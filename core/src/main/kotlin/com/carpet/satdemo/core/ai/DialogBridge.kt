package com.carpet.satdemo.core.ai

import com.carpet.satdemo.core.protocol.DialogDir
import com.carpet.satdemo.core.protocol.DialogOrigin
import com.carpet.satdemo.core.protocol.DialogPayload
import com.carpet.satdemo.core.protocol.DialogSource
import com.carpet.satdemo.core.protocol.MsgType
import com.carpet.satdemo.core.protocol.ScreenMessage
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * B 方案工具链的**生产接线点**配置（宿主注入，core 不认识设置页）。
 *
 * [enabled] 每次取文本时现读：默认关闭的宿主给 `{ false }`，接线代码在生产路径里、
 * 但现有行为一个字节不变；owner 拍板后把开关翻开即可，无需再改 core。
 * [stream] true = 走第三批的流式聚合那趟（SSE 跨 chunk 拼 tool_calls），默认 false 非流式。
 *
 * 工具与本机技能的关系：本机技能（[SkillRegistry.match]）**始终优先** —— 命中技能的问题
 * 走原技能路径（本机规则 + 先答后补），不进工具循环；只有没命中任何技能的问题，
 * 才让模型在 [AiGateway.askWithTools] 里按白名单自己决定是否调工具。两条路径共用同一条
 * onSentence 出口（早到句/双声消音/首字打点全在桥层），发声纪律一致。
 */
data class ToolWiring(
    val enabled: () -> Boolean,
    val stream: () -> Boolean = { false },
)

/**
 * 对话的**唯一一条接线**：谁说话 → 入账 → 该不该触发技能 → 答 → 回镜给圆屏。
 *
 * 为什么这段逻辑住在 core 而不是 App 里：它是这个产品最容易做错、又最不能在手机上试错的部分
 * （去重、镜像方向、小智云那一路不许动技能）。放在 core 才有真单测，
 * 也才让"桌面彩排台"和"手机"跑的是同一份接线 —— 两边各写一遍迟早对不上。
 *
 * App 侧只负责三件事：给 [facts]（从自己的状态机取事实表）、给 [push]（往圆屏发一帧）、
 * 把 [onScreenFrame] 接到链路服务的 dialog 回调上。
 */
class DialogBridge(
    private val gateway: AiGateway,
    /** 事实表。由宿主从自己的状态机填，桥本身不认识 DemoRuntime */
    private val facts: () -> SkillContext,
    /** 出站一帧对话。v1 的连接由服务端自己滤掉，这里不用判断版本 */
    private val push: (DialogPayload) -> Unit,
    /**
     * "把这句跑完"的执行器，App 侧就是 `scope.launch { ... }`。
     * **必须是宿主的作用域**：链路的回调不在协程里，而回答要挂起（读模型端点），
     * 谁起线程谁负责取消 —— 桥自己造一个 GlobalScope 的话，页面关掉它还在往外发。
     */
    private val launch: (suspend () -> Unit) -> Unit,
    private val note: (String) -> Unit = {},
    private val nowMs: () -> Long = System::currentTimeMillis,
    val log: ConversationLog = ConversationLog(guard = { gateway.guard(it) }, log = note),
    /** 冷却钟跟着宿主的钟走：假时钟下"第二轮还会不会再提醒"是能测的，真钟下不能 */
    private val heartbeat: Heartbeat = Heartbeat(nowMs),
    /**
     * 圆屏起的那一轮归手机哪一页。宿主从 `Status.screenPage` 换算（[screenSceneOf]）——
     * 那个字段是屏自己报上来的，**不是手机猜的**，所以换算得出来的页也是屏的话。
     * 默认 null：屏还没报页的时候，那句话只出现在总时间线里。
     */
    private val screenScene: () -> TurnScene? = { null },
    /**
     * **答句**（含主动播报）落地之后的一次回调，问句的回镜不走这里。
     * 宿主拿它去合成语音：彩排台是 Windows 那份离线中文，手机上换 `android.speech.tts`。
     *
     * 为什么不在 [push] 里自己筛：`DialogPayload` 分不出"这是答句"还是"这是被回镜的问句"
     * —— 两者都是 `dir=down`。拿 `source` 猜等于把一条产品规则建在一个显示字段上，
     * 而猜错的代价是屏上把车主自己问的那句又念一遍。
     */
    private val onAnswer: (DialogPayload) -> Unit = {},
    /** §5.1 四段打点里的两段（请求发出/首字回）。不给就是不打，行为和原来一模一样 */
    private val trace: TurnTrace? = null,
    /**
     * §5.1-1 流式的**早到答句**（已过文案闸）：模型那边一句刚凑齐就从这儿交出来，宿主拿去先开口。
     * 这一轮交过早到句之后，整段答落地时**不再走 [onAnswer]** —— 两只嘴念同一句是红线。
     * 不给就是非流式，行为和原来一模一样。
     */
    private val onStreamSentence: (DialogPayload) -> Unit = {},
    /**
     * 家长端管控 B 项的开关（owner 2026-12-12 拍板：默认 21:30–06:30 静默）。
     * 宿主喂"家长此刻开没开夜间静默"（App 侧读设置，core 不认识 SharedPreferences）；
     * 默认 true = 开 —— 默认值必须是"拦"，默认值是"不拦"的话，忘了接线的宿主
     * 就会静默失效，而静默失效在演示现场看不见（孩子半夜聊不聊没人盯着）。
     */
    private val quietEnabled: () -> Boolean = { true },
    /**
     * "此刻在不在静默窗里"。真钟走 [KidsQuietHours.isQuietNow]；彩排台/单测注入假钟 ——
     * 时间判定不许在读死在 core 里，否则 21:30 的边界永远测不了。
     */
    private val quietNow: () -> Boolean = { KidsQuietHours.isQuietNow() },
    /**
     * 分身「代答」总开关（批 0，界面在 Tab4 分身页那张卡上）。
     * false = 圆屏说上来的话**只入账不代答**：问句照样落库、照样回镜（车主得看得见有人问过），
     * 只是不再由我们的网关答一句出去。
     *
     * 默认 true = 沿用现有行为（1.29.63 之前没有这个开关），所以现有单测一条都不用改。
     * 关掉的必须是"开口"这一件事，不能顺手把台账也砍了 —— 否则「暂停代答」变成"删了记录
     * 才发现它其实回过"，那是另一类事故。
     */
    private val proxyEnabled: () -> Boolean = { true },
    /**
     * B 方案工具链接线点的唯一注入口。默认 null = 完全走 [gateway.ask]，一个字节不变。
     * 注入后，[ToolWiring.enabled] 为真且本轮问题没命中本机技能时，取文本那一刀改走
     * [AiGateway.askWithTools]，复用 [AiGateway] 里同一套 dispatchTool 四红线循环。
     */
    private val toolWiring: ToolWiring? = null,
    /**
     * 「思考中」两沿的**同步**回调，给宿主驱动圆屏表情（台账 reczz28kGMyWhlSp）。
     * 快回答（本机规则/技能/假源）里 true 和 false 可能在同一帧内发生，StateFlow
     * 会合并掉 true —— 宿主只 collect thinking 就看不到任何一帧，现场「一闪而过」。
     * 这条回调不受合并影响；默认空，不改变既有调用方行为。
     */
    private val onThinking: (Boolean) -> Unit = {},
) {
    private var turnSeq = 0

    /**
     * 这句还在等回答。界面拿它画那条"想"的占位气泡（手机），也画圆屏那张 THINKING 脸 ——
     * 没有它，按下发送之后屏幕上一动不动，用户只能再点一次（而这里明确不排队）。
     */
    private val _thinking = MutableStateFlow(false)
    val thinking: StateFlow<Boolean> = _thinking

    /**
     * 一次问答。忙的时候**静默取消**（1.29.54 起）—— 排队会让用户以为按了两次就发两遍，
     * 回一句"我在想上一条"又是免责声明的噪声，所以第二句不进账、不回镜、不推屏，
     * 等待感由 `thinking` 那条状态（手机气泡 + 圆屏表情）承担。
     *
     * [scene] 只在手机起头时用（哪一页的输入框发出去的）；**屏起的那轮由 [screenScene] 定**，
     * 因为页是屏自己选的，手机传进来的那一串不算。
     */
    suspend fun ask(
        question: String,
        via: DialogOrigin = DialogOrigin.phone,
        turnId: String? = null,
        scene: TurnScene? = null,
        /** 对话场景的提示词（12-06 任务书 A）：手动场景锁定的口吻，只对手机起头的那一轮生效 */
        hint: String? = null,
    ) {
        val q = question.trim()
        if (q.isEmpty()) return
        val id = turnId ?: newTurnId()
        val to = if (via == DialogOrigin.screen) screenScene() else scene
        // **人格跟着说话的设备走，页归属跟着屏报的页走 —— 两件事**。屏起头还没归页的那一轮
        // （中心脸/时钟/相册都算）用助手人格：Persona.of(null)=Guardian 是给手机首页和主动播报的，
        // 屏上的对话掉进去，模型手里整张事实表全是卫星，问什么它都绕到过顶
        // （owner 2026-11-16 两条：「答话全绕卫星」+「场景技能没体现」—— 屏常停在 face 页，
        // 每一轮都判给了守护人格）。入账归页照旧是 null：那句只在总时间线，不许假造页归属。
        val personaScene = if (via == DialogOrigin.screen) to ?: TurnScene.assistant else to
        // P0 1.29.54 #1：忙时**静默取消**。原来回一句「上一条还在想，等它说完再问吧」——
        // owner 评审 12-11 原话是「这句先不算是什么意思」，那句免责声明本身就是噪声：
        // 用户看到的现象只是"我明明问了它没理我"，而等待感由「思考中」气泡承担（一直挂着），
        // 第二句直接不进对话、不回复、不推屏。判断放在入账**之前**：入了账再取消
        // 就得再插一条"作废"，时间线更乱
        if (_thinking.value) return
        // 家长端管控 B 项（owner 2026-12-12 拍板：默认 21:30–06:30 静默）。
        // 问句**照常入账**：家长在手机时间线看得到"孩子夜里说了话"，这是静默闸的记录价值；
        // 被顶掉的只是模型那一段 —— 答句固定为一句晚安话术，走 [say] 的同一条路，
        // 所以回镜、TTS、台账落盘全都是现成行为，不另开一条"静默专用"通道。
        // 车载守护人格不受拦：车主半夜查车况被「睡觉时间」顶回来是事故（拍板原文只管孩子）。
        KidsQuietHours.replyOrNull(quietEnabled(), quietNow(), Persona.of(personaScene))?.let { quiet ->
            val askedQuiet = log.append(
                Turn(from = TurnFrom.Me, text = q, source = ReplySource.LocalRule, via = via, turnId = id, scene = to),
            ) ?: return
            mirror(askedQuiet)
            // 不进模型历史（record 是网关的私有账）：静默答句和主动播报同一性质，
            // 是我们自己的话术，占模型历史只会把这一档人格的窗口挤掉
            say(AiReply(text = quiet, skill = null, source = ReplySource.LocalRule), via, id, to)
            return
        }
        val asked = log.append(
            Turn(from = TurnFrom.Me, text = q, source = ReplySource.LocalRule, via = via, turnId = id, scene = to),
        ) ?: return
        mirror(asked)
        _thinking.value = true
        onThinking(true)
        val t0 = nowMs()
        trace?.requestSent(id)
        // 这一轮有没有早到句。onSentence 从模型读线程来、launch 回宿主作用域排队，
        // 排在这些块**后面**的才是这里的续体 —— 读这一个变量就够，不用锁
        var streamed = false
        // 12-08 问题 B2：早到句自成一轮（"$id-e"）。模型整段回来时**不再另起第二轮** ——
        // 旧版两条各入账、各播一遍 TTS，现场就是「先弹兜底回复，过一会儿变成 AI 回复，
        // 界面一个声音却两个」。改成把 "$id-e" 那条就地替换成整段答句再回镜（[replaceAiText]），
        // 声音只开早到那一次。同 `streamed`：早到回调先 launch 排队，续体在后面跑，
        // 主调度器 FIFO 下续体读到的一定是已置位的值
        var earlyId: String? = null
        try {
            // B 方案工具链：工具路径与普通/技能路径共用这一条 onSentence 出口 ——
            // 流式早到句、双声消音、首字打点全留在桥层，两条路径的发声纪律逐字一致。
            val emit: (String) -> Unit = { s ->
                val line = s.trim()
                if (line.isNotEmpty()) launch {
                    if (!streamed) {
                        streamed = true
                        // 流式下"首字回"的真实含义提前到第一句生成完 —— 打点吃的就是这一刻
                        trace?.firstToken(id)
                    }
                    // 双声修复（owner 2026-12-18 现场「手机上语音有两个声音」）：
                    // 先答（onLocalFirst）已经开口念过一遍后，模型这批流式句再 onStreamSentence
                    // 就成了同一轮的第二遍声音。消音口径对齐 core AiGateway.answeredEarly
                    // 「先答已播就不再开口」—— 这里不能用 reply.answeredEarly 字段（本场景
                    // 模型最终回来了、该字段为 false），改用桥自己维护的早到句标记 earlyId，
                    // 与整段落地时 replaceAiText 同一判据。文字不丢：整段落地时 earlyId != null
                    // 分支仍把早到句就地换成整段答句。
                    if (earlyId == null) {
                        onStreamSentence(
                            DialogPayload(
                                turnId = id,
                                dir = DialogDir.down,
                                text = line,
                                source = DialogSource.model,
                                skill = null,
                                origin = via,
                            ),
                        )
                    }
                }
            }
            val tw = toolWiring
            // 开关关、或问题命中本机技能 → 原路径，一个字节不变（本机规则优先于模型工具调用）。
            val wantTools = tw?.enabled?.invoke() == true && gateway.skills.match(q) == null
            val reply = if (wantTools && tw != null) {
                gateway.askWithTools(
                    q, context(id), personaScene, turnId = id,
                    hint = hint, stream = tw.stream(), onSentence = emit,
                )
            } else {
                gateway.ask(
                    q, context(id), personaScene, turnId = id,
                    hint = hint,
                    onSentence = emit,
                    onLocalFirst = { early ->
                        // §5.1-2 早到那句自成一轮（"$id-e"）：去重键是 turnId:from，
                        // 蹭同一个 id 会把后面整段答案当重复静默丢掉
                        launch {
                            earlyId = "$id-e"
                            say(early, via, "$id-e", to)
                        }
                    },
                )
            }
            if (!streamed) trace?.firstToken(id)
            // 整段到底等了多久要在日志里看得见：现场说"AI 变慢了"时，
            // 分不清是模型慢、取数慢还是合成慢，这三种要改的地方完全不同
            note("一轮 $id：问 → 答 ${nowMs() - t0} ms（${reply.skill ?: reply.source.name}）")
            when {
                // 早到句已经开口、模型最终没回来：整段文本与早到句相同，不再重播第二条
                //（旧版这里会再入账一条同文案的 "$id"，时间线上两条一样的回答）
                earlyId != null && reply.answeredEarly -> Unit
                // 早到句已经开口、模型真回来了：把 "$id-e" 那条就地换成整段答句，回镜同一
                // turn_id 让屏把早到那句顶掉（**屏侧要按 turn_id 替换同 id 的 down 帧，
                // 不许追加成第二条 —— 这是 12-08 与圆屏侧要对的一条协议口径**）；
                // 不再走 onAnswer —— 早到那遍声音就是这一轮唯一的一遍（双嘴红线）
                earlyId != null -> {
                    val replaced = log.replaceAiText(
                        turnId = "$id-e",
                        text = reply.text,
                        skill = reply.skill,
                        source = reply.source,
                    )
                    if (replaced != null) mirror(replaced) else say(reply, via, id, to)
                }
                else -> say(reply, via, id, to, speak = !(streamed || reply.answeredEarly))
            }
        } finally {
            onThinking(false)
            _thinking.value = false
        }
    }

    /**
     * 一条**分隔线**（12-06 任务书 A §5/§7）：切场景、新开话题时插进时间线。
     * 只入账、不回镜、不出声 —— 它是给人看的排版记号，不是一轮对话：
     * 屏上没切场景（页由屏定），TTS 更不该念一行「已切换到养车顾问」。
     */
    fun marker(text: String) {
        log.append(
            Turn(
                from = TurnFrom.Ai,
                text = text,
                source = ReplySource.LocalRule,
                turnId = "div-${newTurnId()}",
                divider = true,
            ),
        ) ?: return
    }

    /**
     * 交给网关的事实表 = 宿主那份 + **这份记录里屏说过的那几句**。
     * 后半截由桥盖而不是宿主填：记录住在桥里，让宿主筛等于让两个宿主各筛一遍。
     */
    private fun context(excludeTurnId: String? = null): SkillContext =
        facts().copy(screenTalk = log.screenTalk(excluding = excludeTurnId))

    /**
     * 圆屏说上来的一帧。三条规矩：
     * ① 入账先过文案闸（[ask] 走 [ConversationLog.append]，每一句都要过）；
     * ② **[DialogSource.foreignCloud] 那两路不触发任何技能** —— 小智云/Muse 替我们答的话不是从我们的
     *    事实表里来的，拿它当问题再喂一遍网关，等于让别人的模型替我们决定要不要发卫星报文；
     * ③ 答完 [mirror] 回屏。
     *
     * 去重不在这段里另起一套：重发/重连的同一轮走到 [ask] 里 `append` 会返回 null，
     * 于是既不会记两条，也不会答两遍。
     */
    fun onScreenFrame(msg: ScreenMessage) {
        if (msg.t != MsgType.dialog) return
        val d = msg.dialog ?: return
        // 这一整个回调是链路读线程来的（不是主 scope），而 [ConversationLog] 只许主 scope 动。
        // 所以连"只补记录"的两条也得一起交给 launch —— 直接 record 会从两个线程改同一个 list
        if (d.dir == DialogDir.down) {
            // 屏把自己那一轮回显回来（真固件重连后可能这么发），只补记录不触发
            launch {
                log.record(d, screenScene())
            }
            return
        }
        if (d.source.foreignCloud) {
            launch {
                log.record(d, screenScene())
                note("屏侧云代答一句话：只入账，不触发技能，也不回镜（那句话屏上已经显示过了）")
            }
            return
        }
        if (!proxyEnabled()) {
            // 批 0 的代答开关：关掉的是"替车主回一句"，不是"车主看得见"。
            // 问句照常落库 + 回镜（和 [ask] 那条路径同一形状），只是不进模型、不出答句
            launch {
                val q = d.text.trim()
                if (q.isEmpty()) return@launch
                val asked = log.append(
                    Turn(
                        from = TurnFrom.Me, text = q, source = ReplySource.LocalRule,
                        via = DialogOrigin.screen, turnId = d.turnId, scene = screenScene(),
                    ),
                )
                if (asked != null) mirror(asked)
                note("分身代答已暂停：这句只记账，不替车主回")
            }
            return
        }
        launch { ask(d.text, DialogOrigin.screen, d.turnId) }
    }

    /**
     * 一条**屏上要看得见、但不出声**的说明。fail 在屏起头那一侧时用：
     * 语音没配 key、转写没连上、屏上那段没拼齐 —— 这些只有手机知道，
     * 只丢进手机日志的话，站在屏前面的人看到的就是"我说了话，屏没反应"。
     *
     * 跟 [say] 的区别只在最后一步：不回调 [onAnswer]，所以没有 TTS。
     * 入账照旧走 [ConversationLog.append]（要过文案闸，也就在手机记录里留得下）。
     */
    fun notice(text: String, turnId: String = newTurnId()) {
        val stored = log.append(
            Turn(
                from = TurnFrom.Ai,
                text = text,
                source = ReplySource.LocalRule,
                via = DialogOrigin.screen,
                turnId = turnId,
                scene = screenScene(),
            ),
        ) ?: return
        mirror(stored)
    }

    /** 主动播报。宿主按自己的节奏调（App 是 10 秒一轮）。**不归任何一页**：它不是谁在那一页问出来的 */
    fun scanProactive(scene: TurnScene? = null) {
        val persona = Persona.of(scene)
        heartbeat.scan(facts()).forEach { tip ->
            // 亲子/助手态不播卫星链路那几条（§2）：家长听着「星历过期」只会困惑。
            // 电量和队列是通用提醒，保留；围栏本来就是亲子态的主卡，也保留
            if (persona != Persona.Guardian && tip.skill in Heartbeat.SATELLITE_RULE_IDS) return@forEach
            // id 必须带时间戳：主动提醒有冷却但会再来一轮，复用同一个 turn_id 会被去重当成重复丢掉
            say(
                gateway.recordProactive(tip.text, skill = tip.skill),
                DialogOrigin.phone,
                "t-hb-${tip.skill}-${newTurnId()}",
                null,
            )
        }
    }

    /** 网关的回执落成记录 + 上屏。主动播报也走这儿，两条路只有一份代码 */
    private fun say(reply: AiReply, via: DialogOrigin, turnId: String, scene: TurnScene?, speak: Boolean = true) {
        val stored = log.append(
            Turn(
                from = TurnFrom.Ai,
                text = reply.text,
                source = reply.source,
                skill = reply.skill,
                proactive = reply.proactive,
                via = via,
                turnId = turnId,
                scene = scene,
            ),
        ) ?: return
        // 重播那条不回镜：早到句已经占着屏了，再回一帧同文案就是连着两条一样的气泡。
        // 账还是记（时间线要留这条的出处和耗时），只是不再往屏上推
        if (!reply.answeredEarly) mirror(stored)
        // 声音挂在文字后面，而不是替掉文字：合成失败、屏没升到 v3、端点没配 ——
        // 任何一种都只让这一句没声音，那句答话本身已经在屏上了。
        // 流式那一轮这句早就从 onStreamSentence 开口了，这里再交一次就是双嘴（红线）
        if (speak) onAnswer(payloadOf(stored))
    }

    /**
     * **圆屏自己说的话不回镜**：它已经把自己听到的那句画出来了，再回一条同内容的 down
     * 就是同一句问话出现两遍。手机起的那轮两句都要回 —— 车那边的人得知道车主在手机上问了什么、答了什么。
     *
     * 副作用是一条要明说的不对称：小智云那句在屏上显示的是原话，在手机记录里是过闸后的话。
     * 记录要陪车主一辈子，所以过闸那一份以手机为准；屏上那条是临时的，而且已经打了「未过网关」。
     */
    private fun mirror(turn: Turn) {
        if (turn.via == DialogOrigin.screen && turn.from == TurnFrom.Me) return
        push(payloadOf(turn))
    }

    /** 一帧对话的形状。[mirror] 和交给 [onAnswer] 的那一份必须是同一个构造：
     *  语音和文字是同一句话的两半，turn_id 对不上屏就把声音配错了字 */
    private fun payloadOf(turn: Turn) = DialogPayload(
        turnId = turn.turnId,
        // 回屏一律 down：dir 说的是屏该怎么处理这一条，up 是屏"说出去"的方向
        dir = DialogDir.down,
        text = turn.text,
        source = turn.source.toDialog(),
        skill = turn.skill,
        origin = turn.via,
    )

    /** 带自增是因为同一毫秒里连点两次是真会发生的，撞了就会丢掉第二条 */
    private fun newTurnId(): String = "t-${nowMs().toString(36)}-${turnSeq++}"
}
