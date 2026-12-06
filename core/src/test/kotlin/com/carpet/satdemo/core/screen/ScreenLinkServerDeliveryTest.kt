package com.carpet.satdemo.core.screen

import com.carpet.satdemo.core.ai.PhotoChunks
import com.carpet.satdemo.core.nav.NavShapes
import com.carpet.satdemo.core.protocol.CommandPayload
import com.carpet.satdemo.core.protocol.CommandType
import com.carpet.satdemo.core.protocol.FenceState
import com.carpet.satdemo.core.protocol.GeodeticPosition
import com.carpet.satdemo.core.protocol.GnssSource
import com.carpet.satdemo.core.protocol.GnssState
import com.carpet.satdemo.core.protocol.HelloPayload
import com.carpet.satdemo.core.protocol.LinkPrimary
import com.carpet.satdemo.core.protocol.LinkState
import com.carpet.satdemo.core.protocol.MsgType
import com.carpet.satdemo.core.protocol.NavManeuver
import com.carpet.satdemo.core.protocol.NavState
import com.carpet.satdemo.core.protocol.SatPhase
import com.carpet.satdemo.core.protocol.SatState
import com.carpet.satdemo.core.protocol.ScreenMessage
import com.carpet.satdemo.core.protocol.SosLevel
import com.carpet.satdemo.core.protocol.SosState
import com.carpet.satdemo.core.protocol.StatePayload
import java.net.InetSocketAddress
import java.net.URI
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.java_websocket.client.WebSocketClient
import org.java_websocket.handshake.ServerHandshake

/**
 * `broadcast` 那个计数是 12-02 从一句谎里抠出来的：owner 两次说「发图圆屏收不到」，
 * 而 App 卡上每次都念「照片已经推过去了」—— 因为旧版 broadcast 返回 Unit，写没写出去没人知道。
 *
 * 这一组用**真 socket**（临时端口 + 真 WebSocketClient）钉三件事，都要真连接才称得出来，
 * 造假不了：① 连上并 hello 过的连接，帧确实被数进去；② 只谈到 v1 的固件，photo_chunk 被版本
 * 闸整条挡掉，**不许**算成"这块屏接住了"；③ 连接关掉之后计数归 0。
 *
 * 说清楚这一层的边界：这里称的是"写进了发送通道"，不是"屏画出来了"。后者按契约没有 ack
 * （`ScreenLink.CommandType.photo_chunk` 明写不回执行结果），唯一的实证是屏经 `page_report` 报上来的那一页。
 */
class ScreenLinkServerDeliveryTest {

    private val clients = mutableListOf<WebSocketClient>()
    private var server: ScreenLinkServer? = null
    private var port: Int = 0

    @AfterTest
    fun tearDown() {
        clients.forEach { runCatching { it.close() } }
        clients.clear()
        server?.let { runCatching { it.stop(300) } }
        server = null
    }

    /** 自己占一个空闲口再放掉，比绑死 8443 好：撞口的失败原因不是被测的那件事 */
    private fun freePort(): Int = java.net.ServerSocket(0).use { it.localPort }

    private fun started(): ScreenLinkServer {
        port = freePort()
        val s = ScreenLinkServer(port = port)
        server = s
        s.accepting = true
        s.start()
        // start() 之后 bind 还在选择线程里跑，先拿裸 TCP 探到端口真在接了再往上连。
        // 12-04 全量回归那三条红就是这个坑：见 [connect]
        assertTrue(awaitListening(), "服务端 $port 口一直没开始接听")
        return s
    }

    private fun awaitListening(): Boolean {
        val deadline = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < deadline) {
            val ok = runCatching { java.net.Socket().use { it.connect(InetSocketAddress("127.0.0.1", port), 300) } }.isSuccess
            if (ok) return true
            Thread.sleep(50)
        }
        return false
    }

    /**
     * 连一条并送 hello；[protocols] 就是这块"屏"申报的契约档位。
     *
     * 只建一个客户端，**失败也不换新的**：上一版这里写的是"1 秒没连上就 close 掉重建"，全量跑
     * （491 条一起抢 CPU）时那个 1 秒超时会先于握手落地，被丢掉的那条客户端随后仍连上服务端
     * 并留在 `connections` 里 —— 于是 `broadcast` 数到 2 台，第 3 条用例关掉自己那条后计数也不归 0，
     * 三条红的是同一件事。单隔离跑必过、全量必挂就是这么来的。
     */
    private fun connect(s: ScreenLinkServer, protocols: List<Int>?): WebSocketClient {
        val c = newClient()
        clients += c
        assertTrue(c.connectBlocking(10, TimeUnit.SECONDS), "客户端连不上这台服务端（端口 $port）")
        assertTrue(awaitUntil { s.clientCount == 1 }, "服务端上挂了 ${s.clientCount} 条连接，这一条称不出交付台数")
        c.send(
            ScreenMessage(
                t = MsgType.hello,
                seq = 1,
                hello = HelloPayload(screenId = ScreenLinkServer.DEFAULT_SCREEN_ID, fw = "test", protocols = protocols),
            ).encode(),
        )
        return c
    }

    private fun newClient(): WebSocketClient = object : WebSocketClient(URI.create("ws://127.0.0.1:$port")) {
        override fun onOpen(handshake: ServerHandshake) {}
        override fun onMessage(message: String) {}
        override fun onClose(code: Int, reason: String, remote: Boolean) {}
        override fun onError(ex: Exception) {}
    }

    private fun awaitUntil(cond: () -> Boolean): Boolean {
        val deadline = System.currentTimeMillis() + 5_000
        while (System.currentTimeMillis() < deadline) {
            if (cond()) return true
            Thread.sleep(20)
        }
        return false
    }

    /** 一张 3 KB 的"照片" → 至少两帧 photo_chunk，够看出是逐帧写还是整批丢 */
    private fun photoFrames(): List<ScreenMessage> =
        PhotoChunks.commands("a-test", ByteArray(3_000) { (it % 251).toByte() }, 1_700_000_000_000L)

    @Test
    fun `连上并 hello 过的连接，帧被数进交付台数`() {
        val s = started()
        connect(s, listOf(3, 4))
        assertTrue(awaitUntil { s.negotiatedVersion >= 3 }, "hello 没谈到 v3：档位始终是 ${s.negotiatedVersion}")
        val frames = photoFrames()
        assertTrue(frames.size >= 2, "这张图只切出 ${frames.size} 帧，测不出逐帧写")
        assertEquals(1, s.broadcast(frames), "一块谈成 v3 的屏在线，broadcast 却没数到它")
        // 没连上的那一台不该被凭空算进第二条：这里只有一条连接，计数必须正好是 1
        assertEquals(1, s.broadcast(listOf(wakeFrame())))
    }

    @Test
    fun `只谈到 v1 的固件收不到图，不许算成接住`() {
        val s = started()
        connect(s, listOf(1))
        assertTrue(awaitUntil { s.negotiatedVersion >= 1 }, "hello 没落档位")
        // 连接在、帧也切好了，但 photo_chunk 整条被版本闸挡掉 → 0 台，不是 1 台
        assertEquals(0, s.broadcast(photoFrames()), "v1 固件收不到图，却被数成了接住")
        // 同一条连接上不带版本闸的那一帧仍能写出去：证明上面的 0 是"这一条通道挡了"，不是"根本没连上"
        assertEquals(1, s.broadcast(listOf(wakeFrame())), "连接活着却连未分档的帧都没写进去")
    }

    @Test
    fun `连接关掉之后交付归零`() {
        val s = started()
        val c = connect(s, listOf(3, 4))
        assertTrue(awaitUntil { s.negotiatedVersion >= 3 }, "hello 没谈到 v3")
        assertEquals(1, s.broadcast(photoFrames()))
        c.close()
        assertTrue(awaitUntil { s.broadcast(listOf(wakeFrame())) == 0 }, "连接关了还在被数进去")
    }

    /** wake 不在 [ScreenLinkServer] 的版本闸名单里：拿它当"任何档位都写得出去"的那一帧 */
    private fun wakeFrame(): ScreenMessage =
        ScreenMessage(t = MsgType.command, seq = 2, command = CommandPayload(CommandType.wake))

    // —— 12-05 P0：owner「App 里用高德导航，圆屏没有任何导航信息」—— App 侧先自证发到线上。
    // 导航两层：指引骑 state.nav（任何档位都投）、几何走 nav_shape command（只投 v4+），
    // 这正是 nav-frame.md §6 的两条验收口径，在这里用真 socket 各钉一条。

    /** 指引帧。字段照 nav-frame.md §2 必填五项给真值（seg_m=200 不是"不知道"） */
    private fun navStateFrame(): ScreenMessage = ScreenMessage(
        t = MsgType.state,
        seq = 9,
        state = StatePayload(
            link = LinkState(primary = LinkPrimary.cell, cellOk = true, satOk = false),
            sat = SatState(phase = SatPhase.idle, moduleOk = true, queuePending = 0),
            gnss = GnssState(lat = 30.2741, lon = 120.1551, source = GnssSource.phone),
            fence = FenceState(active = false, inside = true),
            sos = SosState(level = SosLevel.normal),
            nav = NavState(
                maneuver = NavManeuver.turn_right,
                segM = 200,
                routeM = 1200,
                etaMin = 4,
                flags = 0,
            ),
        ),
    )

    /** 一条 ~80 米的折线 → 投影分帧，成几何 command 帧（App 起导航第一拍发的那种） */
    private fun navShapeFrames(): List<ScreenMessage> {
        val anchor = GeodeticPosition.of(30.2741, 120.1551)
        val path = listOf(anchor, GeodeticPosition.of(30.2745, 120.1551), GeodeticPosition.of(30.2748, 120.1556))
        val pts = NavShapes.project(anchor, path)
        assertTrue(pts.isNotEmpty(), "这条 80 米折线连 int16 都超不出，测不出分帧")
        return NavShapes.commands("shape-test", anchor, pts, 1_700_000_000_000L)
    }

    private fun connectRecording(s: ScreenLinkServer, protocols: List<Int>?): Pair<WebSocketClient, MutableList<String>> {
        val inbox = mutableListOf<String>()
        val c = object : WebSocketClient(URI.create("ws://127.0.0.1:$port")) {
            override fun onOpen(handshake: ServerHandshake) {}
            override fun onMessage(message: String) {
                synchronized(inbox) { inbox += message }
            }
            override fun onClose(code: Int, reason: String, remote: Boolean) {}
            override fun onError(ex: Exception) {}
        }
        clients += c
        assertTrue(c.connectBlocking(10, TimeUnit.SECONDS), "客户端连不上这台服务端（端口 $port）")
        assertTrue(awaitUntil { s.clientCount == 1 }, "服务端上挂了 ${s.clientCount} 条连接")
        c.send(
            ScreenMessage(
                t = MsgType.hello,
                seq = 1,
                hello = HelloPayload(screenId = ScreenLinkServer.DEFAULT_SCREEN_ID, fw = "test", protocols = protocols),
            ).encode(),
        )
        return c to inbox
    }

    private fun received(inbox: MutableList<String>, mustContain: String): Boolean =
        awaitUntil { synchronized(inbox) { inbox.any { it.contains(mustContain) } } }

    @Test
    fun `v4 屏真收得到导航几何与指引`() {
        val s = started()
        val (_, inbox) = connectRecording(s, listOf(3, 4))
        assertTrue(awaitUntil { s.negotiatedVersion >= 4 }, "hello 没谈到 v4：档位 ${s.negotiatedVersion}")
        assertEquals(1, s.broadcast(navShapeFrames()), "v4 屏在线，几何帧却没写出去")
        assertEquals(1, s.broadcast(listOf(navStateFrame())), "指引帧没写出去")
        assertTrue(received(inbox, "nav_shape"), "线上没看到 nav_shape 帧")
        assertTrue(received(inbox, "\"nav\""), "线上没看到 state.nav 指引块")
    }

    @Test
    fun `v1 屏收得到导航指引 几何被版本闸挡住`() {
        val s = started()
        val (_, inbox) = connectRecording(s, listOf(1))
        assertTrue(awaitUntil { s.negotiatedVersion == 1 }, "hello 没落到 v1")
        assertEquals(0, s.broadcast(navShapeFrames()), "v1 屏不该收到几何，还被数成了接住")
        assertEquals(1, s.broadcast(listOf(navStateFrame())), "指引帧不该被版本闸挡：它骑在 v1 就有的 state 上")
        assertTrue(received(inbox, "\"nav\""), "线上没看到 state.nav 指引块")
    }
}
