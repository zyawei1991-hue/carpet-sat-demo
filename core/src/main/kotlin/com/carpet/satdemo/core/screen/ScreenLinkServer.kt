package com.carpet.satdemo.core.screen

import com.carpet.satdemo.core.protocol.CommandType
import com.carpet.satdemo.core.protocol.MsgType
import com.carpet.satdemo.core.protocol.ScreenCodec
import com.carpet.satdemo.core.protocol.ScreenMessage
import java.net.InetSocketAddress
import java.nio.channels.ByteChannel
import java.nio.channels.SelectionKey
import java.nio.channels.SocketChannel
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.java_websocket.WebSocket
import org.java_websocket.WebSocketAdapter
import org.java_websocket.WebSocketImpl
import org.java_websocket.WebSocketServerFactory
import org.java_websocket.drafts.Draft
import org.java_websocket.enums.ReadyState
import org.java_websocket.exceptions.InvalidDataException
import org.java_websocket.framing.CloseFrame
import org.java_websocket.handshake.ClientHandshake
import org.java_websocket.handshake.ServerHandshakeBuilder
import org.java_websocket.server.DefaultWebSocketServerFactory
import org.java_websocket.server.WebSocketServer

/**
 * 手机当服务端，微雪圆屏当客户端。契约见 protocol/screen-link.md。
 *
 * 明文 ws 而非 wss，是有意的偏离，理由记在 docs/DECISIONS.md：
 * 圆屏侧要连自签证书得在固件里塞 TLS 栈和证书校验旁路，演示 LAN 上换来的实际安全性接近 0，
 * 但工程量会把 W2 直接吃掉。替代控制是三层：默认拒绝接入 + screen_id 白名单 + 只在演示时开。
 * 量产前这条必须重新评估，不能当既成事实带过去。
 *
 * [port] 默认是现场那个 8443；单测要绑一个系统给的临时端口（同一台机器上两个测试进程撞同一个口，
 * 失败原因就变成"端口被占"而不是被测的那件事），所以这一格能从外面传进来。
 */
class ScreenLinkServer(
    private val whitelist: MutableSet<String> = mutableSetOf(DEFAULT_SCREEN_ID),
    port: Int = PORT,
    private val staleHandshakeSweepMs: Long = STALE_HANDSHAKE_SWEEP_MS,
) : WebSocketServer(InetSocketAddress(port)) {

    @Volatile
    var accepting: Boolean = false
        set(value) {
            field = value
            if (!value) closeClients()
        }

    @Volatile
    var onMessage: (ScreenMessage) -> Unit = {}

    /** hello 过了白名单之后回调，参数是整条消息（回执要引用它的 seq） */
    var onHello: (ScreenMessage) -> Unit = {}

    /**
     * 有没有任何一条 TCP 接入尝试到过这台手机。**它与 clientCount 是两件事**：
     * 0 台在线 + 0 次尝试 = 屏根本没进这张网（包到不了手机，App 改什么都不会好）；
     * 0 台在线 + 有尝试 = 屏进来了但被 demo lock / 白名单挡了，App 该把原因说清。
     * 现场分不清这两种时只能两头互相甩锅，所以这一格单独可测。
     */
    val attemptCount: Int get() = attempts.get()

    /** 每次重开接入点清零：这一格说的是"这个接入点起来之后来过几拨"，不是进程一辈子 */
    private val attempts = AtomicInteger(0)

    /**
     * 断开回调。参数是 screen_id，**识别不出来时给 null**（连上没发 hello 就走的连接）。
     * 设备总线要靠这一句把屏标成离线 —— 只靠 clientCount 变化的话，
     * 三台屏里断一台，台账上会留下两台"刚才还在"的幽灵。
     */
    var onDisconnect: (String?) -> Unit = {}

    /**
     * 解不开的帧：(原文, 为什么)。
     *
     * 只关连接不吭声是明天现场最难查的一种失败 —— 固件那侧是手写 cJSON，
     * 第一版一定会发歪某一种帧。把原文和原因交出去，排查从"猜字段"变成"读一行日志"。
     */
    var onContractError: (String, String) -> Unit = { _, _ -> }

    /**
     * 一条已经到手的连接被我们亲手关掉：(原因, 说明了什么)。
     * **必须能被宿主记进日志** —— 现场三种失败（屏没进网 / 被 demo lock 挡 / 编号不在白名单）
     * 在「未连接」三个字里长得一模一样，只有这一行能把后两种从前一种里摘出来。
     */
    var onRejected: (String) -> Unit = {}

    /**
     * 往一条已经不算活着的连接上写帧。参数是原因，由宿主记进运行时日志。
     * 现场最常见的触发是拔屏的电源：不设这一句，1Hz 那圈循环整个死掉，
     * 表现是"拔了一块屏，另一块屏从此再也不更新"。
     */
    var onSendError: (String) -> Unit = {}

    /**
     * 接入点本身起不来（端口被占、进程里还留着旧 accept）。
     *
     * Java-WebSocket 1.5.6 的 bind 发生在选择线程里（`doSetupSelectorAndServerThread`），
     * `start()` 当场不会抛，`BindException` 是从 `onError(null, ex)` 异步出来的 ——
     * 不把这一句接出来，端口冲突在 App 上就只剩一页「服务运行中」。
     */
    var onServerError: (Exception) -> Unit = {}

    private val known = ConcurrentHashMap<String, WebSocket>()

    /**
     * 每条连接谈下来的契约版本。对话通道只对 v2 发 ——
     * 老固件解不开未知类型会**直接断连**（我们这边就是这么规定的），
     * 所以"多一个通道"绝不能变成"把已经连上的屏踢下线"。
     */
    private val negotiated = ConcurrentHashMap<WebSocket, Int>()

    /**
     * TCP 已 accept 但还没完成 WS 握手的连接登记表。
     *
     * **这些连接不在 [connections] 里**（库要等握手完成才 addConnection），
     * 只挂在 selector key 的 attachment 上 —— 上一版清扫扫 [connections] 永远扫不到它们，
     * 屏侧每 40s 一拨的僵尸就这样一路堆到把服务拖死（12-20 联测实证：后半段连 TCP
     * 建连都超时）。登记在 factory 建连接那一刻（= 内核 accept 之后立刻），
     * 销账在 [onClose] 与清扫关掉之后。
     */
    private val accepted: MutableSet<WebSocket> = ConcurrentHashMap.newKeySet()

    init {
        setWebSocketFactory(object : WebSocketServerFactory {
            private val delegate = DefaultWebSocketServerFactory()
            override fun createWebSocket(listener: WebSocketAdapter, draft: Draft): WebSocketImpl =
                delegate.createWebSocket(listener, draft).also(::track)
            override fun createWebSocket(listener: WebSocketAdapter, drafts: List<Draft>): WebSocketImpl =
                delegate.createWebSocket(listener, drafts).also(::track)
            override fun wrapChannel(channel: SocketChannel, key: SelectionKey): ByteChannel =
                delegate.wrapChannel(channel, key)
            override fun close() = delegate.close()
        })
    }

    /**
     * accept 计数 + 未握手登记，挂在 factory 建连接这一格（= TCP accept 成功）。
     * **不能挂在握手关口**：僵尸连接根本不发 Upgrade，挂在那里会把它整段漏掉，
     * 现场又会把「屏一直在敲」错读成「屏根本没进这张网」。
     */
    private fun track(ws: WebSocket) {
        attempts.incrementAndGet()
        accepted.add(ws)
    }

    val clientCount: Int get() = connections.count { it.isOpen }

    /** 有没有任何一条连接能收对话。App 上那句"圆屏可以说话"要读这个，不靠猜 */
    val dialogReady: Boolean get() = negotiated.values.any { it >= 2 } && connections.any { it.isOpen }

    /**
     * 现场改白名单。出厂烧死一个 id 这件事在演示现场是必错的：
     * 屏是量产固件、id 由卖方写，烧错了今天就没有展示端。
     * 加进来的同时**把它连上**（如果它已经在重试），所以这里不清 accepting。
     */
    fun allow(screenId: String): Boolean = whitelist.add(screenId.trim())

    fun revoke(screenId: String) {
        whitelist.remove(screenId)
        known.remove(screenId)?.let { runCatching { it.close(CLOSE_POLICY, "revoked") } }
    }

    /** 台账要显示"允许哪几台接入"，所以这一份得能被读 */
    fun allowed(): Set<String> = whitelist.toSet()

    /**
     * 握手阶段的关口：HTTP Upgrade 到达、WS 升级完成**之前**。
     *
     * 12-20 屏侧联测实锤的病：拒绝逻辑原先长在 [onOpen] 里 —— 升级已经完成才 close，
     * 服务端先答 101 再掐线；而服务一旦僵死（内核 accept 了但从没有应用层字节出去），
     * 屏侧每 40s 一拨、errno=119 挂满超时窗，"没人应门"和"把门关上"在串口上长得一模一样。
     * 把拒绝提前到这一格并抛 [InvalidDataException]，Java-WebSocket 会**先写一行真实的
     * HTTP/1.1 404 WebSocket Upgrade Failure** 再关连接 —— 屏侧（或 PC 直测）只要收到任何
     * HTTP 字节，就证明服务进程活着，现场不再需要两头互相甩锅。
     *
     * 接入计数不在这格：挂在这里会把不发 Upgrade 的僵尸连接整段漏掉——它们连 HTTP 都
     * 不会发，计数已挪到 factory 建连接那一格（= TCP accept），见 [track]。
     */
    override fun onWebsocketHandshakeReceivedAsServer(
        conn: WebSocket,
        draft: Draft,
        request: ClientHandshake,
    ): ServerHandshakeBuilder {
        if (!accepting) {
            onRejected("「允许圆屏接入」没开（屏到了，是 App 把它挡下的）——握手阶段直接回 HTTP，不再升级后掐线")
            throw InvalidDataException(CloseFrame.REFUSE, "demo lock")
        }
        return super.onWebsocketHandshakeReceivedAsServer(conn, draft, request)
    }

    override fun onOpen(conn: WebSocket, handshake: ClientHandshake) {
        // 计数已挪到 accept 那格（factory track），这里不再重复记
        if (!accepting) {
            // 正常到不了这一格（握手阶段已拒）；留它只兜「握手与 onOpen 之间开关被关掉」的窄窗
            onRejected("「允许圆屏接入」没开（屏到了，是 App 把它挡下的）")
            conn.close(CLOSE_POLICY, "demo lock")
            return
        }
        // 首帧必须是 hello，否则拿不到 screen_id 没法校验白名单
    }

    override fun onMessage(conn: WebSocket, message: String) {
        val msg = runCatching { ScreenMessage.decode(message) }.getOrElse { ex ->
            onContractError(message, ex.message ?: ex.toString())
            conn.close(CLOSE_POLICY, "bad contract")
            return
        }
        val hello = msg.hello
        if (hello != null) {
            if (hello.screenId !in whitelist) {
                onRejected("编号 ${hello.screenId} 不在白名单里（屏到了，是 App 把它挡下的）")
                conn.close(CLOSE_POLICY, "unknown screen")
                return
            }
            known[hello.screenId] = conn
            negotiated[conn] = ScreenCodec.negotiated(hello.protocols)
            onHello(msg)
        }
        // 展示端主动告别：固件在重启/换底座前会发一条。当场把它从台账摘掉，
        // 不用等 TCP FIN —— 演示现场拔电是常态，等 FIN 会让那台屏在页面上挂几十秒
        if (msg.t == MsgType.bye && hello == null) {
            known.entries.filter { it.value === conn }.forEach { (id, c) ->
                known.remove(id)
                runCatching { c.close(CLOSE_POLICY, "bye") }
                onDisconnect(id)
            }
        }
        onMessage(msg)
    }

    /**
     * 半开/僵死连接的清扫线程。Java-WebSocket 自带的 connectionLostTimeout 只盯 OPEN
     * 状态（ping/pong），而卡在 [ReadyState.NOT_YET_CONNECTED] 的 —— TCP 已被 accept、
     * HTTP Upgrade 一直没到或没被处理 —— 不在任何超时机制里，也**不在 [connections] 里**
     * （库要等握手完成才收录）：屏侧每 40s 一拨的僵尸就这样一路堆到把服务拖死
     * （12-20 屏侧实测后半段连 TCP 建连都超时）。每 [staleHandshakeSweepMs] 扫一遍
     * [accepted] 登记表，凡停在 NOT_YET_CONNECTED 的一律关掉：健康握手毫秒级完成，
     * 会停留一个清扫周期的只剩僵尸。
     */
    private var reaper: ScheduledExecutorService? = null

    override fun onStart() {
        // Java-WebSocket 1.5 要求实现；接入日志由 DemoRuntime 打，这里不重复。
        // 清扫线程幂等起：stop→start 的重启会再进这一格，不许堆出第二条
        if (reaper == null) {
            reaper = Executors.newSingleThreadScheduledExecutor { r ->
                Thread(r, "screen-link-reaper").apply { isDaemon = true }
            }.also { ex ->
                ex.scheduleWithFixedDelay(
                    {
                        runCatching {
                            accepted.removeAll { conn ->
                                when (conn.readyState) {
                                    ReadyState.NOT_YET_CONNECTED -> {
                                        // 库的礼貌关闭对未握手连接只走到 flushAndClose，
                                        // fd 释放要等 selector 线程收尾；屏 40s 一拨的节奏
                                        // 等不起排队 —— 关完立刻摘 key、关通道，本轮就释放
                                        conn.close(CLOSE_POLICY, "handshake stale")
                                        (conn as? WebSocketImpl)?.let { impl ->
                                            runCatching { impl.selectionKey?.cancel() }
                                            runCatching { impl.channel?.close() }
                                        }
                                        false
                                    }
                                    // 关完的下一个周期销账；[onClose] 也会销，这里只兜漏
                                    ReadyState.CLOSED -> true
                                    else -> false
                                }
                            }
                        }
                    },
                    staleHandshakeSweepMs,
                    staleHandshakeSweepMs,
                    TimeUnit.MILLISECONDS,
                )
            }
        }
    }

    /**
     * 1.5.6 没有 onStop 回调，停机入口全链汇到 `stop(int, String)`（stop()→stop(0)→这里），
     * 覆写这一格收清扫线程；重启（start）时 [onStart] 会再起，幂等。
     */
    override fun stop(timeoutMs: Int, closeMessage: String) {
        reaper?.shutdownNow()
        reaper = null
        accepted.clear()
        super.stop(timeoutMs, closeMessage)
    }

    override fun onClose(conn: WebSocket, code: Int, reason: String, remote: Boolean) {
        accepted.remove(conn)
        negotiated.remove(conn)
        var gone: String? = null
        val it2 = known.entries.iterator()
        while (it2.hasNext()) {
            val e = it2.next()
            if (e.value === conn) {
                it2.remove()
                gone = e.key
            }
        }
        onDisconnect(gone)
    }

    override fun onError(conn: WebSocket?, ex: Exception?) {
        if (ex == null) return
        // conn == null 是服务端级别（bind 失败、选择器关闭失败），不是某一条连接的事
        if (conn == null) onServerError(ex) else ex.printStackTrace()
    }

    /**
     * 广播，并**数出每一帧都写进发送通道的连接台数**。
     *
     * 这个数字只到传输层为止：java-websocket 的 `send` 是 void，`photo_chunk` / `audio_chunk`
     * 按契约**不回 ack、不重试、不排队**（见 `protocol/ScreenLink.CommandType.photo_chunk`），
     * 所以「写进去」不等于「屏画出来了」—— 后半句的唯一证据是屏自己经 `page_report` 报上来的那一页。
     * 但返回 0 和「压根没连上」仍是两件事：0 = 连接在手却一帧都没写进去（刚掉、发送即错、
     * 或这块屏的固件把这条通道整条过滤掉了）。旧版这里返回 Unit 且不看 [sendOrDrop] 的结果，
     * 于是宿主那句「照片已经推过去了」在 0 台写进时照样说 —— 那条谎正是 owner 两次「发图没反应」查不下去的入口。
     */
    fun broadcast(messages: List<ScreenMessage>): Int {
        if (!accepting || messages.isEmpty()) return 0
        // 一条消息一帧，圆屏那边不用拆包。按每条连接谈下来的版本过滤：v1 收不到 dialog
        var written = 0
        connections.forEach { conn ->
            if (!conn.isOpen) return@forEach
            val ver = negotiated[conn] ?: 1
            var wrote = 0
            var all = true
            messages.forEach { if (deliverable(it, ver)) { wrote++; if (!sendOrDrop(conn, it)) all = false } }
            // 一帧都没写出去的连接不算数：老固件的 photo_chunk 全被版本过滤掉了，
            // 数进去就等于把"这块屏收不了图"报成"这块屏收到了"
            if (wrote > 0 && all) written++
        }
        return written
    }

    /**
     * 这一帧这条连接画不画得出来。**每加一条新通道就在这儿多一条**，不要靠"应该都升级了"：
     * 固件解不开陌生的 `t` 是直接关连接，而 v3 之前的固件收到 `audio_chunk` 只会忽略 ——
     * 后者才是我们要的失败方式（文字照念，只是没声音）。
     */
    private fun deliverable(msg: ScreenMessage, ver: Int): Boolean = when {
        msg.t == MsgType.dialog -> ver >= 2
        msg.command?.cmd == CommandType.audio_chunk -> ver >= 3
        // photo_chunk 同挂在 v3 的 command 上：老固件收到不认识的 cmd 只丢帧不断线，
        // 这里过滤是"本来就收不到的连接别白送"，不是防掉线
        msg.command?.cmd == CommandType.photo_chunk -> ver >= 3
        // nav_shape 是 v4 上加的第四条下行。这里过滤同样是"省流量"而不是"防掉线"：
        // 认不出的 cmd 只丢帧。但几何线一单有几十帧，发给收不到的连接是纯浪费那台的 Wi-Fi
        msg.command?.cmd == CommandType.nav_shape -> ver >= 4
        else -> true
    }

    /** 有没有任何一条连接能收语音。彩排台/App 用它决定要不要跑 TTS —— 白跑一遍 TTS 是白等一秒 */
    val audioReady: Boolean get() = negotiated.values.any { it >= 3 } && connections.any { it.isOpen }

    /**
     * 在线连接里谈下来的最高契约版本；0 = 一条都没接上。
     *
     * **必须能被外面读到**：屏上没声音的两种原因（没连 / 固件只报到 v2）在界面上长得一样，
     * 而用户能做的事完全不同 —— 前者去配对，后者要去刷固件。旧版只有 `audioReady` 一个布尔，
     * 语音那条路撞上 v2 时静默返回，一行日志都没有，现场只能猜。
     */
    val negotiatedVersion: Int get() = negotiated.values.maxOrNull() ?: 0

    /**
     * 出站唯一出口（`broadcast` 每条连接、`sendTo` 单发），所以**按版本降级也只在这儿做一次**：
     * `docs/MAINTENANCE.md` 验收判据 #4 要的是「老固件永远收不到 `maint`」，挂在某一条调用点上早晚漏一条路。
     * 另外 `isOpen == true` 不等于可写：这一句抛出来的异常必须在这里被吃掉，
     * 不能顺着调用栈爬回 1Hz 循环。
     *
     * 返回的是「这一帧交出去了没有」，不是「屏收到了」：`send` 是 void、也不给队列结果，
     * 连接正在关时它既不抛也不送达 —— 所以每帧前再读一次 `isOpen`，把能读到的那一点实情用上。
     */
    private fun sendOrDrop(conn: WebSocket, message: ScreenMessage): Boolean {
        if (!conn.isOpen) return false
        return try {
            conn.send(ScreenCodec.forVersion(message, negotiated[conn] ?: 1).encode())
            true
        } catch (e: Exception) {
            negotiated.remove(conn)
            onSendError(e.message ?: e.javaClass.simpleName)
            runCatching { conn.close(CLOSE_POLICY, "send failed") }   // 真正的摘除走 onClose，那儿已经在清台账了
            false
        }
    }

    /**
     * 只发给某个 screen_id。hello 之后才认得出连接是谁，所以建链时的那条 ack
     * 只能走这里 —— 用 broadcast 会把车主位置发给还没通过白名单校验的连接。
     */
    fun sendTo(screenId: String, message: ScreenMessage) {
        if (!accepting) return
        val conn = known[screenId] ?: return
        if (conn.isOpen && deliverable(message, negotiated[conn] ?: 1)) sendOrDrop(conn, message)
    }

    private fun closeClients() {
        connections.forEach { runCatching { it.close(CLOSE_POLICY, "demo lock") } }
        known.clear()
        negotiated.clear()
    }

    companion object {
        const val PORT = 8443
        const val CLOSE_POLICY = 1000
        const val DEFAULT_SCREEN_ID = "WS175B-A3F7"

        /** 现场默认清扫周期：屏 40s 一拨的节奏下，30s 一扫保证堆不过两拨 */
        const val STALE_HANDSHAKE_SWEEP_MS = 30_000L
    }
}
