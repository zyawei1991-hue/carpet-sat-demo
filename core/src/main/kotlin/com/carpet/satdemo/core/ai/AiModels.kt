package com.carpet.satdemo.core.ai

import com.carpet.satdemo.core.vehicle.Reading
import kotlinx.serialization.Serializable

/**
 * AI 网关的数据面（§8 近期四件事 #4）。
 *
 * 这一层存在的理由只有一条：**对话不能等于「接一个大模型」**。这个产品里「车到哪了」「还剩几条额度」
 * 「现在能发 SOS 吗」的正确答案来自我们自己的状态机，不是模型的记忆 —— 模型负责把已有的事实说成人话，
 * 不负责发明事实。所以路由在前、取数在中、生成在最后，权限拦在网关上。
 */

/**
 * 权限五档。Skill 自己声明"我做完这件事要动到哪一档"，网关拿当前授予档比 ——
 * **默认只给 [PermissionTier.ReadLocal]**，出网和不可逆动作必须显式开（§6 隐私档同一条思路：取更严的）。
 */
enum class PermissionTier(val rank: Int, val label: String) {
    /** 只读 App 内已有的状态，不碰设备也不出网 */
    ReadLocal(0, "只读本机"),

    /** 读云端（星历、天气、账号） */
    ReadCloud(1, "读云端"),

    /** 往设备写：圆屏内容、模组参数 */
    WriteDevice(2, "写设备"),

    /** 出网发消息：卫星报文、IM */
    NetworkOut(3, "出网发送"),

    /** 不可逆：SOS、远程熄火、扣费 */
    Irreversible(4, "不可逆动作"),
    ;

    companion object {
        fun allows(granted: PermissionTier, needed: PermissionTier) = needed.rank <= granted.rank
    }
}

/**
 * 一次对话要能看到的事实。**由调用方（App / 圆屏）从自己的状态机填**，网关不认识 DemoRuntime，
 * 这样这一层在 JVM 上就能测完，也避免 AI 层反过来拖住链路层。
 *
 * 每个字段都允许 null —— null 的意思是"这条现在没有真数据源"，Skill 必须把它当成
 * 「说不出口」而不是「编一个」。
 */
@Serializable
data class SkillContext(
    val scene: String = "未知",
    val phase: String? = null,
    val secondsToNextPass: Int? = null,
    val passWindowSec: Int? = null,
    val moduleOnline: Boolean? = null,
    val gnssLat: Double? = null,
    val gnssLon: Double? = null,
    val queueWaiting: Int? = null,
    val queueCapacity: Int? = null,
    val handedOver: Int? = null,
    val phoneBattery: Int? = null,
    val ephemerisFresh: Boolean? = null,
    val fenceActive: Boolean? = null,
    val fenceInside: Boolean? = null,
    val screensOnline: Int? = null,
    val aiEndpointConfigured: Boolean = false,
    /**
     * 圆屏最近听到的那几句原话。**不是状态机里的数，所以不由宿主填**：
     * 记录住在 [DialogBridge] 那一侧，进网关之前由桥自己盖上去（[ConversationLog.screenTalk]）。
     * 空 list 是"屏上还没说过话"，这是一句能说的实话；不是 null 那种"没有这个源"。
     */
    val screenTalk: List<String> = emptyList(),
    /**
     * 车况读数（续航 / 里程 / 胎压 / 停放天数 / 上次保养 / 车上有没有孩子）。
     *
     * **和 [screenTalk] 同一条规矩：不由 [skillContext] 那个宿主填**，由持有板子的一方盖 ——
     * 读数住在 App 的 MaintStore（彩排台另有自己的板子），而 `DemoRuntime.status` 里没有这一组。
     * 空 list = 一块读数都没有，事实表里那一整段不出现，而不是写一句「车况未知」占位。
     *
     * 为什么要进表：模型手里原本只有链路状态，问车况只能靠猜或说不知道 ——
     * 「回复傻傻的」里最大的一刀不是提示词，是**它根本不认识这辆车**。
     * 每条读数自带的 `source` 会一起进表（示意/推算/你填的），假源的数不许被当成真源说出口。
     */
    val vehicle: List<Reading> = emptyList(),
    /**
     * 戒指体征读数。和 [vehicle] 同一条规矩：**不由宿主硬填**，由持有戒指的一方盖上来 ——
     * 读数住在 App 的 VitalStore（彩排台没有戒指，就是空 list）。
     *
     * 只有 [com.carpet.satdemo.core.vitals.VitalSource.real] 的读数会被拼进事实表；
     * 示意数字就算传进来也进不了发给模型的正文（RCS 记法那一道闸）。
     */
    val vitals: List<com.carpet.satdemo.core.vitals.VitalReading> = emptyList(),
    /**
     * 这一轮用户问的原话。**不由宿主填**：宿主构造 [SkillContext] 时往往还没有问句
     * （[DialogBridge] 是先取数后问），由网关在路由前盖上去（[AiGateway.ask] 顶部 `copy`）。
     * 技能要用原话抽关键词的（周边搜索「附近哪修车」→「汽修」）从这里读。
     */
    val question: String? = null,
)

/** Skill 的取数结果。[fields] 是给模型的结构化上下文，也是日志与单测要比对的东西 */
@Serializable
data class SkillResult(
    val skillId: String,
    val intent: String,
    val fields: Map<String, String> = emptyMap(),
    /** 我们已经能确定说出口的那句话。没有真源时它是空状态话术，不是猜测 */
    val line: String? = null,
    /** 这条结论里的数字是不是桩 —— 桩必须一路带到界面上，不能在网关里被洗成事实 */
    val mocked: Boolean = false,
    val blocked: PermissionTier? = null,
)

/** 一次问答的完整回执。[source] 决定界面上要不要打「未接真源」那个标 */
data class AiReply(
    val text: String,
    val skill: String?,
    val source: ReplySource,
    val mocked: Boolean = false,
    val proactive: Boolean = false,
    /** §5.1-2：技能那句本机话术**已经先答过**（模型这回没回来，文本是重播）。宿主入账但不许再开口一次 */
    val answeredEarly: Boolean = false,
)

enum class ReplySource {
    /** 从我们自己的状态机直接答出来的，没经过模型 */
    LocalRule,

    /** 真模型端点生成的 */
    Model,

    /**
     * 该走模型但最后没用上模型的话术：端点没配**或这次没答上来**（密钥、地址、网络）。
     * 界面必须结合端点是否填齐来标 —— 两种情况的下一步不同，见 [com.carpet.satdemo.core.ai.AiProvider.lastError]。
     */
    LocalFallback,

    /** 权限没开，网关拦下了 */
    Denied,

    /**
     * 小智官方云那一路：话不是我们的网关生成的，我们只负责把它镜像进记录和屏幕。
     * **这一路不许触发任何技能**（车控、健康、SOS 都不行），也不许绕过文案闸 ——
     * 界面上必须单独标出来，让观众知道这句"不是我说的"。
     */
    XiaozhiCloud,

    /**
     * 圆屏换到 Muse 底座之后，屏本机那条"会听会说"的链答的话。
     * 和 [XiaozhiCloud] 是同一类东西、同一套规矩 —— 区别只在谁替我们说的，界面上分开标。
     */
    MuseCloud,
    ;

    /** 话不是我们的网关生成的。技能一律不许由它触发，见 [DialogSource.foreignCloud] */
    val foreignCloud: Boolean get() = this == XiaozhiCloud || this == MuseCloud

    val live: Boolean get() = this == Model
}
