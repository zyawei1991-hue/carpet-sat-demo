package com.carpet.satdemo.app

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.net.Uri
import com.carpet.satdemo.core.ai.AiEndpoint
import com.carpet.satdemo.core.ai.AiGateway
import com.carpet.satdemo.core.ai.AiProvider
import com.carpet.satdemo.core.ai.ScreenCommands
import com.carpet.satdemo.core.ai.AzureSpeech
import com.carpet.satdemo.core.ai.BuiltinSkills
import com.carpet.satdemo.core.ai.CozeProvider
import com.carpet.satdemo.core.ai.DialogBridge
import com.carpet.satdemo.core.ai.ToolWiring
import com.carpet.satdemo.core.ai.EmergencyWords
import com.carpet.satdemo.core.ai.MicUplink
import com.carpet.satdemo.core.ai.OpenAiCompatProvider
import com.carpet.satdemo.core.ai.PermissionTier
import com.carpet.satdemo.core.ai.ReplySource
import com.carpet.satdemo.core.ai.AsrClient
import com.carpet.satdemo.core.ai.AsrResult
import com.carpet.satdemo.core.ai.QwenAsr
import com.carpet.satdemo.core.ai.SiliconFlowAsr
import com.carpet.satdemo.core.ai.asrIsFragment
import com.carpet.satdemo.core.ai.SkillContext
import com.carpet.satdemo.core.ai.screenSceneOf
import com.carpet.satdemo.core.ai.skillContext
import com.carpet.satdemo.core.ai.Turn
import com.carpet.satdemo.core.ai.TurnFrom
import com.carpet.satdemo.core.ai.TurnScene
import com.carpet.satdemo.core.ai.TurnTrace
import com.carpet.satdemo.core.ai.Domain
import com.carpet.satdemo.core.ai.ToolResult
import com.carpet.satdemo.core.memory.FullTurn
import com.carpet.satdemo.core.memory.Speaker
import com.carpet.satdemo.core.memory.MemoryEntry
import com.carpet.satdemo.core.memory.MemoryFact
import com.carpet.satdemo.core.memory.MemoryKind
import com.carpet.satdemo.core.memory.MemoryLedger
import com.carpet.satdemo.core.memory.MemoryRetriever
import com.carpet.satdemo.core.memory.MemoryStore
import com.carpet.satdemo.core.memory.ProfileCursor
import com.carpet.satdemo.core.memory.ProfileExtractor
import com.carpet.satdemo.core.memory.SummaryCompressor
import com.carpet.satdemo.core.vitals.JsonFileVitalPersistence
import com.carpet.satdemo.core.vitals.VitalStore
import com.carpet.satdemo.core.vitals.YuchengVitalSource
import com.carpet.satdemo.core.devices.Device
import com.carpet.satdemo.core.engine.DemoEngine
import com.carpet.satdemo.core.ephemeris.EphState
import com.carpet.satdemo.core.ephemeris.EphemerisSource
import com.carpet.satdemo.core.ephemeris.EphemerisTracker
import com.carpet.satdemo.core.ephemeris.SimulatedEphemerisSource
import com.carpet.satdemo.core.guard.LeaveBehindWatch
import com.carpet.satdemo.core.link.CellStatus
import com.carpet.satdemo.core.modem.RawLine
import com.carpet.satdemo.core.modem.SimulatedModem
import com.carpet.satdemo.core.modem.TpiTracker
import com.carpet.satdemo.core.nav.NavGuide
import com.carpet.satdemo.core.protocol.CommandType
import com.carpet.satdemo.core.protocol.GeodeticPosition
import com.carpet.satdemo.core.protocol.NavState
import com.carpet.satdemo.core.protocol.DialogDir
import com.carpet.satdemo.core.protocol.DialogOrigin
import com.carpet.satdemo.core.protocol.DialogPayload
import com.carpet.satdemo.core.protocol.DialogSource
import com.carpet.satdemo.core.protocol.MsgType
import com.carpet.satdemo.core.protocol.ScreenMessage
import com.carpet.satdemo.core.protocol.ScreenPage
import com.carpet.satdemo.core.runtime.DemoRuntime
import com.carpet.satdemo.core.maint.Judgement
import com.carpet.satdemo.core.maint.Severity
import com.carpet.satdemo.core.maint.Suggestion
import com.carpet.satdemo.core.vehicle.Reading
import com.carpet.satdemo.core.vehicle.ValueSource
import com.carpet.satdemo.core.watch.NotifyForward
import com.carpet.satdemo.core.watch.WatchBridge
import com.carpet.satdemo.core.vehicle.ParkingRecorder
import com.carpet.satdemo.core.vehicle.ParkingSpot
import com.carpet.satdemo.core.vehicle.ReadingKey
import com.carpet.satdemo.core.vehicle.XinyeApiFailure
import com.carpet.satdemo.core.vehicle.XinyeCredentials
import com.carpet.satdemo.core.vehicle.XinyeDigitalKeyClient
import com.carpet.satdemo.core.vehicle.XinyeFailureKind
import com.carpet.satdemo.core.vehicle.XinyeInstruction
import com.carpet.satdemo.core.vehicle.XinyeLookupIdSource
import com.carpet.satdemo.core.vehicle.XinyeReadResult
import com.carpet.satdemo.core.vehicle.XinyeReceipt
import com.carpet.satdemo.core.vehicle.XinyeSendResult
import com.carpet.satdemo.app.ui.Availability
import com.carpet.satdemo.app.ui.Capability
import com.carpet.satdemo.app.ui.ChatScheduleRouter
import com.carpet.satdemo.app.ui.PrivacyTier
import com.carpet.satdemo.app.ui.Scene
import com.carpet.satdemo.app.ui.ScreenDialogLine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt
import com.carpet.satdemo.core.link.SosCopy
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.PrintWriter
import java.io.StringWriter

/** 回包说"没成"的说法，门锁这一条用：认不出的一律留给上层报"未识别"，不猜 */
private fun instructionLooksFailed(lower: String, text: String): Boolean =
    lower.contains("fail") || lower.contains("error") || lower.contains("unsuccess") ||
        lower.contains("not success") || lower.contains("no success") ||
        text.contains("失败") || text.contains("拒绝") || text.contains("未成功") ||
        text.contains("没有成功") || text.contains("未能") || text.contains("无法") || text.contains("不成功")

/** 去标点压空格后的短语，[doorOutcome] 用同一把尺子 */
private fun instructionPhrase(response: String?): String =
    response.orEmpty().trim().lowercase().replace(Regex("[^\\p{L}\\p{N}]+"), " ")
        .replace(Regex("\\s+"), " ").trim()

/**
 * 解锁/锁门的回执判读。收得紧：合作方的回包文案我们没见过（现场才第一次称），
 * 凡是短语表里没有的一律"结果未识别"，界面上把原文留在句子里、由人拿去对合作方，
 * 绝不因为看见一个 "success" 就替车说"已开锁"（红线：不假造执行结果）。
 */
internal fun doorOutcome(response: String?): String {
    val text = response.orEmpty().trim()
    if (instructionLooksFailed(text.lowercase(), text)) return "失败"
    return if (instructionPhrase(response) in setOf(
            "unlock success", "unlock successful", "unlock succeeded", "unlocked",
            "door unlocked", "unlock done", "unlock is success",
            "lock success", "lock successful", "lock succeeded", "locked",
            "lock door success", "door locked", "lock done",
            "解锁成功", "开锁成功", "已解锁", "已开锁", "门锁已打开",
            "锁门成功", "上锁成功", "已上锁", "已锁门", "车门已锁",
        )
    ) "成功" else "结果未识别"
}

/**
 * 从 `BuildConfig` 长出内置的数字钥匙凭证（值只落根目录 `local.properties`，`.gitignore` 挡着不进仓库）。
 * 三项缺一就算没配：宁可不接入，也不要拿一份残缺配置去发车辆指令。
 */
internal fun bakedDigitalKey(): XinyeCredentials? = try {
    val license = BuildConfig.DIGITALKEY_LICENSE.takeIf { it.isNotBlank() }
    val imei = BuildConfig.DIGITALKEY_IMEI.takeIf { it.isNotBlank() }
    if (BuildConfig.DIGITALKEY_APPID.isBlank() || BuildConfig.DIGITALKEY_KEY.isBlank() || (license == null && imei == null)) {
        null
    } else {
        XinyeCredentials(BuildConfig.DIGITALKEY_APPID, BuildConfig.DIGITALKEY_KEY, license, imei)
    }
} catch (_: Exception) {
    null
}

/**
 * **连接层持有者，不属于任何页面。**
 *
 * §5.3 硬要求 #2 说"切场景时链路不能断"，靠的就是这件事：runtime、蜂窝/定位监听、
 * 展示端服务器都挂在这里，Tab 和场景怎么换都不重建它们。原来那版把这些字段直接写在
 * MainActivity 里，于是旋转一次屏幕就得重连一次 —— 演示时那一下正好会把展示端踢下线。
 *
 * 前台服务那一层现在接上了（[DemoGuardService]）：守护开关打开时它把进程钉住，
 * 常驻通知念的就是台账上那两件事 —— 链路和额度。只挂到 Activity 之上是不够的，
 * 锁屏久了系统会把进程冻住，那时候 1Hz 那一圈会停、圆屏那头会变灰。
 */
class AppRuntime(
    private val host: Application,
    /** 算路 key。默认烧在 `BuildConfig`（来自根目录 `local.properties` 的 `amap.key`），测试另给一个 */
    private val amapKey: String = BuildConfig.AMAP_KEY,
    /**
     * 高德**地图 SDK**（可交互那一版）的 key。默认烧在 `BuildConfig.AMAP_ANDROID_KEY`。
     * 和上面那把**不是一档**：`amap.key` 是 Web 服务（静态图、算路 REST），这把绑「包名 + 签名 SHA-1」，
     * 只有 Android 平台的 SDK 认。测试一律传 `""` —— 传真值会让地图那一格在 Robolectric 里真去长 `MapView`，
     * 而那是 native 渲染，JVM 里必崩（地图页的测试只称状态机和文案，见 MapStage.kt 顶部那条纪律）。
     */
    private val amapAndroidKey: String = BuildConfig.AMAP_ANDROID_KEY,
    /** 算路的取数口子（URL → 响应正文）。null = 走真 OkHttp；注一个假的就能不联网验完六种失败 */
    private val routeFetcher: ((String) -> String)? = null,
    /** 静态地图的取数字口子（URL → PNG 字节）。null = 走真 OkHttp；测试注一个假的即可不联网验完地图 */
    private val mapBytesFetcher: ((String) -> ByteArray?)? = null,
    /** 编进包的正式数字钥匙凭证。测试传 null，免得某台机器配了 local.properties 就把单测口径改掉 */
    private val embeddedDigitalKey: XinyeCredentials? = bakedDigitalKey(),
    /** 凭据 vault。null = 真机走 AndroidKeyStore；测试注 [InMemorySecretVault] 称迁移与降级两条 */
    private val secretVault: SecretVault? = null,
    /**
     * 模型源注入口（2026-12-15 扣子积分止损）：注一个假 [AiProvider]，对话与端点自检就都问它 ——
     * **带真 token 的请求一发不出网**，而 askAi → DialogBridge → AiGateway → provider 这条真链路照旧走。
     * 12-14 三轮闸门白烧了一天扣子积分：测试构建把真 token 烤进 BuildConfig，每轮全量跑真扣子请求。
     * 生产不注（null）：真源仍是装配期定死的扣子 / OpenAI 兼容端点，行为一个字节不变。
     * **必须放在 [digitalKeyClientFactory] 前面** —— 那个是最后一个参数，数字钥匙单测全靠尾随 lambda 写法。
     */
    private val modelProvider: AiProvider? = null,
    /**
     * AI 对话 B 方案第一批：直连主档的 provider 注入口（owner 12-17 拍板 pos 903）。
     *
     * 生产不注（null）：主档由 [AiPrimaryChain] 按 `ai.primary`/`ai.model` 装配成 OpenAiCompatProvider。
     * 测试注一个带假 SSE transport 的真 [com.carpet.satdemo.core.ai.OpenAiCompatProvider] —— 这样验的是
     * "流式 → 按句切 → 逐句回调"那条真链路，只换掉网络那一跳，不换 provider 本体（core 因此零改）。
     * 放在 [digitalKeyClientFactory] 前面，后者必须保持最后一个参数（尾随 lambda）。
     */
    private val directProviderOverride: AiProvider? = null,
    /** 必须放最后：那批数字钥匙单测全靠 `AppRuntime(ctx) { credentials -> … }` 的尾随 lambda 写法 */
    private val digitalKeyClientFactory: ((XinyeCredentials) -> XinyeDigitalKeyClient)? = null,
) {

    private fun defaultDigitalKeyClient(credentials: XinyeCredentials): XinyeDigitalKeyClient =
        XinyeDigitalKeyClient(
            credentials,
            beforeSend = { PermissionTier.allows(_aiGranted.value, PermissionTier.Irreversible) },
        )

    /**
     * 演示默认跑假卫星模块：GT1005 到货前手机就能整套演。
     * BLE 连上 GT1005 后工程页开关切到真模组（见 [SwitchableModem]）。
     */
    val simModem = SimulatedModem(passWindowMs = ALWAYS_VISIBLE)
    val modem = SwitchableModem(simModem) { msg -> runtimeRef?.log(msg) }

    /** GT1005 的 BLE 管道与连接状态（工程页展示） */
    val blePipe by lazy { BleBytePipe(host) }
    private val _bleState = MutableStateFlow("idle")
    val bleState: StateFlow<String> = _bleState

    /**
     * 圆屏「待连接/不在场」提示每次打开 APP 只给一次（12-24 现场反馈 #1，台账 reczz28qzcsxQXg3）。
     * 常驻内存不落 prefs：这次打开消费掉以后，切 Tab / 断线重连都不再反复弹；
     * 下次冷启 AppRuntime 重建自动复位，恰好兑现「仅每次打开 APP 时提示」。
     */
    private val _screenOfflineHintConsumed = MutableStateFlow(false)
    val screenOfflineHintConsumed: StateFlow<Boolean> = _screenOfflineHintConsumed

    /** 用户点「知道了」或圆屏首次连上后调用；同一次打开内不可逆 */
    fun consumeScreenOfflineHint() {
        _screenOfflineHintConsumed.value = true
    }

    /**
     * 真表 BLE 探测器（只读，不碰 GT1005/圆屏那两条链路）。工程页「真表 BLE 探测」分组用：
     * 扫真表 → 枚举 GATT UUID → 老板回传 [WatchProbe.report]，SDK 到位后照此接入。
     * 默认不启动——只有工程页点了才扫，产品路径零变化。
     */
    val watchProbe by lazy { WatchProbe(host) }

    /**
     * 星迈真表通道（SDK 编解码 + Nordic UART BLE）。工程页「真表告警上腕」分组用：
     * 扫表→连接→配对→推一条测试告警，端到端验真表。默认不连、不推，产品路径零变化。
     */
    val starmaxWatch by lazy { StarmaxWatch(host) }

    /** 告警上腕 Pusher：把 core 的 WatchBridge 红线闸接上真表 transport。开关默认关。 */
    private val watchPusher by lazy {
        WatchBridge.Pusher(
            enabled = { starmaxWatch.state.value == "linked" },
            transport = starmaxWatch,
        )
    }

    // ---- 通知上腕（12-22：微信/短信/来电 → GTR 表）----

    /**
     * 三通道开关。默认全开——owner 要的就是「接通」，真拦人的是通知使用权/表没连；
     * 值持久化在 watch_link prefs（与 last_mac 同家），关掉即整通道零字节。
     */
    private val watchFwdPrefs by lazy {
        host.getSharedPreferences("watch_link", Context.MODE_PRIVATE)
    }
    val watchFwdWechat = MutableStateFlow(watchFwdPrefs.getBoolean("fwd_wechat", true))
    val watchFwdSms = MutableStateFlow(watchFwdPrefs.getBoolean("fwd_sms", true))
    val watchFwdPhone = MutableStateFlow(watchFwdPrefs.getBoolean("fwd_phone", true))

    /** 最近一次通知上腕结果，一句话（固件卡展示用）：来源+判定，不贴用户消息原文 */
    private val _watchNotifyNote = MutableStateFlow("")
    val watchNotifyNote: StateFlow<String> = _watchNotifyNote

    // ---- 12-22 诊断专版：把"事件到没到 App"从猜测变成可导出的硬数据 ----

    /** 通知监听服务是否被系统绑定（onListenerConnected/Disconnected 维护） */
    val listenerBound = MutableStateFlow(false)

    /**
     * 通知通路事件环形缓冲（最近 80 条带时间戳）。**所有到达 onNotificationPosted 的
     * 通知都记一条**（含被分类丢弃的），微信来没来、系统递没递、被哪步拦下一目了然——
     * 这是从"推测根因"改"看数据定位"的关键。
     */
    val watchEventLog = MutableStateFlow<List<String>>(emptyList())
    private val watchEventBuf = ArrayDeque<String>()

    /** 记一条诊断事件（线程安全：Buf 操作集中在这里） */
    fun recordWatchEvent(line: String) {
        val ts = java.text.SimpleDateFormat("MM-dd HH:mm:ss", java.util.Locale.US)
            .format(java.util.Date())
        synchronized(watchEventBuf) {
            watchEventBuf.addLast("[$ts] $line")
            while (watchEventBuf.size > 80) watchEventBuf.removeFirst()
            watchEventLog.value = watchEventBuf.toList()
        }
    }

    /**
     * 导出诊断快照并拉起系统分享（12-22）：系统信息 + 权限/绑定状态 + 自检结论 +
     * 事件环形缓冲 + BLE 日志全量，一个 txt。owner 分享面板选飞书发给开发侧，拿到即定位。
     */
    fun exportWatchDiagnostics() {
        runCatching {
            val sb = StringBuilder()
            sb.appendLine("=== 车宠卫星 通知上腕诊断快照 ===")
            sb.appendLine("版本: ${android.os.Build.VERSION.RELEASE} (SDK ${android.os.Build.VERSION.SDK_INT}) 设备: ${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}")
            val enabledListeners = androidx.core.app.NotificationManagerCompat
                .getEnabledListenerPackages(host)
            sb.appendLine("系统已启用通知监听的包: ${enabledListeners.joinToString(",")}")
            sb.appendLine("其中含本 App: ${enabledListeners.contains(host.packageName)}")
            sb.appendLine("本 App 监听已绑定: ${listenerBound.value}")
            sb.appendLine("自检: ${_watchNotifyNote.value.ifEmpty { "(未测)" }}")
            val pm = host.packageManager
            fun granted(p: String) = pm.checkPermission(p, host.packageName) ==
                android.content.pm.PackageManager.PERMISSION_GRANTED
            sb.appendLine("权限: READ_PHONE_STATE=${granted(android.Manifest.permission.READ_PHONE_STATE)} RECEIVE_SMS=${granted(android.Manifest.permission.RECEIVE_SMS)} POST_NOTIFICATIONS=${granted(android.Manifest.permission.POST_NOTIFICATIONS)}")
            sb.appendLine("电池优化豁免: ${(host.getSystemService(Context.POWER_SERVICE) as android.os.PowerManager).isIgnoringBatteryOptimizations(host.packageName)}")
            sb.appendLine("通道开关: 微信=${watchFwdWechat.value} 短信=${watchFwdSms.value} 来电=${watchFwdPhone.value}")
            sb.appendLine("BLE 状态: ${starmaxWatch.state.value}")
            sb.appendLine()
            sb.appendLine("--- 通知通路事件（最近 80 条）---")
            synchronized(watchEventBuf) { watchEventBuf.toList().forEach { sb.appendLine(it) } }
            sb.appendLine()
            sb.appendLine("--- BLE/连接日志（全量）---")
            sb.append(starmaxWatch.log.value)
            val dir = java.io.File(host.cacheDir, "exports").apply { mkdirs() }
            val f = java.io.File(dir, "watch-diag-${System.currentTimeMillis()}.txt")
            f.writeText(sb.toString())
            val uri = androidx.core.content.FileProvider.getUriForFile(
                host, "${host.packageName}.fileprovider", f)
            val intent = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(android.content.Intent.EXTRA_STREAM, uri)
                addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            host.startActivity(android.content.Intent.createChooser(intent, "发送诊断快照").addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
            _watchNotifyNote.value = "诊断快照已生成，请在分享面板选飞书发出去"
            starmaxWatch.diagLine("诊断快照已生成：${f.name}")
        }.onFailure {
            _watchNotifyNote.value = "导出诊断失败：${it.message}"
            starmaxWatch.diagLine("导出诊断失败：${it.message}")
        }
    }

    /** 分类/去重/开关判定的量都在 core [NotifyForward.Router]；发送复用 starmaxWatch 通道 */
    private val watchNotifyRouter by lazy {
        NotifyForward.Router(
            linked = { starmaxWatch.state.value == "linked" },
            enabled = { src ->
                when (src) {
                    NotifyForward.Source.Wechat -> watchFwdWechat.value
                    NotifyForward.Source.Sms -> watchFwdSms.value
                    NotifyForward.Source.Phone -> watchFwdPhone.value
                    NotifyForward.Source.Alert -> true // 告警路径不走这个 Router
                }
            },
            send = { src, title, content ->
                starmaxWatch.send(WatchBridge.WatchMessage(title, content, src))
            },
        )
    }

    /** 来电/短信广播通路。startMonitors 里挂一次，权限后批的在下次回前台补挂 */
    private val watchNotifyFeed by lazy {
        WatchNotifyFeed(host, watchNotifyRouter) { note ->
            _watchNotifyNote.value = note
            recordWatchEvent(note) // 诊断专版：广播侧留痕统一进事件缓冲（导出可见）
            runtime.log("通知上腕 $note")
        }
    }

    /** [WatchNotifyListener]（通知使用权）抓到一条已分类通知的落点 */
    fun onWatchNotify(
        source: NotifyForward.Source,
        key: String,
        title: String,
        content: String,
        pkg: String,
    ) {
        val d = watchNotifyRouter.onNotify(source, key, title, content)
        _watchNotifyNote.value = "通知上腕($pkg)：$d"
        starmaxWatch.diagLine("通知上腕($pkg)：$d") // 12-22 诊断留痕：判定结果进页面日志
        recordWatchEvent("判定 $pkg/$source → $d")
        if (d is NotifyForward.Dispatch.Sent) runtime.log("通知上腕 已推 $source")
    }

    /**
     * 页面按钮「推测试通知」（12-22 现场二分用）：走通知通路全程（含 linked 判定与去重），
     * 内容是模拟微信消息。它显示、真微信不显示 → 事件源头问题（监听绑定/广播）；
     * 它不显示 → 通道问题（表端类型/开关/链路）。
     */
    fun watchPushTestNotify() {
        val d = watchNotifyRouter.onNotify(
            NotifyForward.Source.Wechat,
            "test-${System.currentTimeMillis()}", // 测试键带时间戳，不撞去重窗
            "微信测试",
            "这条是手机模拟的微信消息（通知通路）",
        )
        _watchNotifyNote.value = "测试通知：$d"
        starmaxWatch.diagLine("测试通知：$d")
    }

    // ---- 通知监听自检（12-22 鸿蒙排查）：闭环验证"系统→监听服务"这一环 ----

    /** 自检通知的通道/标记，[WatchNotifyListener] 认这个 id 回显 */
    val selfTestNotifyId = 9_951_001

    /** 自检超时用：AppRuntime 进程级，跟着进程走 */
    private val selfTestScope = kotlinx.coroutines.CoroutineScope(
        kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Main
    )

    /** 自检是否进行中（listener 收到回显或超时后清掉） */
    val listenerSelfTestRunning = MutableStateFlow(false)

    /**
     * 「监听自检」按钮：本 App 自己 post 一条通知 → 系统 → [WatchNotifyListener] 回显。
     * 5 秒内有回显 = 监听服务被系统绑定、通知能递进来（事件源头没问题）；
     * 没回显 = 系统没绑监听（鸿蒙最常见：勾了使用权但应用被启动管理拦着）。
     */
    fun startListenerSelfTest() {
        val host0 = host
        listenerSelfTestRunning.value = true
        runCatching {
            val nm = host0.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(
                NotificationChannel("selftest", "监听自检", NotificationManager.IMPORTANCE_HIGH)
            )
            val n = android.app.Notification.Builder(host0, "selftest")
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle("通知监听自检")
                .setContentText("看到这条说明手机通知本身正常")
                .build()
            nm.notify(selfTestNotifyId, n)
        }.onFailure {
            listenerSelfTestRunning.value = false
            _watchNotifyNote.value = "自检发通知失败：${it.message}"
            starmaxWatch.diagLine("自检发通知失败：${it.message}")
            return
        }
        starmaxWatch.diagLine("自检通知已发出，等监听回显（5s 超时）…")
        // 5 秒超时：没回显就下"未绑定"结论。AppRuntime 进程级存活，自用 scope 即可
        selfTestScope.launch {
            kotlinx.coroutines.delay(5_000)
            if (listenerSelfTestRunning.value) {
                listenerSelfTestRunning.value = false
                _watchNotifyNote.value = "自检超时：监听服务没被系统绑定（勾了使用权但没绑上）"
                starmaxWatch.diagLine("自检超时：系统未绑定通知监听——去手机设置把本 App 的「应用启动管理」改为手动管理并全开")
            }
        }
    }

    /** [WatchNotifyListener] 收到自家自检通知的回显 */
    fun onListenerSelfTestEcho() {
        if (!listenerSelfTestRunning.value) return
        listenerSelfTestRunning.value = false
        _watchNotifyNote.value = "自检通过：监听服务已绑定、通知能递到 App（事件源头没问题）"
        starmaxWatch.diagLine("自检通过：监听服务已绑定，通知事件能进 App")
    }

    /** 固件卡切换通道开关（写 prefs，即时生效） */
    fun setWatchFwd(source: NotifyForward.Source, on: Boolean) {
        val (flow, name) = when (source) {
            NotifyForward.Source.Wechat -> watchFwdWechat to "fwd_wechat"
            NotifyForward.Source.Sms -> watchFwdSms to "fwd_sms"
            NotifyForward.Source.Phone -> watchFwdPhone to "fwd_phone"
            NotifyForward.Source.Alert -> return
        }
        flow.value = on
        runCatching { watchFwdPrefs.edit().putBoolean(name, on).apply() }
    }

    /** 工程页：推一条测试告警到腕上（走完整 11 条红线闸 + SDK 编码 + BLE 写） */
    fun watchPushTestAlert() {
        val demo = Suggestion(
            rule = "tire.low",
            code = 1,
            headline = "左前胎压偏低",
            detail = "左前胎压 2.3 bar，比标定低 0.2",
            judgement = Judgement("标定 2.5 bar，低 0.2 以上提醒", ValueSource.Nominal),
            evidence = listOf(Reading(ReadingKey.TireFl, 2.3, ValueSource.Device, 1_700_000_000_000L)),
            severity = Severity.Soon,
        )
        val result = watchPusher.push(demo)
        runtime.log("告警上腕：$result")
    }

    /** 工程页：推一条故意踩红线的文案，验证被闸拦下（transport 零字节） */
    fun watchPushRedlineAlert() {
        // 故意踩线的文案：运行时拼出来，避免在源码里留红线字面量（红线词零外泄纪律）。
        // 这三段拼起来正好命中 SosCopy.BANNED 里的词，验证闸能拦下、transport 零字节。
        val bannedHeadline = "救援" + "已在路上"
        val bannedDetail = "平台" + "已受理，" + "保证" + "送达"
        val demo = Suggestion(
            rule = "sos.redline",
            code = 2,
            headline = bannedHeadline,
            detail = bannedDetail,
            judgement = Judgement("测试红线闸", ValueSource.Chosen),
            evidence = listOf(Reading(ReadingKey.TireFr, 2.3, ValueSource.Device, 1_700_000_000_000L)),
            severity = Severity.Due,
        )
        val result = watchPusher.push(demo)
        runtime.log("告警上腕（红线测试，应 Blocked）：$result")
    }

    fun bleConnect() {
        if (_bleState.value == "linked") {
            blePipe.disconnect()
            _bleState.value = "closed"
            return
        }
        _bleState.value = "connecting"
        blePipe.onRawLine { line ->
            if (line.direction != RawLine.Direction.FROM_MODULE) return@onRawLine
        }
        val ok = blePipe.connect()
        if (!ok) _bleState.value = "failed"
        // 连接结果靠回调推进：轮询 BleBytePipe.state 同步给 UI。
        // 终态是 linked/failed/scan-failed/closed —— 注意 connect() 先置 "scanning"，
        // 轮询条件若只认 "connecting" 首轮就会退出，UI 永远卡在扫描
        scope.launch {
            while (_bleState.value !in setOf("linked", "failed", "scan-failed", "closed")) {
                _bleState.value = blePipe.state
                kotlinx.coroutines.delay(500)
            }
        }
    }

    private val prefs = host.getSharedPreferences("demo", 0)

    /**
     * B 方案工具链的**生产开关**（owner 拍板后翻开，默认关 = 非流式路径一个字节不变）。
     * 只读进 dialog 的 [ToolWiring]：命中本机技能的问题仍走原技能路径，没命中且开关开时
     * 才让模型按白名单自己决定调不调工具（复用 core 的 dispatchTool 四红线循环）。
     * 落盘：owner 翻开后重启不丢；setter 即时生效（wiring 每次现读）。
     */
    private val _toolsEnabled = MutableStateFlow(prefs.getBoolean(KEY_TOOLS_ENABLED, false))
    val toolsEnabled: StateFlow<Boolean> = _toolsEnabled

    fun setToolsEnabled(on: Boolean) {
        _toolsEnabled.value = on
        prefs.edit().putBoolean(KEY_TOOLS_ENABLED, on).apply()
        runtime.log(if (on) "模型工具调用 → 开（没命中本机技能的问题走工具白名单）" else "模型工具调用 → 关（回到原非流式路径）")
    }

    /**
     * 圆屏固件 OTA（1.29.69 一期）。状态机/加密/握手在 core（OtaFlow / PairingHandshake），
     * 这里只供三样东西：manifest 的 okhttp 取数口子、BLE 传输的持有、1s 时钟。
     */
    val screenOta = ScreenOtaStore(fetchManifest = { url -> fetchScreenOtaManifest(url) })

    /**
     * provision_v2 凭据数据源（12-21 屏侧 v0.1.6 协议定稿）：ssid/password 取**手机当前热点**
     * （WifiManager.getConnectionInfo——App 自己就是圆屏的接入点，屏要连的就是它）；
     * access_token/refresh_token：App 现无屏账号登录态（数字钥匙 Xinye 的 accessToken 是
     * 临时鉴权且非屏账号体系，不能挪用）——返回 null = 跳过 provision_v2 只走 device.ota，
     * UI 如实提示 300s 健康验证回滚风险。真凭据接好前缺省 null，行为与 1.29.89 一致。
     */
    private fun provisionCredentials(): ScreenOtaStore.ProvisionCredentials? {
        return runCatching {
            val wm = host.getSystemService(Context.WIFI_SERVICE) as? android.net.wifi.WifiManager
            val wifiInfo = wm?.connectionInfo ?: return null
            val ssid = wifiInfo.ssid?.removeSurrounding("\"")?.takeIf { it.isNotBlank() && it != "<unknown ssid>" }
                ?: return null
            // 热点密码系统不向本 App 暴露（自己开的热点系统知道但 API 不给第三方读）——
            // 拿不到就如实返回 null，不编造。token 同理。等真凭据通道（owner/屏侧给）再补。
            null
        }.getOrNull()
    }

    private var otaBle: ScreenOtaBle? = null

    init {
        screenOta.provisionCredentials = { provisionCredentials() }
    }

    @Volatile
    private var otaTickerStarted = false

    @Volatile
    private var otaBleReady = false

    @Volatile
    private var otaBleConnecting = false

    private fun fetchScreenOtaManifest(url: String): ScreenOtaStore.ManifestResult = try {
        val req = okhttp3.Request.Builder().url(url).build()
        (routeClient ?: okhttp3.OkHttpClient().also { routeClient = it }).newCall(req).execute().use { resp ->
            if (resp.isSuccessful) ScreenOtaStore.ManifestResult.Ok(resp.body?.string().orEmpty())
            else ScreenOtaStore.ManifestResult.Err(com.carpet.satdemo.core.screen.OtaFailReason.MANIFEST_UNREACHABLE)
        }
    } catch (_: Exception) {
        ScreenOtaStore.ManifestResult.Err(com.carpet.satdemo.core.screen.OtaFailReason.MANIFEST_UNREACHABLE)
    }

    /** 查版本（stable.json vs hello.fw）——网络在 IO 线程 */
    fun screenOtaCheck() {
        screenOta.bleHint.value = null // 新动作开始，上一轮升级提示清掉
        scope.launch(Dispatchers.IO) { screenOta.check() }
    }

    fun screenOtaRetry() {
        scope.launch(Dispatchers.IO) { screenOta.retryTapped() }
    }

    /**
     * 「升级」入口：BLE 没连先扫连（按 Service UUID 过滤），ble-ready 那一刻接着走
     * 配对（用户短按圆屏 BOOT 键确认）→ pairing_confirmed 后自动补发 device.ota
     * （排队逻辑在 [ScreenOtaStore.upgradeTapped]，READY 只有 120s，确认后立刻发、不等）。
     */
    fun screenOtaUpgrade() {
        if (otaBleReady) {
            screenOta.upgradeTapped()
            return
        }
        if (otaBleConnecting) return
        otaBleConnecting = true
        screenOta.bleHint.value = "正在搜圆屏的蓝牙（10 秒内），请保持屏已上电、在附近…"
        runtime.log("OTA：扫描圆屏（按 Service UUID 过滤，10s 窗口）")
        ScreenOtaBle.scanForScreen(
            host,
            onFound = { dev ->
                screenOta.bleHint.value = "找到圆屏蓝牙，正在连接…"
                val b = ScreenOtaBle(
                    context = host,
                    onMessage = { raw -> screenOta.onBleMessage(raw) },
                    onState = { st ->
                        runtime.log("OTA BLE：$st")
                        when {
                            st == "ble-ready" -> {
                                otaBleReady = true
                                otaBleConnecting = false
                                screenOta.upgradeTapped()
                            }
                            st.startsWith("ble-") -> {
                                otaBleReady = false
                                if (st == "ble-disconnected") {
                                    otaBleConnecting = false
                                    screenOta.bleHint.value = "圆屏蓝牙断了：把屏拿近点再点一次升级"
                                }
                            }
                        }
                    },
                )
                screenOta.onSendBle = { frame -> b.send(frame) }
                otaBle = b
                b.connect(dev)
            },
            onMiss = {
                otaBleConnecting = false
                screenOta.bleHint.value = "10 秒没搜到圆屏的蓝牙：确认屏已上电、在附近，再点一次升级"
                runtime.log("OTA：没扫到圆屏（确认屏已上电、在附近，再点一次升级）")
            },
        )
    }

    /**
     * 凭据存放口子（工单 `reczz28ksPtWittM`）：模型密钥**不再进 `demo.xml` 明文**。
     *
     * 三条判据（owner 12-13 拍）落在这里：卸载重装需重填（钥匙在 Keystore，卸载即没，不自恢复）、
     * 不引入备份面（密文进独立的 `secrets` prefs 文件，备份三处已把 sharedpref 整域排掉）、
     * 覆盖安装不受影响（Keystore 条目绑包名+签名，同签名升级解得开旧密文）。
     *
     * 测试注一个 [InMemorySecretVault] 就能称出「迁移后明文被擦」「存不住就不落盘」两条，
     * 真机 Keystore 那一段只能现场称 —— 不拿假 vault 的结果当真机结论。
     */
    private val secrets: SecretVault = secretVault ?: KeystoreSecretVault(
        host.getSharedPreferences("secrets", 0)
    )

    /**
     * 密钥此刻只在内存里、**没安全落盘**的标记（这台机器拿不到 Keystore 才为真）。
     * 声明在 [secrets] 之后、端点初值之前：`loadEndpoint()` 是属性初始化时就跑的，
     * 写在它后面会被后面的初始化器 reset 掉 —— 顺序就是这条声明存在的理由。
     * 只进运行日志与单测断言，界面上不摆 key 的任何一个字符。
     */
    private var _aiKeyVolatile = false
    val aiKeyVolatile: Boolean get() = _aiKeyVolatile

    /**
     * TK8 体征台账（戒指）：本地落 APP 私有目录（PM 12-10 拍板体征落本地，不依赖网络）。
     * 纯 JVM 代码，构造期不碰 aar —— Robolectric 单测构造 AppRuntime 也安全。
     */
    val vitalStore = VitalStore(JsonFileVitalPersistence(File(host.filesDir, "vitals.json").absolutePath))
    val vitalSource = YuchengVitalSource()

    /**
     * YCBT SDK 桥。**lazy 且只在显式调用时才 initClient**：SDK 会加载 native BLE 库，
     * 构造期碰它会在 JVM 单测里炸。真机 BLE 握手闭合后由 [syncRingVitals] 驱动拉取。
     */
    private val ringBridge by lazy {
        YuchengRingBridge(host, vitalSource, vitalStore) { msg -> runtimeRef?.log(msg) }
    }

    /** 真机握手闭合后调用：初始化 SDK + 拉一轮历史体征落台账。没戒指时不会自动跑 */
    fun syncRingVitals(types: List<Int> = listOf(0, 1, 2, 3, 4)) {
        ringBridge.syncHistory(types)
    }

    /** 车况养护推荐的那份状态。判据、勾选、录入都在这，规则本身在 `:core`。配置落盘走 DataStore */
    val maint = MaintStore(host.maintDataStore)

    /** 星历替身。开关切到厂商 SDK 后它就退场，但「模拟未过顶」那个开关还得能改口，所以留着引用 */
    private var simEph: SimulatedEphemerisSource? = null
    private var ephSource: EphemerisSource? = null

    /**
     * 导航副屏（§3.1）。这个 [NavGuide] 在装配引擎时就注进去，`DemoEngine.snapshot()` 每拍读它的 current。
     *
     * 一轮导航的数据源是 [navFeed]：演示源 [DemoNavFeed]（写死的杭州网格，不要 key）和真源
     * [RouteNavFeed]（高德算出的折线 + 每拍定位投影）**顶同一个接口**，
     * 所以归一化、抢拍、几何分帧、撤帧这一整条链路只有一条 —— 换来源不换验收。
     * 卡上必须写清这一轮是哪个来源，这是不假造的底线（同 [Availability.Mocked] 那档的规矩）。
     */
    private var navGuide: NavGuide? = null

    /** 这一轮的数据源。null = 没在导航。UI 读它的 [NavFeed.sourceNote] 和 [NavFeed.totalM]，不再自己写文案 */
    private val _navFeed = MutableStateFlow<NavFeed?>(null)
    val navFeed: StateFlow<NavFeed?> = _navFeed

    /** 这一轮导航的几何批次号。换一轮就是新 id，屏手里旧折线当场作废（nav-frame.md §5） */
    private var navShapeId: String? = null
    private var navPushedShape: String? = null

    /** 导航跑没跑着 = [navFeed] 有没有值，不留第二根状态（两根迟早各说各话）。
     *
     * 手机自己那一屏要画的指引**不走 `runtime.status.snapshot.nav`**：那条要等服务 1 Hz 那圈在跑才有值，
     * 而导航页打开的那一刻服务可能还没起 —— 点了「开始」而屏幕上什么都没有，就是 owner 说的"没反应"。
     * [navState] 由 [tickNav] 当场填，起导航第一拍就有东西画。
     */
    private val _navState = MutableStateFlow<NavState?>(null)
    val navState: StateFlow<NavState?> = _navState

    /** 这一轮路线的点数与帧数，导航页那行小字用它说"底图有没有发出去" */
    private val _navShape = MutableStateFlow<Pair<Int, Int>?>(null)
    val navShape: StateFlow<Pair<Int, Int>?> = _navShape

    /**
     * 几何这一趟「到底写进几台屏」的一行账（12-06 问题 ②）。broadcast 的返回值原来只进工程日志，
     * 而联调的人手里只有导航卡 —— 现在卡上直接念：点数/帧数/写入台数/屏契约版本。
     * `written=0` 时这行就是「@nav frames=0」的现场答案，不用再两头猜。
     */
    private val _navShapeLine = MutableStateFlow<String?>(null)
    val navShapeLine: StateFlow<String?> = _navShapeLine

    /** 算路这件事走到哪儿了。六种失败六种说法，全落在这根流上（§5「失败原因必须可分辨」） */
    private val _routePlan = MutableStateFlow<RoutePlan>(RoutePlan.Idle)
    val routePlan: StateFlow<RoutePlan> = _routePlan

    /**
     * 目的地候选列表（高德输入提示）。12-11「金茂大厦导到大西北」那一跳的修复：
     * 搜关键词只把候选摊出来，不自动把第一条当目的地 —— 车主点哪条才走 [planRoute]。
     */
    private val _destCandidates = MutableStateFlow<List<AMapInputTips.Tip>>(emptyList())
    val destCandidates: StateFlow<List<AMapInputTips.Tip>> = _destCandidates

    /** 候选这一格要说的话：按没按本市排、查没查到。空列表配这句话，卡片不留白让人猜 */
    private val _destCandidatesNote = MutableStateFlow<String?>(null)
    val destCandidatesNote: StateFlow<String?> = _destCandidatesNote

    /**
     * 手机自己这一颗定位（12-05 P0：交互地图要能看到「我现在在哪」）。
     * [currentPosition] 是拉式读引擎快照，SDK 地图要的是**推式**——
     * LocationMonitor 每 2s 一颗 fix 直接推这儿，MapLive 观察它画 M 徽标、首颗自动居中。
     * hdop 原样带上（LocationMonitor 已折成米级），状态行要拿它说「±X m」。
     */
    data class SelfFix(val pos: GeodeticPosition, val hdop: Double?)

    private val _selfFix = MutableStateFlow<SelfFix?>(null)
    val selfFix: StateFlow<SelfFix?> = _selfFix

    /** 「交给高德 App 导航」那一句的结果（拉起了 / 没装 / 系统拒了）。null = 这颗键还没按过 */
    private val _amapNav = MutableStateFlow<String?>(null)
    val amapNav: StateFlow<String?> = _amapNav
    private var pendingAmapLaunch = false

    /**
     * 地图那一张静态图（车的位置 + 这一轮路线）。owner 12-02：「在地图中查看位置」「没有在地图中显示路线」
     * ——数据早有（parkLng/Lat、PlannedRoute.polyline），缺的是把它画出来这一格。
     * null = 还没图；配不上一句原因由 [_mapNote] 说，不许让界面空着让用户猜。
     */
    private val _mapImage = MutableStateFlow<android.graphics.Bitmap?>(null)
    val mapImage: StateFlow<android.graphics.Bitmap?> = _mapImage
    private val _mapNote = MutableStateFlow<String?>(null)
    val mapNote: StateFlow<String?> = _mapNote

    /**
     * **全屏地图页开没开**（owner 12-04：「不能换成像高德一样的可交互地图吗」）。
     *
     * 之所以挂在这里而不是某个页面里：入口在车辆页那张地图卡上，而画它的是根层的覆盖层
     * （[ui.CarpetRoot]）。挂在页面里就得把回调一路穿到 `CardScope` 那五处构造点，
     * 而挂在这里和 `flags.engineering` 是同一个形状 —— 页中页，链路不动、Tab 不重建。
     */
    private val _mapStage = MutableStateFlow(false)
    val mapStage: StateFlow<Boolean> = _mapStage
    fun openMapStage() {
        _mapStage.value = true
        // 开页顺手要一张静态图：SDK 那一版没 key 时这一张就是唯一的图，别让用户看到空页
        if (amapConfigured) refreshMap()
    }
    fun closeMapStage() { _mapStage.value = false }

    /** 这台包有没有烧「Android 平台」的高德 key。没烧是事实、不是错误：地图页退回到位图那一格 */
    val amapSdkConfigured: Boolean get() = amapAndroidKey.isNotBlank()

    /**
     * **图层控制的相机指令**（方案 v1 §一.2：右下图层控制竖排——日/夜、回中、缩放）。
     *
     * 通道形状：`(序号, 指令)` 一对。用序号而不是裸值，是因为同一指令连点两次（连按两次
     * 「回中」）对 StateFlow 是同一个值、不会重发 —— 序号每点必变，[ui.MapLive] 观察整对即可。
     * 这里只发"想干什么"，**AMap 类型一个都不出现**：落地全在 MapLive，SDK 没起（NoKey/待同意）
     * 时这指令没人消费，点了等于没点，也就不用在这边判模式。
     */
    enum class MapCam { Recenter, ZoomIn, ZoomOut }

    private val _mapCamCmd = MutableStateFlow(0 to MapCam.Recenter)
    val mapCamCmd: StateFlow<Pair<Int, MapCam>> = _mapCamCmd
    private fun sendMapCam(cmd: MapCam) { _mapCamCmd.value = (_mapCamCmd.value.first + 1) to cmd }

    /** 回中：车在哪就回哪，没车位取起终点（与 v1 默认取景同一条尺） */
    fun requestMapRecenter() = sendMapCam(MapCam.Recenter)

    /** 缩放 +/-：一次一档。手势缩放不受这里约束，这只是给没有手势习惯的人的按钮 */
    fun zoomMap(by: Int) = sendMapCam(if (by >= 0) MapCam.ZoomIn else MapCam.ZoomOut)

    /**
     * 高德 SDK 的**隐私合规同意**。不调 `updatePrivacyAgree(true)`，SDK 直接拒绝初始化 ——
     * 表现不是弹窗，是地图区一片白，比崩溃还难查（〔SDK文〕把这条写成"合规要求"而不是"参数校验"）。
     *
     * 落盘（`demo` 首选项）而不是记在内存：这是一次知情决定，不该每次重开 App 再问一遍；
     * 但它**只覆盖地图 SDK**，不等于卫星/数字钥匙那几条链路的授权，卡上也不这么写。
     */
    private val _mapSdkAgreed = MutableStateFlow(prefs.getBoolean(KEY_MAP_SDK_AGREE, false))
    val mapSdkAgreed: StateFlow<Boolean> = _mapSdkAgreed
    fun agreeMapSdk() {
        _mapSdkAgreed.value = true
        prefs.edit().putBoolean(KEY_MAP_SDK_AGREE, true).apply()
        runtime.log("已同意高德地图 SDK 的隐私政策：允许初始化地图（含鉴权所需的设备信息上报）")
    }

    /** 上一次真的发出去、且拿到图的 URL。只用来去重，不进日志（URL 里带 key） */
    private var lastMapUrl: String? = null

    /** 导航自己的走表协程。**只在导航那一轮活着**，停了就取消 —— 平时那圈 1 Hz 还是只有 DemoRuntime 一条 */
    private var navJob: Job? = null

    /** 算路用的 HTTP 客户端。**留给真要算路那一刻再长**：构造期建它是给启动交税（同数字钥匙那条口径） */
    private var routeClient: okhttp3.OkHttpClient? = null

    /** 地图取图复用同一个客户端工厂思路：第一次 refreshMap 时才长，别在构造期交税 */
    private var mapClient: okhttp3.OkHttpClient? = null

    /** 这台包有没有配算路服务。没配是事实、不是错误：演示路线照跑，卡上照实说 */
    val amapConfigured: Boolean get() = amapKey.isNotBlank()

    /** 这一轮要去的点。偏航自动重算靠它；没它（演示路线）就只报偏航、不重算 */
    private var navDest: GeodeticPosition? = null
    private var navDestLabel = ""
    private var replans = 0
    private var lastReplanMs = 0L
    private var yawAnnounced = false

    /**
     * 这一轮导航的**起终点各是从哪来的**。owner 12-03 14:32 评论：「导航起终点根本不对，地图也没有」——
     * 这句话我这边当时根本没法核：卡上只念"全程多少米"，两个点是谁、从哪取的从不露面，
     * 于是"起终点不对"到底指起点、终点、还是坐标算错，四种病只能靠猜。
     * 这一格就是把那两个点摆出来，连来源一起。
     *
     * 兜底点必须标出来（[startIsFallback]）：演示折线在没定位时锚在杭州，那是画的，不是车在那儿。
     */
    data class NavEndpoints(
        val start: GeodeticPosition?,
        val startFrom: String,
        val startIsFallback: Boolean,
        val dest: GeodeticPosition?,
        val destFrom: String,
    )

    private val _navEndpoints = MutableStateFlow<NavEndpoints?>(null)
    val navEndpoints: StateFlow<NavEndpoints?> = _navEndpoints

    /** 按当前 feed 的锚点 + [navDest] 记一次起终点。三个起点（演示 / 算路 / 偏航重算）都走这里，不各写一份 */
    private fun describeEndpoints(startFrom: String, startIsFallback: Boolean) {
        val anchor = _navFeed.value?.anchor
        val dest = navDest
        if (anchor == null && dest == null) {
            _navEndpoints.value = null
            return
        }
        _navEndpoints.value = NavEndpoints(
            start = anchor,
            startFrom = startFrom,
            startIsFallback = startIsFallback,
            dest = dest,
            destFrom = dest?.let { navDestLabel.ifBlank { "已选的那个点" } }
                ?: "这一段是写死的演示折线：没有真终点，走完 ${_navFeed.value?.totalM} 米自动收",
        )
    }

    /** 手机这会儿知不知道自己在哪 */
    private fun hasPhoneFix(): Boolean = currentPosition() != null

    /** 车的位置：数字钥匙自检给的那个点优先，其次手动记下的车位。都没有返回 null */
    private fun vehicleKnownPosition(): GeodeticPosition? {
        val dk = _dk.value
        val lng = dk.parkLng
        val lat = dk.parkLat
        if (lng != null && lat != null && (lng != 0.0 || lat != 0.0)) return GeodeticPosition.of(lat, lng)
        val spot = _parkingSpot.value ?: return null
        return GeodeticPosition.of(spot.latDegrees, spot.lonDegrees)
    }

    /**
     * 起一轮演示导航。**导航不新起定时器**（§3.4）：节拍挂在 DemoRuntime 已有的 1 Hz 那一圈上，
     * [tickNav] 由 [startMonitors] 那条循环带着走。
     */
    fun startDemoNav() {
        if (_navFeed.value != null) {
            // 上一轮还在跑时这颗键不能"没反应"就返回（owner 12-02：点了没动静，只能瞎猜）：
            // 说清现在跑着的是哪一段、剩多少，以及要换得先停
            val left = _navState.value?.routeM
            say(if (left != null) "已经有一段在跑了，这一轮还剩 $left 米：要换路线先点「停止」"
                else "已经有一段在跑了：要换路线先点「停止」")
            return
        }
        // 起点按"能拿到什么用什么"排：手机定位 → 车的位置（数字钥匙/车位）→ 杭州兜底点。
        // 前两条谁被用上，卡上就说谁；用到第三条时必须开口，否则等于拿一个假点冒充车现在的地方。
        val self = currentPosition()
        val car = vehicleKnownPosition()
        val anchor = self ?: car ?: currentOrFallbackPosition()
        val startFrom = when {
            self != null -> "手机定位"
            car != null -> "车的位置（手机这会儿没定位）"
            else -> "兜底点（杭州）：这台机既没有手机定位也没有车的位置"
        }
        if (self == null && car == null) say("这轮演示的起点不是你现在的地方：用的是写死的兜底点")
        beginNav(DemoNavFeed(anchor, "demo-${System.currentTimeMillis().toString(36)}"), startFrom = startFrom, startIsFallback = self == null && car == null)
    }

    /**
     * 起一轮导航。[jumpScreenTo] 是**拍板③**（owner 12-03：「导航跳页选 ③，App 侧现在能做」）：
     * 真路线起导航时，把屏顺手翻到导航页，省掉现场"先开导航再点屏"那一步。
     * 挂在一条下行答句上而不是新造一种帧：跳页永远发生在"刚起了导航"那一刻，
     * 而对话面本来就容忍丢帧 —— **丢了这一条，屏停在原页、手机上这轮导航照走**，
     * 这正是想要的降级（屏侧 12-03 也称过：认不出的页名只是忽略 + WARN，不会关连接）。
     * 演示折线那一档**不传这个参数**：人正在看别的页时，一条写死的折线没资格把屏拽走。
     */
    private fun beginNav(feed: NavFeed, jumpScreenTo: ScreenPage? = null, startFrom: String = "手机定位", startIsFallback: Boolean = false) {
        if (_navFeed.value != null) stopNav()
        val guide = navGuide ?: NavGuide().also { navGuide = it }
        _navFeed.value = feed
        navShapeId = feed.shapeId
        navPushedShape = null
        guide.stop()
        describeEndpoints(startFrom, startIsFallback)
        runtime.log("导航已启动：${feed.sourceNote}")
        // 起了就得当场有一帧下去，等满一秒就是"点了没反应"
        tickNav()
        runtime.pushState()
        // 起了导航就该当场有图：地图卡的自动重画只认「算好路线」和「拿到车辆定位」两个触发，
        // 演示折线那一轮两个都不变，于是卡面停在上一轮的图上 —— owner 12-03 那句「地图也没有」有一半是这个
        if (amapConfigured) refreshMap()
        if (jumpScreenTo != null) {
            runtime.pushDialog(
                DialogPayload(
                    turnId = "navjump-${System.currentTimeMillis().toString(36)}",
                    dir = DialogDir.down,
                    // 这句会在屏上画成一条气泡，所以得是句人话，不能只是一个跳页指令的壳
                    text = "开始导航了：全程 ${feed.totalM} 米，约 ${(feed.totalSec + 30) / 60} 分钟，跟着屏走",
                    source = DialogSource.local_rule,
                    origin = DialogOrigin.phone,
                    action = jumpScreenTo,
                ),
            )
            runtime.log("起了真路线：顺手把屏翻到「${jumpScreenTo.name}」那一页（dialog.action，丢了就停原页）")
        }
        navJob = scope.launch {
            while (_navFeed.value != null) {
                delay(1_000)
                if (_navFeed.value == null) break
                tickNav()
            }
        }
    }

    /** 停车/退出导航页：撤掉这一轮，`state.nav` 整个键从帧里消失，屏自动退回原来那一页 */
    fun stopNav() {
        val feed = _navFeed.value ?: return
        _navFeed.value = null
        navJob?.cancel()
        navJob = null
        _navState.value = null
        _navShape.value = null
        _navShapeLine.value = null
        navShapeId = null
        navGuide?.stop()
        navDest = null
        replans = 0
        yawAnnounced = false
        _navEndpoints.value = null
        runtime.log("导航已停止（${feed.sourceNote}）")
        runtime.pushState()
    }

    /**
     * 走一拍。**只有 urgent 才在这里自己推帧**，平时那一帧由 DemoRuntime 的 1 Hz publish 带下去：
     * 两个定时器各推一路 state，屏看到的就是两个节拍互相踩（§3.4 明写"别做成第二个定时器"）。
     *
     * @return 这一拍有没有真的走（没起导航时 false，调用方不用管）
     */
    fun tickNav(): Boolean {
        val feed = _navFeed.value ?: return false
        val guide = navGuide ?: return false
        // 每拍先把当前定位交给源：演示源用不上，真源靠它把车贴到折线上
        feed.onPosition(currentPosition())
        val reading = feed.tick(1.0)
        val tick = guide.onReading(reading)
        _navState.value = tick.state
        // 几何只在一轮的第一拍发一次（形状分帧不属于 1 Hz 那一拍，走 command）
        val shape = navShapeId
        if (shape != null && shape != navPushedShape) {
            navPushedShape = shape
            val frames = feed.shapeMessages(System.currentTimeMillis())
            _navShape.value = feed.shapePoints.size to frames.size
            if (frames.isEmpty()) {
                runtime.log("这一轮的几何一个点都没生成：屏上只有指引、没底图")
            } else {
                // broadcast 的返回值是"写进发送通道的台数"，0 = 一台都没写进去 —— 没连上，
                // 或屏的固件没报到契约 v4（nav_shape 只发 v4 的连接）。旧版把返回值丢掉照样说
                // 「已推给屏」，屏上等不到线还以为 App 发过（12-06 屏侧实测 @nav frames=0 查不下去的入口）
                val written = runtimeRef?.server?.broadcast(frames) ?: 0
                val ver = runtimeRef?.server?.negotiatedVersion ?: 0
                _navShapeLine.value = "${feed.shapePoints.size} 点 / ${frames.size} 帧 · 写入 $written 台 · 屏契约 v$ver"
                if (written == 0) {
                    runtime.log(
                        "路线几何 ${frames.size} 帧一台都没写进去（在线屏契约 v$ver，nav_shape 只发 v4）：屏上只有指引、没底图",
                    )
                    say("路线图画不进屏：屏没连上，或屏的固件没报到契约 v4")
                } else {
                    runtime.log("路线几何已切 ${frames.size} 帧推给屏（写入 $written 台，同一屏只会留这一条线）")
                }
            }
        }
        if (feed.arrived) {
            runtime.log("导航到站")
            stopNav()
        } else {
            if (reading.yawing) noticeYaw()
            if (tick.urgent) {
                // 抢拍：换动作、进最后 30 米、偏航、到站这几件事不能等下一拍
                runtime.pushState()
            }
        }
        return true
    }

    /**
     * 屏（重）连上来把这一轮的路线几何补一遍。几何整轮只在起导航第一拍广播一次，
     * 屏中途掉线重连手里就永远没有那条线；hello 过闸这一刻是唯一的补发窗口。
     * 收不到的连接 broadcast 自己会按契约版本过滤，这里不用再判版本。
     */
    private fun repushNavShape() {
        val feed = _navFeed.value ?: return
        if (navPushedShape != feed.shapeId) return // 这一轮还没发过：tickNav 马上会发，别抢拍
        val frames = feed.shapeMessages(System.currentTimeMillis())
        if (frames.isEmpty()) return
        val written = runtimeRef?.server?.broadcast(frames) ?: 0
        val ver = runtimeRef?.server?.negotiatedVersion ?: 0
        _navShapeLine.value = "${feed.shapePoints.size} 点 / ${frames.size} 帧 · 重连补发写入 $written 台 · 屏契约 v$ver"
        runtime.log("屏重连：路线几何 ${frames.size} 帧补发（写入 $written 台）")
    }

    /**
     * 偏航就重算，但**带节流**（`docs/AMAP-ROUTE-2026-11-30.md` §5）：一轮最多 [MAX_REPLAN] 次、
     * 两次至少隔 [REPLAN_COOLDOWN_MS]。没节流的话，一条算错的线会让车每秒发一次 HTTP 请求刷爆配额，
     * 而现场看到的仍是"重新规划中"永远不结束。超了就照实说一句不再重算。
     */
    private fun noticeYaw() {
        val dest = navDest ?: return
        val now = System.currentTimeMillis()
        if (replans >= MAX_REPLAN || now - lastReplanMs < REPLAN_COOLDOWN_MS) {
            if (!yawAnnounced) {
                yawAnnounced = true
                runtime.log("已偏离路线，但这一轮不再自动重算（已重算 $replans 次）：停止后重新「算路去车位」")
            }
            return
        }
        replans++
        lastReplanMs = now
        runtime.log("偏航：重新算路（这一轮第 $replans 次）")
        planRoute(dest, navDestLabel, auto = true)
    }

    /**
     * 算一次路（高德 Web 服务）并顺手起一轮真路线。
     * **只在点「开始导航」这一刻算**：个人 key 有日配额与 QPS 上限，不在冷启动算、不做后台刷新（§5）。
     *
     * 失败不合成一句"算路失败"：[AMapRoute.Reason] 每一档指向不同的下一步，
     * 合成一句，owner 就只能把五种病当一种病复测。
     */
    fun planRoute(dest: GeodeticPosition, destLabel: String, auto: Boolean = false) {
        if (!amapConfigured) {
            failRoute(AMapRoute.Reason.NO_KEY)
            return
        }
        val origin = currentPosition()
        if (origin == null) {
            routeFailed("现在没有定位，算不出路线：到能收到 GPS 的地方再点，或先走演示路线")
            return
        }
        if (!auto) {
            navDest = dest
            navDestLabel = destLabel
            replans = 0
            yawAnnounced = false
        }
        _routePlan.value = RoutePlan.Planning
        if (!auto) say("在算路线…")
        scope.launch(Dispatchers.IO) {
            val outcome = try {
                fetchRouteBody(AMapRoute.requestUrl(amapKey, origin, dest))
            } catch (_: Exception) {
                AMapRoute.Outcome.Failed(AMapRoute.Reason.NETWORK, "请求没出去")
            }
            withContext(Dispatchers.Main) {
                when (outcome) {
                    is AMapRoute.Outcome.Ok -> {
                        _routePlan.value = RoutePlan.Ready(outcome.route, destLabel)
                        // 高德一次能回好几条（strategy 10–20），我们取第一条 —— 这个数必须说出口
                        val line = "路线算好了：${outcome.route.totalM} 米，约 ${(outcome.route.etaSec + 30) / 60} 分钟" +
                            "（高德给了 ${outcome.route.candidates} 条，用的第 1 条；前往「$destLabel」）"
                        val feed = RouteNavFeed(
                            origin,
                            "route-${System.currentTimeMillis().toString(36)}",
                            outcome.route,
                        )
                        if (auto) applyReplanned(feed, line) else {
                            say(line)
                            // 真路线才跳页（拍板③）：算路成功那一刻人就在车边，屏停在别页上等于没导
                            beginNav(feed, ScreenPage.nav, startFrom = "手机定位（高德就是按它算的）")
                        }
                        if (pendingAmapLaunch) {
                            pendingAmapLaunch = false
                            fireAmap(dest, destLabel)
                        }
                    }
                    is AMapRoute.Outcome.Failed -> failRoute(outcome.reason, outcome.info, outcome.code)
                }
            }
        }
    }

    /** 取一版算路正文。非 2xx 记成 NETWORK 而不是 BAD_JSON —— 网络和结构是两种病 */
    private fun fetchRouteBody(url: String): AMapRoute.Outcome {
        routeFetcher?.let { return AMapRoute.parse(it(url)) }
        val client = routeClient ?: okhttp3.OkHttpClient().also { routeClient = it }
        val request = okhttp3.Request.Builder().url(url).build()
        return client.newCall(request).execute().use { resp ->
            if (!resp.isSuccessful) AMapRoute.Outcome.Failed(AMapRoute.Reason.NETWORK, "HTTP ${resp.code}")
            else AMapRoute.parse(resp.body?.string().orEmpty())
        }
    }

    /**
     * 关键词 → 候选地址列表（导航卡上「去这里」那颗键走这一条）。
     *
     * 补这一条是因为 owner 12-02「怎么输入我的目的地呢？」；12-11 改成 inputtips 候选
     * （新机1 合流 9442f5b），是因为 geocode 只取 `geocodes[0]`、不传 city 时按全国匹配，
     * 「金茂大厦」会被导到大西北。现在**只出候选、不算路**：带当前定位让高德按本市倾斜，
     * 回来再按距离本地重排。车主点哪条，才由 [selectDestination] 拿那条的坐标去算路。
     * 查不到候选和算不出路线分开报，两种病的下一步不一样。
     */
    fun searchDestinations(query: String) {
        val q = query.trim()
        if (q.isEmpty()) {
            routeFailed("先写个关键词再搜：路名 / 小区 / 门店都行")
            return
        }
        if (!amapConfigured) {
            failRoute(AMapRoute.Reason.NO_KEY)
            return
        }
        _destCandidates.value = emptyList()
        _destCandidatesNote.value = null
        _routePlan.value = RoutePlan.Planning
        say("在查「${q.take(20)}」有哪些地方…")
        val origin = currentPosition()
        scope.launch(Dispatchers.IO) {
            val outcome = try {
                val url = AMapInputTips.requestUrl(amapKey, q, originWgs = origin)
                val raw: String? = routeFetcher?.invoke(url) ?: runCatching {
                    val client = routeClient ?: okhttp3.OkHttpClient().also { routeClient = it }
                    client.newCall(okhttp3.Request.Builder().url(url).build()).execute().use { r ->
                        if (r.isSuccessful) r.body?.string() else null
                    }
                }.getOrNull()
                if (raw == null) AMapInputTips.Outcome.Failed(AMapGeocode.Reason.NETWORK, "请求没出去")
                else AMapInputTips.parse(raw)
            } catch (_: Exception) {
                AMapInputTips.Outcome.Failed(AMapGeocode.Reason.NETWORK, "请求没出去")
            }
            withContext(Dispatchers.Main) {
                when (outcome) {
                    is AMapInputTips.Outcome.Ok -> {
                        if (outcome.tips.isEmpty()) {
                            _routePlan.value = RoutePlan.Idle
                            val note = "没找到叫「${q.take(16)}」的地方：换个词，或把城市写上"
                            _destCandidatesNote.value = note
                            say(note)
                        } else {
                            val ranked = AMapInputTips.rankNearest(outcome.tips, origin)
                            _destCandidates.value = ranked
                            _destCandidatesNote.value = if (origin == null)
                                "这台机没定位，只能按高德给的顺序，没法按本市优先——点一条再算路"
                            else
                                "按离你最近排，第 1 条最近；点一条才去，不会自作主张挑第一条"
                            _routePlan.value = RoutePlan.Idle
                            say("找到 ${ranked.size} 个地方，点一条再去")
                        }
                    }
                    is AMapInputTips.Outcome.Failed -> {
                        _destCandidates.value = emptyList()
                        _routePlan.value = RoutePlan.Idle
                        val line = outcome.reason.line(outcome.info, outcome.code)
                        _destCandidatesNote.value = line
                        say(line)
                    }
                }
            }
        }
    }

    /** 候选列表里点了一条：这时才拿那条的坐标算路，列表随即收起 */
    fun selectDestination(tip: AMapInputTips.Tip) {
        _destCandidates.value = emptyList()
        _destCandidatesNote.value = null
        planRoute(tip.position, tip.display)
    }

    /**
     * 重算成功：换一轮几何（新 `shape_id`，屏手里旧折线当场作废）但**不停表、不另起协程** ——
     * 起了第二个定时器就是两个节拍互相踩（§3.4）。
     */
    private fun applyReplanned(feed: NavFeed, line: String) {
        if (_navFeed.value == null) {
            // 重算回来时导航已经停了：只报这一句，不偷偷起一轮新的
            say(line)
            return
        }
        say(line)
        _navFeed.value = feed
        navShapeId = feed.shapeId
        navPushedShape = null
        describeEndpoints(_navEndpoints.value?.startFrom ?: "手机定位（偏航后重算，起点重取）", _navEndpoints.value?.startIsFallback ?: false)
        if (amapConfigured) refreshMap()
        tickNav()
        runtime.pushState()
    }

    /** 导航到"上次记下的车位" —— 车位是 WGS-84 原始值，和寻车共用同一份数据，不再另造假目的地 */
    fun navToSavedSpot() {
        val spot = _parkingSpot.value
        if (spot == null) {
            routeFailed("还没记过车位：先在车辆页记一个车位，或走演示路线")
            return
        }
        planRoute(GeodeticPosition.of(spot.latDegrees, spot.lonDegrees), "车位 ${spot.describe()}")
    }

    /**
     * 拉起**高德 App** 去导航（owner 12-03：App 里那套指引「太蠢了」，能不能直接叫高德）。
     * 只做一件事：把一个终点坐标交给 `AmapNav`，我们自己的算路照旧在后台跑 ——
     * 因为圆屏那一拍的数据只能来自我们自己那条路线（高德不给第三方读它的实时引导）。
     *
     * 终点按"已经知道的是什么"排：这一轮已选的目的地 → 车位 → 刚填的那句地址（要先变成坐标）。
     * 高德没装就退到浏览器；两个都没人接，卡上说清，不许假装打开了。
     */
    fun openAmapNav(address: String = "") {
        val a = address.trim()
        // 12-08 问题 B4b：**手输的地址优先**。旧版先看 navDest/记过的车位——车位多半就记在
        // 当前所在地，只要它存在，用户输入的「金茂大厦」被整体忽略，拉起的高德里出发地是
        // 当前位置、目的地是车位（≈当前位置），现场看到的就是"起终点都成了现在在哪"。
        // 输入了地址就按地址走；没输入才沿用上一轮终点/车位。
        val known = if (a.isEmpty()) {
            navDest?.let { it to navDestLabel.ifBlank { "这一轮的终点" } }
                ?: _parkingSpot.value?.let {
                    GeodeticPosition.of(it.latDegrees, it.lonDegrees) to "车位 ${it.describe()}"
                }
        } else {
            null
        }
        if (known != null) {
            fireAmap(known.first, known.second)
            return
        }
        if (a.isEmpty()) {
            _amapNav.value = "还不知道去哪儿：在「想去哪儿」里写个地址，或先在车辆页记一个车位"
            say(_amapNav.value!!)
            return
        }
        if (!amapConfigured) {
            _amapNav.value = "这台包没配地理编码的 key（local.properties 的 amap.key）：地址变不成坐标，拉不起高德"
            say(_amapNav.value!!)
            return
        }
        pendingAmapLaunch = true
        _amapNav.value = "在查「${a.take(20)}」的坐标…"
        // 同一条 inputtips 口径：按本市优先挑最近的一条再拉起，不让全国重名把人带去大西北。
        resolveAddressThenRoute(a)
    }

    /**
     * 「用高德导航去这儿」专用：拉起第三方是单发动作、没处摆候选列表，
     * 所以走同一套 inputtips + 本市优先，直接取最近一条。算完路 [planRoute] 会顺手 fireAmap。
     */
    private fun resolveAddressThenRoute(query: String) {
        val origin = currentPosition()
        _routePlan.value = RoutePlan.Planning
        scope.launch(Dispatchers.IO) {
            val outcome = try {
                val url = AMapInputTips.requestUrl(amapKey, query, originWgs = origin)
                val raw: String? = routeFetcher?.invoke(url) ?: runCatching {
                    val client = routeClient ?: okhttp3.OkHttpClient().also { routeClient = it }
                    client.newCall(okhttp3.Request.Builder().url(url).build()).execute().use { r ->
                        if (r.isSuccessful) r.body?.string() else null
                    }
                }.getOrNull()
                if (raw == null) AMapInputTips.Outcome.Failed(AMapGeocode.Reason.NETWORK, "请求没出去")
                else AMapInputTips.parse(raw)
            } catch (_: Exception) {
                AMapInputTips.Outcome.Failed(AMapGeocode.Reason.NETWORK, "请求没出去")
            }
            withContext(Dispatchers.Main) {
                when (outcome) {
                    is AMapInputTips.Outcome.Ok -> {
                        val pick = AMapInputTips.rankNearest(outcome.tips, origin).firstOrNull()
                        if (pick == null) {
                            routeFailed("没找到叫「${query.take(16)}」的地方：换个词，或把城市写上")
                        } else {
                            planRoute(pick.position, pick.display)
                        }
                    }
                    is AMapInputTips.Outcome.Failed ->
                        routeFailed(outcome.reason.line(outcome.info, outcome.code))
                }
            }
        }
    }

    private fun fireAmap(dest: GeodeticPosition, label: String) {
        val outcome = runCatching { AmapNav.launch(host, dest, label) }
            .getOrNull()
        _amapNav.value = when (outcome) {
            is AmapNav.Outcome.Opened ->
                "已交给${outcome.via}导航去「${outcome.destLabel}」；圆屏那一拍仍是我们自己算的路线（高德不对外开放它的实时引导）"
            AmapNav.Outcome.NoHandler -> "这台手机没人接导航链接（高德没装、浏览器也打不开）：卡上这条路线照走"
            null -> "发出去那一下失败了（系统拒了这条 Intent）：卡上这条路线照走"
        }
        runtime.log(AmapNav.logLine(dest) + " -> " + _amapNav.value)
        say(_amapNav.value!!)
    }

    private fun failRoute(reason: AMapRoute.Reason, info: String = "", code: String = "") =
        routeFailed(reason.line(info, code))

    private fun routeFailed(line: String) {
        _routePlan.value = RoutePlan.Failed(line)
        pendingAmapLaunch = false
        runtime.log(line)
        say(line)
    }

    /** 算路这件事的状态 */
    sealed class RoutePlan {
        object Idle : RoutePlan()
        object Planning : RoutePlan()
        data class Ready(val route: PlannedRoute, val destLabel: String) : RoutePlan()
        data class Failed(val line: String) : RoutePlan()
    }

    /** 手机现在的定位（WGS-84 原始值）。拿不到就返回 null，**不许编一个杭州点冒充 GPS** */
    private fun currentPosition(): GeodeticPosition? {
        val g = runCatching { runtime.engine.snapshot().gnss }.getOrNull()
        val lat = g?.lat
        val lon = g?.lon
        return if (lat != null && lon != null && (lat != 0.0 || lon != 0.0)) GeodeticPosition.of(lat, lon) else null
    }

    /** 起导航时的锚点：有定位用当前位置，没有退回杭州默认点（和星历桩同一个口径） */
    private fun currentOrFallbackPosition(): GeodeticPosition =
        currentPosition() ?: GeodeticPosition.of(30.2741, 120.1551)

    /**
     * 刷一张地图：车的位置（数字钥匙定位）+ 手机自己在哪 + 这一轮的路线折线。
     *
     * 三条纪律跟着这套代码走：
     * - **坐标系**：[AMapStatic] 吃 WGS-84，车/手机/终点本来就是 WGS，直接用；
     *   唯独 `PlannedRoute.polyline` 是高德回来的 GCJ，喂进去前先 `gcjToWgs` 折回，否则整条线偏几十到几百米；
     * - **没 key 不发图**：这台包没配 amap.key 就只写一句原因，不去要一张必然失败的请求；
     * - **不编位置**：拿不到车辆定位也不硬造一个点冒充，格子上说清楚"自检后才有"。
     */
    fun refreshMap(force: Boolean = false) {
        if (!amapConfigured) {
            _mapImage.value = null
            _mapNote.value = "这台包没配算路服务的 key（local.properties 的 amap.key）：地图开不了"
            return
        }
        val ready = _routePlan.value as? RoutePlan.Ready
        val route = ready?.route
        val lng = _dk.value.parkLng
        val lat = _dk.value.parkLat
        val self = currentPosition()
        val dest = ready?.let { navDest }
        val feed = _navFeed.value

        val allMarkers = buildList {
            if (lng != null && lat != null) {
                add(AMapStatic.Marker(GeodeticPosition.of(lat, lng), "C", AMapStatic.COLOR_VEHICLE))
            }
            dest?.let { add(AMapStatic.Marker(it, "D", AMapStatic.COLOR_DEST)) }
            self?.let { add(AMapStatic.Marker(it, "M", AMapStatic.COLOR_SELF)) }
            // 起点单独画一颗：owner 12-03「导航起终点根本不对」——此前起点从来没在图上出现过，
            // 兜底点冒充起点时更是没人看得出。画出来 + 卡上写来源，这句才变得可核。
            if (feed != null && feed.anchor != self && feed.anchor != dest) {
                add(AMapStatic.Marker(feed.anchor, "S", AMapStatic.COLOR_POINT))
            }
        }
        // 折线优先取**这一轮 feed 的几何**（锚点 ENU 折回 WGS）：那正是推给圆屏的同一条线，
        // 手机这张图与屏上那条线不该各算各的。没起导航时退回高德原始折线（同样折回 WGS）。
        val feedPts = feed?.let { f ->
            f.shapePoints.map { AMapGeo.enuToWgs(f.anchor, it.eastM.toDouble(), it.northM.toDouble()) }
        }.orEmpty()
        val routePts = if (feedPts.size >= 2) feedPts else route?.polyline.orEmpty().map { p -> AMapGeo.gcjToWgs(p) }
        val fullPath = if (routePts.size >= 2) AMapStatic.Path(routePts) else null

        if (allMarkers.isEmpty() && fullPath == null) {
            _mapImage.value = null
            _mapNote.value = "还没有可画的位置：数字钥匙自检拿到车辆定位、或算一条路线，这里才画得出图"
            return
        }
        val center = self ?: dest ?: feed?.anchor
            ?: (routePts.firstOrNull())
            ?: allMarkers.firstOrNull()?.pos
        val (markers, path) = if (center == null) allMarkers to fullPath else AMapStatic.fitAround(center, allMarkers, fullPath)
        val dropped = allMarkers.filter { m -> markers.none { it.label == m.label } }.map { it.label } +
            if (fullPath != null && path == null) listOf("路线") else emptyList()
        // 高德静态图当前给不了折线（paths 实测一律 20003，见 AMapStatic 顶部），
        // 所以这条线在图上是以「沿路几颗小点」的形式出现的——卡上必须这么说，不能说"画了路线"。
        val crumbs = if (path == null) emptyList() else AMapStatic.sample(path.points, AMapStatic.MAX_MARKERS - markers.size)

        val url = AMapStatic.requestUrl(amapKey, markers, path)
        if (url == null) {
            _mapImage.value = null
            _mapNote.value = "地图参数拼不出来：坐标或路线为空"
            return
        }
        // 同一批点不重复要图：起导航时 `beginNav` 与地图卡的自动重画会同时想到这件事，
        // 静态图有 QPS 与日配额，连着两条一样的请求等于白烧一格配额（卡上那颗「刷新」是显式 force）。
        if (!force && url == lastMapUrl && _mapImage.value != null) return
        lastMapUrl = url
        val shown = buildList {
            if (markers.any { it.label == "C" }) add("车（数字钥匙定位）")
            if (markers.any { it.label == "M" }) add("手机")
            if (markers.any { it.label == "S" }) add("起点")
            if (markers.any { it.label == "D" }) add("终点")
            if (path != null) add(
                "路线 ${path.points.size} 点：图上以 ${crumbs.size} 颗小点标出走向（高德静态图给不了折线）",
            )
            if (dropped.isNotEmpty()) add("${dropped.joinToString("/")} 离这一带太远，没画进来")
        }
        _mapNote.value = "在取地图…"
        scope.launch(Dispatchers.IO) {
            val bytes = try {
                fetchMapBytes(url)
            } catch (_: Exception) {
                null
            }
            val bmp = bytes?.let { runCatching { android.graphics.BitmapFactory.decodeByteArray(it, 0, it.size) }.getOrNull() }
            withContext(Dispatchers.Main) {
                if (bmp != null) {
                    _mapImage.value = bmp
                    _mapNote.value = shown.joinToString(" · ").ifEmpty { null }
                } else {
                    _mapImage.value = null
                    // 这张图没到手，下次同参数还得再去要一次，不能被去重挡掉
                    lastMapUrl = null
                    _mapNote.value = "高德没回图或图读不出来：这一格空着，不代表位置没拿到"
                }
            }
        }
    }

    /** 取一版静态图字节。非 2xx 与空正文都归 null，让上层统一说"没回图"，不假装成功 */
    private fun fetchMapBytes(url: String): ByteArray? {
        mapBytesFetcher?.let { return it(url) }
        val client = mapClient ?: okhttp3.OkHttpClient().also { mapClient = it }
        val request = okhttp3.Request.Builder().url(url).build()
        return client.newCall(request).execute().use { resp ->
            if (!resp.isSuccessful) null else resp.body?.bytes()
        }
    }

    /**
     * 引擎建在 [CarpetApp] 起来的那一刻，不建在页面里 —— §5.3 硬要求 #2 要的就是这件事。
     *
     * 星历那条日志回调用 [runtimeRef] 而不是直接读 `runtime`：这个 lambda 是在
     * `runtime` 还没装配完的时候构造的，直接读会把自己的初始化绕回去。
     */
    private var runtimeRef: DemoRuntime? = null
    val runtime: DemoRuntime = DemoRuntime(buildEngine()).also { runtimeRef = it }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private var location: LocationMonitor? = null
    private var monitor: NetworkMonitor? = null

    /** UI 侧的开关状态。放在这里而不是 Composable 里，是为了切 Tab 之后开关不丢 */
    data class Flags(
        val simulatedOffline: Boolean = false,
        val noPassWindow: Boolean = false,
        val gt1005Offline: Boolean = false,
        /** 全局开关位。「我的设备」卡的「允许圆屏接入」读它 */
        val acceptScreens: Boolean = true,
        val demoMode: Boolean = false,
        /** 工程模式页开着（产品界面被整体换掉） */
        val engineering: Boolean = false,
        /** 线路原文窗。和上面那个不是一回事：工程页是"我们对发生之事的说法"，这一窗是"线路上真正来过什么" */
        val passthrough: Boolean = false,
        /** GT1005 BLE 已连接后，把卫星模组从模拟切到真模组（VendorSdkModem on BleBytePipe） */
        val bleModem: Boolean = false,
        /** SOS 服务是否已开通。默认未开通：产品页那颗钮置灰、点了不发消息（owner 11-25 评论拍板） */
        val sosActivated: Boolean = false,
    )

    private val _flags = MutableStateFlow(
        Flags(
            // 12-07 修订版 #20：默认就允许圆屏接入 —— 连屏不该先过一道用户根本不懂的开关。
            // 显式关过的人仍有自己的 false 落盘，不会被这次默认值翻回来
            acceptScreens = prefs.getBoolean(KEY_ACCEPT_SCREENS, true),
            sosActivated = prefs.getBoolean(KEY_SOS_ACTIVATED, false),
        ),
    )
    val flags: StateFlow<Flags> = _flags

    init {
        // 上一个版本这个开关只活到进程结束：每次重开 App 屏都被「拒绝所有展示端接入」挡回去，
        // 现场表现是"明明配对过，第二天又连不上"，而界面上那个开关还停留在关闭。
        // 配过的屏是用户的长期决定，不是本次演示的临时状态，所以它跟其它开关不一样，要落盘。
        if (_flags.value.acceptScreens) runtime.setAcceptScreens(true)
    }

    /** 家长设的隐私档。生效档位 = 底座默认与这一档里更严的那个（§6 第 3 条） */
    private val _privacyChoice = MutableStateFlow(PrivacyTier.Guarded)
    val privacyChoice: StateFlow<PrivacyTier> = _privacyChoice

    fun setPrivacyChoice(tier: PrivacyTier) {
        _privacyChoice.value = tier
        runtime.log("家长隐私档 → ${tier.label}，生效档位取更严的那个")
    }

    /**
     * 家长端管控 A 项（owner 2026-12-12 拍板：亲子对话分级，默认标准档）。
     * 开/关直接喂给网关的 `kidsFilter`（core 那边只认这一个布尔，不认识 SharedPreferences）。
     * 关掉 = 家长自担内容风险，设置页文案要讲清楚这一点。
     * UI 面走 StateFlow：隐私卡的开关文案跟着翻面靠重组，纯 getter 读 prefs 不触发重绘
     * （测试钉过：点完开关提示行必须跟着换）。
     */
    private val _kidsFilter = MutableStateFlow(prefs.getBoolean(KEY_KIDS_FILTER, true))
    val kidsFilter: Boolean get() = _kidsFilter.value

    /** UI 面订阅入口：开关翻面时隐私卡靠它重组 */
    val kidsFilterFlow: StateFlow<Boolean> = _kidsFilter

    fun setKidsFilter(on: Boolean) {
        _kidsFilter.value = on
        prefs.edit().putBoolean(KEY_KIDS_FILTER, on).apply()
        ai.kidsFilter = on
        runtime.log(if (on) "儿童内容分级 → 标准档（亲子对话兜底词表生效）" else "儿童内容分级 → 关（亲子对话不再过词表，家长自担）")
    }

    /**
     * 家长端管控 B 项（owner 2026-12-12 拍板：默认 21:30–06:30 静默）。
     * 只存偏好；真正的拦截判定在 [DialogBridge]（core），构造时喂的就是这个开关。
     * StateFlow 口径与 [kidsFilter] 相同：落盘 + UI 重组双轨。
     */
    private val _kidsQuiet = MutableStateFlow(prefs.getBoolean(KEY_KIDS_QUIET, true))
    val kidsQuiet: Boolean get() = _kidsQuiet.value

    /** UI 面订阅入口：开关翻面时隐私卡靠它重组 */
    val kidsQuietFlow: StateFlow<Boolean> = _kidsQuiet

    fun setKidsQuiet(on: Boolean) {
        _kidsQuiet.value = on
        prefs.edit().putBoolean(KEY_KIDS_QUIET, on).apply()
        runtime.log(if (on) "夜间静默 → 开（21:30–06:30 亲子对话答晚安，不走模型）" else "夜间静默 → 关（亲子对话夜间照常走模型）")
    }

    /**
     * 批 0：分身「代答」开关（域整合那份 IA §8-2 要的第一行真数）。
     * 以前分身卡上那行「代答中」是写死的假数，「暂停代答」是 Scene 上的一个动作名 —— 点了什么都不改。
     * 默认开 = 与 1.29.63 之前的行为逐字一致（判定本体在 `DialogBridge.proxyEnabled`）。
     */
    private val _avatarProxy = MutableStateFlow(prefs.getBoolean(KEY_AVATAR_PROXY, true))
    val avatarProxy: Boolean get() = _avatarProxy.value

    /** UI 面订阅入口：分身卡上那行状态跟着翻面重组 */
    val avatarProxyFlow: StateFlow<Boolean> = _avatarProxy

    fun setAvatarProxy(on: Boolean) {
        _avatarProxy.value = on
        prefs.edit().putBoolean(KEY_AVATAR_PROXY, on).apply()
        runtime.log(
            if (on) "分身代答 → 开（圆屏说上来的话由车宠回一句）"
            else "分身代答 → 暂停（屏上的话只记账，不替车主回）"
        )
    }

    /** 当前场景。场景切换只改这个数，不动连接（§5.3 硬要求 #1/#2） */
    private val _scene = MutableStateFlow(Scene.Vehicle)
    val scene: StateFlow<Scene> = _scene

    /**
     * 底部导航停在哪一页。放在这里而不是 Composable 里，是为了转屏之后回到原来那一页。
     * **导航收敛（原任务 #7）**：页面间跳转只许走 [openTab]，不许散写 `setTab(3)` ——
     * 底栏重排一次，魔法数字就会把「去我的设备」送错页。
     */
    enum class Tab { Home, Vehicle, Family, Me }

    private val _tab = MutableStateFlow(Tab.Home)
    val tab: StateFlow<Tab> = _tab

    fun setTab(t: Tab) {
        _tab.value = t
    }

    /** 页面间跳转的唯一口。新加一个"去某某页"的入口，从这里过，别直接写枚举名 */
    fun openTab(t: Tab) = setTab(t)

    /** 首页卡片流的隐藏项与排序（§5.1「可排序、可隐藏」） */
    private val _hidden = MutableStateFlow<Set<String>>(emptySet())
    val hiddenCards: StateFlow<Set<String>> = _hidden

    private val _order = MutableStateFlow<List<String>>(emptyList())
    val cardOrder: StateFlow<List<String>> = _order

    val status: StateFlow<DemoRuntime.Status> get() = runtime.status

    /** 星历用的是厂商 SDK 吗。只影响下一次 buildEngine，见那个开关的注释 */
    val vendorEph: Boolean get() = prefs.getBoolean(KEY_VENDOR_EPH, false)

    fun sceneOn(next: Scene) {
        _scene.value = next
    }

    /**
     * 它的名字。空 = 还没起名。起名是产品从"工具"变成"关系"的那一步：
     * 起完之后全 App 的人格化文案（推图、对话、守护）都用这个名字称呼它，
     * 所以这里只有一个 setter 和一个流，文案层各处自己拼。
     */
    private val _petName = MutableStateFlow(prefs.getString(KEY_PET_NAME, "") ?: "")
    val petName: StateFlow<String> = _petName

    /** 给它起名 / 改名。空串 = 清掉（文案退回"它"这种中性称呼） */
    fun setPetName(name: String) {
        val trimmed = name.trim().take(12)
        _petName.value = trimmed
        prefs.edit().putString(KEY_PET_NAME, trimmed).apply()
    }

    /** 文案层用的称呼：起了名用名字，没起名兜一个中性代词 */
    fun petCalled(): String = _petName.value.ifEmpty { "它" }

    // ─────────────────────────────────────────────────────────────────────────────
    // 对话场景（12-06 任务书 A）：7 手动场景 + 自动，单一状态源在 [ChatSceneState]。
    // 手动锁路由与提示词，不剥夺通用 skill；英语开关严格同源（没有独立的陪练布尔，
    // 「英语」chip 就是开关）；LBS 只预留状态，不实现入口与触发。
    // ─────────────────────────────────────────────────────────────────────────────

    private val _chatScene = MutableStateFlow(loadChatScene())
    val chatScene: StateFlow<ChatSceneState> = _chatScene

    /** 紧急词硬切之前的场景状态。非 null = 正处在安全硬切里，红横幅和「退出」按钮都读它 */
    private val _emergencyReturn = MutableStateFlow<ChatSceneState?>(null)
    val emergencyReturn: StateFlow<ChatSceneState?> = _emergencyReturn

    /** 冷启动回灌：上次是手动就恢复那个场景，id 失效回自动（任务书 §3/§6） */
    private fun loadChatScene(): ChatSceneState {
        val mode = prefs.getString(KEY_CHAT_SCENE_MODE, null)
        val id = ChatSceneId.of(prefs.getString(KEY_CHAT_SCENE_ID, null))
        return if (mode == ChatSceneState.Mode.MANUAL.name && id != null && id != ChatSceneId.AUTO) {
            ChatSceneState(ChatSceneState.Mode.MANUAL, id, 0, System.currentTimeMillis())
        } else {
            ChatSceneState.auto()
        }
    }

    /**
     * 手动切场景。返回**切换前**的状态给调用方留作撤销（任务书 §5：3 秒 toast + 撤销）；
     * rev 单调递增，撤销也是一次状态变更。
     */
    fun setChatScene(id: ChatSceneId): ChatSceneState {
        val prev = _chatScene.value
        val next = if (id == ChatSceneId.AUTO) {
            ChatSceneState.auto(prev.rev + 1)
        } else {
            ChatSceneState(ChatSceneState.Mode.MANUAL, id, prev.rev + 1, System.currentTimeMillis())
        }
        _chatScene.value = next
        persistChatScene(next)
        return prev
    }

    /** 撤销上一次切换：恢复调用方留的那份旧状态 */
    fun undoChatScene(prev: ChatSceneState) {
        _chatScene.value = prev.copy(rev = _chatScene.value.rev + 1, updatedAtMs = System.currentTimeMillis())
        persistChatScene(_chatScene.value)
    }

    /** 紧急词硬切进安全场景。不叠层：已在硬切里再来一句紧急词，原状态不被覆盖 */
    private fun hardSwitchToSafety() {
        val prev = _chatScene.value
        if (prev.isManual && prev.sceneId == ChatSceneId.SAFETY) return
        if (_emergencyReturn.value != null) return
        _emergencyReturn.value = prev
        _chatScene.value = ChatSceneState(
            ChatSceneState.Mode.MANUAL, ChatSceneId.SAFETY, prev.rev + 1, System.currentTimeMillis(),
        )
        persistChatScene(_chatScene.value)
        runtime.log("紧急词命中，硬切到「安全」场景（原：${if (prev.isManual) prev.sceneId.label else "自动"}）")
    }

    /** 红横幅上的「退出」：回硬切前的模式 */
    fun exitEmergency() {
        val prev = _emergencyReturn.value ?: return
        _emergencyReturn.value = null
        _chatScene.value = prev.copy(rev = _chatScene.value.rev + 1, updatedAtMs = System.currentTimeMillis())
        persistChatScene(_chatScene.value)
    }

    /** 新开话题（任务书 §5「全部」面板）：清模型上下文 + 时间线插分隔线。二次确认在 UI 侧 */
    fun newChatTopic() {
        ai.newSession()
        // 契约 §5.4：**摘要不许跨窗**。上一个话题压出来的要点接着喂给新话题，
        // 就是「隔夜还接着聊」那种事故。基线传**此刻的轮数**而不是零：台账留着，
        // 归零会让下一次时间线变化立刻又数满 10 轮、把刚废掉的摘要原地复活
        memoryLedger.invalidate("新开话题", SummaryCompressor.roundsOf(chat.value))
        dialog.marker("── 新开话题 · 上面的记录保留 ──")
    }

    /** 切场景的分隔线（任务书 §7：切换保留消息，插「已切换到 X · 上下文延续」） */
    fun sceneSwitchMarker(scene: ChatSceneId) {
        dialog.marker("── 已切换到${scene.label} · 上下文延续 ──")
    }

    private fun persistChatScene(s: ChatSceneState) {
        prefs.edit()
            .putString(KEY_CHAT_SCENE_MODE, s.mode.name)
            .putString(KEY_CHAT_SCENE_ID, s.sceneId.name)
            .apply()
    }

    /** 手机起头、调用方没点名页时，手动场景的路由人格道（自动 = null，语义路由照旧） */
    private fun chatTurnScene(): TurnScene? =
        _chatScene.value.takeIf { it.isManual }?.sceneId?.turn

    /**
     * 手动场景的提示词。调用方**点名了页**（车辆/家人 Tab 的发问条）就不套 ——
     * 那两根条有自己的语境，对话场景的口吻不该盖过去。
     */
    private fun chatHint(explicit: TurnScene?): String? {
        if (explicit != null) return null
        val s = _chatScene.value
        return if (s.isManual) s.sceneId.hint else null
    }

    fun toggleCard(key: String, hidden: Boolean) {
        _hidden.value = if (hidden) _hidden.value + key else _hidden.value - key
    }

    fun moveCard(key: String, up: Boolean) {
        val base = (_order.value + _scene.value.profile.cards).distinct()
        val i = base.indexOf(key)
        val j = if (up) i - 1 else i + 1
        if (i < 0 || j < 0 || j >= base.size) return
        _order.value = base.toMutableList().apply { add(j, removeAt(i)) }
    }

    /** 首页卡片流的最终顺序：手工排过的排前面，其余按场景默认顺序，再减去隐藏的、减去首屏钉住的那两张 */
    fun orderedCards(scene: Scene): List<String> {
        val saved = _order.value.filter { scene.profile.cards.contains(it) }
        val rest = scene.profile.cards.filterNot { saved.contains(it) }
        return (saved + rest).filterNot { _hidden.value.contains(it) || PINNED.contains(it) }
    }

    /** 编辑卡片流时列的清单。**必须含被隐藏的**，否则隐藏的卡从管理页上也消失，就再也点不回来了 */
    fun managedCards(scene: Scene): List<String> = scene.profile.cards.filterNot { PINNED.contains(it) }

    /**
     * 能力可用性。§5.3 硬要求 #3「卡片按能力出现，不按菜单出现」的判据在这一处，
     * 也只有一个地方能声明"这件事现在是假的" —— 别在卡片里各写各的。
     *
     * 注意 **[Availability.Absent] 只留给"这条链路根本不存在"**：GT1005 掉线不是 Absent，
     * 那是卫星守护卡上那行红字，卡片必须还在（用户最需要看见它的就是这一刻）。
     */
    fun availability(c: Capability): Availability = when (c) {
        Capability.SatelliteLink -> Availability.Live
        // 星历替身给的是算得出来的窗口，但周期和卫星是编的，所以它是 Mocked 不是 Live
        Capability.Ephemeris -> if (vendorEph) Availability.Live else Availability.Mocked
        Capability.PositionSource -> if (locationActive) Availability.Live else Availability.Mocked
        Capability.Geofence -> Availability.Live
        Capability.Dock -> Availability.Live
        // 网关这条链路是真的（路由、权限拦截、按状态作答）；**模型是不是真的看有没有配端点**，
        // 那件事不在这里标，逐条回答上标 source —— 否则一条没配端点会把整块能力判成假
        Capability.Assistant -> Availability.Live
        Capability.Sentinel,
        Capability.VehicleBus, Capability.ChildDevice, Capability.HealthBand,
        Capability.AiAgent, Capability.Account,
        -> Availability.Mocked
    }

    private var locationActive = false

    private var monitorsUp = false

    /**
     * 起监听。**可以重复调用**：定位权限是异步批下来的，
     * 第一次调用时 [LocationMonitor.start] 会因为没权限直接空跑，批下来之后必须能再试一次。
     */
    fun startMonitors() {
        // 起来就把 1Hz 那圈跑上：状态卡要在首屏自己动，等用户按"启动服务"就变成又要学一遍旧控制台的操作。
        // 退到后台会被 stop 掉，所以这一句在 monitorsUp 之外，每次回到前台都能把自己接回来
        if (!runtime.status.value.running) setGuard(true) else retryGuard()
        // 12-21 现场反馈：每次重开 App 都要重新扫表配对很烦——有配对记录就自动回连（表不在旁边静默失败）
        runCatching { starmaxWatch.autoReconnect() }
        // 来电/短信广播接收器（12-22 通知上腕）：每次回前台都试挂一次，start 内部幂等且只在有权限时注册——
        // 用户先同意后启动也不怕，权限批下来后下次回到前台会自动补挂
        runCatching { watchNotifyFeed.start() }
        if (!monitorsUp) {
            monitorsUp = true
            location = LocationMonitor(host) { lat, lon, source, hdop, age ->
                locationActive = true
                _selfFix.value = SelfFix(GeodeticPosition.of(lat, lon), hdop)
                runtime.onFix(lat, lon, source, hdop, age)
            }
            monitor = NetworkMonitor(host) { sample: CellStatus ->
                runtime.onCellSample(
                    if (_flags.value.simulatedOffline) {
                        sample.copy(hasInternetCapability = false, validated = false)
                    } else {
                        sample
                    },
                )
            }.also { it.start(scope) }
        }
        location?.start()
        startAiLoop()
        startScheduleLoop()
        // 端点存过、但网关换了口径或密钥过期：不点「试一次」就永远不报，首屏只写着"未接模型"。
        // 每次冷启动只自动试一次，**不为失败重试** —— 那会每十秒打一次网关
        if (!probedOnce) probeModel(quiet = true)
    }

    /**
     * 定时发送的**进程内 1Hz 触发圈**（Q2）。core 的 1Hz 一行不改，这里另起一条 App 层
     * 协程，和 [startAiLoop] 同构、同样随进程冻结而停——这正是 Q2 产品口径要如实说明的
     * "定时只在 App 活着时准点"。[ChatDatabase] 单例在首次 tick 时才懒建，首屏无额外开销。
     */
    private var scheduleLoop: Job? = null

    private fun startScheduleLoop() {
        if (scheduleLoop != null) return
        // 冷启动补判（Q2）：进程被杀期间到点的项，起来第一拍就按宽限窗分档处置；
        // 不放在 delay 之后，否则刚起来那一秒的逾期会被多拖一拍
        tickSchedules()
        scheduleLoop = scope.launch {
            while (true) {
                delay(SCHEDULE_TICK_MS)
                tickSchedules()
            }
        }
    }

    /** 这一进程里有没有自动试过端点。用户手动点「试一次」不受它限制 */
    private var probedOnce = false

    fun setFlag(next: Flags) {
        val prev = _flags.value
        _flags.value = next
        if (prev.simulatedOffline != next.simulatedOffline) {
            runtime.log(if (next.simulatedOffline) "已模拟断网" else "已恢复蜂窝")
        }
        if (prev.noPassWindow != next.noPassWindow) {
            modem.passWindowMs = if (next.noPassWindow) 0 else ALWAYS_VISIBLE
            // 星历替身要跟着改口：屏上说"三分钟后过境"、模组却说"现在就能发"，
            // 这种自己打自己的帧在彩排时最容易漏
            simEph?.state = if (next.noPassWindow) EphState.CALCULATION_FAILED else EphState.SUCCESS
            runtime.log(if (next.noPassWindow) "已切到「没过顶」：MCQ 全部 NO_ACK" else "已恢复：过境窗口常开")
        }
        if (prev.gt1005Offline != next.gt1005Offline) {
            modem.reachable = !next.gt1005Offline
            runtime.log(if (next.gt1005Offline) "GT1005 已断开，心跳只能留在 App 队列" else "GT1005 已恢复")
        }
        if (prev.acceptScreens != next.acceptScreens) {
            runtime.setAcceptScreens(next.acceptScreens)
            prefs.edit().putBoolean(KEY_ACCEPT_SCREENS, next.acceptScreens).apply()
        }
        if (prev.demoMode != next.demoMode) runtime.setDemoMode(next.demoMode)
        if (prev.bleModem != next.bleModem) switchBleModem(next.bleModem)
        if (prev.sosActivated != next.sosActivated) {
            prefs.edit().putBoolean(KEY_SOS_ACTIVATED, next.sosActivated).apply()
            runtime.log(if (next.sosActivated) "SOS 已开通：产品页钮恢复可用" else "SOS 未开通：产品页钮置灰，点了不发消息")
        }
    }

    /** BLE 已连上且开关打开 → 换成真模组；关掉 → 回模拟模组 */
    private fun switchBleModem(on: Boolean) {
        if (on) {
            if (_bleState.value != "linked") {
                runtime.log("BLE 未连接，无法切真模组")
                return
            }
            val vendor = VendorSdkModem(blePipe)
            vendor.start()
            runCatching {
                scope.launch { vendor.bringUp() }
            }
            modem.switchTo(vendor, "已切到 GT1005 真模组（BLE）")
        } else {
            modem.switchTo(simModem, "已切回模拟模组")
        }
    }

    fun setVendorEph(on: Boolean) {
        prefs.edit().putBoolean(KEY_VENDOR_EPH, on).apply()
        // 不当场切换：引擎手里的 tracker 是构造期注入的，运行时换源会让屏上留着上一源的窗口
        runtime.log(if (on) "已记下：下次启动用厂商星历 SDK" else "已记下：下次启动回到星历替身")
    }

    fun pressSos() {
        _cancelLine.value = null
        runtime.pressSos()
    }

    /**
     * 发一条预设短语（L3）。档位聚合、盯梢副本、补发升级都在 engine/runtime 那两层，这里只是按钮的入口。
     *
     * 消息管理页·会话化第一步（owner 12-12 定稿 B 版）：发出去的同时在首页对话流记一条 Me 轮次，
     * turnId 用 satmsg- 前缀挂 [DemoEngine.PresetSend.id] —— 气泡下按 id 回查引擎台账显示状态、
     * 未交出去的给「重发」。不另起新页形态；发送链路一个字没改，只是多记了一轮话。
     * （turnId 非空，普通对话轮的 id 不长这样，不会误挂状态。）
     */
    fun sendPreset(text: String) {
        runtime.sendPreset(text) { out ->
            dialog.log.append(
                Turn(
                    from = TurnFrom.Me,
                    text = out.text,
                    source = ReplySource.LocalRule,
                    skill = "sat.preset",
                    // id 是进程内序号，回灌的历史台账会重号（去重键撞了会把新的一条丢掉）：
                    // 带上发送秒数，跨进程也几乎不重
                    turnId = "satmsg-" + out.id + "-" + out.atSec,
                ),
            )
        }
    }

    // ── 会话式·定时发送（reczz28dbAZs6PIy，owner 12-16 四项拍板 Q1-Q4）────────────────
    /**
     * 定时项仓储。**App 本地 Room**（Q1），core 一行不改。懒建：只在 startMonitors
     * （冷启动补判）或 PetCard 的排定/清单动作第一次用到时才碰库，不拖慢 Application 装配。
     */
    private val scheduleStore: ScheduleStore by lazy { ScheduleStore(host) }

    /** 定时清单随状态走：排定/取消/补发/到点触发后都重算，UI 不各自攒一份 */
    private val _scheduleList = MutableStateFlow<List<ScheduledSend>>(emptyList())
    val scheduleList: StateFlow<List<ScheduledSend>> = _scheduleList

    private fun refreshScheduleList() {
        _scheduleList.value = runCatching { scheduleStore.all() }.getOrDefault(emptyList())
    }

    /**
     * 排一条定时发送。到点由 [tickSchedules] 调 [sendPreset] 复用同一条发送门；
     * 这里只落库 + 回一句话，绝不提前发、也不承诺"到点一定发"（Q2 产品口径）。
     */
    fun schedulePreset(text: String, dueAtMs: Long): String {
        val id = scheduleStore.schedule(text, dueAtMs)
        refreshScheduleList()
        say(ChatScheduleRouter.scheduledLine(text, dueAtMs))
        return id
    }

    fun cancelScheduled(id: String) {
        if (scheduleStore.cancel(id)) {
            refreshScheduleList()
            say("这条定时已取消")
        }
    }

    fun retryScheduled(id: String) {
        if (scheduleStore.retryMissed(id)) {
            refreshScheduleList()
            say("好，到点重新发这条")
        }
    }

    /**
     * 1Hz 每一拍 / 冷启动各扫一次到点项。[ScheduleStore.tick] 用带条件的 UPDATE 保证
     * 一条只触发一次（重复 tick 幂等）；真正触发时复用 [sendPreset]，并把短逾期的
     * 真实原定时刻说清楚（Q3）——不伪装准点、不静默作废。
     */
    private fun tickSchedules() {
        val fired = runCatching { scheduleStore.tick() }.getOrDefault(emptyList())
        if (fired.isNotEmpty()) refreshScheduleList()
        for ((item, delayed) in fired) {
            sendPreset(item.text)
            // Q3：≤5min 照发但要注明延迟补发；准点那拍不添这句
            if (delayed) say(ChatScheduleRouter.lateNote(item.dueAtMs))
        }
    }

    /**
     * SOS 长按的三段倒计时。
     *
     * 状态**扣在 AppRuntime 而不是 Composable 里**：手指按着的时候切了 Tab，
     * 倒计时如果被一起销毁，用户会读成"按失败了"，然后真的再按一次 ——
     * 而那一次可能已经发出去了。§6.1 要求这条线可取消，可取消的前提是它有个不随页面消失的家。
     */
    data class Arm(val leftMs: Long) {
        val active: Boolean get() = leftMs > 0

        /** 已经走完的比例，给环用 */
        val fraction: Float get() = 1f - (leftMs.toFloat() / ARM_MS).coerceIn(0f, 1f)

        /** 三段里现在该亮到第几段（0=一段都没走完） */
        val segment: Int get() = ((ARM_MS - leftMs + SEG_MS - 1) / SEG_MS).toInt().coerceIn(0, 3)
    }

    private val _arm = MutableStateFlow(Arm(0))
    val arm: StateFlow<Arm> = _arm

    private var armJob: Job? = null

    /** 手指按下。走到 0 才算触发，中途抬手一律当没按过 */
    fun pressDownSos() {
        if (armJob != null || _arm.value.active) return
        _arm.value = Arm(ARM_MS)
        armJob = scope.launch {
            var left = ARM_MS
            while (left > 0) {
                _arm.value = Arm(left)
                delay(TICK_MS)
                left -= TICK_MS
            }
            armJob = null
            _arm.value = Arm(0)
            pressSos()
        }
    }

    /** 抬手、划出、被系统抢走焦点 —— 三种中断走同一条路 */
    fun releaseSos() {
        val wasArmed = _arm.value.active
        armJob?.cancel()
        armJob = null
        _arm.value = Arm(0)
        if (wasArmed) runtime.log("长按中断，SOS 没发出")
    }

    /**
     * 撤销 SOS。结果那行人话存成 [cancelLine]（同样出自 [SosCopy]），
     * 它必须活在页面之外：撤销要等一次过境，用户中途去看别的 Tab 是常态。
     */
    private val _cancelLine = MutableStateFlow<String?>(null)
    val cancelLine: StateFlow<String?> = _cancelLine

    fun cancelSos() {
        _cancelLine.value = null
        runtime.cancelSos { r -> _cancelLine.value = SosCopy.cancelLine(r.send, r.alreadyHanded) }
    }

    /**
     * 一次性反馈。以前这类话直接进 `runtime.log`，而那条日志**只在工程模式页显示** ——
     * 也就是说用户按下车辆真动作或"语音输入"之后，正常界面上什么都没发生。
     * 按 Material 的分工，瞬时反馈归 Snackbar，日志归控制台，两边各留一份。
     */
    private val _snack = MutableStateFlow<String?>(null)
    val snack: StateFlow<String?> = _snack

    /** 说一句话给用户听，同时把它记进工程日志 */
    fun say(line: String) {
        _snack.value = line
        runtime.log(line)
    }

    fun snackShown() {
        _snack.value = null
    }

    private data class DigitalKeyFileStamp(val modifiedMs: Long, val length: Long)

    /** 门锁指令的悬挂回执：发送已接受、车辆回执还没认定成功前先挂着，供「只查回执不重发」 */
    private data class PendingDoorReceipt(
        val client: XinyeDigitalKeyClient,
        val sent: XinyeSendResult.Accepted,
        val label: String,
    )

    private val digitalKeyFile = File(host.noBackupFilesDir, "digital-key-partner.properties")
    private var digitalKeyFileStamp: DigitalKeyFileStamp? = null
    private var digitalKeyClient: XinyeDigitalKeyClient? = null
    private var digitalKeyJob: Job? = null

    /** 记下的车位（手动「标记当前手机定位」；此前的「熄火即记」随 12-07 范围收敛一起移除）。真记才显示真点 */
    private val _parkingSpot = MutableStateFlow(ParkingSpot.decode(prefs.getString(KEY_PARKING_SPOT, null)))
    val parkingSpot: StateFlow<ParkingSpot?> = _parkingSpot

    /** 车位备注（评审 #5，1.29.55）：标记时顺手写的那句（"B2 电梯口左转"），随车位一起落盘、一起展示。
     *  坐标只能指到约百米，备注才是能对上具体车位的那行字。删车位时跟着清 */
    private val _parkingSpotNote = MutableStateFlow(prefs.getString(KEY_PARKING_SPOT_NOTE, null).orEmpty())
    val parkingSpotNote: StateFlow<String> = _parkingSpotNote

    fun saveParkingSpotNote(note: String) {
        _parkingSpotNote.value = note
        prefs.edit().putString(KEY_PARKING_SPOT_NOTE, note.ifBlank { null }).commit()
    }

    /**
     * 用手机 GNSS 记一次车位（1.29.55 起唯一 UI 入口在数字钥匙卡寻车段的标记弹窗）。
     * 坐标口径见 [ParkingRecorder]：太旧/零值都不算。记上了返回 true；
     * 没有效定位返回 false，调用方须照实说「没记上」（红线：不假造、失败可分辨）。
     */
    fun recordParkingSpot(nowMs: Long = System.currentTimeMillis()): Boolean {
        val gnss = runCatching { runtime.engine.snapshot().gnss }.getOrNull()
        val spot = ParkingRecorder.spotOrNull(
            lat = gnss?.lat,
            lon = gnss?.lon,
            ageS = gnss?.fixAgeS?.toInt(),
            nowMs = nowMs,
        ) ?: return false
        _parkingSpot.value = spot
        prefs.edit().putString(KEY_PARKING_SPOT, ParkingSpot.encode(spot)).commit()
        return true
    }

    /** 手动记位（1.29.55 起入口在数字钥匙卡寻车段的「标记当前手机定位」弹窗，那边自己组织话术）。
     *  这条留作语音/兜底入口：记没记上都回一句能分辨原因的话 */
    fun recordParkingSpotManually() {
        val ok = recordParkingSpot()
        val spot = _parkingSpot.value
        say(if (ok && spot != null) "车位记下了 ${spot.describe()}" else "这次没记上：手机定位无效（到开阔处等一下再点）")
    }

    /**
     * 「寻车」动作的真身（#21：这颗钮曾经回的是"还没连上车"，那是 #5/#6 落地前的旧账）。
     * 车机闪灯/鸣笛没有接口，能给的只有车位 —— 说得下地，就不算没反应。
     */
    fun findCar() {
        val spot = _parkingSpot.value
        val note = _parkingSpotNote.value.ifBlank { null }
        val cloud = _dk.value.parkAddress?.takeIf { it.isNotBlank() }
        say(when {
            // 合作方定位优先：那是"车现在在哪"，手机记的车位只是"最后一次停车时我在哪"
            cloud != null -> "合作方定位：$cloud（数字钥匙自检拿的）。车机闪灯鸣笛还没接，按这个位置过去"
            spot != null -> "车停在 ${spot.describe()}" +
                (note?.let { "，备注：$it" } ?: "") + "。车机闪灯鸣笛还没接，按这个点过去就能找到"
            else -> "还没标记过车位：在数字钥匙卡点「标记当前手机定位」可以手动记；接入合作方数字钥匙的话，自检会带定位"
        })
    }

    /**
     * 「报一下车况」：念的是「整车状态」那张卡的同一帧读数（[CardScope.board] 一个源头），
     * 数据源是演示桩就必须当场说明是示意 —— 念一遍假数不标注，比不念更糟。
     */
    fun reportVehicleStatus() {
        val u = usage()
        val b = maint.board(u.waiting, u.capacity.takeIf { it > 0 }, maint.quotaReal)
        val parts = mutableListOf<String>()
        b.of(ReadingKey.RangeKm)?.let { parts += "续航 %.0f km".format(it.value) }
        b.of(ReadingKey.FuelFraction)?.let {
            val n = (it.value * 4).roundToInt().coerceIn(0, 4)
            parts += if (n == 4) "油量满箱" else if (n == 0) "油量见底" else "油量 $n/4 箱"
        }
        b.of(ReadingKey.OdometerKm)?.let { parts += "里程 %,.0f km".format(it.value) }
        if (parts.isEmpty()) {
            say("车况数据还没接上真车：「整车状态」卡里的空格就是这个原因")
            return
        }
        say("车况（示意数据）：" + parts.joinToString("，"))
    }

    /**
     * 数字钥匙凭证的唯一来源：**导入的文件优先，没有就用编译期内置的那一份**。
     *
     * owner 11-30 在多维表里下的令是「正式的就是之前发你的，直接写入APP」——现场每台手机
     * 手导一次配置文件是白送的失败面（谁手上有那个文件、括号是全角还是半角，都会变成"没接入"）。
     * 值仍只落根目录 `local.properties`（`.gitignore` 第 5 行），仓库里不出现，日志也不回显。
     * 要换车或轮换 KEY，导入那份文件就覆盖内置，这条口子留着。
     */
    private fun currentDigitalKeyCredentials(): XinyeCredentials? =
        readDigitalKeyCredentials() ?: embeddedDigitalKey

    private fun readDigitalKeyCredentials(): XinyeCredentials? {
        if (!digitalKeyFile.isFile) return null
        return try {
            XinyeCredentials.fromProperties(digitalKeyFile.readText())
        } catch (_: Exception) {
            null
        }
    }

    private fun loadDigitalKeyClient(): XinyeDigitalKeyClient? {
        val credentials = currentDigitalKeyCredentials() ?: run {
            digitalKeyClient = null
            digitalKeyFileStamp = null
            return null
        }
        // 缓存只在"文件那一份"上算：内置凭证是编译期常量，不会中途变，直接复用同一个客户端
        val stamp = if (digitalKeyFile.isFile) DigitalKeyFileStamp(digitalKeyFile.lastModified(), digitalKeyFile.length()) else null
        digitalKeyClient?.let { if (digitalKeyFileStamp == stamp) return it }
        return (digitalKeyClientFactory?.invoke(credentials) ?: defaultDigitalKeyClient(credentials)).also {
            digitalKeyClient = it
            digitalKeyFileStamp = stamp
        }
    }

    fun digitalKeyConfigured(): Boolean = loadDigitalKeyClient() != null

    /**
     * 现在用的凭证是**导入的那份**还是**编进包的那份**。
     * 现场"换了文件却没生效"、"这台包怎么自己就通了"，靠这一句分清，不用回来问我。
     */
    fun digitalKeySourceLabel(): String = when {
        readDigitalKeyCredentials() != null -> "导入的配置文件"
        embeddedDigitalKey != null -> "内置（编译期烧进包）"
        else -> "无"
    }

    /** 「配置可用」的唯一口径：拿得出凭证（导入的文件或内置的任一份）。少一次网络、少一次建客户端 */
    private fun digitalKeyUsable(): Boolean = currentDigitalKeyCredentials() != null

    /**
     * 界面上"接没接入"的那一盏灯。**不给 UI 直接调 [digitalKeyConfigured]**：那一句会去摸文件系统
     * （缓存失效时还要解一遍配置），写在 Composable 里就是每帧摸一次。
     * 而导入成功这件事必须让卡上的措辞当场换掉 —— 否则用户选完文件回到页面，看到的还是"未接入"。
     */
    // 冷启动也按"能不能长出客户端"判，但只读到凭证那一层就停：
    // 构造期建 OkHttpClient 是给启动交一笔没必要的税，客户端留给真要自检时再长
    private val _digitalKeyConfigured = MutableStateFlow(digitalKeyUsable())
    val digitalKeyConfiguredFlow: StateFlow<Boolean> = _digitalKeyConfigured

    fun importDigitalKey(uri: Uri, onResult: (Boolean) -> Unit) {
        scope.launch(Dispatchers.IO) {
            val text = try {
                host.contentResolver.openInputStream(uri)?.use { input ->
                    val output = ByteArrayOutputStream()
                    val buffer = ByteArray(8 * 1024)
                    var total = 0
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        total += read
                        if (total > DIGITAL_KEY_MAX_BYTES) throw IOException("配置文件过大")
                        output.write(buffer, 0, read)
                    }
                    String(output.toByteArray(), Charsets.UTF_8)
                }
            } catch (_: Exception) {
                null
            }
            val ok = text != null && importDigitalKeyText(text)
            if (!ok) {
                withContext(Dispatchers.Main) {
                    say("配置导入失败：文件需不超过 64 KB，并含 appid、key、车牌号或设备号")
                    onResult(false)
                }
                return@launch
            }
            val credentials = readDigitalKeyCredentials()
            val client = loadDigitalKeyClient()
            withContext(Dispatchers.Main) {
                say("数字钥匙配置已导入，正在自检；不会发送车辆指令")
                onResult(true)
            }
            if (credentials != null && client != null) {
                val line = probeDigitalKey(credentials, client)
                withContext(Dispatchers.Main) { say(line) }
            }
        }
    }

    internal fun importDigitalKeyText(text: String): Boolean {
        val ok = try {
            if (text.toByteArray(Charsets.UTF_8).size > DIGITAL_KEY_MAX_BYTES) return false
            XinyeCredentials.fromProperties(text)
            digitalKeyFile.writeText(text, Charsets.UTF_8)
            digitalKeyClient = null
            digitalKeyFileStamp = null
            true
        } catch (_: Exception) {
            false
        }
        // 「已接入」说的是这份凭证真能长出客户端，不是文件落盘了。写进去一份残缺配置却报已接入，
        // 卡上那句话就成了假信息；反过来，导入失败也不该把内置那份说成没接入。口径只在这一处定
        _digitalKeyConfigured.value = digitalKeyUsable()
        return ok
    }

    // ── 解锁 / 锁门 ──────────────────────────────────────────────────────────────
    // owner 12-03 评论：「接口文档里面没写开锁解锁的信息吗？我们自己试能试出来吗？我可以现场实测」。
    // 答：文档正文列了解锁/锁门（`/xinye/instruction/send`），但没给正式枚举写法，且锁门一处写
    // `LOCK DOOR`、一处写 `LOCK`（评估 §2.3 第 3 条），这套口径只能现场一发定。
    // owner 12-07 复核：现场只确认「按钮显示的是 UNLOCK DOOR」，具体哪套通记不清 —— 所以：
    // ①解锁默认按 `UNLOCK DOOR` 发（UNLOCK 留作备选）；②发送后没拿到成功回执就自动换另一套重发
    // （门锁是可逆动作，允许重试；SOS/扣费这类不可逆档不适用）；③哪套通了就记住，按钮/卡上显示
    // 「上次成功」，并落一行工程日志 —— 下次现场一测就能把写法锁死。闸门不变：不可逆权限没放开
    // 不出网；第二次点击才算用户确认过这是真动作。

    /** 解锁/锁门按「动作」下发，写法（wire 拼写）由各自的落盘状态解析 */
    enum class DoorAction { Unlock, Lock }

    private var pendingDoorTap: Pair<DoorAction, Long>? = null
    @Volatile private var pendingDoor: PendingDoorReceipt? = null

    /** 锁门用文档里哪套写法（表格 `LOCK DOOR` / 示例 `LOCK`）。落盘：现场试到一半重启不该抹掉进度 */
    private val _lockDoorWire = MutableStateFlow(
        if (prefs.getInt(KEY_LOCK_DOOR_WIRE, 0) == 1) XinyeInstruction.LOCK else XinyeInstruction.LOCK_DOOR,
    )
    val lockDoorWire: StateFlow<XinyeInstruction> = _lockDoorWire

    /**
     * 解锁用哪套写法。owner 12-07 复核后默认改按 `UNLOCK DOOR` 发（键 `unlock_door_wire_v2`：
     * 0/缺省 = UNLOCK DOOR，1 = UNLOCK；换键是为了不背 1.29.45 旧键相反的语义）。
     * 发送时先按这套，没拿到成功回执自动换 `UNLOCK` 再发一次，通了自动记住。
     */
    private val _unlockDoorWire = MutableStateFlow(
        if (prefs.getInt(KEY_UNLOCK_DOOR_WIRE, 0) == 1) XinyeInstruction.UNLOCK else XinyeInstruction.UNLOCK_DOOR,
    )
    val unlockDoorWire: StateFlow<XinyeInstruction> = _unlockDoorWire

    /**
     * 「上次成功」的显示行（owner 12-07 要求）：哪套写法真拿到过成功回执，就把它亮在卡上，
     * 现场不用再翻记忆。解锁/锁门各自记各自的；一条都没有时返回 null，卡上不占位。
     */
    private val _doorLastSuccess = MutableStateFlow(loadDoorLastSuccess())
    val doorLastSuccess: StateFlow<String?> = _doorLastSuccess

    private fun loadDoorLastSuccess(): String? {
        val unlock = prefs.getString(KEY_LAST_SUCCESS_UNLOCK, null)
        val lock = prefs.getString(KEY_LAST_SUCCESS_LOCK, null)
        val parts = listOfNotNull(
            unlock?.let { "解锁 $it" },
            lock?.let { "锁门 $it" },
        )
        return if (parts.isEmpty()) null else "上次成功：" + parts.joinToString(" · ")
    }

    /** 成功回执 → 把这套写法锁死（落盘 + 换流值 + 记「上次成功」+ 工程日志落一行） */
    private fun rememberDoorWireSuccess(action: DoorAction, instr: XinyeInstruction) {
        when (action) {
            DoorAction.Unlock -> {
                _unlockDoorWire.value = instr
                prefs.edit().putInt(KEY_UNLOCK_DOOR_WIRE, if (instr == XinyeInstruction.UNLOCK) 1 else 0)
                    .putString(KEY_LAST_SUCCESS_UNLOCK, instr.wire).apply()
            }
            DoorAction.Lock -> {
                _lockDoorWire.value = instr
                prefs.edit().putInt(KEY_LOCK_DOOR_WIRE, if (instr == XinyeInstruction.LOCK) 1 else 0)
                    .putString(KEY_LAST_SUCCESS_LOCK, instr.wire).apply()
            }
        }
        _doorLastSuccess.value = loadDoorLastSuccess()
        // 本地日志单独落一行：工程模式页按行看，现场核对写法锁定过程全靠它
        runtime.log("door-wire 已锁死：${if (action == DoorAction.Unlock) "解锁" else "锁门"}=${instr.wire}（回执=成功）")
    }

    fun toggleLockDoorWire() {
        val next = if (_lockDoorWire.value == XinyeInstruction.LOCK_DOOR) XinyeInstruction.LOCK else XinyeInstruction.LOCK_DOOR
        _lockDoorWire.value = next
        prefs.edit().putInt(KEY_LOCK_DOOR_WIRE, if (next == XinyeInstruction.LOCK) 1 else 0).apply()
        say("锁门改按「${next.wire}」先发：不通会自动换另一套再试一次，通了就记住")
    }

    fun toggleUnlockDoorWire() {
        val next = if (_unlockDoorWire.value == XinyeInstruction.UNLOCK) XinyeInstruction.UNLOCK_DOOR else XinyeInstruction.UNLOCK
        _unlockDoorWire.value = next
        prefs.edit().putInt(KEY_UNLOCK_DOOR_WIRE, if (next == XinyeInstruction.UNLOCK) 1 else 0).apply()
        say("解锁改按「${next.wire}」先发：不通会自动换另一套再试一次，通了就记住")
    }

    fun doorCommand(action: DoorAction) {
        val instr = if (action == DoorAction.Unlock) _unlockDoorWire.value else _lockDoorWire.value
        val label = if (action == DoorAction.Unlock) "解锁" else "锁门"
        if (!PermissionTier.allows(_aiGranted.value, PermissionTier.Irreversible)) {
            say("$label 是车辆真动作（不可逆档）：先在「我的」→「放手交给它多少」放开到「不可逆动作」")
            return
        }
        if (digitalKeyJob?.isActive == true) {
            say("数字钥匙这一轮还在等合作方回包，先别重复发")
            return
        }
        pendingDoor?.let {
            // 单槽 pendingDoor 是锁门/解锁共用的（新机2 0c02c84 的交叉审结论，1.29.45 采纳）：
            // 锁门回执判「结果未识别」时它不清空，紧接着点解锁若无条件 pollDoor(锁门的 sent/label)
            // 并 return，解锁指令永远发不出去 —— 现象就是「锁车 OK、解锁仍失败」。
            // 只有同一种指令才走「查回执、不重发」；不同指令先清掉旧悬挂，本次走正常二次确认→发送。
            if (it.label == label) {
                pollDoor(it.client, it.sent, it.label)
                return
            }
            pendingDoor = null
        }
        val client = loadDigitalKeyClient()
        if (client == null) {
            say("数字钥匙未配置：先在这张卡点「导入配置」（配置找合作方对接人要）")
            return
        }
        val now = System.currentTimeMillis()
        val tapped = pendingDoorTap
        if (tapped == null || tapped.first != action || now - tapped.second > DOOR_CONFIRM_MS) {
            pendingDoorTap = action to now
            say("$label 会动车（发出的是「${instr.wire}」）：再点一次「$label」才发送")
            return
        }
        pendingDoorTap = null
        say(
            "正在发送" + label + "指令：先按「${instr.wire}」，没拿到成功回执就自动换另一套再试一次；只有车辆回执才算执行",
        )
        // 发送/回执轮询全程留在 IO（含 delay 节流），只有 say 回主线程 —— 流程放进 withContext(Main)
        // 的求值里会把网络 IO 压到主线程，测试里则直接挂死（compose 测试的 Main 是受控调度器）
        digitalKeyJob = scope.launch(Dispatchers.IO) {
            val line = runDoorWithSpellingFallback(action, label, client)
            withContext(Dispatchers.Main) { say(line) }
        }
    }

    /**
     * 一轮发送里把两套写法都试完（owner 12-07 拍板）：先按当前落盘的那套，没拿到**成功**回执
     * （发送被拒、回执未识别/失败、回执查询不通）就自动换另一套重发一次——门锁是可逆动作，
     * 重试不伤车；「已取消」（权限被降档/限速）是合作方主动拦下，不重试。哪套通了当场记住。
     */
    private suspend fun runDoorWithSpellingFallback(
        action: DoorAction,
        label: String,
        client: XinyeDigitalKeyClient,
    ): String {
        val first = if (action == DoorAction.Unlock) _unlockDoorWire.value else _lockDoorWire.value
        val second = alternateWire(first)
        val notes = mutableListOf<String>()
        for ((index, instr) in listOf(first, second).withIndex()) {
            if (index == 1) {
                // say 只是写 StateFlow + 日志，线程安全，直接在 IO 上发；别为中途回 Main 打断流程
                say("「${first.wire}」没拿到成功回执，自动换「${second.wire}」再发一次（门锁是可逆动作）")
            }
            when (val sent = client.send(instr)) {
                is XinyeSendResult.Rejected -> {
                    if (sent.failure.kind == XinyeFailureKind.Cancelled) {
                        return "$label 已取消（发出前权限被降档或限速）：${sent.failure.message}"
                    }
                    // 合作方的 code 现场排查全靠它：拼写错、权限没配、设备没授权都从这里露出来
                    val code = sent.failure.partnerCode?.let { "（合作方 code=$it）" } ?: ""
                    notes += "「${instr.wire}」未获发送确认：${sent.failure.message}$code"
                }
                is XinyeSendResult.Accepted -> {
                    pendingDoor = PendingDoorReceipt(client, sent, label)
                    val receipt = awaitReceipt(client, sent)
                    if (receipt is XinyeReceipt.Responded && doorOutcome(receipt.response) == "成功") {
                        rememberDoorWireSuccess(action, instr)
                        pendingDoor = null
                        val response = receipt.response?.trim().orEmpty()
                        return "车辆已回复${label}指令，结果=成功；写法 ${instr.wire} 有效，已记住下次直接用它。回包原文：${response.take(120)}"
                    }
                    notes += doorReceiptLine(label, sent, receipt)
                }
            }
        }
        return "两套写法（${first.wire} / ${second.wire}）都试了，$label 没拿到成功回执：" + notes.joinToString("；")
    }

    private fun alternateWire(instr: XinyeInstruction): XinyeInstruction = when (instr) {
        XinyeInstruction.UNLOCK -> XinyeInstruction.UNLOCK_DOOR
        XinyeInstruction.UNLOCK_DOOR -> XinyeInstruction.UNLOCK
        XinyeInstruction.LOCK -> XinyeInstruction.LOCK_DOOR
        XinyeInstruction.LOCK_DOOR -> XinyeInstruction.LOCK
        else -> instr
    }

    private fun pollDoor(client: XinyeDigitalKeyClient, sent: XinyeSendResult.Accepted, label: String) {
        if (sent.lookupId.isNullOrBlank() || sent.lookupIdSource != XinyeLookupIdSource.Uuid) {
            say(doorReceiptLine(label, sent, null))
            return
        }
        say("正在查上次" + label + "的回执，不会重复发送")
        digitalKeyJob = scope.launch(Dispatchers.IO) {
            val receipt = awaitReceipt(client, sent)
            if (receipt is XinyeReceipt.Responded && doorOutcome(receipt.response) != "结果未识别") {
                pendingDoor = null
            }
            withContext(Dispatchers.Main) { say(doorReceiptLine(label, sent, receipt)) }
        }
    }

    private fun doorReceiptLine(label: String, sent: XinyeSendResult.Accepted, receipt: XinyeReceipt?): String {
        val id = sent.historyId ?: sent.lookupId ?: "未知"
        return when (receipt) {
            is XinyeReceipt.Responded -> {
                val response = receipt.response?.trim().orEmpty()
                val outcome = doorOutcome(response)
                val hint = if (outcome == "结果未识别") "；回包原文留着拿去对合作方" else ""
                "车辆已回复" + label + "指令，结果=$outcome（编号 $id）：${response.take(160)}$hint"
            }
            is XinyeReceipt.Rejected ->
                "$label 已发送，但回执查询失败：${receipt.failure.message}；不能确认已执行"
            null, XinyeReceipt.Pending ->
                if (sent.lookupId.isNullOrBlank() || sent.lookupIdSource != XinyeLookupIdSource.Uuid) {
                    "$label 已发送（编号 $id）；合作方没给可查回执的 uuid，执行状态未确认；同写法本轮不重发，请先看车"
                } else {
                    "$label 已发送（编号 $id）；车辆暂未回复，不能确认已执行；再点只查回执，不重发"
                }
        }
    }

    private suspend fun awaitReceipt(
        client: XinyeDigitalKeyClient,
        sent: XinyeSendResult.Accepted,
    ): XinyeReceipt? {
        val lookupId = sent.lookupId ?: return null
        repeat(8) {
            delay(750)
            val receipt = client.receipt(lookupId)
            if (receipt !is XinyeReceipt.Pending) return receipt
        }
        return null
    }

    /** 设备台账（§8 R1 第一件事）。切 Tab、切场景都不会让它空一格 */
    val devices: StateFlow<List<Device>> get() = runtime.devicesSnapshot

    // ─────────────────────────────────────────────────────────────────────────────
    // AI 助手。对话是首页两个主区之一（V1.7 重排），所以它跟链路一样挂在连接层，
    // 不挂在页面上 —— 用户发完问题去切 Tab，回答回来时不该丢上下文。
    // ─────────────────────────────────────────────────────────────────────────────

    private val _endpoint = MutableStateFlow(loadEndpoint())
    // 对外暴露的「当前端点」挪到下面 Coze 块之后声明（要用到 cozeProvider，不能前置引用）。
    // 见那里 [aiEndpoint] 那条：配了扣子就报扣子，没配才报这条 OpenAI 兼容端点。

    init {
        // 屏报 photo 页自动推一组照片（11-11 §8.3）。推一次就停 —— 屏停在相册页上，
        // 状态流每拍都发，不做去重会把同一张反复糊上去
        scope.launch {
            runtime.status.collect { onScreenPageReported(it.screenPage) }
        }
        // 断联提醒的每一拍判定都会从 core 回调过来，通知和界面文案都收在这儿。
        // **这条必须回主线程**：回调可能来自 1Hz 协程，也可能来自 WebSocket 的读线程
        //（屏在那边下发命令），而 notify() 之外还要写 StateFlow 给 Compose 读
        runtime.onLeaveBehind = { note ->
            scope.launch {
                when (note) {
                    is LeaveBehindWatch.Note.Fire -> {
                        // App 内告警面（#14）：通知之外界面也钉一条红的。通知被系统丢的时候，
                        // 屏幕上这条还在 —— 用户至少看得见"出事了"
                        _leaveBehindAlarm.value = LeaveBehindAlarm(
                            note.device.title, note.awayM, note.heldMs, System.currentTimeMillis(),
                        )
                        LeaveBehindNotifier.fire(
                            host,
                            "断联提醒：${note.device.title} 没跟着你走",
                            "你已离开停车点 ${note.awayM} 米，那台设备 ${note.heldMs / 1000} 秒前就断了。" +
                                "车里若留了孩子或宠物，请回去确认",
                        )
                        if (!notificationsGranted) {
                            say("通知权限没批：刚才那条断联告警弹不出来，App 内红条是唯一的提醒面")
                        }
                    }
                    // 重新连上就把那条报警撤掉：留在通知栏/界面里的一句过期结论，比不提醒更误导人
                    is LeaveBehindWatch.Note.Back -> if (note.wasAlarmed) {
                        _leaveBehindAlarm.value = null
                        LeaveBehindNotifier.clear(host)
                    }
                    // Lost / InPlace 只在工程日志里留痕，不值得为它响一次
                    else -> Unit
                }
                refreshLeaveBehind()
            }
        }
        // Azure Speech F0（D13 正路）：region/key 从 BuildConfig 灌进 :core 的合成器。
        // 没配就是空串，AzureSpeech.configured 不过，NetVoice 自动跳过这条
        AzureSpeech.region = BuildConfig.AZURE_SPEECH_REGION
        AzureSpeech.speechKey = BuildConfig.AZURE_SPEECH_KEY
        // ASR 供应商接线（12-07 换 Qwen3-ASR）：两家都喂 key，走哪家由 ASR_PROVIDER 决定。
        // 没配的那家 configured=false，选它等于整条语音输入退回"未接"——照 AzureSpeech 同款纪律
        SiliconFlowAsr.apiKey = BuildConfig.SILICONFLOW_ASR_KEY
        QwenAsr.apiKey = BuildConfig.DASHSCOPE_API_KEY
        QwenAsr.workspaceId = BuildConfig.DASHSCOPE_WORKSPACE_ID
    }

    private val aiProvider = OpenAiCompatProvider(_endpoint.value)

    /**
     * 扣子后端（owner 12-02 拍板：五项能力光接大模型跑不通，走托管智能体先跑通）。
     * **同一套"没烤进包就自动跳过"的纪律**：token/bot_id 只落 `local.properties`（gitignore），
     * 公开仓库里退成空串 → [CozeProvider.live] 为 false → 网关照旧走下面那条 OpenAI 兼容端点（maomao）。
     * 烤上了就用扣子拿语义/联网/知识库/工具/记忆；**不可逆动作（SOS、扣费）不住在扣子里**，
     * 命中的永远是本地 [SkillRegistry] + 屏幕确认，§6.1 文案闸与 §4 进模型闸门一条不松。
     */
    private val cozeProvider = CozeProvider(
        token = BuildConfig.COZE_TOKEN,
        botId = BuildConfig.COZE_BOT_ID,
        apiBase = BuildConfig.COZE_API_BASE,
    )

    /** 工程模式/首页要能说出"这句到底是谁写的"：配了扣子这一路就标扣子 */
    val cozeConfigured: Boolean get() = cozeProvider.live

    /**
     * AI 对话 B 方案第一批（owner 12-17 拍板 pos 903）：dashscope qwen-flash **直连主档**。
     *
     * 复用 core 现成的 [OpenAiCompatProvider] —— SSE 流式 → 按句切 → 逐句回调那套全现成，core 零改。
     * `ai.primary` 不是 `direct`（含公开仓库缺省空串）时 [AiPrimaryChain.primaryOrNull] 返回 null，
     * 这一档不构造、装配原样落回 1.29.76 的链 —— 这就是"公开仓库退空串自动落回现行为"。
     */
    private val directEndpoint: AiEndpoint? = AiPrimaryChain.primaryOrNull(
        primary = BuildConfig.AI_PRIMARY,
        model = BuildConfig.AI_PRIMARY_MODEL,
        apiKey = BuildConfig.DASHSCOPE_API_KEY,
    )
    private val directProvider: AiProvider? = directProviderOverride ?: directEndpoint?.let { OpenAiCompatProvider(it) }

    /** 直连主档是否真的接上了（界面/自检按这一格报，别拿已退场的扣子冒充） */
    val directConfigured: Boolean get() = directProvider?.live == true

    /**
     * 实际喂给网关的 provider —— **主档优先**（B 方案第一批）：
     * ① 测试假源 [modelProvider] / [directProviderOverride]（带真 token 的请求一发不出网）；
     * ② 直连主档 [directProvider]（ai.primary=direct，dashscope qwen-flash）；
     * ③ 没开直连才落回 1.29.76 现行为：配了扣子用扣子，否则 maomao OpenAI 兼容端点。
     *
     * 降级链**两级**：主档答不上由 core 的 [AiGateway] 落本机话术兜底；扣子已移出这条链
     *（[cozeProvider] 代码留着不删不接）。装配期定死，demo 不做运行时热切。
     */
    private val activeProvider: AiProvider =
        modelProvider ?: directProvider ?: if (cozeProvider.live) cozeProvider else aiProvider

    /**
     * 界面上「当前接的是哪个模型」那一格的数据源。**按真正生效的后端报**：
     * 直连主档真接上（端点在且 provider live）才标 dashscope · qwen-flash；否则看配没配扣子，最后落回 maomao。
     * 不这么报会出现最尴尬的一种假真源——界面念着 dashscope、网关实际却走 maomao/coze 的旧链。
     * 缺口1 修准：判据从「端点非空」改为 [AiPrimaryChain.reportDirect]（端点在 且 provider.live），
     * 与 [directConfigured] 同源。半配置（开了 direct 却没填 dashscope key）时端点在但 live=false，
     * 现在如实回退到 coze/maomao，不再虚报 dashscope。
     */
    val aiEndpoint: StateFlow<AiEndpoint> = when {
        AiPrimaryChain.reportDirect(directEndpoint, directProvider?.live == true) -> MutableStateFlow(directEndpoint!!)
        cozeProvider.live -> MutableStateFlow(AiEndpoint("coze", "内置", "扣子 · ${BuildConfig.COZE_BOT_ID}"))
        else -> _endpoint
    }

    /**
     * 那条 OpenAI 兼容端点本身（**不管它此刻生不生效**）。
     * 工程模式里「列清单 / 换模型档」动的是这一档，而 [aiEndpoint] 报的是真正在答的那一档 ——
     * 两者在装了扣子的包里就是两件事，混用会写出只在那台没配扣子的机器上才通过的测试。
     */
    internal val fallbackEndpoint: StateFlow<AiEndpoint> get() = _endpoint

    /**
     * 权限档默认只到 [PermissionTier.ReadLocal]：**能说话不等于能动手**。
     * 出网发送和不可逆动作要在「我的」里明确放开，SOS 那一档就算放开也不许由对话触发（§6.1）。
     */
    private val ai = AiGateway(
        // poi.nearby 用 Web 服务那把 key 查高德周边（12-05 场景表 #6）；没配就让它明说查不了
        skills = BuiltinSkills.registry(amapKey = BuildConfig.AMAP_KEY.takeIf { it.isNotBlank() }),
        provider = activeProvider,
        initialGranted = runCatching {
            PermissionTier.valueOf(prefs.getString(KEY_AI_TIER, PermissionTier.ReadLocal.name) ?: "ReadLocal")
        }.getOrDefault(PermissionTier.ReadLocal),
        log = { line -> runtime.log(line) },
    )

    init {
        // 家长端管控 A 项（owner 12-12 拍板，默认标准档）：上次关掉过分级的话，这次起来还是关的
        ai.kidsFilter = prefs.getBoolean(KEY_KIDS_FILTER, true)
    }

    /**
     * 当前权限档。**必须是 StateFlow**：这一档在「我的」页上就地改，普通 getter 改完界面不会重画，
     * 用户会以为点了没反应，然后连点五下 —— 每一下都写了一次 SharedPreferences。
     */
    private val _aiGranted = MutableStateFlow(ai.granted)
    val aiGranted: StateFlow<PermissionTier> = _aiGranted

    /**
     * 屏幕语音。**答句的嘴在手机上**：圆屏只负责放，合成和切块都在这台设备里
     * （见 [ScreenVoice] 那段为什么桌面有声音、手机没有）。
     */
    private val voice = ScreenVoice(
        host = host,
        // **每次用时重新读**：`runtime.server` 在每次 start 之后是一个新对象，
        // 抓一个引用下来，第二次启动之后的声音就会推给上一代那个已经关掉的服务器
        server = { runtimeRef?.server },
        log = { line -> runtimeRef?.log(line) },
        // 选过的引擎和音色是用户的长期决定，和"允许圆屏接入"一样要跨进程活着
        initialEngine = prefs.getString(KEY_VOICE_ENGINE, null),
        initialTone = VoiceTone.of(prefs.getString(KEY_VOICE_TONE, null)),
        initialFace = prefs.getString(KEY_VOICE_FACE, null),
        initialVoiceId = com.carpet.satdemo.core.ai.VoiceCatalog.normalizeId(prefs.getString(KEY_VOICE_ID, null)),
        // 发声落点同样要跨进程活着：只回灌界面、不回灌语音层的话，重启后界面写着「这台手机」，
        // 路由却按默认「圆屏」走 —— 手机一声不出，用户只会说"设了手机发声还是没声"
        initialDevice = savedAnswerDevice(),
        // 圆屏音量同理跨进程活着：界面滑条回灌的是"用户上次要的档"，不是出厂默认
        initialScreenVolume = savedScreenVolume(),
    )

    /**
     * 相册推图（11-11 清单 §8.3）：屏报 photo 页时自动推、设置页可手动选图推。
     * 照片从相册 URI 现读现压，不打包进 APK。
     * 最近三张落盘 filesDir/recent-photos（#13，12-12）：进程死了重推按钮也不断档。
     */
    private val photoPush = PhotoPush(
        server = { runtimeRef?.server },
        log = { line -> runtimeRef?.log(line) },
        recentDir = File(host.filesDir, "recent-photos").apply { mkdirs() },
    )

    /** 推一张相册照片。false = 屏不在线，调用方给可见反馈 */
    fun pushPhoto(uri: android.net.Uri): Boolean = photoPush.push(host, uri)

    /** 相册卡读的推图结果（每支因可分辨，见 [PhotoReport]） */
    val photoReport: StateFlow<PhotoReport?> get() = photoPush.last

    /** 推图台账（新的在前，8 条封顶）。会话气泡的两格从这里按 id+ts 现查 */
    val photoLog: StateFlow<List<PhotoReport>> get() = photoPush.entries

    /** 本机内存里留着的最近几张（屏断电相册就空了，靠这一份补回去） */
    val recentPhotoCount: Int get() = photoPush.recentCount

    /** 把最近那几张再推一遍，成败落在 [photoReport] */
    fun repushRecentPhotos(): Boolean = photoPush.repushRecent()

    /**
     * 屏报页面的三件事（12-08 修订）：
     * ① photo 页自动推一组（11-11 §8.3）。**推成过就不再来**（[autoPushedTo] 由
     *    photoReport 收集器在 outcome=pushed 时置位）：旧版选图当场推一遍、屏停在相册页时
     *    页面上报又推一遍，同一张照片两个 album_id 到屏上，屏就显示两张（12-08 问题 B5）；
     * ② nav 页把这一轮的路线几何补一遍：几何整轮只在起导航第一拍广播一次，屏当时不在
     *    导航页（或跳页帧丢了）自己翻过来时手里也没有那条线 —— 进页这一次补发，离开复位；
     * ③ 其余页面只复位 ② 的补发闸。
     */
    fun onScreenPageReported(page: com.carpet.satdemo.core.protocol.ScreenPage?) {
        when (page) {
            com.carpet.satdemo.core.protocol.ScreenPage.photo -> {
                if (autoPushedTo) return
                autoPushedTo = true
                pendingAlbumPick?.let { uri ->
                    pushPhoto(uri)
                } ?: runtime.log("圆屏翻到相册页 · 还没选过照片，去「我的」页选一张推上去")
            }
            com.carpet.satdemo.core.protocol.ScreenPage.nav -> {
                if (navShapeRepushedOnPage) return
                navShapeRepushedOnPage = true
                repushNavShape()
            }
            else -> navShapeRepushedOnPage = false
        }
    }

    private var autoPushedTo: Boolean = false
    /** 当前选中的这张真推成了（photoReport=pushed）：重连补推不再对同一张发第二个 album_id */
    private var pendingPickPushed: Boolean = false
    /** 屏进导航页已补发过一次路线几何：离开页面才复位，防止 1Hz 状态流把形状帧糊成刷屏 */
    private var navShapeRepushedOnPage: Boolean = false
    private var pendingAlbumPick: android.net.Uri? = null
    /** 已记进会话流的推图台账序号。photoPush 的 last 会被多次 collect 到同一值，靠它去重 */
    private var photoBubbleSeq = 0

    /** 设置页选定的那张照片，屏翻到相册页时自动推 */
    fun setAlbumPick(uri: android.net.Uri?) {
        pendingAlbumPick = uri
        pendingPickPushed = false
        uri?.let { pushPhoto(it) }
    }

    // 12-08 问题 B5：推图成败的账要同步给相册自动推/重连补推两路 ——
    // 推成（pushed）= 这张已经在屏的发送通道里走了一趟，两条自动重推路都不许再对它发
    // 第二个 album_id（屏按 album 分组，重复组就是"一张变两张"）；
    // 推败（notConnected/notWritten）= 自动重试闸重新打开，页面再报相册页/屏重连时还能补。
    init {
        scope.launch {
            photoPush.last.collect { r ->
                // 会话化第二批（owner 定稿 B 版）：每条新落账的推图（含没走成的）往首页对话流
                // 记一条 Me 轮次，turnId 挂 id+ts 复合键 —— 台账是进程内存的，重启后序号从 1 重来，
                // 光 id 会撞回灌历史轮次的去重键，把新记录丢掉。两格状态由气泡按这个键现查
                if (r != null && r.id > photoBubbleSeq) {
                    photoBubbleSeq = r.id
                    dialog.log.append(
                        Turn(
                            from = TurnFrom.Me,
                            text = photoBubbleText(r),
                            source = ReplySource.LocalRule,
                            skill = "sat.photo",
                            turnId = "satphoto-" + r.id + "-" + r.tsMs,
                        ),
                    )
                }
                when (r?.outcome) {
                    PhotoOutcome.pushed -> { autoPushedTo = true; pendingPickPushed = true }
                    PhotoOutcome.notConnected, PhotoOutcome.notWritten -> {
                        autoPushedTo = false; pendingPickPushed = false
                    }
                    else -> Unit
                }
            }
        }
    }

    /**
     * §5.1 四段打点：识别完 → 请求发出 → 首字回 → 首帧音频推屏。
     * 现场说"AI 变慢了"时，这一行日志直接把锅分给 ASR、模型、合成还是链路。
     */
    private val turnTrace = TurnTrace(sink = { line -> runtimeRef?.log(line) })

    init {
        // §5.1 打点第 ④ 段：语音层第一帧真推给屏那一刻回填（一轮只报一次，守卫在 ScreenVoice 里）
        voice.onFirstAudioToScreen = { turnTrace.firstAudio(it) }
    }

    /**
     * 全量原文第一批：每落一轮就把"时间/场景/说话人"标签钉进 memory_turn。
     * [dialog] 在 [memory] 之前构造，故这里先放一个可后装的槽 —— [memory] 就绪后在 init 里
     * 把真实现指进来；构造期若有轮次落账（回灌不触发 onCommit，只有真 append 才触发）不会踩空。
     */
    private var fullTurnSink: ((com.carpet.satdemo.core.ai.Turn) -> Unit)? = null

    /**
     * P0「思考中」表情两沿驱动（台账 reczz28kGMyWhlSp）：走 [DialogBridge.onThinking] 同步回调，
     * 而不是 collect `dialog.thinking` —— 快回答下 true/false 同帧发生会被 StateFlow 合并掉。
     * 答句文本落地到圆屏开口之间还有 TTS 合成，所以 false 之后只延长**屏上表情**最少 900ms；
     * 不动 dialog.thinking 忙时静默取消闸（否则驻留期内的追问会被吞），新轮开始就取消旧收尾定时器。
     */
    private var thinkingHoldJob: Job? = null
    private var thinkingSinceMs = 0L
    private var thinkingInFlight = false

    /**
     * 对话的唯一一条接线：入账 → 该不该触发技能 → 答 → 回镜给圆屏。
     * 逻辑本体在 `core/ai/DialogBridge`（那边才有真单测，彩排台和手机跑的也才是同一份），
     * 这里只填三个口子：事实表、往屏发一帧、宿主自己的协程作用域。
     */
    private val dialog = DialogBridge(
        gateway = ai,
        facts = { aiContext() },
        push = { d ->
            _screenLine.value = ScreenDialogLine(d.source, System.currentTimeMillis())
            runtime.pushDialog(d)
        },
        launch = { body -> scope.launch { body() } },
        note = { line -> runtime.log(line) },
        // 台账落盘 + 启动回灌（TurnDatabase.kt）：杀进程之后"刚才是不是有人在车边跟屏说话"
        // 依然能在手机上看到。同步读 Room（构造时一次 <1ms/条），首页不会闪"历史飞回来"
        log = conversationLogWithDb(
            host,
            // 家长端管控 A 项（owner 12-12 拍板）：外部云代答那一路没有 persona 上下文
            // （ConversationLog.guard 只有 text 一个参数），按屏报的页换算 —— 屏停在亲子页
            // 就按亲子档拦。真模型的输出由 AiGateway.ask 自己按 persona 拦，不经过这里。
            guard = { ai.guard(it, kids = runtime.status.value.screenPage == ScreenPage.kids) },
            log = { line -> runtimeRef?.log(line) },
            // 全量原文第一批：过闸后的每一轮交给宿主打标签落 memory_turn（speaker 在宿主侧解析）
            onCommit = { turn -> fullTurnSink?.invoke(turn) },
        ),
        // 屏起的那一轮归哪一页，读屏自己报上来的那个字段。屏没报过页就不归页 ——
        // 那种句子只在首页的总时间线里出现，比"猜一个亲子"诚实
        screenScene = { screenSceneOf(runtime.status.value.screenPage) },
        // 答句落地之后合成语音推给屏。**问句不回镜的那一侧也不会走到这儿**，
        // 所以屏上不会把车主自己问的那句又念一遍
        onAnswer = { d ->
            voice.speak(d.turnId, d.text, d.origin)
            // 场景识别 → 变装（设计稿 §4）：答句落地后把网关算出的 outfit 写到屏幕状态；
            // 变化沿才推帧，同值不重绘。早到句那一轮整段不走 onAnswer，由下面的流式回调兜住。
            if (runtime.setOutfit(ai.autoOutfit)) runtime.pushState()
        },
        trace = turnTrace,
        // §5.1-1 流式：第一句一凑齐就先开合成（voice.speak 自己排串行 worker，模型还在写第二句）。
        // 这一轮交过早到句后，DialogBridge 不再把整段交给 onAnswer —— 不会念两遍
        onStreamSentence = { d ->
            voice.speak(d.turnId, d.text, d.origin)
            if (runtime.setOutfit(ai.autoOutfit)) runtime.pushState()
        },
        // 家长端管控 B 项（owner 12-12 拍板）：开关从设置读（默认开=拦）。
        // "此刻在不在静默窗"不用喂 —— core 默认走真钟（KidsQuietHours.isQuietNow），
        // 手机上没有假钟的场景。
        quietEnabled = { kidsQuiet },
        // 批 0：分身卡上那个开关的落点。每次用时现读，关掉的瞬间下一句就不代答
        proxyEnabled = { avatarProxy },
        // B 方案生产接线：开关每次现读；当前只接非流式工具路径（stream 默认 false）。
        // 流式聚合那趟（7309eb5）作为后续开关项，owner 要时再翻 stream() 即可，core 无需再改。
        toolWiring = ToolWiring(enabled = { _toolsEnabled.value }),
        onThinking = { on ->
            thinkingHoldJob?.cancel()
            thinkingInFlight = on
            if (on) {
                thinkingSinceMs = System.currentTimeMillis()
                if (runtime.setThinking(true)) runtime.pushState()
            } else {
                val remain = THINKING_HOLD_MS - (System.currentTimeMillis() - thinkingSinceMs)
                thinkingHoldJob = scope.launch {
                    if (remain > 0) delay(remain)
                    // 收尾前确认：期间若已开启新一轮思考，stale timer 不许把新脸关掉
                    if (!thinkingInFlight && runtime.setThinking(false)) runtime.pushState()
                }
            }
        },
    )

    /** 唯一的那份对话时间线。圆屏和手机都只是它的两个入口 */
    val chat: StateFlow<List<Turn>> = dialog.log.turns

    // ── 记忆层（批 A：L2 摘要 · 批 B：L3 画像）─────────────────────────────────────
    /**
     * L3 抽取游标的落点：prefs 里只存**一个整数**（已扫到过第几轮），画像内容一个字节都不存 ——
     * 值在 `memory.db`，prefs 的敏感面维持在"一个数"那么大（同 [KEY_MEMORY_EGRESS] 的口径）。
     * 为什么要持久化：车主在家底页删掉一条画像后，重启不该把同一句话再抽回来（"删得掉"那条承诺）。
     */
    private val profileCursor: ProfileCursor = object : ProfileCursor {
        override fun rounds(): Int = prefs.getInt(KEY_PROFILE_ROUNDS, 0)
        override fun setRounds(rounds: Int) {
            prefs.edit().putInt(KEY_PROFILE_ROUNDS, rounds).apply()
        }
    }

    /**
     * 摘要的账本 + 落盘（`MemoryDatabase.kt`）。批 A 落 L2，批 B 起 `memory_profile` 也有了 ——
     * 接口从第一天就是三层形状，建表时这一段的调用方一行都没改。
     * [MemoryStore] 一起留着：家底页要说"库里现在几条"，那得是库的答案，不是内存的答案。
     */
    private val memory: Pair<MemoryLedger, MemoryStore> =
        memoryLedgerWithDb(
            host,
            log = { line -> runtimeRef?.log(line) },
            profileCursor = profileCursor,
            // 「常去地点」带的是说那句话时的那**一格**（约 10 公里）。没定位就是 null，不编一个点冒充 GPS
            profileGrid = { currentPosition()?.let { ProfileExtractor.coarseGrid(it.latitude.degrees, it.longitude.degrees) } },
        )

    private val memoryLedger: MemoryLedger get() = memory.first

    /** 家底页订阅这一条：压出新摘要、作废、清空都跟着换文案（批 B 的画像走 [memoryProfiles]） */
    val memorySummary: StateFlow<MemoryEntry?> get() = memoryLedger.summary

    /** **L3 画像的全部条目**（批 B）。家底页按域分组逐条列，改/删之后这一沓当场跟着换 */
    val memoryProfiles: StateFlow<List<MemoryEntry>> get() = memoryLedger.profiles

    /** 画像表条数。批 A 恒为 0（那时无表）；批 B 起是库里的真数，家底页据此说"记了 N 条" */
    val memoryProfileCount: Int get() = memory.second.profileCount()

    // ── 全量原文第一批（owner 12-17：memory_turn 表 + 每轮标签 + 家底页可见可删）─────────

    /** 家底页订阅全量逐轮原文：落一轮、删一轮、一键全清都当场跟着换 */
    val memoryFullTurns: StateFlow<List<FullTurn>> get() = memoryLedger.fullTurns
    val memoryFullTurnCount: Int get() = memoryLedger.fullTurnCount

    /**
     * speaker 手动开关（owner 12-17 C3：手动为主、亲子道默认推断兜底、声纹不做）。
     * null=自动（按场景推断）；家长显式切到 adult/child 后，覆盖到之后每一轮，直到再切回自动。
     * **speaker 只是标注**（C4-B）：这里只决定写进 memory_turn 的标签，不碰任何上行判定。
     */
    private val _speakerOverride = MutableStateFlow<Speaker?>(null)
    val speakerOverride: StateFlow<Speaker?> = _speakerOverride
    fun setSpeakerOverride(speaker: Speaker?) {
        _speakerOverride.value = speaker
        runtime.log("说话人标注 → ${speaker?.name ?: "自动"}（仅作记忆标注，不影响上行）")
    }

    /** 解析这一轮的说话人标签：AI 那侧恒 [Speaker.ai]；用户侧手动 > 场景推断 */
    private fun resolveSpeaker(t: com.carpet.satdemo.core.ai.Turn): Speaker {
        if (t.from == TurnFrom.Ai) return Speaker.ai
        _speakerOverride.value?.let { return it }
        return if (Domain.isKidsFacing(t.scene)) Speaker.child else Speaker.adult
    }

    /** 把落账的这一轮写进 memory_turn：一问一答同 turnId，speaker/scene/时间就地钉死 */
    private fun commitFullTurn(t: com.carpet.satdemo.core.ai.Turn) {
        memoryLedger.recordFullTurn(
            turnId = t.turnId,
            isQuestion = t.from == TurnFrom.Me,
            rawText = t.text,
            createdAtMs = System.currentTimeMillis(),
            scene = t.scene?.name,
            speaker = resolveSpeaker(t),
            origin = t.via.name,
        )
    }

    /** 家底页全量原文单条删（owner C2） */
    fun deleteMemoryFullTurn(turnId: String): Boolean = memoryLedger.deleteFullTurn(turnId)

    /** 家底页全量原文一键全清（owner C2） */
    fun clearMemoryFullTurns() = memoryLedger.clearFullTurns()

    /** 家底页"看来源"那一格的人话（网格精度 / 掩码车牌 / 提醒钟点），从条目的 structured 现解 */
    fun memoryProfileHint(e: MemoryEntry): String = ProfileExtractor.structuredHint(e.kind, e.structured)

    /**
     * 这条画像是不是**久未使用**（owner 12-13 定案 3 + 契约 §5.3 注记：L3 的沉底 = 只停止上行 + 家底页标注，
     * **不自动删**）。L3 本来就 `egress=NEVER`，所以"停止上行"对它是既成事实 ——
     * 界面上要兑现的只剩标注那一半，这条函数就是那一半的判据。
     */
    fun memoryProfileStale(e: MemoryEntry): Boolean = memoryLedger.isProfileStale(e)

    /**
     * 家底页"看来源"那一格（契约 §2 `provenance` 的用途：答得出"这条是从哪句来的"）。
     * 回显的是**车主自己那句话**（L1 台账里本来就在对话页明文显示着，不是新暴露），
     * 那句话已经不在了（滚出台账窗口）就只报轮数，不编一句"原话"。
     */
    fun memoryProfileSource(e: MemoryEntry): String {
        val tid = e.provenance.firstOrNull() ?: return "来源轮次已滚出台账"
        val line = chat.value.firstOrNull { it.turnId == tid && it.from == TurnFrom.Me }?.text?.trim()
        val tail = " · 存本机 · 恒不上行"
        if (line.isNullOrEmpty()) return "来自 1 轮对话（那句话已滚出台账）" + tail
        val q = if (line.length > 24) line.take(24) + "…" else line
        return "说过：「$q」" + tail
    }

    /** 单条删（契约 §4.3）。删完这一条不会被同一轮重新抽回来，判据在 [ProfileCursor] */
    fun deleteMemoryProfile(id: String): Boolean = memoryLedger.deleteProfile(id).also {
        runtime.log(if (it) "画像已删一条，家底页当场少一行" else "这条画像没删掉（库里没有这个 id）")
    }

    /**
     * 改值（契约 §1「可改可删」）。**改完的值再过一次红线闸**：把密钥或门牌粘进编辑框落不了库，
     * 原条目保留不动 —— 宁可不改，也不许把一条踩线的值以"车主说的"名义留在画像里。
     */
    fun editMemoryProfile(id: String, text: String): Boolean {
        val before = memoryLedger.profileEntries().firstOrNull { it.id == id }?.content
        val next = memoryLedger.editProfile(id, text)
        return when {
            next != null -> {
                runtime.log("画像改值（${SummaryCompressor.label(next.kind)}）· 改值同样过红线闸")
                true
            }
            before == text.trim() -> true
            else -> {
                runtime.log("改后的内容没过记忆红线（凭据/健康数值/精确位置），保留原条目没改")
                false
            }
        }
    }

    /**
     * 逐条上行开关（owner 12-13 定案 4：**默认全关，0 条上行**）。
     * 只认 [SummaryCompressor.L2_KINDS] 那 4 类；读 prefs 时也过这张白名单，
     * 于是一类将来被撤掉，老 prefs 里的值不会悄悄复活。
     */
    private val _memoryEgress = MutableStateFlow(loadMemoryEgress())
    val memoryEgress: StateFlow<Set<MemoryKind>> = _memoryEgress

    fun isMemoryEgressOn(kind: MemoryKind): Boolean = kind in _memoryEgress.value

    /** 家底页那几行的正文（类别 + 值）。顺序与进 prompt 的一致，界面上不另排一套 */
    fun memoryFacts(): List<MemoryFact> = SummaryCompressor.decodeFacts(memoryLedger.current()?.structured)

    /**
     * 此刻**真的**会拼进 prompt 的那段附录（开了的类才有）。
     * 网关那个 lambda 读的就是这一个函数：界面上的"上行 N 条"和实际发出去的东西不许各算各的，
     * 单测也钉这里 —— 钉 prefs 只证明存了，钉它才证明"点了才上行"这条默认档真的生效。
     *
     * 域批 0 的红线①在这里接上真源：**孩子在听的那一窗（亲子道/讲故事道）一个字都不上行**，
     * 判据是 `Domain.isKidsFacing` 读那条真滞回道（IA §8-4）。家底页仍走 [memoryFacts]，
     * 看得见、删得掉不受这条影响。
     */
    fun memoryAppendixNow(): String =
        memoryLedger.appendixFor(_memoryEgress.value, Domain.isKidsFacing(chatLane.value))

    /**
     * B 方案第③批：全量原文（memory_turn）按标签/相关度捞最近轮次拼进 prompt 的那段附录。
     *
     * 接在网关 [memoryRecall] 那一刀上，逐问现取。两条红线照旧：
     * · **儿童域不上行** —— 孩子在听的那一窗（亲子/故事道）一个字都不带（`Domain.isKidsFacing`，
     *   与 L2 附录同一把尺，C4-B 只改"不按 speaker 区分上行"，不动这条域闸）；
     * · **默认 0 上行** —— 复用 [memoryEgress] 的显式开关：一类都没开就不捞全量原文，
     *   只有用户显式开了至少一类才让检索进上下文（12-13 定案 4 的同一条口径）。
     *
     * 检索出来的只是"本地筛选哪几条进上下文"，不改任何一条的 egress 档；speaker 只做标注、
     * 这里按当前滞回道取 scene 作为相关度加权，不做说话人拦截。
     */
    fun memoryRecallNow(question: String): String {
        if (Domain.isKidsFacing(chatLane.value)) return ""
        if (_memoryEgress.value.isEmpty()) return ""
        val sceneName = chatLane.value?.name
        val keywords = question.split(Regex("[\\s，。！？、,.\"']+")).filter { it.length >= 2 }.toSet()
        return MemoryRetriever.appendix(
            memoryLedger.fullTurns.value,
            MemoryRetriever.Query(keywords = keywords, scene = null, maxTurns = 3, maxChars = 600),
        ).also { if (it.isNotEmpty()) runtime.log("全量原文检索：捞 ${it.lines().count { l -> l.startsWith("·") }} 轮进上下文（按相关度+最近，受上行开关+儿童域闸管）· scene=$sceneName") }
    }

    /** 红线①的界面口径：这一刻是不是"孩子在听"（上行被域闸压住，开关点了也不带） */
    fun memoryEgressHeldByKids(): Boolean = Domain.isKidsFacing(chatLane.value)

    fun setMemoryEgress(kind: MemoryKind, on: Boolean) {
        if (kind !in SummaryCompressor.L2_KINDS) {
            // 「待办」那一类（提醒偏好）不在批 A 的上行面上：点开它没意义，比让它假装生效诚实
            runtime.log("「${SummaryCompressor.label(kind)}」这一类批 A 不上行，开关不生效")
            return
        }
        val next = if (on) _memoryEgress.value + kind else _memoryEgress.value - kind
        _memoryEgress.value = next
        prefs.edit().putString(KEY_MEMORY_EGRESS, next.joinToString(",") { it.name }).apply()
        runtime.log(
            "记忆上行 →「${SummaryCompressor.label(kind)}」${if (on) "开（这类要点会进模型上下文）" else "关"}" +
                "；当前 $next.size 类上行，默认 0 类"
        )
    }

    private fun loadMemoryEgress(): Set<MemoryKind> =
        (prefs.getString(KEY_MEMORY_EGRESS, null) ?: "").split(',')
            .mapNotNull { name -> SummaryCompressor.L2_KINDS.firstOrNull { it.name == name } }
            .toSet()

    /**
     * 分身页那行「域 · 人格道」（批 0 唯一新增的界面事实源）。
     * 跟着时间线走：每落一轮重算一次，读的是网关里那条**真在用的**滞回道，不是界面自己猜的。
     */
    private val _chatDomain = MutableStateFlow(Domain.LIFE)
    val chatDomain: StateFlow<Domain> = _chatDomain

    /** 那条道此刻具体是哪一副人格（null = 这轮还没经过自动识别，界面要写"还没识别过"而不是猜） */
    private val _chatLane = MutableStateFlow<TurnScene?>(null)
    val chatLane: StateFlow<TurnScene?> = _chatLane

    init {
        // [memory] 就绪后把全量原文的落账回调指进来（dialog 构造早于 memory，槽在这时后装）
        fullTurnSink = { turn -> commitFullTurn(turn) }

        // 摘要的触发点挂在**整条时间线**上（契约 §1：摘要从全量里压，网关只握自己那条 20 轮道）。
        // 冷启动回灌不漏：ConversationLog 的 seed 在构造时就有值，第一次 collect 立刻拿到全量。
        // 平时这里只是一次数轮次（≤200 条），真落库只在满 10 轮那一次。
        scope.launch {
            dialog.log.turns.collect { turns ->
                memoryLedger.onTurns(turns)
                val lane = ai.currentLaneScene ?: chatTurnScene()
                _chatLane.value = lane
                _chatDomain.value = Domain.of(lane)
            }
        }
        // 附录每问现取。网关不参与决定谁上行，它只问一句"这轮能带什么"（IA §9 那条口径的落点）
        ai.memoryAppendix = { memoryAppendixNow() }
        // B 方案第③批：全量原文检索附录接同一条 memoryLine 口子，逐问现取（红线在 memoryRecallNow 里守）
        ai.memoryRecall = { q -> memoryRecallNow(q) }
        // B 方案第二批：工具执行器。**静默纪律**：这四个 helper 只读状态/拼文本、绝不调 say()
        // 也不碰 dialog.log —— 工具跑过的中间话一个字都不上屏，只有最终话术那趟才发声。
        // 权限/SOS/kids/Irreversible 四道闸在 core 的 AiGateway.dispatchTool 里已经守过，这里只管执行。
        ai.toolExecutor = { id, args ->
            ToolResult(
                callId = id,
                text = when (id) {
                    "find_car" -> toolFindCarSilent()
                    "report_vehicle_status" -> toolVehicleStatusSilent()
                    "memory_recall" -> toolMemoryRecallSilent(args)
                    "send_preset" -> toolSendPresetSilent(args)
                    else -> "没有这个动作。"
                },
            )
        }
    }

    // ── B 方案第二批：工具执行的静默取数（一律不调 say()、不碰 dialog.log）──────────
    /** find_car：与 [findCar] 同源的状态，但只拼文本、不上屏 */
    private fun toolFindCarSilent(): String {
        val spot = _parkingSpot.value
        val note = _parkingSpotNote.value.ifBlank { null }
        val cloud = _dk.value.parkAddress?.takeIf { it.isNotBlank() }
        return when {
            cloud != null -> "合作方定位：$cloud（数字钥匙自检拿的）。车机闪灯鸣笛还没接，按这个位置过去"
            spot != null -> "车停在 ${spot.describe()}" + (note?.let { "，备注：$it" } ?: "") + "。按这个点过去就能找到"
            else -> "还没标记过车位：在数字钥匙卡点「标记当前手机定位」可以手动记"
        }
    }

    /** report_vehicle_status：与 [reportVehicleStatus] 同源的整帧读数，只拼文本、不上屏 */
    private fun toolVehicleStatusSilent(): String {
        val u = usage()
        val b = maint.board(u.waiting, u.capacity.takeIf { it > 0 }, maint.quotaReal)
        val parts = mutableListOf<String>()
        b.of(ReadingKey.RangeKm)?.let { parts += "续航 %.0f km".format(it.value) }
        b.of(ReadingKey.FuelFraction)?.let {
            val n = (it.value * 4).roundToInt().coerceIn(0, 4)
            parts += if (n == 4) "油量满箱" else if (n == 0) "油量见底" else "油量 $n/4 箱"
        }
        b.of(ReadingKey.OdometerKm)?.let { parts += "里程 %,.0f km".format(it.value) }
        return if (parts.isEmpty()) "车况数据还没接上真车" else "车况（示意数据）：" + parts.joinToString("，")
    }

    /** 从一层的 JSON 对象里抠一个字符串字段（工具入参就一层，避免为它拖进 JSON 库依赖） */
    private fun jsonStringArg(args: String, key: String): String {
        val m = Regex("\"$key\"\\s*:\\s*\"((?:\\\\.|[^\"\\\\])*)\"").find(args) ?: return ""
        return m.groupValues[1].replace("\\\"", "\"").replace("\\\\", "\\").replace("\\n", "\n")
    }

    /** memory_recall：画像字段匹配（非语义检索），query 从 args 里抠出来，只返回命中条目的正文 */
    private fun toolMemoryRecallSilent(args: String): String {
        val query = jsonStringArg(args, "query").trim()
        if (query.isEmpty()) return "没说要回忆哪一项。"
        val hits = memoryLedger.profileEntries()
            .filter { it.content.contains(query, ignoreCase = true) }
            .take(3)
            .map { it.content }
        return if (hits.isEmpty()) "画像里没有「$query」这一条。" else hits.joinToString("；")
    }

    /** send_preset：只出"已登记"回执话术、不真发也不上屏；真发送仍由 UI 的 [sendPreset] 按钮那条路做 */
    private fun toolSendPresetSilent(args: String): String {
        val text = jsonStringArg(args, "text")
        return com.carpet.satdemo.app.ui.ChatSendRouter.registerLine(petCalled(), text)
    }

    /**
     * **A-1 硬门槛的落点**：「清空所有对话」一次收干净三层（契约 §4.3）。
     * 只清 L1 的话，"删了聊天 AI 还记得"是隐私事故，不是体验瑕疵。
     * `TurnDao.clear` 在此之前全仓零调用点 —— 这条函数就是那个调用点，单测钉它。
     * 二次确认在 UI 侧（隐私卡的「它记得你这些」那一节），这里不弹窗。
     */
    fun clearAllChatAndMemory() {
        val before = chat.value.size
        dialog.log.clear()        // L1：内存那份 + turns 表
        memoryLedger.clearAll()   // L2 摘要 + L3 画像（级联，不留"只清了聊天"的缝）
        ai.newSession()           // 模型侧按人格的那 20 轮道一起断掉，否则删完还能接着聊
        runtime.log("已清空所有对话：L1 台账 $before 条 + L2 摘要 + L3 画像，模型上下文一并断")
    }

    /** 发出去的那句还在等回答。首屏那条占位气泡靠它，不然按了发送屏幕不动 */
    val aiThinking: StateFlow<Boolean> get() = dialog.thinking

    /**
     * 上一次真模型没答上来的具体原因（404 / 超时 / 密钥…）。
     * 「未接模型」只是状态，车主还得知道下一步是改地址还是换网络，所以这一句要原样摆到界面上。
     */
    private val _aiError = MutableStateFlow<String?>(null)
    val aiError: StateFlow<String?> = _aiError

    /** 正在打那句自检请求。界面据此把按钮改成"正在试…"，避免连点发出五次 */
    private val _aiProbing = MutableStateFlow(false)
    val aiProbing: StateFlow<Boolean> = _aiProbing

    /**
     * 端点的初值。**出包时就该能直接用**（V1.18）：地址/密钥/模型烧在 BuildConfig 里，
     * 首次起来写进 prefs 一次，之后 prefs 优先 —— 工程模式里手改过的不被覆盖。
     *
     * 公开仓库里没有 `local.properties` 里的那一组，BuildConfig 三个字段是空串，
     * 这时行为与旧版一致：读 prefs，读不到就走本机规则。
     *
     * 种子用版本号当标记：换了一家网关/一把新密钥就改 [AI_SEED]，老机器上那份旧配置才会被顶掉。
     * 不能每次启动都盖 —— 那样工程模式里调的模型活不过一次重启。
     *
     * 12-13 工单 `reczz28ksPtWittM` 改的一处：**地址与模型名仍进 prefs，密钥不进**。
     * 地址/模型名不是凭据（泄露它们换不来调用），密钥能；所以走 [secrets]，
     * 老机器上躺着的明文那一份在第一次起来时被读进 vault 再从 `demo.xml` 抹掉。
     */
    private fun loadEndpoint(): AiEndpoint {
        val baked = AiEndpoint(BuildConfig.AI_BASE_URL, BuildConfig.AI_API_KEY, BuildConfig.AI_MODEL, disableThinking = true)
        migrateLegacyAiKey()
        // 我们发的是纯文本问答、不回收思维链；这家网关在思考模式下会要求把 thinking 回传，
        // 不回传就 400。默认关掉思考，网关不认这一项时 provider 会去掉重发
        if (baked.configured && prefs.getString(KEY_AI_SEED, null) != AI_SEED) {
            prefs.edit()
                .putString(KEY_AI_URL, baked.baseUrl)
                .putString(KEY_AI_MODEL, baked.model)
                .putString(KEY_AI_SEED, AI_SEED)
                .apply()
            if (!secrets.put(SECRET_AI_KEY, baked.apiKey)) _aiKeyVolatile = true
        }
        return AiEndpoint(
            baseUrl = prefs.getString(KEY_AI_URL, "") ?: "",
            apiKey = secrets.get(SECRET_AI_KEY).orEmpty(),
            model = prefs.getString(KEY_AI_MODEL, "") ?: "",
            disableThinking = true,
        )
    }

    /**
     * 一次性迁移：`demo.xml` 里那把明文 `ai_key` → vault，随后**无条件**把明文删掉。
     *
     * 删这件事不看 Keystore 脸色：工单要消的就是"明文躺在 shared_prefs"这一面，
     * 存不住时宁可让车主重填一次（判据①同一个方向），也不留一份明文在盘上等谁来读。
     */
    private fun migrateLegacyAiKey() {
        val legacy = prefs.getString(KEY_AI_KEY, null)
        if (legacy.isNullOrBlank()) return
        val stored = secrets.put(SECRET_AI_KEY, legacy)
        prefs.edit().remove(KEY_AI_KEY).commit()
        if (!stored) _aiKeyVolatile = true
    }

    /**
     * 屏收到的最后一帧下行对话。首页那格镜像要照屏的规矩画出"手机在说 · …"那一行，
     * 而那行只由**屏收到的帧**决定（屏自己没收到，屏上就是空的），所以记在 push 的口子上。
     */
    private val _screenLine = MutableStateFlow<ScreenDialogLine?>(null)
    val screenLine: StateFlow<ScreenDialogLine?> = _screenLine

    /** 工程模式/演示要用：屏在不在、能不能说话 */
    val screenDialog: Boolean get() = runtime.screenCanTalk

    /** 屏谈下来的契约版本（0 = 没连上）。语音要 ≥3，这句话得能摆到界面上 */
    val screenProtocol: Int get() = runtime.screenProtocol

    /**
     * 最近一次答句**为什么没送到屏上**。null = 最近一次是好的，或者还没念过。
     *
     * 这一格存在的理由就是"没声音"这件事：屏只报到 v2 时旧实现静默返回，界面上什么都看不见。
     * 现在这条原因直接摆到设置页，而且它说的下一步是什么（刷固件 / 去配对 / 换引擎）。
     */
    val voiceIssue: StateFlow<String?> get() = voice.issue

    /** 这台手机念答句用的 TTS 引擎（系统引擎，不是桌面那侧的 Edge） */
    val voiceEngine: StateFlow<String?> get() = voice.engine

    /**
     * 最近一句是谁念的：`net` = 网络合成，`system` = 本机引擎。
     * 用户问"现在你接的是哪个声音"，这一格就是答案
     */
    val voiceSource: StateFlow<String?> get() = voice.source

    /** 这台手机上装了哪些中文引擎。换一台可能就有更甜的女声，不替用户认定默认最好 */
    val voiceEngines: StateFlow<List<VoiceEngine>> get() = voice.engines

    /**
     * 换了引擎之后 [voiceEngine] 报的是**新引擎自己的默认值**，不是用户选的那个包名。
     * 界面要能勾中"用户选过的那一台"，所以这里单独存一份选择（null = 系统默认）
     */
    private val _voiceChoice = MutableStateFlow(prefs.getString(KEY_VOICE_ENGINE, null))
    val voiceChoice: StateFlow<String?> = _voiceChoice

    /** 当前音色档。可爱女声不是换模型，是同一句合成成什么音高语速 */
    private val _voiceTone = MutableStateFlow(VoiceTone.of(prefs.getString(KEY_VOICE_TONE, null)))
    val voiceTone: StateFlow<VoiceTone> = _voiceTone

    /**
     * 单④ TTS 音色选择：从 [com.carpet.satdemo.core.ai.VoiceCatalog] 里选一档，
     * 默认晓伊；选择落 prefs 跨进程活着，播报与缓存键都带它（换音色不串缓存）。
     */
    private val _voiceId = MutableStateFlow(
        com.carpet.satdemo.core.ai.VoiceCatalog.normalizeId(prefs.getString(KEY_VOICE_ID, null)),
    )
    val voiceId: StateFlow<String> = _voiceId
    val voiceCatalog: List<com.carpet.satdemo.core.ai.ProviderVoice>
        get() = com.carpet.satdemo.core.ai.VoiceCatalog.all

    fun setVoiceId(id: String) {
        val normalized = com.carpet.satdemo.core.ai.VoiceCatalog.normalizeId(id)
        _voiceId.value = normalized
        prefs.edit().putString(KEY_VOICE_ID, normalized).apply()
        voice.setVoiceId(normalized)
        runtime.log("答句音色 → ${com.carpet.satdemo.core.ai.VoiceCatalog.byId(normalized).display}")
    }

    /** 手机起头那一轮由哪个设备发声（owner 2026-11-11 拍的规矩）。默认圆屏，落盘 */
    private val _answerDevice = MutableStateFlow(savedAnswerDevice())
    val answerDevice: StateFlow<ScreenVoice.ScreenDevice> = _answerDevice

    private fun savedAnswerDevice(): ScreenVoice.ScreenDevice {
        val saved = prefs.getString(KEY_ANSWER_DEVICE, null)
        return ScreenVoice.ScreenDevice.entries.firstOrNull { it.name == saved } ?: ScreenVoice.ScreenDevice.screen
    }

    fun setAnswerDevice(next: ScreenVoice.ScreenDevice) {
        _answerDevice.value = next
        voice.setScreenDevice(next)
        prefs.edit().putString(KEY_ANSWER_DEVICE, next.name).apply()
        runtime.log("答句发声设备 → ${next.label}")
    }

    /** 圆屏扬声器音量。App 侧记的是"用户想要多少"，固件那边才是真值（没法回读） */
    private fun savedScreenVolume(): Int {
        val v = prefs.getInt(KEY_SCREEN_VOLUME, ScreenVoice.DEFAULT_SCREEN_VOLUME)
        return v.coerceIn(ScreenCommands.PCT_MIN, ScreenCommands.PCT_MAX)
    }

    /**
     * 1.29.51：App 侧先落的圆屏音量链路（协议 `audio_volume`，固件 handler 待屏侧跟）。
     * 返回 broadcast 的 written 台数给界面文案：0 = 没连上或固件不支持，**不说"调好了"**。
     */
    fun setScreenVolume(pct: Int): Int? {
        val written = voice.setScreenVolume(pct)
        if (written != null) {
            prefs.edit().putInt(KEY_SCREEN_VOLUME, pct.coerceIn(ScreenCommands.PCT_MIN, ScreenCommands.PCT_MAX)).apply()
            runtime.log("圆屏音量 → $pct%（写入 $written 台；固件没这条 handler 之前屏上不会有变化）")
        }
        return written
    }

    val screenVolume: StateFlow<Int> get() = voice.screenVolume

    /** 这台引擎里的中文人声。空 = 引擎没报清单；这也是"默认给的是男声"最常见的坑 */
    val voiceFaces: StateFlow<List<VoiceFace>> get() = voice.faces

    /** 用户选过的发音人（引擎自己那个 name）。null = 引擎默认 */
    private val _voiceFaceChoice = MutableStateFlow(prefs.getString(KEY_VOICE_FACE, null))
    val voiceFaceChoice: StateFlow<String?> = _voiceFaceChoice

    /** 换发音人。同一台引擎里换人，比换引擎的动静小，通常也最接近"可爱女声" */
    fun setVoiceFace(name: String?) {
        _voiceFaceChoice.value = name
        prefs.edit().putString(KEY_VOICE_FACE, name).apply()
        voice.setFace(name)
    }

    /** 换语音引擎。[engineName] 为 null = 回到系统默认那台 */
    fun setVoiceEngine(engineName: String?) {
        _voiceChoice.value = engineName
        prefs.edit().putString(KEY_VOICE_ENGINE, engineName).apply()
        voice.setEngine(engineName)
    }

    /** 换音色档，立刻用新音高语速试听一句，用户不用再去点那颗试听键 */
    fun setVoiceTone(tone: VoiceTone) {
        _voiceTone.value = tone
        prefs.edit().putString(KEY_VOICE_TONE, tone.id).apply()
        voice.setTone(tone)
    }

    /** 本机试听有没有在念 */
    val voicePreviewing: StateFlow<Boolean> get() = voice.previewing

    /** 在手机上试听一句：不经过圆屏，用来先把"引擎有没有声"和"圆屏收没收"分开 */
    fun previewVoice(text: String = "我在。信号正常，十二分钟后卫星就来。") {
        voice.speakOnPhone(text)
    }

    /**
     * 模型端点自检：**直接打一次真请求**，不经过技能路由、不经过对话记录。
     *
     * 用户填了端点、界面上每次仍是「规则兜底」，却看不到原因 —— 因为旧版只有真问一句才会去试，
     * 而问的那句可能命中了技能、模型只是没轮上。这里用一句最小的自检文去试：通了就写一行日志，
     * 不通就把 HTTP 状态 / 超时 / DNS 原样摆到首页。圆屏在不在都不影响这一步。
     */
    fun probeModel(quiet: Boolean = false) {
        if (_aiProbing.value) return
        probedOnce = true
        // B 方案第一批：直连主档接上时，自检问的就是主档 —— 不能拿已退场的扣子冒充"通了"。
        // 公开仓库没开直连时 directProvider 为 null，这一分支整段跳过，行为与 1.29.76 逐字一致。
        if (directProvider != null) {
            _aiProbing.value = true
            _aiError.value = null
            scope.launch {
                runtime.log("模型自检：用直连主档 ${directEndpoint?.model ?: "dashscope"} 发一句最小请求")
                // 注了假源（[modelProvider]/[directProviderOverride]）自检也问假的：真 token 一发不出网
                val probe: AiProvider = modelProvider ?: directProvider!!
                val answer = probe.complete(
                    facts = "（自检请求，不是真实车况）",
                    history = emptyList(),
                    question = "只回两个字：在。",
                )
                _aiProbing.value = false
                _aiError.value = probe.lastError
                runtime.log(
                    if (answer != null) "模型自检：直连主档通了，回了「${answer.take(24)}」"
                    else "模型自检：直连主档没通 —— ${probe.lastError ?: "原因未知"}",
                )
            }
            return
        }
        // 配了扣子：自检问的是扣子那一路，不是原来那条 OpenAI 兼容端点（后者此时可能压根没配）
        if (cozeConfigured) {
            _aiProbing.value = true
            _aiError.value = null
            scope.launch {
                runtime.log("模型自检：用扣子 Bot 发一句最小请求")
                // 注了假源（[modelProvider]）自检也问假的：这跳是真 token 出网的口子之一（12-15 止损）
                val probe: AiProvider = modelProvider ?: cozeProvider
                val answer = probe.complete(
                    facts = "（自检请求，不是真实车况）",
                    history = emptyList(),
                    question = "只回两个字：在。",
                )
                _aiProbing.value = false
                _aiError.value = probe.lastError
                runtime.log(
                    if (answer != null) "模型自检：扣子通了，回了「${answer.take(24)}」"
                    else "模型自检：扣子没通 —— ${probe.lastError ?: "原因未知"}",
                )
            }
            return
        }
        if (!_endpoint.value.configured) {
            // 冷启动时不把"还没配"写成红色报错：空态由卡片上那句中性提示负责，
            // 红线只留给"配了也通不了"（那才是用户需要动手的）
            if (!quiet) {
                _aiError.value = missingOf(_endpoint.value)
                say("模型自检：${missingOf(_endpoint.value)}")
            }
            return
        }
        _aiProbing.value = true
        _aiError.value = null
        scope.launch {
            runtime.log("模型自检：用 ${_endpoint.value.model} 发一句最小请求")
            // 同扣子那一档：注了假源（[modelProvider]）自检也问假的，真 token 的请求一发不出网
            val probe: AiProvider = modelProvider ?: aiProvider
            val answer = probe.complete(
                facts = "（自检请求，不是真实车况）",
                history = emptyList(),
                question = "只回两个字：在。",
            )
            _aiProbing.value = false
            // 地址写错被自检纠回来：直接落盘，否则下一次开 App 还是那条错地址。
            // 这一步只在**真通了**之后做 —— 没通就改用户填的东西，等于替他瞎猜
            val fixed = aiProvider.correctedBase
            if (answer != null && fixed != null) {
                val current = _endpoint.value
                val next = current.copy(baseUrl = fixed)
                _endpoint.value = next
                aiProvider.setEndpoint(next)
                prefs.edit().putString(KEY_AI_URL, next.baseUrl).apply()
                runtime.log("模型自检：地址已按网关口径改成 $fixed")
            }
            _aiError.value = probe.lastError
            runtime.log(
                if (answer != null) "模型自检：通了，回了「${answer.take(24)}」"
                else "模型自检：没通 —— ${probe.lastError ?: "原因未知"}",
            )
        }
    }

    /**
     * 这把 key 在网关上**能点哪些模型**（`GET /models`），连同「点一下就换」一起摆进工程模式。
     *
     * 摆出来的理由：「回复傻傻的」最大一条成因是出包时烧进去的那一档是闪速档，而端点/模型
     * 自 V1.18 起不在界面露出。换一档就得重新打包，于是 owner 那句「你换个模型试试」根本没法执行。
     * 清单向网关要，不靠我们抄别人的模型名 —— 错一个字母就是 404，和断网在界面上长一个样。
     */
    private val _aiModels = MutableStateFlow<List<String>>(emptyList())
    val aiModels: StateFlow<List<String>> = _aiModels

    fun loadAiModels() {
        // 直连主档：从 dashscope 兼容面拉 /models，和旧的那条 OpenAI 兼容端点同一套形状
        if (directProvider is OpenAiCompatProvider) {
            val p = directProvider as OpenAiCompatProvider
            scope.launch {
                val ids = p.listModels()
                _aiModels.value = ids
                runtime.log(
                    if (ids.isEmpty()) "模型清单：直连主档没给（${p.lastError ?: "没返回 /models"}）"
                    else "模型清单：直连主档 ${ids.size} 个可点",
                )
            }
            return
        }
        // 走扣子这一路时，模型档在扣子控制台里选（发布 + 换 Bot 里的模型），不在这台 App 换 /models
        if (cozeConfigured) {
            _aiModels.value = emptyList()
            runtime.log("模型清单：这一路是扣子 Bot，模型在扣子控制台调，本机不列清单")
            return
        }
        if (!_endpoint.value.configured) {
            _aiModels.value = emptyList()
            _aiError.value = missingOf(_endpoint.value)
            runtime.log("模型清单：端点没配齐（${missingOf(_endpoint.value)}），没处可问")
            return
        }
        scope.launch {
            val ids = aiProvider.listModels()
            _aiModels.value = ids
            runtime.log(
                if (ids.isEmpty()) "模型清单：网关没给（${aiProvider.lastError ?: "没返回 /models"}）"
                else "模型清单：${ids.size} 个可点，工程模式里点一下就换",
            )
        }
    }

    /**
     * 只换模型名 —— 端点和密钥一个字节不动（也不打印）。不顺手发自检：
     * 那会在单测里打真网络。换完下一句问话就用新档，要当场验就点上面那颗自检键。
     */
    fun setAiModel(model: String) {
        val m = model.trim()
        val current = _endpoint.value
        if (m.isEmpty() || m == current.model) return
        val next = current.copy(model = m)
        _endpoint.value = next
        aiProvider.setEndpoint(next)
        prefs.edit().putString(KEY_AI_MODEL, next.model).apply()
        runtime.log("模型名 → ${next.model}（端点与密钥没动；直接问一句就按这档答）")
    }

    /**
     * 数字钥匙（风控在线）只读自检状态，不进圆屏下行协议。
     * 区间里程不是总表、油量缺少油箱容量标定，所以不把云端数字换算进车况卡。
     */
    data class DigitalKeyState(
        val probing: Boolean = false,
        val lastOkMs: Long? = null,
        val accOn: Boolean? = null,
        val speedKmh: Int? = null,
        val chargePercent: Int? = null,
        val oilVolumeMl: Int? = null,
        val extVoltageDv: Int? = null,
        val parkLng: Double? = null,
        val parkLat: Double? = null,
        val parkAddress: String? = null,
        val issue: String? = null,
    )

    private val _dk = MutableStateFlow(DigitalKeyState())
    val digitalKey: StateFlow<DigitalKeyState> = _dk

    private fun dkIssueCn(failure: XinyeApiFailure): String = when (failure.kind) {
        XinyeFailureKind.Network -> "出网失败：${failure.message}"
        XinyeFailureKind.Http -> "合作方 HTTP ${failure.httpStatus ?: "异常"}"
        XinyeFailureKind.Auth -> "鉴权失败：${failure.message}"
        XinyeFailureKind.Rejected, XinyeFailureKind.Receipt ->
            "对方返回码 ${failure.partnerCode ?: "未知"}：${failure.message}"
        XinyeFailureKind.Protocol -> "回包形状不符：${failure.message}"
        XinyeFailureKind.RateLimited -> "合作方限流：${failure.message}"
        XinyeFailureKind.Cancelled -> "已取消：${failure.message}"
    }

    private fun probeDigitalKey(
        credentials: XinyeCredentials,
        client: XinyeDigitalKeyClient,
    ): String {
        _dk.value = DigitalKeyState(probing = true)
        val auth = client.authenticate()
        if (auth is XinyeReadResult.Failure) {
            val issue = "鉴权：" + dkIssueCn(auth.failure)
            _dk.value = _dk.value.copy(probing = false, issue = issue)
            return "数字钥匙自检没通：$issue"
        }
        val imei = credentials.imei?.takeIf { it.isNotBlank() }
        if (imei == null) {
            val issue = "配置未含 imei，车况/定位未查询"
            _dk.value = _dk.value.copy(probing = false, issue = issue)
            return "数字钥匙鉴权通过；$issue"
        }
        val status = client.deviceStatus(imei)
        val location = client.deviceLocation(imei)
        var issue: String? = null
        if (status is XinyeReadResult.Ok) {
            _dk.value = _dk.value.copy(
                accOn = status.value.accOn,
                speedKmh = status.value.speedKmh,
                chargePercent = status.value.chargePercent,
                oilVolumeMl = status.value.oilVolumeMl,
                extVoltageDv = status.value.extVoltageDv,
            )
        } else if (status is XinyeReadResult.Failure) {
            issue = "状态：" + dkIssueCn(status.failure)
        }
        if (location is XinyeReadResult.Ok) {
            _dk.value = _dk.value.copy(
                parkLng = location.value.lngWgs84,
                parkLat = location.value.latWgs84,
                parkAddress = location.value.address,
            )
        } else if (location is XinyeReadResult.Failure && issue == null) {
            issue = "定位：" + dkIssueCn(location.failure)
        }
        val current = _dk.value
        _dk.value = current.copy(
            probing = false,
            lastOkMs = if (issue == null) System.currentTimeMillis() else current.lastOkMs,
            issue = issue,
        )
        val line = if (issue == null) {
            "数字钥匙自检通过：ACC=" + (current.accOn?.let { if (it) "点火" else "熄火" } ?: "无") +
                "，电量=" + (current.chargePercent?.let { "$it%" } ?: "无") +
                "，位置=" + (current.parkAddress?.take(30) ?: "无地址")
        } else {
            "数字钥匙自检未完成：$issue"
        }
        runtime.log(line)
        return line
    }

    fun probeDigitalKey() {
        if (_dk.value.probing) return
        val credentials = currentDigitalKeyCredentials()
        if (credentials == null) {
            say("数字钥匙未配置：在车辆页「数字钥匙」卡点「导入配置」，配置找合作方对接人要")
            return
        }
        val client = loadDigitalKeyClient()
        if (client == null) {
            say("数字钥匙配置无法读取，请重新导入")
            return
        }
        scope.launch(Dispatchers.IO) {
            val line = probeDigitalKey(credentials, client)
            withContext(Dispatchers.Main) { say(line) }
        }
    }

    /**
     * 端点缺哪一项，**就说缺哪一项**。
     *
     * 旧的那句"地址 / 密钥 / 模型名少填了一项"在三项全空和三缺一时长得一模一样 ——
     * 而这正是现场最常见的一态（新装、或换了包名 SharedPreferences 没跟上）。
     * 车主照着这句话去改，改哪一项都是猜。
     */
    private fun missingOf(e: AiEndpoint): String {
        val miss = buildList {
            if (e.baseUrl.isBlank()) add("地址")
            if (e.apiKey.isBlank()) add("密钥")
            if (e.model.isBlank()) add("模型名")
        }
        return "这个版本没带 AI 连接信息（缺" + miss.joinToString("、") + "），先按手机上的规则回答"
    }

    private var aiLoop: Job? = null

    /**
     * 手机上问一句。[turnId] 由调用方给：圆屏起的那一轮必须沿用它那个 id，
     * 否则手机把问和答记成两轮，屏上那条追问也钉不回原来的对话。
     *
     * [scene] 是**从哪一页发的问**：车辆页发的问和它的答都只出现在车辆页那串里
     * （首页那条总时间线照常全显）。谁问的记给谁，不是"最近在看哪个 Tab"——
     * 回答回来时用户可能已经切走了，那一条也不该跑到别的页里去。
     */
    fun askAi(question: String, via: DialogOrigin = DialogOrigin.phone, turnId: String? = null, scene: TurnScene? = null) {
        // 紧急词硬切（任务书 §3/§6）：手机起头的问句带紧急说法 → 立刻切「安全」。
        // 问句本身照常在安全场景里被回答 —— 硬切改变的是语境，不是吞掉这句话。
        // 只认手机起头：屏上来的句子归屏自己的页，不替圆屏做场景决定。
        if (via == DialogOrigin.phone && EmergencyWords.matched(question) != null) hardSwitchToSafety()
        val effective = scene ?: chatTurnScene()
        val hint = chatHint(scene)
        scope.launch {
            dialog.ask(question, via, turnId, effective, hint)
            // 每一次问完把失败原因带上来。成功时 provider 会清掉它，界面上的那句提示也就一起消失
            _aiError.value = ai.lastModelError
        }
    }

    // ─────────────────────────────────────────────────────────────────────────────
    // 手机侧语音输入（ASR 默认 Qwen3-ASR，备选硅基流动）。圆屏的麦克风链路在板子上还没修通（README §2：
    // muse_audio_read() 开机 5.7s 后就失败），所以"说话"这一半先落在手机上：
    // 按住麦克风 → 录 16k WAV → SenseVoiceSmall 转写 → 文本直接进对话，和打字同一入口。
    // 转写结果走 askAi 本身，不另开通道 —— 屏上镜像、技能路由全部白得。
    // ─────────────────────────────────────────────────────────────────────────────

    private val mic = MicRecorder()

    private val _listening = MutableStateFlow(false)
    /** 麦克风正在录音，输入框那枚按钮拿它画"按住说话中"的状态 */
    val listening: StateFlow<Boolean> = _listening

    private val _transcribing = MutableStateFlow(false)
    /** 转写进行中（松手后到出文本之间），UI 用它挡住重复按 */
    val transcribing: StateFlow<Boolean> = _transcribing

    /**
     * 转写供应商路由（12-07 owner 拍板：默认换阿里云百炼 Qwen3-ASR-Flash，
     * 硅基流动账户 402 余额不足）。`local.properties` 里 `asr.provider=siliconflow`
     * 切回旧的做对比，缺省（含烧成空串）一律走 Qwen3。切换是出包时的口径——
     * key 和供应商都烧 BuildConfig，没有运行时通道。
     */
    private val asr: AsrClient =
        if (BuildConfig.ASR_PROVIDER == "siliconflow") SiliconFlowAsr else QwenAsr

    /** ASR 有没有配好 key：没配的时候按钮还是"未接"那套 */
    val voiceInputConfigured: Boolean get() = asr.configured

    /** UI 层的权限询问：有没有录音权限（没有就由按钮去弹系统对话框） */
    fun micPermissionGranted(ctx: Context): Boolean = mic.hasPermission(ctx)

    /**
     * 按下麦克风。返回 false = 没权限或录音起不来，调用方直接给人话提示。
     */
    fun startVoiceInput(): Boolean {
        if (_transcribing.value) return false
        if (!voiceInputConfigured) {
            say("这台包没配语音识别，语音输入用不了")
            return false
        }
        val ok = mic.start()
        if (!ok) say("麦克风没起来：检查有没有给录音权限")
        _listening.value = ok
        return ok
    }

    /**
     * 松开麦克风：取 WAV → 后台转写 → 文本当一句用户提问走 [askAi]。
     * 录得太短（<0.4s）当成误触，不出题、不报错。
     */
    fun stopVoiceInput(scene: TurnScene? = null) {
        if (!_listening.value) return
        _listening.value = false
        val wav = mic.stop() ?: return
        // 16k/16bit/单声道 = 32KB/s。0.4s 以下基本是碰了一下
        if (wav.size < 32 * 1024 * 2 / 5) {
            // 12-08 问题 B1：原来"不出题、不报错"，车主那边就是"说了话没反应"——
            // 分不清是识别坏了还是自己说太快。给一句人话，至少让人知道下一步该按住说完
            say("这句太短了：按住麦克风，说完再松手")
            return
        }
        _transcribing.value = true
        scope.launch(Dispatchers.IO) {
            val r = asr.transcribe(wav)
            _transcribing.value = false
            when (r) {
                is AsrResult.Text -> {
                    // 12-06 问题 ⑤：手机麦同一条残缺闸（判据在 [asrIsFragment]）
                    val audioMs = wav.size / 32L // 16k/16bit/mono WAV ≈ 32 B/ms（头部 44B 忽略不计）
                    if (asrIsFragment(r.text, audioMs)) {
                        runtime.log("语音输入转写像半句：「${r.text}」（${audioMs} ms）—— 当没听清，不生成回答")
                        withContext(Dispatchers.Main) { say("没听清，这句没说完整 —— 再说一遍？") }
                        return@launch
                    }
                    runtime.log("语音输入：「${r.text}」")
                    withContext(Dispatchers.Main) { askAi(r.text, scene = scene) }
                }
                is AsrResult.Rejected ->
                    runtime.log("转写服务拒绝（HTTP ${r.status}）：${r.bodyHead}")
                else -> {}
            }
            // 失败才开口：Text 那一格 asrFailLine 是空串，旧代码每句成功转写都白 snack 一回
            if (r !is AsrResult.Text) {
                withContext(Dispatchers.Main) { say(asrFailLine(r)) }
            }
        }
    }

    /** 取消这次录音（用户拖出去松手），不出题 */
    fun cancelVoiceInput() {
        if (!_listening.value) return
        _listening.value = false
        mic.cancel()
    }

    /**
     * 工程模式的对话自检：**投一帧"圆屏说的话"进来，走的是真链路同一段代码**
     * （[DialogBridge.onScreenFrame]），不是另写一遍好让页面上有东西可点。
     *
     * 明天圆屏到货前这三颗键就能验完整条：入账 → 过闸 → 触发技能 → 镜像回屏。
     * 到货后表现不对，先按它一次，能立刻分清是链路的问题还是这段逻辑的问题。
     */
    fun simulateScreenQuestion(text: String, source: DialogSource = DialogSource.asr) {
        runtime.log("自检：模拟圆屏说「$text」（${source.name}）")
        dialog.onScreenFrame(
            ScreenMessage(
                t = MsgType.dialog,
                seq = 0,
                ts = System.currentTimeMillis(),
                dialog = DialogPayload(
                    turnId = "t-sim-" + System.nanoTime().toString(36),
                    dir = DialogDir.up,
                    text = text,
                    source = source,
                    origin = DialogOrigin.screen,
                ),
            ),
        )
    }

    private var greeted = false

    /**
     * 首屏那一句开场白。走记录而不是硬塞进 UI，是为了让它也镜像得到圆屏。
     *
     * **只在真接了模型之后才说**。没接的时候它是一句自我介绍，把首屏撑到三行，
     * 内容还是"我会答这五个词"—— 那五个词就在输入框上面一排，不需要再念一遍。
     * 空态由界面上那句"还没有对话"负责。
     */
    private fun greet() {
        if (greeted || !_endpoint.value.configured) return
        greeted = true
        dialog.log.append(
            Turn(
                from = TurnFrom.Ai,
                text = "我在。可以问：通信怎么样、卫星什么时候来、额度还剩几条、圆屏怎么连、车在哪。",
                source = ReplySource.LocalRule,
                turnId = "t-greet",
            ),
        )
    }

    /** 端点配置。**只填不全就当作没配**：宁可显示"未接真源"，也不要现场等一次 12 秒超时 */
    fun setAiEndpoint(url: String, key: String, model: String) {
        val next = AiEndpoint(url.trim(), key.trim(), model.trim(), disableThinking = true)
        _endpoint.value = next
        aiProvider.setEndpoint(next)
        prefs.edit().putString(KEY_AI_URL, next.baseUrl).putString(KEY_AI_MODEL, next.model).apply()
        // 清旧账：这台机器哪天升上来时 demo.xml 里可能还躺着明文那把，一起抹掉
        if (prefs.contains(KEY_AI_KEY)) prefs.edit().remove(KEY_AI_KEY).commit()
        // 清空框就是把存的那把一起清掉：只改内存不删 vault 的话，重启后旧密钥会自己回来
        _aiKeyVolatile = if (next.apiKey.isBlank()) {
            secrets.clear(SECRET_AI_KEY)
            false
        } else {
            !secrets.put(SECRET_AI_KEY, next.apiKey)
        }
        runtime.log(
            if (next.configured) "模型端点已配：${next.model}" +
                // 只说存没存住，不说存的是什么
                if (_aiKeyVolatile) "（密钥这台机器存不住：Keystore 不可用，仅本次运行有效）" else ""
            else "模型端点未配齐，回到本机规则"
        )
        // 上一版换完端点旧报错还挂在首页上：用户以为新端点也没通，其实还没试过
        _aiError.value = null
        greet()
        // 填完就立刻试一次，不必等用户先问一句才知道通没通
        if (next.configured) probeModel()
    }

    fun setAiGranted(tier: PermissionTier) {
        val before = _aiGranted.value
        ai.setGranted(tier)
        _aiGranted.value = ai.granted
        prefs.edit().putString(KEY_AI_TIER, tier.name).apply()
        if (!PermissionTier.allows(before, PermissionTier.Irreversible) &&
            PermissionTier.allows(tier, PermissionTier.Irreversible) &&
            digitalKeyJob?.isActive == true
        ) {
            // 关闭再放开不可逆权限 = 用户核对过车辆明确允许重试；但上一发还在等回包时别叠加新请求
            say("上一条门锁指令还在等回包；等本次流程结束再操作")
        }
    }

    /**
     * 技能清单 + 当前这一档准不准。**逐条摆出来**：只写一句"权限已放开"的话，
     * 用户不知道放开的是什么，出问题时也读不出是哪一条越了档。
     */
    data class AiSkillRow(val title: String, val needs: PermissionTier, val allowed: Boolean)

    fun aiSkills(): List<AiSkillRow> = ai.skills.all.map { AiSkillRow(it.title, it.needs, ai.can(it.id)) }

    /** 注册表 id → 人话名字。界面上只许出现后者：`dock.pair` 是我们的键名，不是车主的词 */
    fun skillTitle(id: String): String = ai.skills.all.firstOrNull { it.id == id }?.title ?: id

    /**
     * 事实表：本体在 `core/ai/Facts`，和桌面彩排台共用同一份实现。
     * 车况那一组由这里盖上去 —— 读数住在 [maint]，不在 runtime 的快照里（同 screenTalk 住在桥里）。
     */
    fun aiContext(): SkillContext {
        val u = usage()
        return runtime.skillContext(_scene.value.label, _endpoint.value.configured).copy(
            vehicle = maint.board(u.waiting, u.capacity.takeIf { it > 0 }, maint.quotaReal).all(),
            vitals = vitalStore.current(),
        )
    }

    /** 主动扫描。10 秒一轮，够快也不至于把对话刷屏 */
    private fun startAiLoop() {
        if (aiLoop != null) return
        aiLoop = scope.launch {
            while (true) {
                delay(AI_SCAN_MS)
                dialog.scanProactive(sceneForHeartbeat())
            }
        }
    }

    /** 主动提醒跟当前手机场景走：亲子页开着就不播卫星链路那几条（§2） */
    private fun sceneForHeartbeat(): TurnScene = when (_scene.value) {
        Scene.Kids -> TurnScene.family
        else -> TurnScene.vehicle
    }

    /** 额度与队列水位。**现场读模组**，不是写死的数（§9 #12/#16 那两个口径未定，所以只能读） */
    fun usage(): DemoEngine.Usage = runtime.engine.usage()

    /** 星历重算在跑。那张卡上的「重试」按下去得立刻有个形状变化回应，不然用户只会在三秒内再按两次 */
    private val _ephRetrying = MutableStateFlow(false)
    val ephRetrying: StateFlow<Boolean> = _ephRetrying

    /**
     * 「重试」按钮的实现：**只重算星历这一件事**，不重连模组、不清队列。
     * 结果必须回话，包括"还是不行"那一支 —— 静默的按钮比没有按钮更让人怀疑 App 坏了。
     */
    fun retryEphemeris() {
        if (_ephRetrying.value) return
        _ephRetrying.value = true
        runtime.retryEphemeris { status ->
            // 回调跑在 runtime 的 Default 线程上；say() 会写 1Hz 那条日志列表，
            // 那边同一时刻也在写，所以这句要挪回主线程，别让两条写撞出一行丢字
            scope.launch {
                _ephRetrying.value = false
                say(
                    when {
                        status == null -> "这一屏还没拿到卫星位置数据，重试没有东西可算"
                        status.state == EphState.SUCCESS -> "卫星位置重算完了，几点能发排出来了"
                        else -> "还是算不出来：" + (status.failMessage ?: "终端没回应")
                    },
                )
            }
        }
    }

    /**
     * 圆屏配对入口：**只负责"放开接入 + 把 screen_id 加进白名单 + 把接入点地址念出来"这三件事**，
     * 剩下的都在圆屏那侧（它自己是 WebSocket 客户端）。
     *
     * 这里刻意**不**做"设备自己冒出来"：那要 mDNS/BLE 广播，而 `firmware/screen/` 到今天还是空的，
     * 扫描结果的形状必须由真实固件定 —— 现在编一个发现协议，到货当天百分之百对不上。
     * 明天固件一起来，第一件事是往设备总线上 upsert 一行，这个入口换成"扫到的设备列表"，别的都不动。
     */
    fun pairScreen(screenId: String): Boolean {
        val id = screenId.trim()
        if (id.isEmpty()) return false
        val ok = runtime.allowScreen(id)
        say(if (ok) "已把 $id 放进白名单" else "白名单里已经有 $id")
        if (ok && !_flags.value.acceptScreens) setFlag(_flags.value.copy(acceptScreens = true))
        return ok
    }

    fun allowScreen(screenId: String): Boolean = runtime.allowScreen(screenId)

    fun revokeScreen(screenId: String) = runtime.revokeScreen(screenId)

    fun allowedScreens(): Set<String> = runtime.allowedScreens()

    /** 想要常驻、但那一刻权限还没批 → 只跑了进程内那一圈。这两个记的是"欠着的那半" */
    private var guardWanted = false
    private var guardNoted = false

    /**
     * 进程真被钉住了吗。**页面上凡是"守护"两个字都得读这一句**，不能读 `status.running`：
     * 后者只代表 1Hz 在转，而锁屏之后系统照样能把它冻住 —— 那正是这次闪退之后剩下的唯一风险。
     */
    val guardPinned: Boolean get() = guardWanted && DemoGuardService.canHold(host)

    /**
     * 守护服务的总闸。**开的时候同时把进程钉住**（[DemoGuardService]）：
     * 连接层只挂在 Application 上时，锁屏久了系统照样冻住进程，1Hz 那一圈会停。
     *
     * ⚠️ **钉进程这一步必须先有权限**。两台手机首启必闪退就是这么来的：`MainActivity.onCreate`
     * 里 `requestPermissions` 只是把系统对话框弹出去（异步），紧接着的 `startMonitors()` 就把
     * 前台服务拉起来，而 Android 10 起 `startForeground(..., TYPE_LOCATION)` 要求**调用那一刻**
     * 定位权限已经批下来 —— 系统抛 SecurityException，进程当场没了。V1.6 那个包没这问题，
     * 因为守护那时只在「我的」里手动开；V1.7 把它挪到启动路径上，顺手把崩溃也挪了过来。
     *
     * 所以这里分成两层，各自的条件不一样：
     * **进程内 1Hz 不要任何权限**，无条件起；**前台服务只在系统认账时起**（[DemoGuardService.canHold]），
     * 起不来就记下 [guardWanted] 等 [retryGuard] 补 —— 权限是异步批下来的，这条路必须能重试。
     */
    fun setGuard(on: Boolean) {
        guardWanted = on
        if (on) {
            runtime.start()
            retryGuard()
        } else {
            // 断联提醒的判定就挂在 1Hz 那一圈上：圈停了、开关还画着勾，
            // 等于让用户带着一个已经瞎掉的保险丝回家
            if (runtime.leaveBehindArmed) say("守护已停，断联提醒一起关掉了 —— 它靠守护那一圈判定")
            runtime.disarmLeaveBehind()
            // 圈停了告警面一起收，理由同撤防
            _leaveBehindAlarm.value = null
            LeaveBehindNotifier.clear(host)
            DemoGuardService.stop(host)
            runtime.stop()
        }
    }

    private fun retryGuard() {
        if (!guardWanted) return
        if (!DemoGuardService.canHold(host)) {
            if (!guardNoted) {
                guardNoted = true
                runtime.log("守护先只在 App 里跑：定位权限还没批，这时候起前台服务会被系统当场拒（上次闪退就是这一下）")
            }
            return
        }
        guardNoted = false
        DemoGuardService.start(host)
    }

    fun setSentinel(on: Boolean) = runtime.armSentinel(on)

    fun setFence(on: Boolean, name: String?) = runtime.setFence(on, name)

    /**
     * 「我的 → 守护开关」那一行读这个：布防状态 + 最近一句判定的话。
     * 界面不许自己攒一份状态，否则切 Tab 之后开关和日志就各说各的。
     */
    private val _leaveBehind = MutableStateFlow("")
    val leaveBehindLine: StateFlow<String> = _leaveBehind

    /**
     * 断联告警的 App 内出口（#14，12-12）：通知栏之外**界面自己也要响**。
     *
     * 为什么不只是通知：owner 实测「从没见过提醒」。查下来通知权限一被拒
     * （Android 13 运行时权限，[MainActivity] 批权限时部分拒绝是静默的），系统直接丢
     * [LeaveBehindNotifier] 那条 —— 界面上没有任何补偿面，用户连"该有提醒"这个认知都建立不起来。
     * 这条 StateFlow 一变，四个 Tab 顶部的告警条就现出来；设备重连（Back+wasAlarmed）自动撤。
     */
    data class LeaveBehindAlarm(val device: String, val awayM: Long, val heldMs: Long, val tsMs: Long)

    private val _leaveBehindAlarm = MutableStateFlow<LeaveBehindAlarm?>(null)
    val leaveBehindAlarm: StateFlow<LeaveBehindAlarm?> = _leaveBehindAlarm

    /**
     * 测试专用：直接摆一条告警（绕过守护链路 60 秒判定）。UI 测试要称的是
     * 「告警条长什么样、两行拆没拆」，不是判定本身 —— 那是 core LeaveBehindWatchTest 的事。
     */
    fun simulateLeaveBehindAlarmForTest(device: String, awayM: Long, heldMs: Long) {
        _leaveBehindAlarm.value = LeaveBehindAlarm(device, awayM, heldMs, System.currentTimeMillis())
    }

    /**
     * 工程页自检（12-24 现场反馈「目前还是没有弹窗/推送」，台账 reczz28dbAZs86Vj）：
     * 现场真触发要同时满足「布防时手机有定位 + 车内设备在线 + 断链满 60 秒 + 人走出 80 米圈」，
     * 缺一道闸就一声不响。这颗键**走真判定同一条 Note.Fire 回调**（通知栏 + App 内红条），
     * 用来当场分清是「告警出口坏了」还是「前面四道闸没过」。只挂在工程页，产品路径零变化。
     */
    fun selfTestLeaveBehindAlarm() {
        val t = runtime.leaveBehind.tracked.firstOrNull()
            ?: LeaveBehindWatch.Tracked("desk-01", "自检圆屏")
        runtime.onLeaveBehind(LeaveBehindWatch.Note.Fire(t, awayM = 120L, heldMs = 60_000L))
    }

    /** 撤掉自检告警（通知栏 + 红条一起收） */
    fun clearLeaveBehindAlarm() {
        _leaveBehindAlarm.value = null
        LeaveBehindNotifier.clear(host)
    }

    /** 通知权限有没有批。真值来自 [DemoGuardService] 同款 ContextCompat 判定；没批时开关旁要写明后果 */
    val notificationsGranted: Boolean
        get() = androidx.core.content.ContextCompat.checkSelfPermission(
            host, android.Manifest.permission.POST_NOTIFICATIONS,
        ) == android.content.pm.PackageManager.PERMISSION_GRANTED || android.os.Build.VERSION.SDK_INT < 33

    /**
     * 断联提醒开关。
     *
     * **开之前先把守护拉起来**：判定挂在 1Hz 那一圈上，守护没开着就没有那一圈。
     * 允许用户开一个永远不会响的开关，比不开更危险 —— 他会以为有人在看着。
     * 开不起来时 [say] 出原因，开关那一格由 [leaveBehindArmed] 决定，画出来就是真的。
     */
    fun setLeaveBehind(on: Boolean) {
        if (!on) {
            runtime.disarmLeaveBehind()
            _leaveBehind.value = ""
            // 撤防连告警面一起收：开关关了红条还钉在页顶，用户会以为还在报
            _leaveBehindAlarm.value = null
            LeaveBehindNotifier.clear(host)
            say("断联提醒已关")
            return
        }
        if (!runtime.status.value.running) setGuard(true)
        val why = runtime.armLeaveBehind()
        if (why != null) {
            say(why)
            return
        }
        refreshLeaveBehind()
        say(
            if (guardPinned) "断联提醒已开，盯住车上那台设备"
            else "断联提醒已开，但守护没能常驻：定位权限批下来之前，锁屏后可能停判",
        )
    }

    fun leaveBehindArmed(): Boolean = runtime.leaveBehindArmed

    private fun refreshLeaveBehind() {
        _leaveBehind.value = runtime.leaveBehind.statusLine(System.currentTimeMillis())
    }

    fun runUpgrade() {
        runtime.firmwareUpgrade(onProgress = { pct -> runtime.log("模组升级中 $pct%") })
    }

    private fun buildEngine(): DemoEngine {
        val source: EphemerisSource = if (vendorEph) {
            StarManagerEphemeris(host)
        } else {
            SimulatedEphemerisSource().also { simEph = it }
        }
        ephSource = source
        return DemoEngine(
            modem = modem,
            ownerId = DemoRuntime.DEFAULT_OWNER_ID,
            tpi = TpiTracker(modem),
            ephemeris = EphemerisTracker(source, log = { msg -> runtimeRef?.log(msg) }),
            // 导航指引走构造注入（同 tpi/ephemeris）：没起导航时 guide 里没有 current，state 帧里 nav 键整个不上线
            nav = navGuide ?: NavGuide().also { navGuide = it },
        )
    }

    /**
     * 圆屏上的按键动作。在 App 启动服务之后才会被填上。
     *
     * **这里不再自己 dispatch**：那一张表在 [DemoRuntime.handleScreenCommand]，真机和彩排台共用。
     * 本机只管两件屏管不到的事 —— 清掉/写上首页那行撤销文案。
     */
    internal fun wireCommands() {
        runtime.onDialog = { msg -> dialog.onScreenFrame(msg) }
        // OTA 版本门：hello.fw 是唯一真相（「ws 连上了」不算数，要 fw ≥ manifest latest）
        runtime.onScreenHello = { hello -> screenOta.onScreenHello(hello.fw) }
        // OTA 侧的联调定位日志（1.29.70：device_proof ProofUnverified 等），只进控制台
        screenOta.onLog = { runtime.log(it) }
        // OTA 状态机的时钟（3s/180s/300s 超时 + 配对 120s 窗口）：1s 一圈，
        // store 在空闲时自己直接回，不会空转状态
        if (!otaTickerStarted) {
            otaTickerStarted = true
            scope.launch {
                while (true) {
                    kotlinx.coroutines.delay(1000)
                    screenOta.tick()
                }
            }
        }
        // 屏（重）连上来补发两样东西（12-06 问题 ②③）：
        // ① 这一轮的路线几何 —— 起导航只广播一次，重连的屏手里没有那条线；
        // ② 最近推成过的照片 —— 屏断电相册就空了，以前只能用户手点「重推」，
        //    现在重连这一刻自动补一遍（PhotoPush 自己会按 v3 闸过滤，连不上就报 notWritten）
        runtime.onScreenReady = { _, _ ->
            repushNavShape()
            if (recentPhotoCount > 0) repushRecentPhotos()
            // 屏离线时选的那张照片当时推不出去（notConnected）：重连这一刻补推一次，
            // 不然用户得自己想起来「先选照片 → 等屏连上 → 再选一遍」这套顺序。
            // **只在它没推成过时补**（12-08 问题 B5）：推成过的已经在 recent 里，
            // repushRecentPhotos 那一遍就带上了，再补一遍就是同一张照片两个 album_id ——
            // 屏上多出一张一模一样的"第二张"
            pendingAlbumPick?.takeIf { !pendingPickPushed }?.let { uri ->
                runtime.log("屏连上了：补推离线时选定的那张照片")
                pushPhoto(uri)
            }
        }
        // 屏上行的那段录音收齐了：封 WAV → 转写 → 合成一帧 dialog{dir:up} 回灌对话那条线。
        // turn_id 用屏起的那个（m- 前缀），重编号会坏掉问答配对；转写失败只出一句人话，不留半句
        runtime.onMicSegment = { seg ->
            scope.launch(Dispatchers.IO) {
                // 和手机按键那条同一条闸（屏侧交接 §0.9）：key 没配就直接说，别让它冒充"没听清"
                if (!asr.configured) {
                    val line = asrNoKeyLine()
                    withContext(Dispatchers.Main) {
                        say(line)
                        // 只进手机日志的话，站在屏前的人看到的是"我说了话，屏没反应"。
                        // 沿用它那一轮的 turn_id：这是对屏那一次问话的答复，屏那边靠 id 把它钉回原来那一轮
                        dialog.notice(line, seg.turnId)
                    }
                    return@launch
                }
                val t0 = System.currentTimeMillis()
                val r = asr.transcribe(MicUplink.pcmToWav(seg.pcm))
                // 掐表给 #1「到手机的时间好长」：这一段（攒齐+转写）是唯一能量化的屏→字延迟，
                // 屏侧判尾 ~0.9 秒和爆发上传 ~0.7 秒另有屏日志，三段加起来才说得出慢在哪
                runtime.log(
                    "上行一轮：${seg.frames} 帧 / ${seg.pcm.size} B / " +
                        "${"%.1f".format(seg.seconds)} 秒语音 → 转写耗时 ${System.currentTimeMillis() - t0} ms",
                )
                when (r) {
                    is AsrResult.Text -> {
                        // §5.1 打点第 ① 段：这句的字已经出来了，后面两段（模型、合成）拿同一个 turn_id 接
                        turnTrace.asrDone(seg.turnId)
                        // 12-06 问题 ⑤：中英混说被截断时 SenseVoice 会吐「How would you」这种半句，
                        // 拿半句生成一个错误回答比「没听清」更误事 —— 残缺的转写走没听清，不进模型
                        val audioMs = seg.pcm.size / 32L // 16k/16bit/mono = 32 B/ms
                        if (asrIsFragment(r.text, audioMs)) {
                            runtime.log("屏上转写像半句：「${r.text}」（${audioMs} ms 语音）—— 当没听清，不生成回答")
                            val line = "没听清，这句没说完整 —— 再说一遍？"
                            withContext(Dispatchers.Main) {
                                say(line)
                                dialog.notice(line, seg.turnId)
                            }
                            return@launch
                        }
                        withContext(Dispatchers.Main) { say("屏上说了：「${r.text}」") }
                        dialog.onScreenFrame(
                            ScreenMessage(
                                t = MsgType.dialog,
                                seq = 0,
                                ts = System.currentTimeMillis(),
                                dialog = DialogPayload(
                                    turnId = seg.turnId,
                                    dir = DialogDir.up,
                                    text = r.text,
                                    source = DialogSource.asr,
                                    origin = DialogOrigin.screen,
                                ),
                            ),
                        )
                    }
                    // 拆成四种可分辨的话（屏侧交接 §0.7 第 2 条）；Rejected 另打日志但不带 key
                    is AsrResult.Rejected ->
                        runtime.log("转写服务拒绝（HTTP ${r.status}）：${r.bodyHead}")
                    else -> {}
                }
                if (r !is AsrResult.Text) {
                    // 空转写 + 段子本身过短 = 误触/屏端空段，不进对话：一句话都没说就不挂
                    // 「没听清」，否则它和手机那一路的 AI 答各成一套（12-06 owner 实录里
                    // 「没听清 + AI 回答」同屏出现，这条噪声线占一半）。闸口和手机侧同一条 0.4 秒
                    val silent = r is AsrResult.Empty &&
                        seg.pcm.size < MicUplink.SAMPLE_RATE * 2 * 2 / 5
                    if (silent) {
                        runtime.log("屏上那段 ${seg.frames} 帧没转出字、语音不足 0.4 秒：当误触，不打扰")
                    } else {
                        val line = asrFailLine(r)
                        withContext(Dispatchers.Main) {
                            say(line)
                            dialog.notice(line, seg.turnId)
                        }
                    }
                }
            }
        }
        // 拼段失败（缺号/越界/采样率）也要屏上可见，不能只留日志（§0.7 第 4 条）。
        // 这条回调在链路读线程上，而 dialog 只许主 scope 动 —— say/notice 都跳回主线程再做
        runtime.onMicReject = { reason ->
            val line = "屏上那段语音没拼齐：$reason"
            scope.launch {
                say(line)
                dialog.notice(line)
            }
        }
        // 护闸（11-18 交接单第 2 条）：屏开新一轮录音，手机立刻闭嘴 ——
        // 不然上一句答话会从手机喇叭录进这一句问话里。这一步**不能排队**：
        // 串行 worker 那时正卡在上一句的 await 上，排队的停止要等放完才执行，等于没停。
        // stopForNewScreenTurn 自己加锁、只碰播放器，从这条读线程直接调是安全的
        runtime.onMicTurnStart = { turnId -> voice.stopForNewScreenTurn(turnId) }
        runtime.onCancelResult = { r -> _cancelLine.value = SosCopy.cancelLine(r.send, r.alreadyHanded) }
        runtime.onCommand = { msg ->
            // 屏上按出来的呼救和手机上按的是同一件事，那首页就不许留着上一条"撤销中"
            if (msg.command?.cmd == CommandType.sos_press) _cancelLine.value = null
        }
    }

    fun release() {
        digitalKeyJob?.cancel()
        navJob?.cancel()
        location?.stop()
        monitor?.stop()
        ephSource?.release()
        voice.release()
        runtime.shutdown()
        scope.cancel()
    }

    /**
     * 转写失败的那句人话（屏侧交接 §0.7 第 2 条：四种因各一句，
     * 只有"没听清"才让用户重说；"没配 key"那句和手机按键那条一致）。
     */
    /**
     * "没配 key"那句按当前供应商说清要加哪个字段（12-07 起 Qwen3 是默认，
     * 话术再指硅基流动就把现场往错的方向引）。
     */
    private fun asrNoKeyLine(): String =
        if (asr === QwenAsr) "语音输入没配 key：local.properties 里加 dashscope.apiKey 再打包"
        else "语音输入没配 key：local.properties 里加 siliconflow.asrKey 再打包"

    private fun asrFailLine(r: AsrResult): String = when (r) {
        is AsrResult.NoKey -> asrNoKeyLine()
        is AsrResult.Network -> "转写连不上网：检查手机蜂窝或 Wi-Fi"
        is AsrResult.Rejected ->
            // 402 = 转写账户余额不足（12-07 硅基流动实测：code 30001 "account balance is insufficient"）。
            // 这句要和"服务拒绝"分开：现场看到 402 该去做的是充值/开通额度，不是重试也不是查网络。
            // 文案按当前供应商分流——默认是 Qwen3（百炼），别再把现场往硅基流动引。
            if (r.status == 402) {
                if (asr === QwenAsr) "转写服务余额不足（HTTP 402）：给阿里云百炼账户充值或确认额度后自动恢复"
                else "转写服务余额不足（HTTP 402）：给硅基流动账户充值后自动恢复"
            } else "转写服务拒绝（HTTP ${r.status}）"
        is AsrResult.Empty -> "没听清：这句话是空的"
        is AsrResult.Text -> ""
    }

    companion object {
        /** P0 思考中表情最短驻留（台账 reczz28kGMyWhlSp）：给屏端至少 0.9s 画出 THINKING 脸 */
        private const val THINKING_HOLD_MS = 900L
        /** 假模块的"永远在过境窗口内"。真机的窗口由星历算，不靠这个数 */
        private const val ALWAYS_VISIBLE = Long.MAX_VALUE / 4
        private const val KEY_VENDOR_EPH = "vendor_eph"
        private const val KEY_ACCEPT_SCREENS = "accept_screens"
        private const val KEY_SOS_ACTIVATED = "sos_activated"
        private const val KEY_TOOLS_ENABLED = "tools_enabled"
        private const val KEY_MAP_SDK_AGREE = "amap-map-sdk-agreed"
        private const val KEY_AI_URL = "ai_url"
        private const val KEY_AI_KEY = "ai_key"

        /**
         * vault 里那把模型密钥的**项名**（不是密钥本身）。沿用旧 prefs 键名 "ai_key"：
         * [KEY_AI_KEY] 从此只剩一个用途 —— 读老机器上那份明文并在迁移后删掉它。
         */
        private const val SECRET_AI_KEY = "ai_key"
        private const val KEY_AI_MODEL = "ai_model"

        /** 烧进包的那套端点已经写进 prefs 的标记。改网关/换密钥时改这个值，老机器才会被顶掉 */
        private const val KEY_AI_SEED = "ai_seed"
        private const val AI_SEED = "1.20"
        private const val KEY_AI_TIER = "ai_tier"
        private const val KEY_PARKING_SPOT = "parking_spot_v1"
        private const val KEY_PARKING_SPOT_NOTE = "parking_spot_note_v1"
        private const val KEY_LOCK_DOOR_WIRE = "lock_door_wire"

        /**
         * 解锁写法键用 v2：1.29.45 的 `unlock_door_wire` 是 1=UNLOCK_DOOR，12-07 默认翻成
         * UNLOCK DOOR 后语义相反，换键避免老值把默认顶回去。0/缺省 = UNLOCK DOOR，1 = UNLOCK。
         */
        private const val KEY_UNLOCK_DOOR_WIRE = "unlock_door_wire_v2"
        private const val KEY_LAST_SUCCESS_UNLOCK = "door_last_success_unlock"
        private const val KEY_LAST_SUCCESS_LOCK = "door_last_success_lock"

        /** 解锁/锁门第一次点击只提确认、不发送；超过这个窗口再点，重新当成第一次 */
        private const val DOOR_CONFIRM_MS = 60_000L
        private const val DIGITAL_KEY_MAX_BYTES = 64 * 1024
        private const val KEY_VOICE_ENGINE = "voice_engine"
        private const val KEY_VOICE_TONE = "voice_tone"
        private const val KEY_VOICE_FACE = "voice_face"
        private const val KEY_VOICE_ID = "voice_id"
        private const val KEY_ANSWER_DEVICE = "answer_device"
        private const val KEY_SCREEN_VOLUME = "screen_volume"
        private const val KEY_PET_NAME = "pet_name"
        private const val KEY_CHAT_SCENE_MODE = "chat_scene_mode"
        private const val KEY_CHAT_SCENE_ID = "chat_scene_id"

        /** 家长端管控（owner 12-12 拍板 A/B）：内容分级、夜间静默，都默认开 */
        private const val KEY_KIDS_FILTER = "kids_filter"
        private const val KEY_KIDS_QUIET = "kids_quiet"

        /**
         * 记忆层逐条上行开关（owner 12-13 定案 4）：存的是**已开启的 kind 名**，逗号拼。
         * 默认 null = 空集 = 0 条上行。**只存类别名，不存摘要内容**——内容在 memory.db，
         * 这把 prefs 的敏感面维持在"四个枚举名"那么大。
         */
        private const val KEY_MEMORY_EGRESS = "memory_egress_kinds"

        /**
         * L3 画像的抽取游标（批 B）：**已扫到过第几轮**，一个整数。
         * 存它是为了"删掉的画像不许在重启后被同一句话重新抽回来"（见 `ProfileCursor` 的注释）。
         * 这里不存任何画像内容 —— 内容只在 `memory.db`。
         */
        private const val KEY_PROFILE_ROUNDS = "memory_profile_rounds"

        /** 分身页「让分身代答」总开关（批 0）：默认开 = 沿用现有行为，关掉=只入账不代答 */
        private const val KEY_AVATAR_PROXY = "avatar_proxy"

        /** 主动扫描的间隔。比 1Hz 慢一个量级：提醒是"这事值得说一句"，不是刷屏 */
        private const val AI_SCAN_MS = 10_000L

        /** 长按总量与"三段"。3 秒是〔规〕里那颗侧键的口径，三段是给眼睛看的进度 */
        const val ARM_MS = 3_000L
        const val SEG_MS = 1_000L
        private const val TICK_MS = 100L

        /**
         * 首屏钉死的两张卡（§5.1：SOS 和链路状态在 Tab1 首屏，不在设置里）。
         * 场景的卡片清单里也列了它们，所以流里要滤掉 —— 否则首页会出现两张 SOS 卡
         */
        val PINNED = setOf("sos", "link")

        /** 一轮导航最多自动重算几次。个人 key 的日配额是硬账，算错的线不能靠反复请求蒙对 */
        internal const val MAX_REPLAN = 2

        /** 两次自动重算的最小间隔（毫秒）。1 Hz 的拍里偏航会连着成立几十拍，没这个就会秒秒请求 */
        internal const val REPLAN_COOLDOWN_MS = 20_000L

        /** 定时发送的进程内 1Hz 触发间隔（Q2） */
        private const val SCHEDULE_TICK_MS = 1_000L
    }
}

/** 挂在 Application 上，这样 Activity 重建（旋转、深色模式切换）不会踢掉链路 */
class CarpetApp : Application() {
    val appRuntime: AppRuntime by lazy { AppRuntime(this).also { it.wireCommands() } }

    override fun onCreate() {
        super.onCreate()
        // **先装崩溃记录，再装配 runtime**：那次闪退就闪退在装配里（Providers 引了 Android
        // 没有的 java.net.http）。顺序反了，现场连一份栈都留不下，只剩用户一句"又闪退了"
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            runCatching {
                val sw = StringWriter()
                e.printStackTrace(PrintWriter(sw))
                File(filesDir, "crash-${System.currentTimeMillis()}.log").writeText("线程 ${t.name}\n$sw")
                // 只留最近 5 份，演示机上跑一整天也不许把内部存储写满
                filesDir.listFiles { f -> f.name.startsWith("crash-") && f.name.endsWith(".log") }
                    ?.sortedBy { it.name }?.dropLast(5)?.forEach { it.delete() }
            }
            // 自己这行绝不能抛，否则连系统那个"应用已停止"的对话框都看不到
            previous?.uncaughtException(t, e)
        }
        // 上一次异常退出留下的栈读进运行时日志 —— 手机上那一屏字，是我们在这台没有手机的机器上
        // 唯一读得到"真机上到底发生了什么"的通道
        val last = filesDir.listFiles { f -> f.name.startsWith("crash-") && f.name.endsWith(".log") }
            ?.maxByOrNull { it.name }
        // 让 lazy 在进程起来时就落地一次：第一件事是接线展示端指令，
        // 否则用户先点圆屏、App 才第一次读 runtime，那条指令会被丢掉
        appRuntime.wireCommands()
        last?.let { f ->
            val tail = runCatching { f.readText().lines().filter { it.isNotBlank() }.takeLast(2) }
                .getOrDefault(emptyList()).joinToString(" ← ")
            appRuntime.runtime.log("上次异常退出：$tail")
        }
    }
}
