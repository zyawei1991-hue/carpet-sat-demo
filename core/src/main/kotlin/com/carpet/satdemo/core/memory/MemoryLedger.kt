package com.carpet.satdemo.core.memory

import com.carpet.satdemo.core.ai.Turn
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * 摘要的落盘接缝（形状照 [com.carpet.satdemo.core.ai.TurnStore]：`:core` 纯 JVM 不引 Room，
 * 实现住在 app 的 `MemoryDatabase.kt`，彩排台与单测走内存档）。
 *
 * **每层都要有 `clear()`**（契约 §4.3）：清空只清 L1 的话，"删了聊天 AI 还记得"就是隐私事故，
 * 不是体验瑕疵。[MemoryStore] 一次把 L2/L3 两侧都收在同一个接口上，
 * 批 A 只有 L2 有表、L3 侧是空实现 —— 级联从第一天就是三层形状，批 B 建表时不必改调用方。
 */
interface MemoryStore {
    /** 写一条 L2 摘要（`supersedes` 由调用方带上，实现方把被取代的那条淘汰） */
    fun putSummary(entry: MemoryEntry)

    /** 当前那一份摘要；没有 = null。最多 1 条（契约 §1 L2 保留列） */
    fun latestSummary(): MemoryEntry?

    /**
     * L3 画像的**写入**（批 B）。实现方要自己拒收 `STUB` 与 layer 不符的条目（契约 §2.2），
     * 同 id 再来一次不许变成两行。
     */
    fun putProfile(entry: MemoryEntry)

    /** L3 画像的全部条目（家底页要逐条列，故给全量不给分页） */
    fun profiles(): List<MemoryEntry>

    /** 单条删（契约 §4.3「L3 六字段另外支持单条删」）。返回是否真删掉了一行 */
    fun deleteProfile(id: String): Boolean

    /** L3 画像条数（批 B 之前恒为 0，家底页要能据此说"还没接"而不是"0 条"） */
    fun profileCount(): Int

    /** 用过一次就盖时间戳：久未使用只沉底、不自动删，判据是 lastUsedAtMs（owner 12-13 定案 3） */
    fun touch(id: String, nowMs: Long)

    /** 清 L2。实现方自己管 IO，不许把异常抛给调用方（同 TurnStore 的纪律） */
    fun clearSummary()

    /** 清 L3。批 A 无表 = 空实现，批 B 填 */
    fun clearProfile()

    // ── 全量原文层 memory_turn（owner 12-17 拍板第一批，C1-A/C2/C5-A）────────────────
    // 默认空实现：老的实现方（模拟器、旧测试）不接这张表也能编译。真落点只在 Room / 内存档。
    /** 写一轮原文（`turnId` 主键，一问一答同一行；重复 id 顶掉旧行） */
    fun putFullTurn(row: FullTurn) {}

    /** 全量原文（家底页逐条列，只增不删到用户主动清） */
    fun fullTurns(): List<FullTurn> = emptyList()

    /** 单条删（owner C2）。返回是否真删掉一行 */
    fun deleteFullTurn(turnId: String): Boolean = false

    /** 一键全清（owner C2）。只清全量原文层，不碰 L2/L3 —— 级联由 [clearAll] 串 */
    fun clearFullTurns() {}

    /** 全量原文条数（家底页据此说"记了几轮"） */
    fun fullTurnCount(): Int = 0

    /** 三层里的本机两层都清（L1 由 [com.carpet.satdemo.core.ai.ConversationLog.clear] 负责，调用方串起来） */
    fun clearAll() {
        clearSummary()
        clearProfile()
    }
}

/**
 * L3 抽取游标：**已经扫到过第几轮**。宿主存自己的偏好档（app 侧 prefs），`:core` 只管要一个数。
 *
 * 为什么要持久化：家底页承诺了"逐条删"（契约 §5.3）。若重启后从第 0 轮重扫全量台账，
 * 用户删掉的那条"叫王老板"会被同一个句子原样再抽一次 —— **删掉的记忆复活**，
 * 那就是"看得见删不掉"，正是 §5.3 那句话要防的事。游标把每一轮只扫一次钉住。
 */
interface ProfileCursor {
    fun rounds(): Int
    fun setRounds(rounds: Int)
}

/** 内存档游标：彩排台、单测，以及宿主没接上偏好档时的默认 */
class InMemoryProfileCursor(start: Int = 0) : ProfileCursor {
    private var rounds: Int = start
    override fun rounds(): Int = rounds
    override fun setRounds(rounds: Int) {
        this.rounds = rounds
    }
}

/** 内存档：彩排台、单测、以及 Room 起不来时的兜底（不许因为落盘失败就不记账） */
class InMemoryMemoryStore(seed: List<MemoryEntry> = emptyList()) : MemoryStore {
    private val rows = ArrayDeque<MemoryEntry>().apply { seed.forEach { addLast(it) } }
    private val full = LinkedHashMap<String, FullTurn>()

    override fun putSummary(entry: MemoryEntry) {
        // 两道闸里的第二道：[MemoryLedger] 的写入路径已经拒收一次，落库这层再兜一次 ——
        // 未来的写入方（批 B 的画像抽取、手动添加）绕不过这里（契约 §2.2「STUB 永不落库」）
        if (entry.stub) return
        rows.removeAll { it.layer == MemoryLayer.L2_SUMMARY }
        rows.addLast(entry)
    }

    override fun latestSummary(): MemoryEntry? = rows.lastOrNull { it.layer == MemoryLayer.L2_SUMMARY }

    override fun putProfile(entry: MemoryEntry) {
        if (entry.stub) return                                        // 契约 §2.2
        if (entry.layer != MemoryLayer.L3_PROFILE || !entry.kind.isProfileField) return
        rows.removeAll { it.id == entry.id }                          // 同 id 再来一次 = 同一行，不裂成两行
        rows.addLast(entry)
    }

    override fun profiles(): List<MemoryEntry> = rows.filter { it.layer == MemoryLayer.L3_PROFILE }

    override fun deleteProfile(id: String): Boolean = rows.removeAll { it.id == id && it.layer == MemoryLayer.L3_PROFILE }

    override fun profileCount(): Int = rows.count { it.layer == MemoryLayer.L3_PROFILE }

    override fun touch(id: String, nowMs: Long) {
        val i = rows.indexOfFirst { it.id == id }
        if (i >= 0) rows[i] = rows[i].copy(lastUsedAtMs = nowMs)
    }

    override fun clearSummary() = rows.removeAll { it.layer == MemoryLayer.L2_SUMMARY }.let { }

    override fun clearProfile() = rows.removeAll { it.layer == MemoryLayer.L3_PROFILE }.let { }

    override fun putFullTurn(row: FullTurn) { full[row.turnId] = row }

    override fun fullTurns(): List<FullTurn> = full.values.sortedBy { it.createdAtMs }

    override fun deleteFullTurn(turnId: String): Boolean = full.remove(turnId) != null

    override fun clearFullTurns() = full.clear()

    override fun fullTurnCount(): Int = full.size

    /** 当前 L2 行数（契约 §1「最多留 1 条」的可测口径，也是彩排台家底页要看的面板数） */
    val summaryRowCount: Int get() = rows.count { it.layer == MemoryLayer.L2_SUMMARY }
}

/**
 * 摘要的**状态机**：谁触发、按什么口径滚、什么情况下作废。宿主只调 [onTurns] 和 [appendixFor]。
 *
 * 为什么不放在 [com.carpet.satdemo.core.ai.AiGateway] 里：网关不认识落盘、也不认识时间线全量
 * （它只握着自己那条按人格的 20 轮道），而摘要恰恰要从**整条时间线**里压。
 * 这一刀也是"记忆层不许改路由"那条口径的落点：网关问一句"这轮能带什么"，不参与决定。
 */
class MemoryLedger(
    private val store: MemoryStore,
    private val log: (String) -> Unit = {},
    private val nowMs: () -> Long = System::currentTimeMillis,
    /** 批 B：L3 只扫"还没扫过的那些轮"，游标由宿主持久化（见 [ProfileCursor]） */
    private val profileCursor: ProfileCursor = InMemoryProfileCursor(),
    /** 批 B：说那句话时的粗略网格（约 10 公里一格）。宿主给不出就 null —— 不编坐标 */
    private val profileGrid: () -> ProfileExtractor.CoarseGrid? = { null },
) {
    /** 上一次压缩时已累计到第几轮。进程重启归零 = 从当前窗口重新数，摘要本身在库里不丢 */
    private var lastRounds: Int = 0

    private val _summary = MutableStateFlow(store.latestSummary())

    /** 家底页/隐私中心订阅这一条：压出新摘要要跟着换文案 */
    val summary: StateFlow<MemoryEntry?> = _summary

    /** 家底页订阅这**一沓**：L3 画像逐条列，新增/改值/删掉都要当场跟着换（批 B） */
    private val _profiles = MutableStateFlow(store.profiles())
    val profiles: StateFlow<List<MemoryEntry>> = _profiles

    /** 库里现在有几条画像（[profiles] 的长度，读的是同一份） */
    val profileCount: Int get() = _profiles.value.size

    /** 家底页订阅全量原文（owner 12-17 第一批）：落一轮、删一轮、一键全清都当场跟着换 */
    private val _fullTurns = MutableStateFlow(store.fullTurns())
    val fullTurns: StateFlow<List<FullTurn>> = _fullTurns

    /** 全量原文条数 */
    val fullTurnCount: Int get() = _fullTurns.value.size

    fun current(): MemoryEntry? = _summary.value

    /** 画像条目的只读快照（落盘面为准，不给界面另存一份） */
    fun profileEntries(): List<MemoryEntry> = store.profiles().also { _profiles.value = it }

    /**
     * 记一轮全量原文（owner 12-17 拍板第一批 C1-A/C3/C4）。
     *
     * 一问一答同一行、[turnId] 主键：问句先落（[question] 非空、[answer]=null），答句到齐后
     * [attachAnswer] 补上同一行。入账那一刻就把标签钉死 —— 时间/场景/说话人/来源都不事后补。
     * **speaker 只是标注**：C4-B 后上行不按说话人区分，这里存它只为家底页与将来的本地检索。
     *
     * 红线（C4）：过 [MemoryRedlines.forMemory] —— 凭据/健康/精确轨迹换占位、车牌掩码，原值不入库。
     */
    fun recordFullTurn(
        turnId: String,
        isQuestion: Boolean,
        rawText: String,
        createdAtMs: Long,
        scene: String?,
        speaker: Speaker,
        origin: String,
    ): FullTurn? {
        val (safe, redacted) = MemoryRedlines.forMemory(rawText)
        val source = MemorySource.USER_EXPLICIT.name
        val sensitivity = if (redacted) MemorySensitivity.SENSITIVE.name else MemorySensitivity.PERSONAL.name
        val existing = store.fullTurns().firstOrNull { it.turnId == turnId }
        val row = if (isQuestion || existing == null) {
            FullTurn(
                turnId = turnId,
                question = if (isQuestion) safe else MemoryRedlines.MEMORY_PLACEHOLDER,
                answer = if (isQuestion) null else safe,
                createdAtMs = createdAtMs,
                dayKey = FullTurn.dayKeyOf(createdAtMs),
                scene = scene,
                speaker = if (isQuestion) speaker else existing?.speaker ?: Speaker.ai,
                origin = origin,
                source = source,
                sensitivity = sensitivity,
                redacted = redacted || (existing?.redacted ?: false),
            )
        } else {
            existing.copy(
                answer = safe,
                redacted = redacted || existing.redacted,
                sensitivity = if (redacted) MemorySensitivity.SENSITIVE.name else existing.sensitivity,
            )
        }
        store.putFullTurn(row)
        _fullTurns.value = store.fullTurns()
        if (redacted) log("全量原文有敏感值，已脱敏占位后入库（轮次 $turnId，值不回显）")
        return row
    }

    /** 家底页单条删（owner C2）。删完 StateFlow 当场跟上 */
    fun deleteFullTurn(turnId: String): Boolean {
        val ok = store.deleteFullTurn(turnId)
        if (ok) {
            _fullTurns.value = store.fullTurns()
            log("删掉一轮全量原文（$turnId）· 库里剩 ${_fullTurns.value.size} 轮")
        }
        return ok
    }

    /** 家底页一键全清（owner C2）。只清全量原文层 */
    fun clearFullTurns() {
        store.clearFullTurns()
        _fullTurns.value = emptyList()
        log("全量原文已清空（${_fullTurns.value.size} 轮归零）")
    }

    /**
     * 这条画像**久未使用**（owner 12-13 定案 3 / 契约 §5.3 注记：只沉底 + 标注，**不自动删**）。
     * 判据是 `max(createdAtMs, lastUsedAtMs)` 过 90 天 —— 与 L2 的沉底同一把尺（[SummaryCompressor.isStale]），
     * 差别在后果：L2 的沉底意味着不再上行，L3 本来就 `NEVER`，所以对它只剩"家底页标注"这一半。
     */
    fun isProfileStale(e: MemoryEntry, atMs: Long = nowMs()): Boolean = SummaryCompressor.isStale(e, atMs)

    /**
     * 时间线变化时调一次（App 侧订阅 [com.carpet.satdemo.core.ai.ConversationLog.turns]）。
     * 返回本次是否压出了新摘要。**没到 10 轮就什么都不做** —— 不预先压、不凑数。
     *
     * L3 画像挂在**同一处**、但不等 10 轮（[onTurnsProfile]）：车主说完"叫我王老板"就该在家底页看到，
     * 那是他亲口说的一条事实，不是一段要攒够上下文才压的要点。
     */
    fun onTurns(turns: List<Turn>): MemoryEntry? {
        val rounds = SummaryCompressor.roundsOf(turns)
        onTurnsProfile(turns, rounds)
        if (!SummaryCompressor.shouldCompress(rounds, lastRounds)) return null
        val entry = SummaryCompressor.build(turns, _summary.value, nowMs())
        if (entry == null) {
            // 这一窗一条要点都没抽到。轮数照样前进，否则每一轮都重试一次空抽，
            // 而且"没抽到"和"还没到 10 轮"在日志里就分不开了
            lastRounds = rounds
            log("满 $rounds 轮：规则式压缩没提取到可用要点（不空写一条摘要）")
            return null
        }
        // STUB 永不落库（契约 §2.2）。抽取器不产 STUB，这一道是给未来的写入方兜底的
        if (entry.stub) {
            log("STUB 来源的条目拒收，不落库")
            return null
        }
        store.putSummary(entry)
        _summary.value = entry
        lastRounds = rounds
        log("满 $rounds 轮：压出摘要 ${entry.id}（${SummaryCompressor.decodeFacts(entry.structured).size} 条要点，默认不上行）")
        return entry
    }

    /**
     * **L3 画像的落库**（批 B）：把候选比对后写进 `memory_profile`，返回本次真的新增/替换掉的条目。
     *
     * 三条比对口径（契约 §2.1「一条一项」+ §5.3「删得掉」）：
     * · **同 kind 同正文 = 已记过**，不再并列第二条，也不盖新来源 —— 家底页看到的是"一条事实"，不是"说过几次"；
     * · **[ProfileExtractor.SINGLE_VALUED]（称呼）**换了说法 = 取代：新行带 `supersedes` 指旧行，旧行删掉。
     *   留两条"叫王老板 / 叫老王"等于让家底页自相矛盾，也等于让车主得手动删两条；
     * · 其余字段（家人称呼/常去/忌口/用车/提醒）**多条并存** —— 一个车主有多个家人、多处常去。
     *
     * 拒收的不落库也不留空行：[ProfileExtractor.entry] 返回 null 的（来源缺失 / 踩红线 / 非六字段）就当没这条。
     */
    fun mergeProfile(facts: List<ProfileExtractor.ProfileFact>, atMs: Long = nowMs()): List<MemoryEntry> {
        val now = atMs
        val existing = store.profiles().toMutableList()
        val landed = ArrayList<MemoryEntry>()
        facts.forEach { f ->
            if (existing.any { it.kind == f.kind && it.content == f.text }) return@forEach      // 一条一项
            val single = if (f.kind in ProfileExtractor.SINGLE_VALUED) existing.firstOrNull { it.kind == f.kind } else null
            val entry = ProfileExtractor.entry(f, now, supersedes = single?.id) ?: run {
                log("画像候选被红线/形状闸拒收（${SummaryCompressor.label(f.kind)}）：不落库")
                return@forEach
            }
            if (single != null) store.deleteProfile(single.id)
            store.putProfile(entry)
            existing.removeAll { it.id == single?.id }
            existing.add(entry)
            landed.add(entry)
        }
        if (landed.isNotEmpty()) {
            _profiles.value = store.profiles()
            // 日志只说类别与条数，**值本身不进日志**（契约 §5.1 末句）
            log("画像层落地 ${landed.size} 条（${landed.joinToString("、") { SummaryCompressor.label(it.kind) }}）· 恒不上行")
        }
        return landed
    }

    /**
     * 画像的**扫窗**：只处理游标之后的那些轮。游标钳在当前轮数以内 ——
     * 台账窗口被截短（老轮次滚出台账）时宁可少扫，也不回头重扫已经扫过的轮。
     */
    private fun onTurnsProfile(turns: List<Turn>, rounds: Int) {
        val stored = profileCursor.rounds()
        val done = minOf(stored, rounds)
        // 台账窗口被截短（老轮次滚出内存）时把游标钳回来：宁可少扫，也不让游标停在"比现在还能扫到的更晚"
        // 那个位置上 —— 那样新说的那几句反而一轮都进不来（单测 `台账窗口截短时钳住游标` 钉的就是这一格）
        if (done != stored) profileCursor.setRounds(done)
        if (rounds <= done) return
        val fresh = ProfileExtractor.extract(turns, fromRound = done, grid = profileGrid())
        if (fresh.isNotEmpty()) mergeProfile(fresh)
        profileCursor.setRounds(rounds)
    }

    /**
     * 家底页的**单条删**（契约 §4.3「L3 六字段另外支持单条删」）。
     * `deletable=false` 的条目删不掉是设计，不是 bug —— 但 L3 六字段按 §2.1 必须 `deletable=true`，
     * 所以这里真删的只有画像。删完不许被同一轮重新抽回来：那条保护在 [ProfileCursor]。
     */
    fun deleteProfile(id: String): Boolean {
        val hit = store.profiles().firstOrNull { it.id == id } ?: return false
        if (!hit.deletable) {
            log("这条画像标了不可删，界面上也不该给删除入口")
            return false
        }
        val ok = store.deleteProfile(id)
        if (ok) {
            _profiles.value = store.profiles()
            log("已删一条画像（${SummaryCompressor.label(hit.kind)}）· 库里剩 ${_profiles.value.size} 条")
        }
        return ok
    }

    /**
     * 家底页的**改值**（契约 §1 L3 那行「可改可删」）。
     * 改 = 新条目取代旧条目（新 id 由正文+来源算，`supersedes` 指旧行），不是原地 UPDATE ——
     * 因为 id 本身就是内容的指纹，原地改会让 id 和形状对不上（契约 §2 的 id 口径）。
     * 改完的值再过一次红线闸：把密钥粘进画像编辑框也落不了库。
     */
    fun editProfile(id: String, text: String): MemoryEntry? {
        val old = store.profiles().firstOrNull { it.id == id } ?: return null
        val v = text.trim()
        if (v.isEmpty()) return null
        if (old.content == v) return old
        val fact = ProfileExtractor.ProfileFact(
            kind = old.kind,
            text = v,
            turnId = old.provenance.firstOrNull() ?: return null,   // 来源沿用原条目那一轮，改值不等于凭空多一条来源
            structured = ProfileExtractor.restructure(old.kind, v, old.structured),
        )
        val next = ProfileExtractor.entry(fact, nowMs(), supersedes = old.id) ?: run {
            log("改后的画像值没过红线闸（${SummaryCompressor.label(old.kind)}），保留原条目不动")
            return null
        }
        store.deleteProfile(old.id)
        store.putProfile(next)
        _profiles.value = store.profiles()
        log("画像改值（${SummaryCompressor.label(old.kind)}）· 库里 ${_profiles.value.size} 条")
        return next
    }

    /**
     * 这一轮能带进 prompt 的附录。**[allowed] 为空 = 默认档 = 一个字都不带**（owner 12-13 定案 4）。
     * 带出去就盖 lastUsedAtMs —— 沉底判据要的是"真的被用过"，不是"存在过"。
     *
     * **[kidsFacing] = 这一刻孩子会在听**（域批 0 的判据入口 `Domain.isKidsFacing(当前滞回道)`）。
     * true 时同样一个字都不带，而且**不看 [allowed]** —— 那是三条回归红线里的「儿童域不上行」
     * （`docs/TWIN-DOMAIN-IA-2026-12-13.md` §8-4）：车主把四类开关都点开，也不等于同意把
     * 陪孩子那一窗的要点送去模型。放在这里而不是放在调用方，是为了让界面、网关、单测
     * 共用同一个判定，别处再写一遍就早晚对不上。
     * 注意**只拦上行**：摘要照压、家底页照列、删得掉照删 —— 红线说的是"不出这台机器"。
     *
     * **L3 画像压根不经过这个函数**（契约 §4.2「NEVER：L3 固定这一档」）。
     * 批 B 没有给画像开任何上行口子，也不给 `allowed` 传画像 kind 的机会：
     * [allowed] 在 App 侧由 [SummaryCompressor.L2_KINDS] 过滤，`FAMILY_ADDRESS` 不在那张表上，
     * 其余五类即使被点开，附录也只从摘要那一条里拼。单测钉的是这条结构性事实，不是某个开关。
     */
    fun appendixFor(allowed: Set<MemoryKind>, kidsFacing: Boolean = false): String {
        if (kidsFacing) return ""
        val entry = _summary.value ?: return ""
        val text = SummaryCompressor.appendix(entry, allowed, nowMs())
        if (text.isNotEmpty()) store.touch(entry.id, nowMs())
        return text
    }

    /**
     * 作废当前摘要（"新开话题"走这里，契约 §5.4：会话窗口关时摘要不许跨窗）。
     *
     * **[atRounds] 是这一刻整条时间线已累计的轮数**，不是零。宿主喂给 [onTurns] 的是**全量**
     * （契约 §1：摘要从全量里压），新开话题只废摘要、记录照留 —— 这里若归零，
     * 下一次时间线变化立刻又数够 10 轮，上一个话题的要点当场复活，"不跨窗"就成了空话。
     * 记成当时的轮数，等于**从这一刻起重新数 10 轮**。调用方手里没有时间线时才传默认 0。
     */
    fun invalidate(reason: String, atRounds: Int = 0) {
        if (_summary.value == null && lastRounds == atRounds) return
        store.clearSummary()
        _summary.value = null
        lastRounds = atRounds
        // 画像（L3）**不跟着作废**：`retention=UNTIL_DELETED`，"叫我王老板"不该因为换了个话题就失效。
        // 游标也不动 —— 作废摘要不许把扫过的轮次退回未扫，否则删掉的画像会被重扫捞回来（[ProfileCursor]）
        log("摘要作废（$reason）：新话题从第 $atRounds 轮起重新数，不带上一个话题的要点")
    }

    /** 「清空所有对话」的级联里属于记忆的这一刀（A-1）：全量原文 + L2 + L3，一次清干净 */
    fun clearAll() {
        // 全量原文层也要跟着清（owner 12-17 第一批 C2 级联）：否则"清空所有对话"之后
        // memory_turn 里还留着逐轮原话，家底页照样能看到 —— 那就不是"清空"了。
        store.clearFullTurns()
        _fullTurns.value = emptyList()
        store.clearAll()
        _summary.value = null
        _profiles.value = emptyList()
        lastRounds = 0
        // 游标跟着归零：清完台账就是一段新对话，从第 0 轮起重新扫。
        // 这里不会"复活"删掉的画像 —— 上一轮的全清把 L1 台账也清了，没有旧句子可再抽（A-1 的级联顺序）
        profileCursor.setRounds(0)
        log("记忆层已清（全量原文 + L2 摘要 + L3 画像）")
    }
}
