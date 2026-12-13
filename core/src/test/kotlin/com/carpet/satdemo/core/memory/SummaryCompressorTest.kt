package com.carpet.satdemo.core.memory

import com.carpet.satdemo.core.ai.ReplySource
import com.carpet.satdemo.core.ai.Turn
import com.carpet.satdemo.core.ai.TurnFrom
import com.carpet.satdemo.core.ai.TurnScene
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * 批 A 的**压缩口径**（owner 12-13 定案：规则/抽取式、每 10 轮一次、默认 0 上行）。
 * 这里钉的是"什么时候压、压出什么、按什么滚动"，红线本身在 [MemoryRedlineTest] 钉。
 */
class SummaryCompressorTest {

    private fun me(i: Int, text: String, scene: TurnScene? = TurnScene.assistant) =
        Turn(TurnFrom.Me, text, ReplySource.LocalRule, turnId = "t$i", scene = scene)

    private fun ai(i: Int) = Turn(TurnFrom.Ai, "好的", ReplySource.Model, turnId = "t$i")

    /** 把若干句话摊成一问一答的轮次序列 */
    private fun rounds(vararg texts: String) =
        texts.toList().mapIndexed { i, t -> listOf(me(i + 1, t), ai(i + 1)) }.flatten()

    private val filler = List(6) { "嗯嗯知道了" }

    @Test
    fun `轮数按去重后的问句算，分隔线与回答不计`() {
        val turns = listOf(
            me(1, "叫我王老板"), ai(1),
            Turn(TurnFrom.Me, "—— 新话题 ——", ReplySource.LocalRule, turnId = "d1", divider = true),
            Turn(TurnFrom.Ai, "—— 新话题 ——", ReplySource.LocalRule, turnId = "d1", divider = true),
            me(2, "今天有点忙"), ai(2),
            me(2, "重复一次同一轮"), ai(2),
        )
        assertEquals(2, SummaryCompressor.roundsOf(turns))
    }

    @Test
    fun `没满十轮什么都不压`() {
        val turns = rounds(*filler.toTypedArray())
        assertFalse(SummaryCompressor.shouldCompress(SummaryCompressor.roundsOf(turns), 0))
        assertNull(SummaryCompressor.build(turns, null, 1_000L))
    }

    @Test
    fun `满十轮按槽位压出要点并标 DERIVED 滚动本地`() {
        val turns = rounds(
            *filler.toTypedArray(),
            "叫我王老板",
            "我常去怀柔农家院吃饭",
            "我不吃香菜",
            "一般7点提醒我加油",
        )
        assertEquals(10, SummaryCompressor.roundsOf(turns))
        assertTrue(SummaryCompressor.shouldCompress(10, 0))
        val e = assertNotNull(SummaryCompressor.build(turns, null, 1_797_122_040_000L))
        val facts = SummaryCompressor.decodeFacts(e.structured)
        assertTrue(facts.any { it.kind == MemoryKind.FORM_OF_ADDRESS && it.text.contains("王老板") }, facts.toString())
        assertTrue(facts.any { it.kind == MemoryKind.FREQUENT_PLACE && it.text == "怀柔农家院" }, facts.toString())
        assertTrue(facts.any { it.kind == MemoryKind.TASTE && it.text == "香菜" }, facts.toString())
        assertTrue(facts.any { it.kind == MemoryKind.REMINDER_PREF && it.text.contains("07:00") }, facts.toString())

        // 契约 §1/§2.2/§4.1/§4.2 的四个默认值，一个都不许在实装里悄悄变宽
        assertEquals(MemoryLayer.L2_SUMMARY, e.layer)
        assertEquals(MemorySource.DERIVED, e.source)
        assertTrue(e.source.real)
        assertEquals(MemoryStorage.LOCAL, e.storage)
        assertEquals(MemoryRetention.ROLLING, e.retention)
        assertEquals(MemoryEgress.GATED_C, e.egress)
        assertNull(e.supersedes)
        assertTrue(e.provenance.contains("t7"), e.provenance.toString())
    }

    @Test
    fun `同窗重复触发幂等`() {
        val turns = rounds(*filler.toTypedArray(), "我不吃香菜", "我常去怀柔农家院吃饭")
        assertEquals(SummaryCompressor.extract(turns), SummaryCompressor.extract(turns))
    }

    @Test
    fun `新摘要合并旧要点并且最多八条`() {
        val first = assertNotNull(
            SummaryCompressor.build(rounds(*filler.toTypedArray(), "叫我王老板", "我不吃香菜", "我讨厌葱", "少放盐"), null, 1L)
        )
        val second = assertNotNull(
            SummaryCompressor.build(rounds("嗯嗯", "对呀", "行吧", "好的", "是啊", "知道了", "我常去怀柔农家院吃饭"), first, 2L)
        )
        assertEquals(first.id, second.supersedes)
        val merged = SummaryCompressor.decodeFacts(second.structured)
        assertTrue(merged.size <= SummaryCompressor.MAX_FACTS, "最多 ${SummaryCompressor.MAX_FACTS} 条，实得 ${merged.size}")
        assertTrue(merged.any { it.kind == MemoryKind.TASTE && it.text == "香菜" }, "上一份的要点要留着：" + merged)
        assertTrue(merged.any { it.kind == MemoryKind.FREQUENT_PLACE }, "本窗新抽的要排在前面：" + merged)
        assertEquals(merged.first(), merged.firstOrNull { it.kind == MemoryKind.FREQUENT_PLACE })
    }

    @Test
    fun `抽不到要点就不留一条空摘要冒充记过了`() {
        val turns = rounds(*filler.toTypedArray(), "今天路况真好", "是啊", "对呀")
        assertTrue(SummaryCompressor.extract(turns).isEmpty())
        assertNull(SummaryCompressor.build(turns, null, 1L))
    }

    @Test
    fun `默认档一个字都不带，逐条开启后才进附录`() {
        val e = assertNotNull(
            SummaryCompressor.build(rounds(*filler.toTypedArray(), "叫我王老板", "我不吃香菜", "我常去怀柔农家院吃饭"), null, 1L)
        )
        // owner 12-13 定案 4：L2 即便 GATED_C，未显式开启 = 0 上行
        assertEquals("", SummaryCompressor.appendix(e, emptySet(), 1L))
        val only = SummaryCompressor.appendix(e, setOf(MemoryKind.TASTE), 1L)
        assertTrue(only.contains("香菜"), only)
        assertFalse(only.contains("农家院"), only)
        assertFalse(only.contains("王老板"), only)
        // 附录要说清"这是压缩要点，不是这轮原话"，否则模型会把"常去"答成"这次要去"
        assertTrue(only.contains("不是这一轮的原话"), only)
    }

    @Test
    fun `NEVER 档的条目永不出附录`() {
        val base = assertNotNull(SummaryCompressor.build(rounds(*filler.toTypedArray(), "我不吃香菜"), null, 1L))
        val never = base.copy(egress = MemoryEgress.NEVER)
        assertEquals("", SummaryCompressor.appendix(never, MemoryKind.entries.toSet(), 1L))
    }

    @Test
    fun `久未使用只沉底不自动删，且只管住 L3 那种 UNTIL_DELETED`() {
        val rolling = assertNotNull(SummaryCompressor.build(rounds(*filler.toTypedArray(), "我不吃香菜"), null, 1L))
        assertFalse(SummaryCompressor.isStale(rolling, rolling.createdAtMs + SummaryCompressor.STALE_MS * 3))
        val profile = rolling.copy(retention = MemoryRetention.UNTIL_DELETED, lastUsedAtMs = 0L)
        assertFalse(SummaryCompressor.isStale(profile, profile.createdAtMs + SummaryCompressor.STALE_MS / 2))
        assertTrue(SummaryCompressor.isStale(profile, profile.createdAtMs + SummaryCompressor.STALE_MS * 2))
        // 沉底的判据是"最后一次真的被用过"，用过就不算久未使用
        val used = profile.copy(lastUsedAtMs = profile.createdAtMs + SummaryCompressor.STALE_MS * 2)
        assertFalse(SummaryCompressor.isStale(used, used.lastUsedAtMs + 1_000L))
    }

    @Test
    fun `structured 编解码一轮往返，坏数据当作没有而不是全放行`() {
        val facts = listOf(
            MemoryFact(MemoryKind.FREQUENT_PLACE, "怀柔农家院", "t3"),
            MemoryFact(MemoryKind.TASTE, "香菜", "t5"),
        )
        assertEquals(facts, SummaryCompressor.decodeFacts(SummaryCompressor.encodeFacts(facts)))
        assertTrue(SummaryCompressor.decodeFacts(null).isEmpty())
        assertTrue(SummaryCompressor.decodeFacts("{不是 JSON").isEmpty())
        // 认不出的 kind 整条丢掉：悄悄放行等于给未来的字段开了后门
        assertTrue(SummaryCompressor.decodeFacts("""{"facts":[{"kind":"FUTURE_FIELD","text":"x","turn":"t1"}]}""").isEmpty())
    }
}
