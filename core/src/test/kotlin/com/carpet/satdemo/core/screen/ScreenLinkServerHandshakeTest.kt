package com.carpet.satdemo.core.screen

import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetSocketAddress
import java.net.Socket
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * 12-20 屏侧联测实锤的病（COM8 串口 + PC 同热点网裸 socket 双向实证）：
 * 屏每 40s 拨 ws 全部 errno=119、http=0 —— App 8443 上 TCP 能建连但一个应用层字节都不出，
 * 后半段连 TCP 建连都超时（半开连接堆死 accept 队列）。
 *
 * 这一组全走**裸 TCP + 手写 HTTP Upgrade**（不用 WebSocketClient：它连不上就抛，
 * 称不出"对端到底回了什么字节"），钉三件事：
 * ① 开关没开时，握手法宝立即被拒且**真有 HTTP 字节回来** —— 屏侧从此分得清
 *    "没人应门"（服务僵死）和"把门关上"（App 主动拒）；
 * ② 升级被拒的那次敲门也计入 attemptCount（原先 onOpen 才数，被拒的全漏）；
 * ③ 不发 Upgrade 的僵尸连接被清扫回收，且扫完服务端依然能正常应答下一拨。
 */
class ScreenLinkServerHandshakeTest {

    private var server: ScreenLinkServer? = null
    private var port: Int = 0

    @AfterTest
    fun tearDown() {
        server?.let { runCatching { it.stop(300) } }
        server = null
    }

    /** 自己占一个空闲口再放掉，比绑死 8443 好：撞口的失败原因不是被测的那件事 */
    private fun freePort(): Int = java.net.ServerSocket(0).use { it.localPort }

    /**
     * 返回 (服务端, 起跑计数)。awaitListening 的探测连接本身就是一次 TCP accept——
     * accept 计数的新语义下它也计入 base，后续断言一律以 base 为零点。
     */
    private fun started(accepting: Boolean, sweepMs: Long = 30_000): Pair<ScreenLinkServer, Int> {
        port = freePort()
        val s = ScreenLinkServer(port = port, staleHandshakeSweepMs = sweepMs)
        server = s
        s.accepting = accepting
        s.start()
        // start() 之后 bind 还在选择线程里跑，先拿裸 TCP 探到端口真在接了再往上连
        assertTrue(awaitListening(), "服务端 $port 口一直没开始接听")
        // connect() 成功只说明内核收了 SYN，selector 线程处理 accept（=计数）还要一点时间；
        // 不等这一拍，base 会随机抓到 0，后面 base+1 的断言就变成抽签
        assertTrue(awaitUntil { s.attemptCount >= 1 }, "探测连接一直没被 accept 计数")
        return s to s.attemptCount
    }

    private fun awaitListening(): Boolean {
        val deadline = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < deadline) {
            val ok = runCatching { Socket().use { it.connect(InetSocketAddress("127.0.0.1", port), 300) } }.isSuccess
            if (ok) return true
            Thread.sleep(50)
        }
        return false
    }

    private fun awaitUntil(cond: () -> Boolean): Boolean {
        val deadline = System.currentTimeMillis() + 5_000
        while (System.currentTimeMillis() < deadline) {
            if (cond()) return true
            Thread.sleep(20)
        }
        return false
    }

    private fun upgradeRequest(): ByteArray = (
        "GET / HTTP/1.1\r\n" +
            "Host: 127.0.0.1:$port\r\n" +
            "Upgrade: websocket\r\n" +
            "Connection: Upgrade\r\n" +
            "Sec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==\r\n" +
            "Sec-WebSocket-Version: 13\r\n\r\n"
        ).toByteArray(Charsets.US_ASCII)

    /** 连上、发标准 Upgrade、读回服务端写出的第一行 */
    private fun dialUpgrade(): String = Socket("127.0.0.1", port).use { sock ->
        sock.soTimeout = 5_000
        sock.getOutputStream().apply { write(upgradeRequest()); flush() }
        BufferedReader(InputStreamReader(sock.getInputStream(), Charsets.ISO_8859_1)).readLine() ?: ""
    }

    @Test
    fun `开关没开时握手阶段就回 HTTP 拒绝字节`() {
        val (s, base) = started(accepting = false)
        val line = dialUpgrade()
        assertTrue(line.startsWith("HTTP/1.1"), "握手被拒时服务端一个 HTTP 字节都没回（现场只能等 40s 超时）：\"$line\"")
        assertFalse(line.contains("101"), "开关没开却完成了 WS 升级（这就是升级后掐线的老病）：\"$line\"")
        assertEquals(base + 1, s.attemptCount, "被拒的敲门也必须计入 attemptCount，否则现场会把「一直被拒」错读成「从没敲过」")
    }

    @Test
    fun `开关开着时正常升级不被新关口误伤`() {
        val (s, base) = started(accepting = true)
        val line = dialUpgrade()
        assertTrue(line.startsWith("HTTP/1.1 101"), "开关开着时升级被误拒：\"$line\"")
        assertEquals(base + 1, s.attemptCount)
    }

    @Test
    fun `不发 Upgrade 的僵尸连接被清扫回收且服务不倒`() {
        val (s, base) = started(accepting = true, sweepMs = 300)
        // 只建 TCP、永远不发 Upgrade：这就是堆死 accept 队列的那种连接
        Socket("127.0.0.1", port).use { zombie ->
            zombie.soTimeout = 200
            assertTrue(
                awaitUntil { runCatching { zombie.getInputStream().read() == -1 }.getOrDefault(false) },
                "清扫周期过了僵尸连接还挂着（accept 队列就是这么被堆死的）",
            )
        }
        // 僵尸被 accept 也被计数（accept 计数新语义的钉子：探测 base + 僵尸 = base+1）
        assertEquals(base + 1, s.attemptCount, "僵尸敲门只数到 ${s.attemptCount}，基线 $base")
        // 扫完服务端必须还活着：下一拨正常握手照常有 HTTP 应答。全量并发下 selector 线程
        // 刚清完僵尸可能有百毫秒级抖动（12-20 1.29.87 首轮闸门实锤单拨 5s 撞空），判据不变
        // ——101 应答必须回来——给 10s 重拨窗口，不把调度抖动误判成服务倒了
        var revived = false
        val deadline = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < deadline && !revived) {
            if (dialUpgrade().startsWith("HTTP/1.1 101")) revived = true
        }
        assertTrue(revived, "清扫之后 10s 内服务端没有一次正常应答握手")
        assertTrue(s.attemptCount >= base + 2, "正常握手未计入 attemptCount（${s.attemptCount}，基线 $base）")
    }
}
