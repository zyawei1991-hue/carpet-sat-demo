package com.carpet.satdemo.app.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.carpet.satdemo.app.AppRuntime
import com.carpet.satdemo.app.ScheduledSend
import com.carpet.satdemo.app.ScreenVoice
import com.carpet.satdemo.app.VoiceEngine
import com.carpet.satdemo.app.VoiceFace
import com.carpet.satdemo.app.VoiceTone
import com.carpet.satdemo.app.ui.Scene
import com.carpet.satdemo.app.ui.ScreenDialogLine
import com.carpet.satdemo.app.ui.ChatScheduleRouter
import com.carpet.satdemo.app.ui.ChatSendIntent
import com.carpet.satdemo.app.ui.ChatSendRouter
import com.carpet.satdemo.core.ai.AiEndpoint
import com.carpet.satdemo.core.ai.PermissionTier
import com.carpet.satdemo.core.ai.Turn
import com.carpet.satdemo.core.ai.TurnScene
import com.carpet.satdemo.core.devices.Device
import com.carpet.satdemo.core.devices.DeviceKind
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn

/**
 * 首页（Tab 1）的 UI 状态层。UDF 的"数据向上"在这一层汇拢：
 * [AppRuntime] 还是领域层唯一的那一份事实，这里只把 UI 要读的十几条流
 * 合成一个 [HomeUiState]；界面不再各自 collectAsState，事件一律走 VM 的动作方法向下传。
 *
 * 之前 [com.carpet.satdemo.app.ui.HomeShell] 一棵组件树里散着 26 处 collectAsState 和
 * 6 处不走 Flow 的裸读（guardPinned / screenDialog / screenProtocol / allowedScreens /
 * orderedCards / managedCards）—— 裸读的那些不随状态变化重算，界面有没有刷新全看运气。
 * 合进 combine 之后它们跟着同一条流走，同帧同值。
 */
sealed interface HomeUiState {
    data object Loading : HomeUiState

    data class Ready(
        val scene: Scene,
        /** 场景卡片流（已按用户排序、滤掉隐藏和固定项），过境卡由兜底栏管，不在这串里 */
        val stream: List<String>,
        /** 「调整顺序」那一页管得了的卡（滤掉 SOS / 链路） */
        val managed: List<String>,
        val hidden: Set<String>,
        val guardOn: Boolean,
        val cancelLine: String?,
        val assistant: AssistantUiState,
        val dock: DockUiState,
        /** 会话式定时清单（Pending/Missed）。到点/取消/补发后由 AppRuntime 刷新 */
        val scheduled: List<ScheduledSend> = emptyList(),
    ) : HomeUiState
}

/** 就地发问条共用的那一小份：车辆页和亲子页各挂一个，首页用的是整块 [AssistantUiState] */
data class AskUiState(
    val chat: List<Turn> = emptyList(),
    val thinking: Boolean = false,
    val modelConfigured: Boolean = false,
)

/** AI 助手主卡（首页那张 Raised）。语音引擎/发音人/收音全部从 AppRuntime 的流里合出来 */
data class AssistantUiState(
    val chat: List<Turn> = emptyList(),
    val thinking: Boolean = false,
    val endpoint: AiEndpoint = AiEndpoint(),
    val granted: PermissionTier = PermissionTier.ReadLocal,
    val error: String? = null,
    val probing: Boolean = false,
    val engine: String? = null,
    val source: String? = null,
    val engines: List<VoiceEngine> = emptyList(),
    val engineChoice: String? = null,
    val tone: VoiceTone = VoiceTone.Normal,
    val voiceId: String = com.carpet.satdemo.core.ai.VoiceCatalog.DEFAULT_ID,
    val voiceCatalog: List<com.carpet.satdemo.core.ai.ProviderVoice> = com.carpet.satdemo.core.ai.VoiceCatalog.all,
    val answerDevice: ScreenVoice.ScreenDevice = ScreenVoice.ScreenDevice.screen,
    val screenVolume: Int = ScreenVoice.DEFAULT_SCREEN_VOLUME,
    val faces: List<VoiceFace> = emptyList(),
    val faceChoice: String? = null,
    val previewing: Boolean = false,
    val voiceIssue: String? = null,
    val listening: Boolean = false,
    val transcribing: Boolean = false,
    val screenDialog: Boolean = false,
    val screenProtocol: Int = 0,
)

/** 圆屏接入卡。allowed 从"组合时裸读"变成随 devices/flags/status 一起重算 */
data class DockUiState(
    val acceptScreens: Boolean = true,
    val screens: List<Device> = emptyList(),
    val allowed: Set<String> = emptySet(),
    val screenLine: ScreenDialogLine? = null,
)

class HomeViewModel(private val app: AppRuntime) : ViewModel() {

    private data class DialogPart(val chat: List<Turn>, val thinking: Boolean, val error: String?, val probing: Boolean)
    private data class VoiceCore(
        val engine: String?, val source: String?, val engines: List<VoiceEngine>, val choice: String?, val tone: VoiceTone,
        val voiceId: String,
    )
    private data class VoiceFacePart(
        val device: ScreenVoice.ScreenDevice, val faces: List<VoiceFace>, val choice: String?,
        val previewing: Boolean, val issue: String?, val screenVolume: Int = ScreenVoice.DEFAULT_SCREEN_VOLUME,
    )
    private data class MicScreenPart(val listening: Boolean, val transcribing: Boolean, val dialog: Boolean, val protocol: Int)
    private data class CardPart(val scene: Scene, val stream: List<String>, val managed: List<String>, val hidden: Set<String>)

    private val assistantFlow = combine(
        combine(app.chat, app.aiThinking, app.aiError, app.aiProbing) { c, t, e, p -> DialogPart(c, t, e, p) },
        combine(app.aiEndpoint, app.aiGranted) { ep, g -> ep to g },
        // 单④ 音色选择挂进来后超过 5 条流，内层先收拢成三对再并（同 VoiceFacePart 手法）
        combine(
            combine(app.voiceEngine, app.voiceSource, app.voiceEngines) { e, s, es -> Triple(e, s, es) },
            combine(app.voiceChoice, app.voiceTone) { c, t -> c to t },
            app.voiceId,
        ) { a, ct, vid ->
            VoiceCore(a.first, a.second, a.third, ct.first, ct.second, vid)
        },
        // screenVolume 挂进来凑六条流超了 combine 的上限，内层先收拢成对再并（见 VoiceCore 同款手法）
        combine(
            combine(app.answerDevice, app.voiceFaces, app.voiceFaceChoice, app.voicePreviewing, app.voiceIssue) { d, f, fc, p, i ->
                VoiceFacePart(d, f, fc, p, i)
            },
            app.screenVolume,
        ) { vf, vol -> vf.copy(screenVolume = vol) },
        // screenDialog / screenProtocol 是裸 getter，原来组合到哪算到哪；挂上 status 流，链路一动就重算
        combine(app.listening, app.transcribing, app.status) { l, t, _ -> MicScreenPart(l, t, app.screenDialog, app.screenProtocol) },
    ) { d, cfg, vc, vf, ms ->
        AssistantUiState(
            chat = d.chat,
            thinking = d.thinking,
            endpoint = cfg.first,
            granted = cfg.second,
            error = d.error,
            probing = d.probing,
            engine = vc.engine,
            source = vc.source,
            engines = vc.engines,
            engineChoice = vc.choice,
            tone = vc.tone,
            voiceId = vc.voiceId,
            voiceCatalog = app.voiceCatalog,
            answerDevice = vf.device,
            screenVolume = vf.screenVolume,
            faces = vf.faces,
            faceChoice = vf.choice,
            previewing = vf.previewing,
            voiceIssue = vf.issue,
            listening = ms.listening,
            transcribing = ms.transcribing,
            screenDialog = ms.dialog,
            screenProtocol = ms.protocol,
        )
    }

    private val cardFlow = combine(app.scene, app.cardOrder, app.hiddenCards) { scene, _, hidden ->
        CardPart(scene, app.orderedCards(scene).filterNot { it == "pass" }, app.managedCards(scene), hidden)
    }

    private val dockFlow = combine(app.flags, app.devices, app.screenLine, app.status) { f, devs, line, _ ->
        DockUiState(f.acceptScreens, devs.filter { it.kind == DeviceKind.DisplayScreen }, app.allowedScreens(), line)
    }

    val uiState: StateFlow<HomeUiState> =
        combine(assistantFlow, cardFlow, dockFlow, app.cancelLine, app.scheduleList) { a, cards, dock, cancel, scheduled ->
            // guardPinned 读的是守护服务在不在跑；status 汇进 dockFlow，服务一有动静这里就跟着重算
            HomeUiState.Ready(
                cards.scene, cards.stream, cards.managed, cards.hidden, app.guardPinned, cancel, a, dock,
                scheduled = scheduled,
            )
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), HomeUiState.Loading)

    private val micFlow = combine(app.listening, app.transcribing) { l, t -> l to t }

    /** 麦克风那颗钮只吃这两条；挂在 VM 上，壳里不再各自 collect */
    val listenState: StateFlow<Pair<Boolean, Boolean>> =
        micFlow.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false to false)

    fun ask(text: String, tutor: Boolean = false) {
        if (text.isBlank()) return
        // 英语陪练（12-05 场景表 #11）：开关开着的那几轮打进 TurnScene.english ——
        // 人格/历史道跟着换，页面归属还是「它」卡（不是新页面，不动别的场景）
        app.askAi(text, scene = if (tutor) TurnScene.english else null)
    }

    /**
     * 会话式消息发送（reczz28dbAZs6PIy，owner 12-16 批复 A 口径）：输入框的总出口。
     *
     * 先过意图路由：明确的"看照片/发条消息"就地走已有的发送门（[AppRuntime.setAlbumPick] /
     * [AppRuntime.sendPreset]），不再错答成 AI；其余照旧 [ask]。发送链路一行没动 ——
     * 这两个入口本来就会往同一条时间线记一条带状态徽标的气泡。
     *
     * 照片要系统 Picker，只能从 Composable 里 launch，所以以回调交给页面层；VM 只认结果
     * （[onPickPhoto] 拿 uri 回填 [AppRuntime.setAlbumPick]），不持有 ActivityResult。
     */
    fun submit(text: String, tutor: Boolean = false, onPickPhoto: (() -> Unit)? = null): Boolean {
        if (text.isBlank()) return false
        // 定时命令先判：它同样含"发"字，若先过 ChatSendRouter 会被当成普通预设立刻发走。
        // 解析失败（没时刻/没正文）自然落回原来的三路分流，第一批行为不变。
        val schedule = ChatScheduleRouter.parse(text)
        if (schedule != null) {
            app.schedulePreset(schedule.text, ChatScheduleRouter.dueAtMs(schedule, System.currentTimeMillis()))
            return true
        }
        val route = ChatSendRouter.classify(text)
        return when (route.intent) {
            ChatSendIntent.Preset -> {
                app.sendPreset(route.payload)
                // A 口径「发给谁」：登记回执走 snackbar + 工程日志，不新增状态档、不碰模型字段
                app.say(ChatSendRouter.registerLine(app.petCalled(), route.payload))
                true
            }
            ChatSendIntent.Photo -> {
                if (onPickPhoto != null) onPickPhoto() else app.say("从这里选照片：去「我的 → 给它看你拍的照片」")
                true
            }
            ChatSendIntent.Ask -> {
                ask(text, tutor)
                false
            }
        }
    }

    fun cancelScheduled(id: String) = app.cancelScheduled(id)

    fun retryScheduled(id: String) = app.retryScheduled(id)

    fun skillTitle(id: String?): String? = id?.let { app.skillTitle(it) }

    fun setTone(tone: VoiceTone) = app.setVoiceTone(tone)

    fun setVoiceId(id: String) = app.setVoiceId(id)

    fun setEngine(id: String?) = app.setVoiceEngine(id)

    fun setFace(name: String?) = app.setVoiceFace(name)

    fun setAnswerDevice(device: ScreenVoice.ScreenDevice) = app.setAnswerDevice(device)

    /** 圆屏音量（1.29.51 APP 侧先落）。返回 written 台数，0 = 没连上或固件不支持 */
    fun setScreenVolume(pct: Int): Int? = app.setScreenVolume(pct)

    fun previewVoice() = app.previewVoice()

    fun sceneOn(scene: Scene) = app.sceneOn(scene)

    fun moveCardUp(key: String) = app.moveCard(key, up = true)

    fun toggleCard(key: String, hidden: Boolean) = app.toggleCard(key, hidden)

    fun setAcceptScreens(on: Boolean) = app.setFlag(app.flags.value.copy(acceptScreens = on))

    fun pairScreen(id: String): Boolean = app.pairScreen(id)

    fun revokeScreen(id: String) = app.revokeScreen(id)

    fun openSkills() = app.openTab(AppRuntime.Tab.Me)

    /** 首页圆屏卡进来的：设备与底座中心在「我的」（Tab 3），配对表单整个归它管 */
    fun openDeviceCenter() = app.openTab(AppRuntime.Tab.Me)
}
