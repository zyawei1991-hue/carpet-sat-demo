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

    /** L3 画像条数（批 B 之前恒为 0，家底页要能据此说"还没接"而不是"0 条"） */
    fun profileCount(): Int

    /** 用过一次就盖时间戳：久未使用只沉底、不自动删，判据是 lastUsedAtMs（owner 12-13 定案 3） */
    fun touch(id: String, nowMs: Long)

    /** 清 L2。实现方自己管 IO，不许把异常抛给调用方（同 TurnStore 的纪律） */
    fun clearSummary()

    /** 清 L3。批 A 无表 = 空实现，批 B 填 */
    fun clearProfile()

    /** 三层里的本机两层都清（L1 由 [com.carpet.satdemo.core.ai.ConversationLog.clear] 负责，调用方串起来） */
    fun clearAll() {
        clearSummary()
        clearProfile()
    }
}

/** 内存档：彩排台、单测、以及 Room 起不来时的兜底（不许因为落盘失败就不记账） */
class InMemoryMemoryStore(seed: List<MemoryEntry> = emptyList()) : MemoryStore {
    private val rows = ArrayDeque<MemoryEntry>().apply { seed.forEach { addLast(it) } }

    override fun putSummary(entry: MemoryEntry) {
        // 两道闸里的第二道：[MemoryLedger] 的写入路径已经拒收一次，落库这层再兜一次 ——
        // 未来的写入方（批 B 的画像抽取、手动添加）绕不过这里（契约 §2.2「STUB 永不落库」）
        if (entry.stub) return
        rows.removeAll { it.layer == MemoryLayer.L2_SUMMARY }
        rows.addLast(entry)
    }

    override fun latestSummary(): MemoryEntry? = rows.lastOrNull { it.layer == MemoryLayer.L2_SUMMARY }

    override fun profileCount(): Int = rows.count { it.layer == MemoryLayer.L3_PROFILE }

    override fun touch(id: String, nowMs: Long) {
        val i = rows.indexOfFirst { it.id == id }
        if (i >= 0) rows[i] = rows[i].copy(lastUsedAtMs = nowMs)
    }

    override fun clearSummary() = rows.removeAll { it.layer == MemoryLayer.L2_SUMMARY }.let { }

    override fun clearProfile() = rows.removeAll { it.layer == MemoryLayer.L3_PROFILE }.let { }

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
) {
    /** 上一次压缩时已累计到第几轮。进程重启归零 = 从当前窗口重新数，摘要本身在库里不丢 */
    private var lastRounds: Int = 0

    private val _summary = MutableStateFlow(store.latestSummary())

    /** 家底页/隐私中心订阅这一条：压出新摘要要跟着换文案 */
    val summary: StateFlow<MemoryEntry?> = _summary

    fun current(): MemoryEntry? = _summary.value

    /**
     * 时间线变化时调一次（App 侧订阅 [com.carpet.satdemo.core.ai.ConversationLog.turns]）。
     * 返回本次是否压出了新摘要。**没到 10 轮就什么都不做** —— 不预先压、不凑数。
     */
    fun onTurns(turns: List<Turn>): MemoryEntry? {
        val rounds = SummaryCompressor.roundsOf(turns)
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
     * 这一轮能带进 prompt 的附录。**[allowed] 为空 = 默认档 = 一个字都不带**（owner 12-13 定案 4）。
     * 带出去就盖 lastUsedAtMs —— 沉底判据要的是"真的被用过"，不是"存在过"。
     *
     * **[kidsFacing] = 这一刻孩子会在听**（域批 0 的判据入口 `Domain.isKidsFacing(当前滞回道)`）。
     * true 时同样一个字都不带，而且**不看 [allowed]** —— 那是三条回归红线里的「儿童域不上行」
     * （`docs/TWIN-DOMAIN-IA-2026-12-13.md` §8-4）：车主把四类开关都点开，也不等于同意把
     * 陪孩子那一窗的要点送去模型。放在这里而不是放在调用方，是为了让界面、网关、单测
     * 共用同一个判定，别处再写一遍就早晚对不上。
     * 注意**只拦上行**：摘要照压、家底页照列、删得掉照删 —— 红线说的是"不出这台机器"。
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
        log("摘要作废（$reason）：新话题从第 $atRounds 轮起重新数，不带上一个话题的要点")
    }

    /** 「清空所有对话」的级联里属于记忆的这一刀（A-1）：L2 + L3，一次清干净 */
    fun clearAll() {
        store.clearAll()
        _summary.value = null
        lastRounds = 0
        log("记忆层已清（L2 摘要 + L3 画像）")
    }
}
