package com.carpet.satdemo.core.memory

/**
 * 全量原文（memory_turn）的本地检索：按标签/相关度捞最近的历史轮次，按条数与字符预算拼进 prompt。
 *
 * **纯逻辑、零 IO、零副作用** —— 落盘归 [MemoryStore]，本对象只吃 `List<FullTurn>`，
 * 宿主在 `memoryLine` 那一刀现取现喂。这样 core 单测能直接钉三条判据（标签过滤 / 预算截断 /
 * 空记忆不注入），不必拉起 Room。
 *
 * 纪律（owner 12-17 拍板 + `docs/MEMORY-REV-FULL-RECALL-2026-12-16.md` §2.2）：
 * - **speaker 只标注、不拦上行（C4-B）**：本函数里的 speaker 是调用方显式指定的**检索条件**，
 *   不是"儿童轮不许上行"那种拦截。默认 Query.speaker=null = 谁的话都可能被捞到。
 * - 只决定"哪几条进上下文"，**不改任何一条的 egress 档**：出网闸（儿童域不上行）与显式开关
 *   在宿主侧，检索这一层不替它们做决定。
 * - **空记忆 = 空串**：一个字都不占 prompt，跟 `AiGateway.memoryLine` 的"取不到当没有"同一条。
 */
object MemoryRetriever {
    /** 默认最多带几轮进上下文（轮 = 一问一答一行） */
    const val DEFAULT_MAX_TURNS = 3

    /** 默认字符预算：防一次把全库原文塞进 prompt（12-01 §0 那条） */
    const val DEFAULT_MAX_CHARS = 600

    /** 拼装时每行额外开销（日期/场景标签/箭头/换行）的估算，用于行级预算 */
    private const val LINE_OVERHEAD = 32

    /**
     * [keywords] 相关度关键词：命中问/答原文越多分越高（不区分大小写）。
     * [scene]/[speaker]/[dayKey] 为 null = 该维度不过滤。
     * [maxTurns]/[maxChars] 任一 <= 0 = 直接拒绝注入（预算为 0 就不带）。
     */
    data class Query(
        val keywords: Set<String> = emptySet(),
        val scene: String? = null,
        val speaker: Speaker? = null,
        val dayKey: String? = null,
        val maxTurns: Int = DEFAULT_MAX_TURNS,
        val maxChars: Int = DEFAULT_MAX_CHARS,
    )

    /** 检索出的轮次，按时间从旧到新（读起来是一段对话，不是乱序命中） */
    fun retrieve(turns: List<FullTurn>, query: Query): List<FullTurn> {
        if (query.maxTurns <= 0 || query.maxChars <= 0) return emptyList()
        val filtered = turns.filter { t ->
            (query.scene == null || t.scene == query.scene) &&
                (query.speaker == null || t.speaker == query.speaker) &&
                (query.dayKey == null || t.dayKey == query.dayKey)
        }
        if (filtered.isEmpty()) return emptyList()

        val kw = query.keywords.filter { it.isNotBlank() }.map { it.lowercase() }.toSet()
        fun score(t: FullTurn): Int {
            if (kw.isEmpty()) return 0
            val hay = (t.question + " " + (t.answer ?: "")).lowercase()
            return kw.count { hay.contains(it) }
        }
        // 相关度优先，其次最近，最后用原下标稳定顺序（同分同刻不随排序实现抖动）
        val ranked = filtered.withIndex()
            .sortedWith(
                compareByDescending<IndexedValue<FullTurn>> { score(it.value) }
                    .thenByDescending { it.value.createdAtMs }
                    .thenBy { it.index },
            )
            .map { it.value }

        val picked = ArrayList<FullTurn>()
        var chars = 0
        for (t in ranked) {
            if (picked.size >= query.maxTurns) break
            val cost = t.question.length + (t.answer?.length ?: 0) + LINE_OVERHEAD
            if (picked.isNotEmpty() && chars + cost > query.maxChars) break
            picked.add(t)
            chars += cost
        }
        // 返回"优先级顺序"：相关度高的在前，同分则最近的在前。拼装成可读文本时再按时间排（见 appendix）
        return picked
    }

    /** 拼成追加在事实表后的附录文本；空结果 = 空串。正文按时间从旧到新，读起来是一段对话 */
    fun appendix(turns: List<FullTurn>, query: Query): String {
        val picked = retrieve(turns, query)
        if (picked.isEmpty()) return ""
        return buildString {
            append("从前的对话（本地记忆，仅供参考）：\n")
            picked.sortedBy { it.createdAtMs }.forEach { t ->
                append("· ").append(t.dayKey).append(' ')
                if (t.scene != null) append('[').append(t.scene).append("] ")
                append(t.question)
                t.answer?.let { append(" → ").append(it) }
                append('\n')
            }
        }.take(query.maxChars)
    }
}
