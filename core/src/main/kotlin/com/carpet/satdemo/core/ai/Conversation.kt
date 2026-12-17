package com.carpet.satdemo.core.ai

import com.carpet.satdemo.core.protocol.DialogDir
import com.carpet.satdemo.core.protocol.DialogOrigin
import com.carpet.satdemo.core.protocol.DialogPayload
import com.carpet.satdemo.core.protocol.DialogSource
import com.carpet.satdemo.core.protocol.ScreenPage
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * 对话记录。**这一份是整个产品里唯一的一条对话时间线**，圆屏和手机都只是它的两个入口。
 *
 * 为什么宿主必须在手机而不是圆屏：
 * ① 回答要读的事实（链路相位、额度、围栏、位置）全在手机的状态机里，圆屏拿不到；
 * ② §6.1 那条文案红线只能约束经过网关的话 —— 记录落在别处，红线就形同虚设；
 * ③ 车主的诉求很具体：**在手机上看到刚才是不是有人在车那边跟屏说话**。
 *    这句话反过来也成立：圆屏上说的话只有圆屏自己记得，等于没有记录。
 *
 * 所以规则是：谁说话都往这里追加一条 [Turn]，`via` 记住是从哪块屏进来的，
 * `scene` 记住它归手机哪一页（[TurnScene]），出站时同一份记录再镜像回圆屏。
 * 两边看到的是同一个 list，不是"各存一份再对齐"；手机上那一页看到的是**同一个 list 的视图**。
 */
enum class TurnFrom { Me, Ai }

/**
 * 一句话归手机上的哪一页，以及这句话该用哪副"对话人格"。
 *
 * [vehicle] 车载守护、[family] 亲子陪伴、[assistant] 屏的 avatar/对话页 —— 通用助手。
 * [english] 英语陪练（12-05 场景表 #11）：**没有自己的页面**，由「它」卡上的「英语陪练」
 * 开关把那几轮打进这一档 —— 人格、历史道、事实表取材全跟着换，页面归属仍是发起的那块。
 * null = 归不进任何一页 —— 比如屏报它在「时钟」页时说的话，那种句子只属于总时间线。
 *
 * 这一刀是"不同场景的功能页面还是应该区分开"和"所有对话整合成一份"的接缝：
 * 记录**永远只有一份**（[ConversationLog]），页面上按 scene 各取各的视图，
 * 不是每页存一份再想办法对齐 —— 存两份就一定会有对不上的那一天。
 */
enum class TurnScene { vehicle, family, assistant, english, story }

/**
 * 屏报上来的那一页换算成手机的一页。avatar/对话页映射到助手态（owner 2026-11-15：
 * "对话应该是在不同场景下要有不同的内容"，屏上跟数字分身聊天不该满嘴卫星）；
 * 时钟、图片、选场景那种页上的话没有对应的手机页面，null 只归总时间线。
 */
fun screenSceneOf(page: ScreenPage?): TurnScene? = when (page) {
    ScreenPage.vehicle -> TurnScene.vehicle
    ScreenPage.kids -> TurnScene.family
    ScreenPage.avatar -> TurnScene.assistant
    else -> null
}

data class Turn(
    val from: TurnFrom,
    val text: String,
    val source: ReplySource,
    val skill: String? = null,
    val proactive: Boolean = false,
    /** 这一轮是从哪儿起的：手机打字，还是圆屏说话 */
    val via: DialogOrigin = DialogOrigin.phone,
    /** 一轮问答共用同一个 id（上行和下行各一条 Turn，所以去重键是 id + from） */
    val turnId: String,
    /**
     * 这一轮归手机的哪一页。手机起的问题由发起那一屏带进来；
     * 圆屏起的从 [screenSceneOf] 换算，**屏没报过页就是 null**（只在总时间线里出现）。
     */
    val scene: TurnScene? = null,
    /**
     * 分隔线记号（12-06 任务书 A §5/§7）：切场景、新开话题的排版记号，不是一轮对话。
     * 界面画成居中的一行小字，不进气泡、不进模型历史（模型历史走 [AiGateway] 的 track，
     * 这类记号根本不入道）；落盘照常 —— 重装后时间线还是能读出"当时在哪个话题里"。
     */
    val divider: Boolean = false,
) {
    /** 是不是"我们生成的话"。屏那侧的云答的不是，界面上必须分开标 */
    val ours: Boolean get() = !source.foreignCloud
}

/**
 * 台账的落盘接缝。**:core 是纯 JVM 模块，不引 Room** —— Room 的实现住在 app 模块
 * （[com.carpet.satdemo.app.TurnDatabase]），彩排台（simulator）不接、保持内存。
 *
 * 同步小接口，跟 [ConversationLog] 的线程模型对齐：只从主 scope 调。
 * 实现方自己管 IO 线程（Room 允许在主线程之外的同步调用），crash 也不许往外抛 ——
 * 落盘失败不能把一句话从时间线上挤掉，"记录只有一份"指的是内存这条线。
 */
interface TurnStore {
    /** 追加一条（[ConversationLog.append] 过闸之后、进内存 list 的同时调用） */
    fun put(turn: Turn)

    /** 启动回灌：取最近 [cap] 条，按记录顺序返回。实现方在宿主线程同步读 */
    fun loadRecent(cap: Int): List<Turn>

    fun clear()
}

/**
 * 会话记录本体。线程不安全 —— 和 DemoRuntime 一样只从主 scope 动它，
 * 链路那边进来的帧由 AppRuntime 切回同一线程后再 append。
 */
class ConversationLog(
    private val cap: Int = 200,
    /** 文案闸。默认放行，App 侧传 [AiGateway.guard] 进来：话不是我们生成的也要过这一道 */
    private val guard: (String) -> String = { it },
    private val log: (String) -> Unit = {},
    /**
     * 落盘（App 侧 Room，2026-11-14 起）。null = 纯内存（彩排台、旧测试都是这一档）。
     * 回灌不走这里 —— 宿主在构造本类**之前**先 [TurnStore.loadRecent]，把结果交给 [seed]：
     * StateFlow 一初始化就该有值，不然首页先闪一下空白再"历史回来"，看着像丢过数据。
     */
    private val store: TurnStore? = null,
    seed: List<Turn> = emptyList(),
    /**
     * 每落一条（过闸之后、去重之后）回调一次，给"入账那一刻打标签"的落点用
     * （owner 12-17 全量原文第一批：memory_turn 的 speaker/scene/时间就在这一刻钉死）。
     * 默认 null —— 彩排台/旧测试不接全量原文层，行为不变。回调用方自己吞异常，不许影响记账。
     */
    private val onCommit: ((Turn) -> Unit)? = null,
) {
    private val _turns = MutableStateFlow(seed.takeLast(cap))
    val turns: StateFlow<List<Turn>> = _turns

    private val seen = LinkedHashSet<String>().apply { seed.takeLast(cap).forEach { add(dedupKey(it)) } }

    val size: Int get() = _turns.value.size

    /**
     * 追加一轮。**返回落库的那条（文案已经过闸），重复时被丢掉返回 null** ——
     * 圆屏按两下就出现两条一样的回答是不可接受的，而调用方（AppRuntime）要拿返回值镜像回屏，
     * 所以它得看见"存进去的到底是哪句话"，不能自己再拼一遍。
     */
    fun append(turn: Turn): Turn? {
        val key = dedupKey(turn)
        if (!seen.add(key)) {
            log("这一轮已经记过了（${turn.turnId}），丢掉重复的那条")
            return null
        }
        val before = _turns.value
        val kept = turn.copy(text = guard(turn.text))
        _turns.value = (before + kept).takeLast(cap)
        // 被挤出去的那几轮要把去重键一起放掉，否则 cap 到了上限，旧 id 反而永久占位
        (before + kept).take((before.size + 1) - _turns.value.size).forEach {
            seen.remove(dedupKey(it))
        }
        // 落盘跟着内存走：内存收下的才是"发生过的话"。挤出去的旧条目由 Room 的
        // loadRecent(cap) 天然挡在外面，不用在这里逐条删 —— 台账多留一点在库里不伤谁
        store?.let { runCatching { it.put(kept) }.onFailure { log("台账落盘失败：${it.message}") } }
        // 入账那一刻的回调（全量原文层）：异常自己吞，绝不让它把一句话从时间线上挤掉
        onCommit?.let { runCatching { it(kept) }.onFailure { log("入账回调失败：${it.message}") } }
        return kept
    }

    /**
     * 把契约上的一帧对话变成记录。**进来的路上就过一次文案闸**：
     * [DialogSource.foreignCloud] 那两路的话不是我们生成的，但它们即将出现在屏幕上、
     * 并永久留在车主的记录里 —— 这两件事任何一件都值得拦一道。
     *
     * [scene] 不在契约里：页归屏、内容归手机，屏说的是它自己那套页名（[ScreenPage]），
     * 换算成手机的一页是宿主的事，所以由调用方给。
     */
    fun record(d: DialogPayload, scene: TurnScene? = null): Turn? {
        val from = if (d.dir == DialogDir.up) TurnFrom.Me else TurnFrom.Ai
        return append(
            Turn(
                from = from,
                text = d.text,
                source = d.source.toReply(),
                skill = d.skill,
                via = d.origin,
                turnId = d.turnId,
                scene = scene,
            ),
        )
    }

    /**
     * 就地替换一条 AI 轮的文本（12-08 问题 B2「先答后补」收口）。早到的本机话术已经占了
     * "$id-e" 这个 turn_id 并开过口；模型整段回来时**不再另起第二轮** —— 那是第二个答复、
     * 第二遍 TTS（owner 12-08 实测「APP 只显示一个但语音播报两个」）—— 而是把那一条的
     * 文本/技能/来源换成整段答句。时间线上还是一轮一答，记录、回镜、落盘都换新。
     * 去重键没变（id:from），`seen` 不用动；落盘走 REPLACE 主键（turnId+from）顶掉同一行。
     * 找不到这条（理论不会，早到句刚由 [append] 入账）返回 null。
     */
    fun replaceAiText(turnId: String, text: String, skill: String?, source: ReplySource): Turn? {
        val before = _turns.value
        val idx = before.indexOfLast { it.turnId == turnId && it.from == TurnFrom.Ai }
        if (idx < 0) return null
        val kept = before[idx].copy(text = guard(text), skill = skill, source = source)
        _turns.value = before.toMutableList().also { it[idx] = kept }
        store?.let { runCatching { it.put(kept) }.onFailure { log("台账落盘失败：${it.message}") } }
        return kept
    }

    fun clear() {
        _turns.value = emptyList()
        seen.clear()
        store?.let { runCatching { it.clear() }.onFailure { log("台账清库失败：${it.message}") } }
    }

    private fun dedupKey(t: Turn) = "${t.turnId}:${t.from.name}"

    /**
     * 「娃在屏上说了啥」要的那几句：**只数屏说上来的**（`via=screen` 且是问句那一条），
     * 手机上打的字不算 —— 车主问的是车那边有没有人跟屏说话。
     *
     * [excluding] 把正在答的这一轮排掉：那一轮如果本来就是屏起头的，不加这一句
     * 回答会把用户刚问的那句原样念回去（「屏上最近有 3 句：「屏上说了啥」…」）。
     *
     * 筛法住在这儿而不是两个宿主各写一遍：手机筛出一条、彩排台筛出另一条的话，
     * 同一块屏在两种场合会回答出两句不一样的话，那种分歧在现场没法当场解释。
     */
    fun screenTalk(limit: Int = 3, excluding: String? = null): List<String> = _turns.value
        .filter { it.via == DialogOrigin.screen && it.from == TurnFrom.Me && it.turnId != excluding }
        .takeLast(limit)
        .map { it.text }

    /** 镜像给圆屏：只发"该让屏显示的那几条"，主动提醒也算，屏上不该看不到自己为什么开口 */
    fun toDialog(t: Turn, dir: DialogDir): DialogPayload = DialogPayload(
        turnId = t.turnId,
        dir = dir,
        text = t.text,
        source = t.source.toDialog(),
        skill = t.skill,
        origin = t.via,
    )
}

fun DialogSource.toReply(): ReplySource = when (this) {
    DialogSource.model -> ReplySource.Model
    DialogSource.local_fallback -> ReplySource.LocalFallback
    DialogSource.denied -> ReplySource.Denied
    DialogSource.xiaozhi_cloud -> ReplySource.XiaozhiCloud
    DialogSource.muse_cloud -> ReplySource.MuseCloud
    else -> ReplySource.LocalRule
}

fun ReplySource.toDialog(): DialogSource = when (this) {
    ReplySource.Model -> DialogSource.model
    ReplySource.LocalFallback -> DialogSource.local_fallback
    ReplySource.Denied -> DialogSource.denied
    ReplySource.XiaozhiCloud -> DialogSource.xiaozhi_cloud
    ReplySource.MuseCloud -> DialogSource.muse_cloud
    ReplySource.LocalRule -> DialogSource.local_rule
}
