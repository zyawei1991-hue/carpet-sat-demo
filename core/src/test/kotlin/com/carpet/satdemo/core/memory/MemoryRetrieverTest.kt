package com.carpet.satdemo.core.memory

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * B 方案第③批「记忆检索接线」的纯逻辑判据（台账 reczz28mSZzS5TRV）：
 * 按标签过滤 / 预算截断 / 空记忆不注入。全 JVM、零 IO、零网络。
 */
class MemoryRetrieverTest {

    private fun row(
        id: String,
        q: String,
        a: String? = "好的记住了",
        atMs: Long,
        scene: String? = "assistant",
        speaker: Speaker = Speaker.adult,
        day: String = "2026-12-18",
    ) = FullTurn(
        turnId = id,
        question = q,
        answer = a,
        createdAtMs = atMs,
        dayKey = day,
        scene = scene,
        speaker = speaker,
        origin = "phone",
        source = MemorySource.USER_EXPLICIT.name,
        sensitivity = MemorySensitivity.PERSONAL.name,
        redacted = false,
    )

    private val turns = listOf(
        row("t1", "我常去怀柔农家院吃饭", atMs = 1_000, scene = "family", speaker = Speaker.adult, day = "2026-12-17"),
        row("t2", "英语怎么读 hello", atMs = 2_000, scene = "english", speaker = Speaker.child, day = "2026-12-18"),
        row("t3", "车油量还剩多少", atMs = 3_000, scene = "vehicle", speaker = Speaker.adult, day = "2026-12-18"),
        row("t4", "给孩子讲个恐龙故事", atMs = 4_000, scene = "story", speaker = Speaker.child, day = "2026-12-18"),
    )

    // ── 判据 1：按标签过滤 ──────────────────────────────────────────────
    @Test
    fun `按场景标签过滤只捞那一道的历史`() {
        val got = MemoryRetriever.retrieve(turns, MemoryRetriever.Query(scene = "family"))
        assertEquals(listOf("t1"), got.map { it.turnId })
    }

    @Test
    fun `按说话人标签过滤捞 child 的轮（speaker 是检索条件不是上行拦截）`() {
        val got = MemoryRetriever.retrieve(turns, MemoryRetriever.Query(speaker = Speaker.child))
        assertEquals(setOf("t2", "t4"), got.map { it.turnId }.toSet())
    }

    @Test
    fun `按天过滤只捞那一天`() {
        val got = MemoryRetriever.retrieve(turns, MemoryRetriever.Query(dayKey = "2026-12-17"))
        assertEquals(listOf("t1"), got.map { it.turnId })
    }

    @Test
    fun `相关度关键词命中多的排前面`() {
        val got = MemoryRetriever.retrieve(turns, MemoryRetriever.Query(keywords = setOf("恐龙")))
        assertEquals("t4", got.first().turnId)
    }

    @Test
    fun `多条标签合取过滤`() {
        val got = MemoryRetriever.retrieve(
            turns,
            MemoryRetriever.Query(scene = "english", speaker = Speaker.child, dayKey = "2026-12-18"),
        )
        assertEquals(listOf("t2"), got.map { it.turnId })
    }

    // ── 判据 2：预算截断（条数 + 字符）──────────────────────────────────
    @Test
    fun `条数预算截到 maxTurns 条且取最近`() {
        val got = MemoryRetriever.retrieve(turns, MemoryRetriever.Query(maxTurns = 2))
        assertEquals(2, got.size)
        // 无关键词时按最近取：t4、t3（优先级序：最近的在前）
        assertEquals(setOf("t3", "t4"), got.map { it.turnId }.toSet())
    }

    @Test
    fun `字符预算截断不超上限`() {
        val big = (1..20).map { row("b$it", "问题${it}问题${it}", a = "答案${it}答案${it}", atMs = it.toLong()) }
        val maxChars = 120
        val text = MemoryRetriever.appendix(big, MemoryRetriever.Query(maxChars = maxChars, maxTurns = 20))
        assertTrue(text.isNotEmpty())
        assertTrue(text.length <= maxChars, "附录长度 ${text.length} 不得超过预算 $maxChars")
    }

    @Test
    fun `预算为零直接不注入`() {
        assertTrue(MemoryRetriever.retrieve(turns, MemoryRetriever.Query(maxTurns = 0)).isEmpty())
        assertTrue(MemoryRetriever.appendix(turns, MemoryRetriever.Query(maxChars = 0)).isEmpty())
    }

    // ── 判据 3：空记忆不注入 ────────────────────────────────────────────
    @Test
    fun `空记忆一个字都不注入`() {
        assertEquals("", MemoryRetriever.appendix(emptyList(), MemoryRetriever.Query()))
        assertTrue(MemoryRetriever.retrieve(emptyList(), MemoryRetriever.Query()).isEmpty())
    }

    @Test
    fun `过滤后一条不中也不注入`() {
        val text = MemoryRetriever.appendix(turns, MemoryRetriever.Query(scene = "不存在的场景"))
        assertEquals("", text)
    }

    @Test
    fun `拼装的附录可读且按时间顺序`() {
        val text = MemoryRetriever.appendix(turns, MemoryRetriever.Query(maxTurns = 4))
        assertTrue(text.contains("从前的对话"))
        assertTrue(text.contains("怀柔农家院"))
        assertTrue(text.indexOf("t1") == -1) // turnId 不进正文
        val q1 = text.indexOf("我常去怀柔")
        val q4 = text.indexOf("给孩子讲个恐龙")
        assertTrue(q1 in 0..q4, "旧轮在前、新轮在后")
        assertTrue(text.contains("好的记住了"), "答句原文也进附录")
    }
}
