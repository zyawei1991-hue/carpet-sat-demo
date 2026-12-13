package com.carpet.satdemo.core.memory

import com.carpet.satdemo.core.ai.ReplySource
import com.carpet.satdemo.core.ai.Turn
import com.carpet.satdemo.core.ai.TurnFrom
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * 摘要**状态机**：触发、落库、逐条开启、作废（不跨窗）、清空级联（A-1 的记忆这一刀）。
 * 这里用内存档 [InMemoryMemoryStore]，与 app 侧 Room 实现同一套接口（形状照 TurnStore 那条接缝）。
 */
class MemoryLedgerTest {

    private fun rounds(texts: List<String>, from: Int = 1) =
        texts.mapIndexed { i, t ->
            listOf(
                Turn(TurnFrom.Me, t, ReplySource.LocalRule, turnId = "t${from + i}"),
                Turn(TurnFrom.Ai, "好的", ReplySource.Model, turnId = "t${from + i}"),
            )
        }.flatten()

    private val filler = listOf("嗯嗯", "对呀", "行吧", "好的", "是啊", "知道了", "没问题")

    @Test
    fun `满十轮压一次，落库并且 StateFlow 跟着换`() {
        val store = InMemoryMemoryStore()
        val notes = mutableListOf<String>()
        val ledger = MemoryLedger(store, log = { notes.add(it) }, nowMs = { 1_000L })
        assertNull(ledger.current())

        val first = ledger.onTurns(rounds(filler + listOf("叫我王老板", "我不吃香菜", "我常去怀柔农家院吃饭")))
        assertNotNull(first)
        assertEquals(first, ledger.current())
        assertEquals(first, store.latestSummary())
        assertEquals(first, ledger.summary.value)
        assertTrue(notes.any { it.contains("压出摘要") }, notes.toString())

        // 同一窗口再触发一次（时间线还会变）：没满下一个十轮就什么都不做
        assertNull(ledger.onTurns(rounds(filler + listOf("叫我王老板", "我不吃香菜", "我常去怀柔农家院吃饭"))))
    }

    @Test
    fun `第二个十轮换新摘要，库里始终只留一条`() {
        val store = InMemoryMemoryStore()
        val ledger = MemoryLedger(store, nowMs = { 2_000L })
        // 宿主传的是**整条时间线**（App 侧订阅 ConversationLog.turns），不是"这一窗"
        val window1 = rounds(filler + listOf("叫我王老板", "我不吃香菜", "我常去怀柔农家院吃饭"))
        val first = assertNotNull(ledger.onTurns(window1))
        val window2 = window1 + rounds(
            listOf("我一般加95号", "周末喜欢停在万象城", "行", "好", "嗯", "对", "是", "啊", "OK", "没问题"), from = 11
        )
        val second = assertNotNull(ledger.onTurns(window2))
        assertEquals(first.id, second.supersedes)
        assertEquals(second, store.latestSummary())
        // 契约 §4.1「最多留 1 条」：新的进来，被取代的那条不许还躺在库里
        assertEquals(1, store.summaryRowCount)
        assertTrue(store.summaryRowCount <= 1)
    }

    @Test
    fun `抽不到要点时轮数照样前进，日志里能和没满十轮分开`() {
        val store = InMemoryMemoryStore()
        val notes = mutableListOf<String>()
        val ledger = MemoryLedger(store, log = { notes.add(it) })
        assertNull(ledger.onTurns(rounds(List(10) { "嗯嗯" })))
        assertNull(store.latestSummary())
        assertTrue(notes.any { it.contains("没提取到可用要点") }, notes.toString())
        // 下一轮不许因为"这次没抽到"就立刻重试空抽
        assertTrue(notes.none { it.contains("满 11") }, notes.toString())
    }

    @Test
    fun `默认档不带附录，开启后才带并且盖使用时间`() {
        val store = InMemoryMemoryStore()
        var now = 1_000L
        val ledger = MemoryLedger(store, nowMs = { now })
        val e = assertNotNull(ledger.onTurns(rounds(filler + listOf("叫我王老板", "我不吃香菜", "我常去怀柔农家院吃饭"))))
        assertEquals(0L, e.lastUsedAtMs)
        assertEquals("", ledger.appendixFor(emptySet()))
        now = 5_000L
        assertTrue(ledger.appendixFor(setOf(MemoryKind.TASTE)).contains("香菜"))
        assertEquals(5_000L, assertNotNull(store.latestSummary()).lastUsedAtMs)
        // 没带出去就不算"被用过"
        assertEquals("", ledger.appendixFor(emptySet()))
        assertEquals(5_000L, store.latestSummary()?.lastUsedAtMs)
    }

    @Test
    fun `儿童域在听时一个字都不上行，开关全开也不行`() {
        val store = InMemoryMemoryStore()
        var now = 1_000L
        val ledger = MemoryLedger(store, nowMs = { now })
        val all = MemoryKind.entries.toSet()
        assertNotNull(ledger.onTurns(rounds(filler + listOf("叫我王老板", "我不吃香菜", "我常去怀柔农家院吃饭"))))
        // 红线①（域批 0 §8-4「儿童域不上行」）：传进来的布尔由 `Domain.isKidsFacing(滞回道)` 算，
        // 判据只有一处，这里钉的是"它为 true 时开关全开也带不出去、并且不算被用过"
        now = 2_000L
        assertEquals("", ledger.appendixFor(all, kidsFacing = true))
        // 拦的是上行，不是台账：摘要还在，家底页还列得出，也还删得掉
        assertNotNull(ledger.current())
        assertEquals(0L, assertNotNull(store.latestSummary()).lastUsedAtMs)
        now = 3_000L
        assertTrue(ledger.appendixFor(all, kidsFacing = false).contains("香菜"))
        assertEquals(3_000L, assertNotNull(store.latestSummary()).lastUsedAtMs)
    }

    @Test
    fun `新开话题作废摘要，上一个话题的要点不许跨窗`() {
        val store = InMemoryMemoryStore()
        val ledger = MemoryLedger(store, log = {}, nowMs = { 1L })
        assertNotNull(ledger.onTurns(rounds(filler + listOf("叫我王老板", "我不吃香菜", "我常去怀柔农家院吃饭"))))
        val withTaste = ledger.appendixFor(MemoryKind.entries.toSet())
        assertTrue(withTaste.isNotEmpty())
        ledger.invalidate("新开话题", atRounds = 10)
        assertNull(ledger.current())
        assertNull(store.latestSummary())
        assertEquals("", ledger.appendixFor(MemoryKind.entries.toSet()))
        // 基线是"此刻这 10 轮"：全量时间线继续喂（宿主每次都传整条），旧轮数不许再触发一次压缩
        assertNull(ledger.onTurns(rounds(listOf("嗯嗯"), from = 11)))
    }

    @Test
    fun `新开话题后满十个新轮才再压，旧那批要点不复活`() {
        val store = InMemoryMemoryStore()
        val ledger = MemoryLedger(store, log = {}, nowMs = { 1L })
        val window1 = rounds(filler + listOf("叫我王老板", "我不吃香菜", "我常去怀柔农家院吃饭"))
        assertNotNull(ledger.onTurns(window1))
        ledger.invalidate("新开话题", atRounds = SummaryCompressor.roundsOf(window1))
        // 现场就是这么翻车的：台账留着，时间线立刻又变一次。归零的写法在这里原地复活上一条摘要
        assertNull(ledger.onTurns(window1))
        val window2 = window1 + rounds(
            listOf("我一般加95号", "周末喜欢停在万象城", "行", "好", "嗯", "对", "是", "啊", "OK", "没问题"), from = 11
        )
        val next = assertNotNull(ledger.onTurns(window2))
        assertTrue(next.supersedes == null, "新摘要要接着往下数，不是把旧那份还回来：$next")
        assertTrue(ledger.appendixFor(MemoryKind.entries.toSet()).isNotEmpty())
    }

    @Test
    fun `清空级联一次收干净 L2 与 L3（A-1 的记忆这一刀）`() {
        val seed = listOf(
            MemoryEntry(
                id = "L2_SUMMARY/FACT_SUMMARY/aaaa0000", layer = MemoryLayer.L2_SUMMARY, kind = MemoryKind.FACT_SUMMARY,
                content = "· 忌口/口味：香菜", source = MemorySource.DERIVED, createdAtMs = 1L,
                egress = MemoryEgress.GATED_C, sensitivity = MemorySensitivity.PERSONAL,
                retention = MemoryRetention.ROLLING, redacted = true, visible = true, deletable = true,
            ),
            MemoryEntry(
                id = "L3_PROFILE/TASTE/bbbb0001", layer = MemoryLayer.L3_PROFILE, kind = MemoryKind.TASTE,
                content = "不吃香菜", source = MemorySource.USER_EXPLICIT, createdAtMs = 1L,
                egress = MemoryEgress.NEVER, sensitivity = MemorySensitivity.PERSONAL,
                retention = MemoryRetention.UNTIL_DELETED, redacted = false, visible = true, deletable = true,
            ),
        )
        val store = InMemoryMemoryStore(seed)
        val ledger = MemoryLedger(store, nowMs = { 2L })
        assertEquals(1, store.profileCount())
        assertNotNull(ledger.current())
        ledger.clearAll()
        assertNull(store.latestSummary())
        assertEquals(0, store.profileCount())
        assertNull(ledger.current())
    }

    @Test
    fun `STUB 条目两处都进不去：账本拒收，落库层再兜一次`() {
        val stub = MemoryEntry(
            id = "L2_SUMMARY/FACT_SUMMARY/cccc0002", layer = MemoryLayer.L2_SUMMARY, kind = MemoryKind.FACT_SUMMARY,
            content = "· 常去：演示编造的地点", source = MemorySource.STUB, createdAtMs = 1L,
            egress = MemoryEgress.GATED_C, sensitivity = MemorySensitivity.PERSONAL,
            retention = MemoryRetention.ROLLING, redacted = false, visible = true, deletable = true,
        )
        assertTrue(stub.stub)
        assertFalse(stub.source.real)
        val store = InMemoryMemoryStore()
        store.putSummary(stub)
        assertNull(store.latestSummary(), "演示编造的东西一旦落库，下一轮就以「车主说过」的名义回到 prompt")
        // 即便有人绕过账本直接拿它当当前摘要，附录也不带
        assertEquals("", SummaryCompressor.appendix(stub, MemoryKind.entries.toSet(), 1L))
    }

    @Test
    fun `信封 id 由内容与来源算，同输入同 id`() {
        val a = memoryId(MemoryLayer.L2_SUMMARY, MemoryKind.FACT_SUMMARY, "· 常去：怀柔农家院", listOf("t3"))
        val b = memoryId(MemoryLayer.L2_SUMMARY, MemoryKind.FACT_SUMMARY, "· 常去：怀柔农家院", listOf("t3"))
        val c = memoryId(MemoryLayer.L2_SUMMARY, MemoryKind.FACT_SUMMARY, "· 常去：怀柔农家院", listOf("t4"))
        assertEquals(a, b)
        assertTrue(a.startsWith("L2_SUMMARY/FACT_SUMMARY/"))
        assertEquals(32, a.length)   // 前缀 + sha8（契约 §2 的 id 口径）
        assertTrue(a != c)
    }
}
