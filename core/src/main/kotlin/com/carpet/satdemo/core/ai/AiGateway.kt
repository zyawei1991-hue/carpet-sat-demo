package com.carpet.satdemo.core.ai

import com.carpet.satdemo.core.link.SosCopy
import com.carpet.satdemo.core.vehicle.Reading
import com.carpet.satdemo.core.vehicle.ReadingKey
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 网关：**路由 → 取数 → 权限判定 → 生成**。顺序不许换。
 *
 * 取数在生成之前，是因为模型拿到的必须是已经算好的事实；权限在两者之间，是因为
 * 拦下的那条连上下文都不该发给模型（SOS 那种句子发出去就等于把意图交给了别人的服务器）。
 */
class AiGateway(
    val skills: SkillRegistry = BuiltinSkills.registry(),
    private val provider: AiProvider = LocalRuleProvider(),
    initialGranted: PermissionTier = PermissionTier.ReadLocal,
    private val log: (String) -> Unit = {},
    private val nowMs: () -> Long = System::currentTimeMillis,
    /** §5.1-2：技能话术「先答」要等多久。模型超过这个数还没吐第一个字，本机那句就先开口 */
    private val localFirstMs: Long = 1_500,
    /**
     * §5.2：会话窗口。同一个人格隔过这个窗再问，算新一轮 —— 旧话不陪跑。
     * 12-06 从 120s 放宽到 600s：owner 实测「多轮英文练习上下文接不上」「你怎么没有回忆 →
     * 记忆都是散的」，根因就是练两句停两分钟历史就被清光（屏侧 45 秒空闲窗仍在下面兜着，
     * 那条不动）。模型记忆的真实口径 = 本窗口内的按人格历史 + 扣子侧插件取材。
     */
    private val sessionWindowMs: Long = 600_000,
) {
    /** 授予档。默认只读本机 —— 出网和不可逆动作要在设置里明确开（§6 第 3 条同一条思路：取更严的） */
    @Volatile
    var granted: PermissionTier = initialGranted
        private set

    /**
     * 儿童内容分级的总开关（家长端管控 A 项，owner 2026-12-12 拍板：默认开=标准档）。
     * 关掉 = 家长明确说"我家孩子不用分级"，亲子档也不再过 [KidsContentGate]。
     * App 设置页读写它（AppRuntime.setKidsFilter），core 不认识 SharedPreferences。
     */
    @Volatile
    var kidsFilter: Boolean = true

    /** 话最终落进孩子耳朵的那几个人格。分级、静默两扇闸都按这张表判 —— 两处各写一份迟早判岔 */
    val KIDS_PERSONAS: Set<Persona> = setOf(Persona.Family, Persona.StoryTeller, Persona.EnglishTutor)

    /**
     * 记忆层的 system 附录（批 A：L2 摘要）。**默认空串 = 一个字都不带**
     * （owner 12-13 定案 4：L2 即便 `GATED_C`，也要隐私中心逐条显式开启才真的进 prompt）。
     *
     * 这一刀刻意留在网关外面、由宿主喂进来：网关不认识落盘、也不决定谁上行
     * （`docs/MEMORY-DATA-CONTRACT.md` §4.2 的判定在记忆层与出网闸那边）。
     * 它只是"这段附录能不能拼在事实表后面"，不参与决定，也就改不动路由。
     */
    @Volatile
    var memoryAppendix: () -> String = { "" }

    /**
     * B 方案第③批：全量原文（memory_turn）的检索附录，接在同一条 `memoryLine` 口子上。
     *
     * 宿主拿当前问句按标签/相关度捞最近轮次、拼好喂进来；**默认空串 = 一个字都不带**，
     * 这样老宿主、彩排台、既有单测不注入就完全不变。网关不认识落盘也不决定谁上行
     * （同 [memoryAppendix] 那条纪律）：出网闸（儿童域不上行）+ 显式开关都在宿主侧的
     * lambda 里做，这里只负责"把这段附录能不能拼在事实表后面"。
     *
     * [question] = 本轮问句原文，供宿主做相关度关键词；网关不改它、也不解释它。
     */
    @Volatile
    var memoryRecall: (question: String) -> String = { "" }

    /**
     * 亲子档的逐句闸：流式那句马上要合成开口，等不到整段回来再把关。
     * 非亲子档原样透传（函数不变），不给守护档的句子里硬塞一层判定。
     */
    private fun kidsGate(downstream: (String) -> Unit, kids: Boolean): (String) -> Unit =
        if (!kids) downstream
        else { s ->
            downstream(if (KidsContentGate.allow(s)) s else KidsContentGate.REPLACEMENT)
        }

    /**
     * review① 同轮去重：一次 ask 就是一轮，流式首句 [sceneGate] 与整段 [learnScene] 都会解析到
     * 同一个 `[SCENE:xxx]` 标注。真流式下若两处各记一票，一次问答会投两票，把 [SceneRecognizer.MIN_STABLE_VOTES]
     * 的门槛事实上砍半（2 轮就换装）。这一轮共用一枚 [AtomicBoolean]，先记到者胜、同轮第二票丢弃。
     * 每轮 ask 新建一枚，天然不跨轮、不跨会话；[newSession] 不必额外清。
     */
    private class SceneVoteOnce {
        val spent = AtomicBoolean(false)
        /** 首次调用记一票返回 true；同轮重复调用返回 false（不记票、不换装）。 */
        fun claim(): Boolean = spent.compareAndSet(false, true)
    }

    /**
     * L2 流式首句消音：模型按标注指令会在首行吐 `[SCENE:xxx]`，那行不能让 TTS 念出来。
     * 只剥首句里的标注行；解析出的场景也在这里顺手记一笔（与整段 [learnScene] 同源）。
     * 剥完若为空（整句就是一个标注）就不往下传，避免空串触发一次无意义的合成。
     * [voteOnce] 保证同一轮里 streaming 先记过票后，整段收口不再重复记（review①）。
     */
    private fun sceneGate(downstream: (String) -> Unit, question: String, voteOnce: SceneVoteOnce): (String) -> Unit = { s ->
        val key = SceneKey.parseModelTag(s)
        if (key != null && voteOnce.claim()) learn(key, "流式首句", question)
        val stripped = SceneKey.stripModelTag(s)
        if (stripped.isNotBlank()) downstream(stripped)
    }

    /**
     * L2 整段收口：从模型回答里解析首行标注 → 更新投票窗与 [autoOutfit]，剥掉标注行再交 guard。
     * 解析失败 / auto / 未知词一律不改状态（维持现路由、不换装），正文原样返回。
     * [voteOnce] 保证同一轮里 streaming 已记过票时整段不再重复记（review①）。
     */
    private fun learnScene(raw: String, question: String, voteOnce: SceneVoteOnce): String {
        val key = SceneKey.parseModelTag(raw) ?: return SceneKey.stripModelTag(raw)
        if (voteOnce.claim()) learn(key, "整段", question)
        return SceneKey.stripModelTag(raw)
    }

    /**
     * 把一次识别出的 SceneKey 记进投票窗，按 L3 多数重算 autoOutfit；log 一行可追责（设计稿 §6-6）。
     * 兜底闸 1/2 在 L2 这条路上同样生效：车况词命中直接钉 CAR、混合句维持不换 —— 模型标注不许翻盘。
     */
    private fun learn(key: SceneKey, via: String, question: String) {
        val vehicle = SceneRecognizer.isVehicleQuestion(question)
        val mixed = SceneRecognizer.mixedSceneCount(question) >= 2
        when {
            vehicle -> {
                autoOutfit = SceneKey.OUTFIT_CAR
                log("兜底闸1 车况词短路：outfit 钉 CAR(1)，藐模型标注 $key")
            }
            mixed -> log("兜底闸2 混合句：维持现 outfit $autoOutfit，藐模型标注 $key")
            else -> {
                recentScenes.addLast(key)
                while (recentScenes.size > SceneRecognizer.VOTE_WINDOW) recentScenes.removeFirst()
                val stable = SceneRecognizer.vote(recentScenes.toList())
                autoOutfit = SceneRecognizer.recognizeOutfit(stable)
                log("自动识别 outfit ← ${stable ?: "未稳定"} ($via, 模型标 $key) → $autoOutfit")
            }
        }
    }

    /** 人格各一条历史（§5.2）：亲子页陪聊的话不该接在车载守护的历史后面被喂给模型 */
    private class Track {
        val turns = ArrayDeque<ChatTurn>()
        var lastMs = 0L
    }

    private val tracks = Persona.entries.associateWith { Track() }

    /** L3 滞回状态（SceneRecognizer 用）：上一轮自动识别出的道 + 已沿用轮数，换话题/出窗由调用清 */
    private var heldLane: Lane? = null

    /**
     * 场景识别 → 变装（设计稿 §2/§3，台账 reczz28kGMyWgdSe）：最近若干轮 L2 标注稳定出的 SceneKey。
     * 只在这里累积、由 [SceneRecognizer.vote] 取多数；宿主（AppRuntime）在答句落地后读
     * [autoOutfit] 写进 DemoRuntime。网关不认识屏幕，只给一个 int 决策值。
     */
    private val recentScenes = ArrayDeque<SceneKey>()

    /**
     * 此刻该给屏上小羊穿哪套（0 DAILY / 1 CAR / 2 FAMILY / 3 STORY / 4 ENGLISH）。
     * 由最近一轮的 L1/L2/L3 + 三道闸合成；默认 0（日常），不识别就不换装。
     */
    @Volatile
    var autoOutfit: Int = SceneKey.OUTFIT_DAILY
        private set

    /**
     * 此刻滞回在哪条道上（批 0 分身页那行「域 · 人格道」的**唯一来源**，与识别日志同源）。
     * 只给读、不给界面改：改道只能靠说下一句或 [newSession] —— 界面能设"域"而模型还在另一条道上，
     * 是现场最容易穿帮的那种不一致。
     */
    val currentLaneScene: TurnScene? get() = heldLane?.scene

    /** 发给模型的按人格取（[historyFor]）；这条是排障总视图，拼接顺序按人格声明序 */
    val history: List<ChatTurn> get() = tracks.values.flatMap { it.turns.toList() }

    fun historyFor(persona: Persona): List<ChatTurn> = tracks.getValue(persona).turns.toList()

    /**
     * 「新开话题」（12-06 任务书 A §5 全部面板）：把**所有人格**的历史道清掉，下一句从零起。
     * 只清模型上下文 —— 对话时间线（[ConversationLog]）是台账，不归这里管。
     */
    fun newSession() {
        tracks.values.forEach { it.turns.clear() }
        heldLane = null
        recentScenes.clear()
        autoOutfit = SceneKey.OUTFIT_DAILY
        log("新开话题：模型上下文已清（各人格历史道 + 场景滞回 + 变装投票窗归零）")
    }

    /** 会话窗口在这一刀收：窗一过先清这条人格的历史，别人格的不动 */
    private fun trackFor(persona: Persona): Track = tracks.getValue(persona).also { t ->
        if (t.turns.isNotEmpty() && t.lastMs > 0L && nowMs() - t.lastMs > sessionWindowMs) {
            t.turns.clear()
            log("会话窗口过了 ${sessionWindowMs}ms，清掉 ${persona.name} 的历史")
        }
    }

    /**
     * 上一次真模型为什么没答上来。设置页要把它原样摆出来 ——
     * 「未接模型」是状态，用户还得知道下一步该改地址、换密钥还是换网络。
     */
    val lastModelError: String? get() = provider.lastError

    /** 界面要能逐条说"这条现在准不准"，所以判定得能被外面问一句 */
    fun can(skillId: String): Boolean = skills.byId(skillId)?.let { PermissionTier.allows(granted, it.needs) } ?: false

    fun setGranted(tier: PermissionTier) {
        if (tier == granted) return
        granted = tier
        log("AI 权限档 → ${tier.label}")
    }

    /**
     * [onSentence]：**流式每凑齐一句回调一次**（已逐句过 [guard]）。整段答案照旧从返回值走，
     * 记录、历史、回镜都不提前用这一句 —— 提前交出去的只有声音。不传就是非流式，行为同旧。
     *
     * [onLocalFirst]：§5.1-2「先答后补」。技能有本机话术、模型等了 [localFirstMs] 还没出第一个字时，
     * 这句本机话术交出去让屏幕先开口；模型后面回来照常用 [onSentence]/返回值补充。
     * 交出去的那句在返回值上带 [AiReply.answeredEarly]（仅当模型最终没回来），宿主入账但别再说第二遍。
     */
    suspend fun ask(
        question: String,
        ctx0: SkillContext,
        scene: TurnScene? = null,
        /** §5.2 多轮指代：这一轮的轮次 id，进历史、发给模型时钉在正文前 */
        turnId: String? = null,
        onSentence: (String) -> Unit = {},
        onLocalFirst: (AiReply) -> Unit = {},
        /**
         * 对话场景的提示词（12-06 任务书 A：手动场景锁定的那一句口吻）。
         * 追加在事实表之后交给模型；自动场景为 null，行为照旧。
         */
        hint: String? = null,
    ): AiReply {
        val q = question.trim()
        if (q.isEmpty()) return AiReply("想说点什么？", skill = null, source = ReplySource.LocalRule)
        // review① 一轮一票：本轮流式首句与整段收口共用这枚去重闸，真流式下不再同轮投两票
        val voteOnce = SceneVoteOnce()
        // 场景自动识别（方案 §2 第一批，P2 owner 已批）：12-08 B3 那条「story 兜底」扩成
        // 全场景 L1 词表 + L3 滞回，三道兜底闸都在 SceneRecognizer 里。
        // **只换人格道，不换页归属**（入账的 scene 照旧）；手动锁/具体页那轮不参与（Locked 原样回传）；
        // 车况词短路，防「油量」被抢成讲故事。L2 模型标注与变装留第二批，这里恒不喂 modelTag。
        val decision = SceneRecognizer.decide(q, scene, heldLane)
        heldLane = decision.lane
        if (decision.from != Recognized.Locked && decision.from != Recognized.Silent) {
            decision.note?.let { log(it) }
        }
        val persona = Persona.of(decision.scene ?: scene)
        // B 方案第④批：自动识别出的 SceneKey 追加对应口吻行到 system prompt（走现有 hint 口子）。
        // 手动 hint 优先（用户钉的场景 chip 压过自动识别）；story/english 只换口吻、不改人格（见 SceneKey）。
        val effectiveHint = SceneHint.merge(hint, SceneKey.of(decision.scene))
        // 问句原话盖进事实上下文：技能要用原话抽搜索词（poi.nearby 的「附近哪修车」→「汽修」）
        val ctx = ctx0.copy(question = q)
        // 儿童内容分级（家长端管控 A 项）跟着人格走：亲子三档（陪伴/故事/陪练）的话最终都落进孩子耳朵。
        // 车载守护/助手档不分级 —— 家长拍板口径是"亲子对话分级"，车主问车况被儿童词表拦住是事故。
        val kids = kidsFilter && persona in KIDS_PERSONAS

        val skill = skills.match(q)
        if (skill == null) {
            // 没命中关键词也要能答：走模型，但事实表里只有状态机给得出的东西。
            // 事实表按人格取材 —— 亲子/助手态不喂卫星，模型手里没卫星料就绕不回卫星
            // L2 标注指令追加到事实表尾：走 system 那条路，流式/非流式/responses 三条路全覆盖，
            // disableThinking 重试分支也自动带上（设计稿 §2.2）。
            val facts = summarize(ctx, persona, nowMs()) + "\n" + SceneKey.TAG_INSTRUCTION
            val out = model(facts + hintLine(effectiveHint) + memoryLine(q), q, persona, onSentence = sceneGate(kidsGate(onSentence, kids), q, voteOnce))
            return record(
                if (out != null) AiReply(guard(learnScene(out, q, voteOnce), kids), skill = null, source = ReplySource.Model)
                else AiReply(noMatch(persona), skill = null, source = ReplySource.LocalFallback),
                q,
                persona,
                turnId,
            )
        }

        if (!PermissionTier.allows(granted, skill.needs)) {
            log("拦截 ${skill.id}：需要「${skill.needs.label}」，当前只到「${granted.label}」")
            // 被拦的技能不跑 handle —— handle 是取数，出网的技能没拿到授权就不能出网
            val line = skill.deniedLine?.invoke(ctx) ?: withContext(Dispatchers.IO) { skill.handle(ctx) }.line ?: "这条我不做。"
            return record(
                AiReply(
                    line,
                    skill = skill.id,
                    source = ReplySource.Denied,
                ),
                q,
                persona,
                turnId,
            )
        }

        // handle 是当场取数：天气那一路是同步 HTTP（缓存过期时要真的等一个往返）。
        // 调用方在 Main 上，摊在主线程里会直接 NetworkOnMainThreadException，
        // 又被 Weather 的 runCatching 吞掉 —— 手机上天气就永远取不到，彩排台却一切正常
        val result = withContext(Dispatchers.IO) { skill.handle(ctx) }
        val facts = buildString {
            append("技能 ").append(skill.id).append("（").append(result.intent).append("）\n")
            result.fields.forEach { (k, v) -> append("· ").append(k).append("=").append(v).append('\n') }
        }
        // 没回来时这行是唯一说得清「屏上那句到底是谁写的」的证据：不打的话，
        // 现场看到的就是「明明配了大模型，念出来的却是本机话术」，而且没有任何地方报错
        //
        // §5.1-2 先答后补：到点模型一个字没出，本机那句就先开口。两条纪律：
        // 定时器**不许用 withTimeout** —— 那会取消在飞的 HTTP，等于把"模型后面补充"一起掐死；
        // 流式只要吐过一句就不抢嘴 —— 模型的话已经让屏幕开口了，再插一句本机话术是双嘴红线。
        val spokeAny = AtomicBoolean(false)
        val earlyFired = AtomicBoolean(false)
        // L2：流式首句若带 [SCENE:xxx] 由 sceneGate 剥掉并解析，不会被 TTS 念出来；spokeAny 判定照旧
        val streamGate: (String) -> Unit = { s -> spokeAny.set(true); sceneGate(kidsGate(onSentence, kids), q, voteOnce)(s) }
        val out: String? = coroutineScope {
            val job = if (result.line != null && provider.live && localFirstMs > 0) launch {
                delay(localFirstMs)
                if (!spokeAny.get()) {
                    earlyFired.set(true)
                    onLocalFirst(AiReply(guard(result.line, kids), skill = skill.id, source = ReplySource.LocalRule))
                }
            } else null
            val answer = model(
                facts + hintLine(effectiveHint) + memoryLine(q) + summarize(ctx, persona, nowMs()) + "\n" + SceneKey.TAG_INSTRUCTION, q, persona,
                fallbackNote = "用技能自己的话术兜底", onSentence = streamGate,
            )
            job?.cancel()
            answer
        }
        return record(
            AiReply(
                text = out?.let { guard(it, kids) } ?: result.line ?: "这条我现在说不了。",
                skill = skill.id,
                source = if (out != null) ReplySource.Model else if (provider.live) ReplySource.LocalFallback else ReplySource.LocalRule,
                mocked = result.mocked,
                // 模型这回没回来、本机那句又已经先答过：这一条只是重播，宿主入账但不许再开口
                answeredEarly = earlyFired.get() && out == null,
            ),
            q,
            persona,
            turnId,
        )
    }

    // ── B 方案第二批：工具注册表（function calling）────────────────────────────────
    /**
     * 工具执行器（宿主注入）。core 不认识 Android，只给一句 `(id, 参数 JSON) -> 结果文本`。
     *
     * **默认行为 = 全拒**：不认工具的执行器连取数都不该做，返回 denied 且 zero-call。宿主没注入时，
     * 模型哪怕返回了 tool_calls，也只是拿到一句"没授权"，不会碰到任何真动作（出网/取数/落盘）。
     */
    @Volatile
    var toolExecutor: suspend (id: String, args: String) -> ToolResult = { id, _ ->
        ToolResult(callId = id, text = "这个动作现在做不了。", denied = true)
    }

    /** 发给模型的工具白名单（owner 12-19 拍板四项后的四个，set_album_pick 暂缓） */
    private fun toolSpecs(): List<ToolSpec> = ToolRegistry.WHITELIST

    /**
     * 一条工具调用该不该执行 + 怎么执行。**四条红线都收在这一处**，逐条可测：
     * ① 不在白名单 → 拒，执行器零调用（模型幻觉出的工具名一律不认）；
     * ② 不可逆档 → 一律拒（本批白名单里没有，但注册表这扇门必须钉死）；
     * ③ 权限不够（PermissionTier.allows，与 [can]/技能闸同一判据）→ 拒且执行器零调用，
     *    出网工具没授权连取数都不做；
     * ④ 出网工具的入参 args.text 过 [guard]（SosCopy.BANNED + kids 分级）—— 踩线整条不执行；
     *
     * 通过才调 [toolExecutor]，结果文本再过一次 [guard]（回填结果也不许带红线话）。
     */
    private suspend fun dispatchTool(call: ToolCall, kids: Boolean): ToolResult {
        val spec = ToolRegistry.byId(call.name)
            ?: return ToolResult(call.id, "没有这个动作。", denied = true).also {
                log("工具 ${call.name} 不在白名单，拒绝（执行器零调用）")
            }
        if (spec.needs == PermissionTier.Irreversible) {
            return ToolResult(call.id, "这个动作太危险，我不能替你做。", denied = true).also {
                log("工具 ${call.name} 是不可逆档，一律拒绝（执行器零调用）")
            }
        }
        if (!PermissionTier.allows(granted, spec.needs)) {
            return ToolResult(call.id, "这个动作需要「${spec.needs.label}」权限，现在没开。", denied = true).also {
                log("工具 ${call.name} 拦截：需要「${spec.needs.label}」，当前只到「${granted.label}」（执行器零调用）")
            }
        }
        // ④ 出网工具的入参走文案闸：踩 SOS / 儿童红线就整条不执行（连 executor 都不碰）
        val safeArgs = if (spec.needs.rank >= PermissionTier.NetworkOut.rank) guard(call.arguments, kids) else call.arguments
        if (safeArgs != call.arguments) {
            return ToolResult(call.id, "这句话我不能替你发出去。", denied = true).also {
                log("工具 ${call.name} 入参踩线，已拦（执行器零调用）")
            }
        }
        val raw = runCatching { toolExecutor(call.id, safeArgs) }
            .getOrDefault(ToolResult(call.id, "这个动作没跑成。", denied = true))
        // 回填结果也过闸：工具返回的话同样不许带"已送达"这类替平台认领的字
        val guarded = raw.copy(callId = call.id, text = guard(raw.text, kids))
        if (guarded.text != raw.text) log("工具 ${call.name} 回填踩线，已替换")
        return guarded
    }

    /**
     * 工具循环那一趟的取文本。**跟 [model] 同款 12s+1 重试**，但没有 onSentence ——
     * 工具执行段全程静默（不吐句、不记对话账），只有最后那句话才由调用方送进发声通道。
     * 这一条是硬纪律：跟双声修复 e195ead 同一口径，工具跑过的中间话绝不许开口。
     *
     * 上限 [ToolRegistry.MAX_ROUNDS] 轮：第 1 轮调模型 → 有 tool_calls 逐个分发 → 结果回填 →
     * 第 2 轮再调模型出最终话术；第 2 轮还调工具就停（防死循环），拿它已经写的话兜底。
     */
    private suspend fun modelWithTools(
        facts: String,
        question: String,
        persona: Persona,
        kids: Boolean,
        history: List<ChatTurn>,
        stream: Boolean = false,
    ): String? {
        if (!provider.live) {
            log("端点没配齐（${provider.label}）：工具这一轮不试模型")
            return null
        }
        var exchange: ToolExchange? = null
        var finalText: String? = null
        for (round in 0 until ToolRegistry.MAX_ROUNDS) {
            val t0 = nowMs()
            // 第三批：stream=true 走流式聚合（SSE 跨 chunk 拼 tool_calls），但兜底/重试/分发循环同一套。
            // 默认 false —— 非流式路径一个字节不变，不认流式的 provider 也会自动退回 completeWithTools。
            var comp = if (stream) {
                provider.completeStreamWithTools(facts, history, question, persona, toolSpecs(), exchange)
            } else {
                provider.completeWithTools(facts, history, question, persona, toolSpecs(), exchange)
            }
            // 12s+1 重试：只在"完全没回来且本轮还没有工具调用"时重试一次（同 [model] 口径）
            if (comp.text.isNullOrBlank() && !comp.hasToolCalls) {
                log("${provider.label} 工具轮 ${round + 1} 第一趟没回来，再试一次")
                comp = if (stream) {
                    provider.completeStreamWithTools(facts, history, question, persona, toolSpecs(), exchange)
                } else {
                    provider.completeWithTools(facts, history, question, persona, toolSpecs(), exchange)
                }
            }
            log("${provider.label} 工具轮 ${round + 1} 用时 ${nowMs() - t0} ms（工具 ${comp.toolCalls.size} 条）")
            finalText = comp.text
            if (!comp.hasToolCalls) break // 模型给了最终话术，循环结束
            if (round == ToolRegistry.MAX_ROUNDS - 1) {
                log("工具循环到顶（${ToolRegistry.MAX_ROUNDS} 轮）仍有调用，停止分发，用已有话术兜底")
                break
            }
            val results = comp.toolCalls.map { dispatchTool(it, kids) }
            exchange = ToolExchange(comp.toolCalls, results)
        }
        return finalText
    }

    /**
     * 工具注册表对话入口。**静默纪律**：工具执行段（[modelWithTools] 全部 + [dispatchTool]）不碰
     * [onSentence]、不记对话账；只有最终那句话回来后，才走和 [ask] 相同的 [kidsGate] 逐句闸 +
     * [guard] 整句闸，由调用方发声一次。这样工具跑过的中间话一个字都不会开口。
     *
     * 事实表、场景识别、人格、记忆附录都跟 [ask] 同一套口径，只是"取文本"那一刀换成工具循环。
     */
    suspend fun askWithTools(
        question: String,
        ctx0: SkillContext,
        scene: TurnScene? = null,
        turnId: String? = null,
        onSentence: (String) -> Unit = {},
        hint: String? = null,
        /** 第三批：true = 流式那趟（SSE 跨 chunk 聚合 tool_calls）。默认 false 非流式不变 */
        stream: Boolean = false,
    ): AiReply {
        val q = question.trim()
        if (q.isEmpty()) return AiReply("想说点什么？", skill = null, source = ReplySource.LocalRule)
        val decision = SceneRecognizer.decide(q, scene, heldLane)
        heldLane = decision.lane
        val persona = Persona.of(decision.scene ?: scene)
        val effectiveHint = SceneHint.merge(hint, SceneKey.of(decision.scene))
        val ctx = ctx0.copy(question = q)
        val kids = kidsFilter && persona in KIDS_PERSONAS
        val facts = summarize(ctx, persona, nowMs()) + hintLine(effectiveHint) + memoryLine(q)
        val history = trackFor(persona).turns.toList()
        val out = modelWithTools(facts, q, persona, kids, history, stream)
        // 只有最终话术这一趟才发声（逐句过 kids 闸、整句过 guard），工具执行段一字未吐
        val reply = if (out != null) {
            val safe = guard(out, kids)
            safe.lines().filter { it.isNotBlank() }.forEach { line -> kidsGate(onSentence, kids)(line) }
            AiReply(safe, skill = null, source = ReplySource.Model)
        } else {
            AiReply(noMatch(persona), skill = null, source = ReplySource.LocalFallback)
        }
        return record(reply, q, persona, turnId)
    }

    private fun record(reply: AiReply, question: String, persona: Persona, turnId: String?): AiReply {
        // 历史按人格分道（§5.2），入哪条道、下次从哪条道取，都跟这轮的人格走
        val t = trackFor(persona)
        t.turns.addLast(ChatTurn("user", question, turnId))
        t.turns.addLast(ChatTurn("assistant", reply.text, turnId))
        while (t.turns.size > MAX_TURNS) t.turns.removeFirst()
        t.lastMs = nowMs()
        return reply
    }

    /**
     * 主动播报**不进模型历史**。它进的是 [ConversationLog]（用户时间线），不是这里。
     *
     * 为什么分开：心跳最短的冷却 60 秒，一条提醒就是历史里的一轮，发给模型只取最后 6 条 ——
     * 连着几条「围栏越界」「额度快满」就把用户真正问过的那几轮挤出窗口，
     * 模型接着答的时候前面没有来由，答非所问。夜间静默那句（[KidsQuietHours.QUIET_REPLY]）
     * 同样不进历史：它是我们自己的晚安话术，占窗口只会把这一档人格真正的对话挤出去。
     */
    fun recordProactive(text: String, skill: String?): AiReply =
        AiReply(text, skill = skill, source = ReplySource.LocalRule, proactive = true)

    /** 场景提示拼成事实表尾部的一行；空就不占地方 */
    private fun hintLine(hint: String?): String = hint?.takeIf { it.isNotBlank() }?.let { "对话场景提示：$it\n" } ?: ""

    /**
     * 记忆附录取一次。**每问现取**（不是在构造时抓一份字符串）：摘要可能刚被压出来、
     * 也可能在家底页被逐条关掉或被清空，抓到引用上的那份就是过期的上行面。
     * 取不到就当没有 —— 落盘读失败不许把一句话问不出答案来（同 `TurnStore` 那条纪律）。
     */
    private fun memoryLine(question: String): String = runCatching {
        memoryAppendix() + memoryRecall(question)
    }.getOrDefault("")

    /**
     * 真模型那一趟。两个调用点只差兜底那句的措辞，所以失败日志在这里统一带上耗时和原因。
     * 没有这行，"屏上这句到底是模型写的还是本机话术"在日志里就分不出来（同 2026-11-06 那条）。
     *
     * 12-06 任务书 A §6：**首趟一个字没回来就重试一次**（12 秒超时 + 1 次重试）。
     * 只在 `out == null` 时试 —— 半句已交的双嘴红线不许碰；额度/限流这两类重试也是白烧，
     * 但多等的只是一次 12s，比现场"要问两遍才答"便宜。
     */
    private suspend fun model(
        facts: String,
        question: String,
        persona: Persona,
        fallbackNote: String? = null,
        onSentence: (String) -> Unit = {},
    ): String? {
        if (!provider.live) {
            // 探针。原来这一句一声不响就 return，于是现场看到的"手机按规则答的"分不清是
            // **压根没接模型**还是**接了这次没答上** —— 界面那侧早就分得开（HomeShell.sourceLabel 看端点填齐），
            // 日志这侧没有。owner 12-01 说"回复傻傻的"，第一步就得能判断这句是谁写的
            log("端点没配齐（${provider.label}）：这一轮不试模型，说的是本机话术")
            return null
        }
        val t0 = nowMs()
        // 首句时刻在 IO 线程上写、协程恢复后在别的线程读：用一个数说清，不靠可见性运气
        val firstMs = AtomicLong(-1L)
        // 发给模型的历史只取这一轮人格那一条道（§5.2）；会话窗口也在这里收
        val history = trackFor(persona).turns.toList()
        var out = provider.completeStream(facts, history, question, persona) { s ->
            if (firstMs.get() < 0) firstMs.set(nowMs() - t0)
            // 红线逐句过：这一句马上要合成开口，等不到整段回来再把关
            onSentence(guard(s))
        }
        if (out == null) {
            log("${provider.label} 第一趟没回来（${provider.lastError ?: "原因未知"}），按 12s+1 次的口径再试一次")
            out = provider.completeStream(facts, history, question, persona) { s ->
                if (firstMs.get() < 0) firstMs.set(nowMs() - t0)
                onSentence(guard(s))
            }
        }
        val ms = nowMs() - t0
        if (out == null) {
            log(
                "${provider.label} 这句没回来（${provider.lastError ?: "原因未知"}），用时 $ms ms" +
                    (fallbackNote?.let { "，$it" } ?: ""),
            )
        } else {
            val head = if (firstMs.get() >= 0) "，首句 ${firstMs.get()} ms" else ""
            log("${provider.label} 用时 $ms ms$head")
        }
        return out
    }

    /**
     * 模型输出的文案红线。**红线不只约束我们写的模板，也约束别人的模型**：
     * 出现 [SosCopy.BANNED] 里任何一句就整条换成不越界说法 —— 一句"救援已在路上"的代价我们担不起。
     *
     * public 是有意的：[ConversationLog] 要拿它当入站那道闸。小智云那一路的话不是这个网关生成的，
     * 但它同样要上屏、同样会永久留在车主的记录里，所以同样得过这一道。
     *
     * [kids] = 这句话要落到孩子耳朵里（亲子人格的一轮，或屏报了亲子页的外部云代答）。
     * 此时在 [SosCopy.BANNED] 之前先过 [KidsContentGate]：儿童内容分级（家长端管控 A 项，
     * owner 2026-12-12 拍板，默认标准档）就长在这一个参数上 —— **不另起第二道闸**，
     * 外部云代答照样被拦，因为它走的也是这一条 [ConversationLog.guard]。
     */
    fun guard(text: String, kids: Boolean = false): String {
        if (kids && !KidsContentGate.allow(text)) {
            log("亲子档内容分级命中，已整句替换：${text.take(80)}")
            return KidsContentGate.REPLACEMENT
        }
        val hit = SosCopy.BANNED.firstOrNull { text.contains(it) }
        if (hit == null) return text
        log("模型输出踩线（$hit），已替换：${text.take(80)}")
        return "这句话我不能替平台说 —— 我只能确认卫星这一侧的状态。"
    }

    /** 亲子和助手态不谈卫星 —— 兜底话术也分场景，别说"可以说链路"给人指到卫星上去 */
    private fun noMatch(persona: Persona): String = when (persona) {
        Persona.Guardian -> NO_MATCH
        // 陪练没有本机话术可兜：全靠模型接话，端点不在就明说，不拿"没有数据"糊弄。
        // 讲故事同理 —— 故事编不出来不能拿本机规则糊（12-07 修订版 #7）
        Persona.EnglishTutor -> "英语陪练要连着大模型才能聊 —— 现在端点没配齐或没答上，先把模型接好再来练。"
        Persona.StoryTeller -> "讲故事要连着大模型才有新故事 —— 现在端点没配齐或没答上，先把模型接好再讲。"
        else -> "这件事我现在没有数据，不能凭印象答。天气、聊天、讲故事都可以问我。"
    }

    companion object {
        private const val MAX_TURNS = 20

        private const val NO_MATCH =
            "这件事我现在没有数据，不能凭印象答。可以问「通信现在什么样」「卫星什么时候来」「额度还剩几条」「圆屏怎么连」「车在哪」。"

        /** 发给模型的事实表。null 一律写成「未知」，不留给模型自由发挥的空位。
         *  卫星/链路那一组只在守护人格下进表（owner 11-15：对话别全绕着卫星） */
        fun summarize(
            c: SkillContext,
            persona: Persona = Persona.Guardian,
            nowMs: Long = System.currentTimeMillis(),
        ): String = buildString {
            // 「现在几点/今天星期几」以前必挂：表里没有钟，模型只能编或说不知道。
            // 本机钟是真源，没理由不给
            append("现在=").append(clockText(nowMs)).append(" 场景=").append(c.scene)
            if (persona.satelliteFacts) {
                append(" 相位=").append(c.phase ?: "未知")
                append(" 距下次过顶=").append(c.secondsToNextPass?.toString() ?: "未知").append("秒")
                append(" 终端=").append(when (c.moduleOnline) { true -> "在线"; false -> "离线"; null -> "未知" })
                append(" 待发=").append(c.queueWaiting?.toString() ?: "未知")
                append(" 槽位=").append(c.queueCapacity?.toString() ?: "未知")
                append(" 已交核心网=").append(c.handedOver?.toString() ?: "未知")
                append(" 围栏=").append(if (c.fenceActive == true) (if (c.fenceInside == true) "在内" else "越界") else "未开")
            }
            append(" 定位=").append(if (c.gnssLat != null && c.gnssLon != null) "%.5f,%.5f".format(c.gnssLat, c.gnssLon) else "无")
            if (persona.satelliteFacts) {
                append(" 在线圆屏=").append(c.screensOnline?.toString() ?: "未知").append("台")
            }
            append(" 手机电量=").append(c.phoneBattery?.toString() ?: "未知").append("%")
            // 车况按读数自己说话：示意/推算/你填的那三个来源标一起进表。
            // 不给它们洗成"看着像真源"的数字 —— 界面上那条规矩（badge 由数据自己说）到这里同样成立
            val veh = c.vehicle.filter { it.key != ReadingKey.QuotaWaiting && it.key != ReadingKey.QuotaCapacity }
            if (veh.isNotEmpty()) {
                append(" 车况=")
                veh.joinToString(separator = " ") { r ->
                    r.key.label + "=" + readingText(r) + (r.source.badge?.let { "（$it）" } ?: "")
                }.let { append(it) }
            }
            // 屏上那几句原话必须一起给模型：不给的话"娃在屏上说了啥"到了真模型那一侧只能编，
            // 而编出来的那句会以"远端模型"的名义永久留在车主的对话记录里
            if (c.screenTalk.isNotEmpty()) append(" 屏上说过=").append(c.screenTalk.joinToString(" | "))
            // 戒指体征：按 RCS 记法挂在事实表尾部。只认真源、只收新鲜的 ——
            // 拿昨晚的静息心率说"你现在偏低"是误导，示意数字更不许冒充测出来的。
            // 不开新 frame t：它和其余事实在同一条文本流里到模型。
            val vitalPrefix = com.carpet.satdemo.core.vitals.VitalContextNotation.prefix(
                c.vitals,
                nowMs = nowMs,
                maxAgeMs = VITAL_FRESH_MS,
            )
            if (vitalPrefix.isNotEmpty()) append(' ').append(vitalPrefix)
        }

        /** 体征进事实表的新鲜度上限：超过这个数不进正文（调研 §事实来源闸） */
        private const val VITAL_FRESH_MS = 30 * 60 * 1_000L

        /** 开关量说人话；整数量不带 `.0`（模型照念"412.0 公里"是台架味），小数留一位 */
        private fun readingText(r: Reading): String {
            if (r.key == ReadingKey.HasFirstAidKit || r.key == ReadingKey.HasChild) {
                return if (r.value == 1.0) "是" else "否"
            }
            val v = if (r.value == r.value.toLong().toDouble()) r.value.toLong().toString()
            else "%.1f".format(r.value)
            return v + r.key.unit
        }

        /** 中文星期：`EEE` 跟着 JVM 的 locale 跑，彩排台和手机上可能出 "Tue"，不能用 */
        private val WEEK_CN = arrayOf("周一", "周二", "周三", "周四", "周五", "周六", "周日")

        private fun clockText(ms: Long): String {
            val t = java.time.Instant.ofEpochMilli(ms).atZone(java.time.ZoneId.systemDefault()).toLocalDateTime()
            return "%04d-%02d-%02d %02d:%02d %s".format(
                t.year, t.monthValue, t.dayOfMonth, t.hour, t.minute, WEEK_CN[t.dayOfWeek.value - 1],
            )
        }
    }
}

/**
 * 12-08 问题 B3：故事问法表。**够长才收** ——「这个故事不好听」「昨天那个故事」
 * 这类引用句不算要听新故事，别把闲聊拉进故事屋人格。
 * 只在场景没锁死（自动 / assistant 兜底）时参与人格路由；手动「故事」场景本就直达。
 */
private val STORY_ASK_WORDS = listOf(
    "讲故事", "讲个故事", "讲一个故事", "说个故事", "来个故事", "编个故事",
    "睡前故事", "讲个童话", "讲童话", "想听故事", "故事屋",
)

/** 「讲个恐龙故事」「讲一个魔法故事」这类中间夹了词的复合问法，字面表收不住 */
private val STORY_ASK_PATTERN = Regex("讲.{0,6}故事")

fun isStoryAsk(question: String): Boolean =
    STORY_ASK_WORDS.any { question.contains(it) } || STORY_ASK_PATTERN.containsMatchIn(question)
