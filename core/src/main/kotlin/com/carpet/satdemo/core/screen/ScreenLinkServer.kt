package com.carpet.satdemo.core.screen

import com.carpet.satdemo.core.protocol.CommandType
import com.carpet.satdemo.core.protocol.MsgType
import com.carpet.satdemo.core.protocol.ScreenCodec
import com.carpet.satdemo.core.protocol.ScreenMessage
import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.java_websocket.WebSocket
import org.java_websocket.WebSocketAdapter
import org.java_websocket.WebSocketImpl
import org.java_websocket.drafts.Draft
import org.java_websocket.enums.ReadyState
import org.java_websocket.exceptions.InvalidDataException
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
    /**
     * 一条 TCP 连上来、迟迟不发完 WS Upgrade 就算僵死，[HANDSHAKE_TIMEOUT_MS] 毫秒后回收。
     * 单测里调小以便几十毫秒内看到效果；现场默认 5s（屏 40s 一拨，5s 足够完成握手）。
     */
    private val handshakeTimeoutMs: Long = HANDSHAKE_TIMEOUT_MS,
    /** [reapStaleHandshakes] 的扫描周期，单测调小 */
    private val reapIntervalMs: Long = REAP_INTERVAL_MS,
) : WebSocketServer(InetSocketAddress(port)) {

    @Volatile
    var accepting: Boolean = false
        set(value) {
            field = value
            if (!value) closeClients()
        }

    /**
     * 每条 TCP 连接 accept 进来的时刻（毫秒），键是连接对象本身。
     *
     * 这是"半开连接回收"的账本：Java-WebSocket 1.5.6 单 selector 线程 accept 之后才等人发
     * HTTP Upgrade，对端的 [onOpen] 要等握手走完才回调。卡在握手阶段的连接既不在 [known]
     * 也不在 negotiated 里，库自己只在 ReadyState.OPEN 上跑 connectionLostTimeout（默认 60s），
     * 所以半开连接没有任何回收 —— 屏每 40s 拨一次、连续数小时，堆积的连接把 selector 和
     * accept backlog 堵死，最终 TCP 建连也超时（12-20 现场实证）。这里自己记时刻、定时扫。
     */
    private val acceptedAt = ConcurrentHashMap<WebSocket, Long>()

    /** 被握手阶段拒绝的连接数（accepting=false 时也有字节应答，不再静默挂死） */
    private val handshakeRejects = AtomicInteger(0)

    val handshakeRejectCount: Int get() = handshakeRejects.get()

    /** 被回收的僵死半开连接数，现场日志/单测都靠它确认回收真的发生 */
    private val staleReaped = AtomicInteger(0)

    val staleReapCount: Int get() = staleReaped.get()

    @Volatile
    private var reaper: ScheduledExecutorService? = null

    init {
        // 覆写 factory，在每条连接刚被 accept（还没握手）时记一笔时刻。
        // 这是唯一能覆盖"卡在握手阶段、永远到不了 onOpen"的连接的位置。
        setWebSocketFactory(object : DefaultWebSocketServerFactory() {
            override fun createWebSocket(wsl: WebSocketAdapter, drafts: List<Draft>): WebSocketImpl {
                val conn = super.createWebSocket(wsl, drafts)
                acceptedAt[conn] = System.currentTimeMillis()
                return conn
            }
        })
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
     * 握手阶段就把"没放行"和"协议不合"变成一条真实的 HTTP 响应发回去。
     *
     * 根因就在这里：Java-WebSocket 只有在 `onWebsocketHandshakeReceivedAsServer` 正常返回时
     * 才会写 101 字节；一旦这条钩子抛 [InvalidDataException]，库会走
     * `closeConnectionDueToWrongHandshake` —— 先 write 一条 `HTTP/1.1 404 WebSocket Upgrade
     * Failure` 的响应（有字节），再关连接（见 1.5.6 字节码，非我臆测）。
     *
     * 旧代码在 [onOpen] 里 `conn.close()` 拒绝：那时 101 已经是"过去式"，但屏侧抓到的是
     * "http=0 / errno=119 握手超时" —— 因为连接根本没走到写响应那一步就被静默 close 了，
     * 屏只能干等到超时。把拒绝前移到握手阶段，屏能立刻收到 HTTP 字节：
     * 收到任何 HTTP 回复（401 也算）即坐实"服务活着，只是没放行/协议不合"，排查不再互相甩锅。
     *
     * 注意白名单要等 hello 帧里的 screen_id，握手里拿不到，那一路仍在 [onMessage] 里 close。
     */
    override fun onWebsocketHandshakeReceivedAsServer(
        conn: WebSocket,
        draft: Draft,
        request: ClientHandshake,
    ): ServerHandshakeBuilder {
        attempts.incrementAndGet()
        if (!accepting) {
            handshakeRejects.incrementAndGet()
            onRejected("「允许圆屏接入」没开（握手阶段回 HTTP 404 字节应答，不再静默挂死）")
            throw InvalidDataException(REJECT_HTTP_STATUS, "pairing not established: demo lock")
        }
        return super.onWebsocketHandshakeReceivedAsServer(conn, draft, request)
    }

    override fun onOpen(conn: WebSocket, handshake: ClientHandshake) {
        // 握手走完了，从半开账本里摘掉；这条连接从此由 connectionLostTimeout 管活
        acceptedAt.remove(conn)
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

    override fun onStart() {
        // 半开回收守护：单 selector 线程 accept 后卡在握手的连接不会被库自己的
        // connectionLostTimeout（只在 OPEN 上跑）回收，只能自己定时扫（见 acceptedAt 注释）。
        reaper = Executors.newSingleThreadScheduledExecutor { r ->
            Thread(r, "screenlink-handshake-reaper").apply { isDaemon = true }
        }.also { ex ->
            ex.scheduleAtFixedRate(
                { runCatching { reapStaleHandshakes() } },
                reapIntervalMs, reapIntervalMs, TimeUnit.MILLISECONDS,
            )
        }
    }

    /**
     * 回收卡在握手阶段的半开连接：留在 [acceptedAt] 里的就是 accept 了但没走到 [onOpen] 的。
     * 屏每 40s 拨一次、连续数小时，这些连接既不会收到响应也不会被库回收，堆满 accept 队列后
     * 连 TCP 建连都超时（12-20 现场实证）。这里按 accept 时刻超时关闭，计数留给日志/单测确认。
     */
    private fun reapStaleHandshakes() {
        val deadline = System.currentTimeMillis() - handshakeTimeoutMs
        acceptedAt.forEach { (conn, t) ->
            if (t < deadline && acceptedAt.remove(conn, t)) {
                staleReaped.incrementAndGet()
                runCatching { conn.close(CLOSE_POLICY, "handshake timeout") }
            }
        }
    }

    override fun onClose(conn: WebSocket, code: Int, reason: String, remote: Boolean) {
        acceptedAt.remove(conn)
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
        /** 一条 TCP 连上来、5s 内没走完 WS Upgrade 就算僵死半开，交给 reaper 回收 */
        const val HANDSHAKE_TIMEOUT_MS = 5_000L
        /** reaper 扫描周期 */
        const val REAP_INTERVAL_MS = 1_000L
        /** Java-WebSocket 握手失败时实际写出的响应是 HTTP/1.1 404，这里只作语义标注 */
        const val REJECT_HTTP_STATUS = 404
    }
}
