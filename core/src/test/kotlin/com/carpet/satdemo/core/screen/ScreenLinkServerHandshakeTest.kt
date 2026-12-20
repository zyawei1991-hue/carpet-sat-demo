package com.carpet.satdemo.core.screen

import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.java_websocket.client.WebSocketClient
import org.java_websocket.handshake.ServerHandshake

/**
 * 12-20 现场实证的回归：屏每 40s 拨 8443，握全卡在 errno=119 / http=0，连拨数小时后 TCP
 * 建连也超时。根因两条，都靠真 socket 钉死，不靠 mock：
 *
 *  1. accepting=false 时旧代码在 onOpen 里 close —— 那一步 101 已是过去式，屏抓到的是
 *     "没有字节、干等超时"。修复把拒绝前移到握手钩子，抛 InvalidDataException 让库写一条
 *     真实 HTTP 响应字节（404 + body）再关。这里发标准 Upgrade，必须读到 HTTP 状态行。
 *  2. 卡在握手阶段（连上但不发完 Upgrade）的半开连接，库自己不回收（connectionLostTimeout
 *     只在 OPEN 上跑）。修复用 [ScreenLinkServer] 的 factory 钩子记 accept 时刻 + 定时扫回收。
 *     这里开一条裸 TCP 只连不发，等到期，必须看到 staleReapCount 增长。
 *
 * 两条都把"服务活着就必回 HTTP 字节"和"半开有回收"变成可称量的断言，现场屏侧一通即可对照。
 */
class ScreenLinkServerHandshakeTest {

    private var server: ScreenLinkServer? = null
    private var port: Int = 0
    private val sockets = mutableListOf<Socket>()
    private val clients = mutableListOf<WebSocketClient>()

    @AfterTest
    fun tearDown() {
        sockets.forEach { runCatching { it.close() } }
        sockets.clear()
        clients.forEach { runCatching { it.close() } }
        clients.clear()
        server?.let { runCatching { it.stop(300) } }
        server = null
    }

    private fun freePort(): Int = java.net.ServerSocket(0).use { it.localPort }

    private fun newServer(accepting: Boolean, handshakeTimeoutMs: Long, reapIntervalMs: Long): ScreenLinkServer {
        port = freePort()
        val s = ScreenLinkServer(port = port, handshakeTimeoutMs = handshakeTimeoutMs, reapIntervalMs = reapIntervalMs)
        server = s
        s.accepting = accepting
        s.start()
        awaitListening()
        return s
    }

    private fun awaitListening() {
        val deadline = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < deadline) {
            if (runCatching { Socket().use { it.connect(InetSocketAddress("127.0.0.1", port), 300) } }.isSuccess) return
            Thread.sleep(50)
        }
        assertTrue(false, "服务端 $port 口一直没开始接听")
    }

    private fun awaitUntil(timeoutMs: Long = 8_000, cond: () -> Boolean): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (cond()) return true
            Thread.sleep(20)
        }
        return false
    }

    /** 标准 WS Upgrade 请求；不带 Sec-WebSocket-Protocol，走最普通的 Draft 6455 路径 */
    private fun wsUpgrade(key: String = "dGhlIHNhbXBsZSBub25jZQ=="): String = buildString {
        append("GET / HTTP/1.1\r\n")
        append("Host: 127.0.0.1:$port\r\n")
        append("Upgrade: websocket\r\n")
        append("Connection: Upgrade\r\n")
        append("Sec-WebSocket-Key: $key\r\n")
        append("Sec-WebSocket-Version: 13\r\n")
        append("\r\n")
    }

    /**
     * ① 未放行（accepting=false）：握手阶段也必须回一条 HTTP 响应字节，而不是静默挂死到超时。
     * 这是 12-20 "http=0 / errno=119" 的直接解药 —— 屏收到状态行即坐实服务活着。
     */
    @Test
    fun `未放行时握手段回 HTTP 字节而非静默挂死`() {
        val s = newServer(accepting = false, handshakeTimeoutMs = 5_000, reapIntervalMs = 200)

        val sock = Socket().also { sockets += it }
        sock.connect(InetSocketAddress("127.0.0.1", port), 2_000)
        sock.soTimeout = 5_000
        sock.getOutputStream().write(wsUpgrade().toByteArray(Charsets.US_ASCII))
        sock.getOutputStream().flush()

        val statusLine = BufferedReader(InputStreamReader(sock.getInputStream(), Charsets.US_ASCII)).readLine()
        assertTrue(
            statusLine != null && statusLine.startsWith("HTTP/1.1 "),
            "握手段没回 HTTP 状态行（拿到: $statusLine）—— 屏侧就会 errno=119 / http=0 干等超时",
        )
        assertTrue(
            awaitUntil { s.handshakeRejectCount >= 1 },
            "握手拒绝没被计数：handshakeRejectCount=${s.handshakeRejectCount}",
        )
        assertEquals(1, s.handshakeRejectCount, "这条连接应恰好拒绝一次")
    }

    /**
     * ② 半开连接回收：连上 TCP 只发半截 Upgrade（不闭合、不搬完握手），停在 NOT_YET_CONNECTED。
     * 到期后 reaper 必须关掉它、计数增长 —— 否则屏每 40s 拨一次会把 accept 队列堆死。
     */
    @Test
    fun `卡在握手的半开连接到期被回收`() {
        val s = newServer(accepting = true, handshakeTimeoutMs = 300, reapIntervalMs = 100)

        val half = Socket().also { sockets += it }
        half.connect(InetSocketAddress("127.0.0.1", port), 2_000)
        // 只发请求行 + 部分头，故意不收尾、不发空行 —— 握手永远走不完
        half.getOutputStream().write("GET / HTTP/1.1\r\nHost: 127.0.0.1:$port\r\nUpgrade: websocket\r\n".toByteArray(Charsets.US_ASCII))
        half.getOutputStream().flush()

        assertTrue(
            awaitUntil { s.staleReapCount >= 1 },
            "半开连接没被回收：staleReapCount=${s.staleReapCount}",
        )
    }

    /**
     * ③ accept 计数覆盖握手阶段：即使没走到 onOpen（被握手段拒掉），attempts 也要 +1，
     * 这样台账"屏来拨过几次"不会因为拒绝而漏计。
     */
    @Test
    fun `握手段拒绝也计入 attempts`() {
        val s = newServer(accepting = false, handshakeTimeoutMs = 5_000, reapIntervalMs = 200)
        val attemptsBefore = s.attemptCount

        val sock = Socket().also { sockets += it }
        sock.connect(InetSocketAddress("127.0.0.1", port), 2_000)
        sock.soTimeout = 5_000
        sock.getOutputStream().write(wsUpgrade().toByteArray(Charsets.US_ASCII))
        sock.getOutputStream().flush()
        BufferedReader(InputStreamReader(sock.getInputStream(), Charsets.US_ASCII)).readLine()

        assertTrue(
            awaitUntil { s.attemptCount > attemptsBefore },
            "握手段拒绝没计入 attempts：before=$attemptsBefore after=${s.attemptCount}",
        )
    }

    /**
     * ④ 放行时握手照常成功（回归保护）：修复不能把正常配对路径弄坏。
     */
    @Test
    fun `放行时握手仍正常建连`() {
        val s = newServer(accepting = true, handshakeTimeoutMs = 5_000, reapIntervalMs = 200)
        val c = object : WebSocketClient(java.net.URI.create("ws://127.0.0.1:$port")) {
            override fun onOpen(handshake: ServerHandshake) {}
            override fun onMessage(message: String) {}
            override fun onClose(code: Int, reason: String, remote: Boolean) {}
            override fun onError(ex: Exception) {}
        }.also { clients += it }
        assertTrue(c.connectBlocking(10, TimeUnit.SECONDS), "放行时正常握手连不上")
        assertTrue(awaitUntil { s.clientCount >= 1 }, "放行时服务端没挂上连接")
        assertEquals(0, s.handshakeRejectCount, "放行路径不应触发握手拒绝")
    }
}
