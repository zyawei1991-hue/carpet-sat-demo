package com.carpet.satdemo.core.memory

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * 全量原文第一批的 core 形状面（owner 12-17 拍板，台账 reczz28dbAZs4wq1）。
 * 落盘面（真 Room + 覆盖安装迁移）在 app 的 MemoryStoreTest；这里只证形状与纪律：
 * 一条=一轮、每轮标签、speaker 只是标注、红线原值不入库、只沉底不自动删、单条删/全清。
 */
class FullTurnTest {

    private fun ledger() = MemoryLedger(InMemoryMemoryStore(), nowMs = { 1_700_000_000_000L })

    @Test
    fun `一条一轮：问句先落答句补同一行，标签就地钉死`() {
        val l = ledger()
        val q = l.recordFullTurn(
            turnId = "t1", isQuestion = true, rawText = "我常去怀柔农家院吃饭",
            createdAtMs = 1_700_000_000_000L, scene = "family",
            speaker = Speaker.adult, origin = "phone",
        )!!
        assertEquals("t1", q.turnId)
        assertEquals("我常去怀柔农家院吃饭", q.question)
        assertNull(q.answer)
        assertEquals("family", q.scene)
        assertEquals(Speaker.adult, q.speaker)     // 说话人标注写进去了
        assertEquals("phone", q.origin)
        assertEquals(1, l.fullTurnCount)

        val a = l.recordFullTurn(
            turnId = "t1", isQuestion = false, rawText = "好，记住了",
            createdAtMs = 1_700_000_001_000L, scene = "family",
            speaker = Speaker.ai, origin = "phone",
        )!!
        assertEquals(q.turnId, a.turnId)
        assertEquals("好，记住了", a.answer)
        assertEquals(Speaker.adult, a.speaker)     // 答句补进来，不覆盖那一轮的说话人标注
        assertEquals(1, l.fullTurnCount)           // 仍是一行，没裂成两条
    }

    @Test
    fun `dayKey 从产生时刻换算，不是写入刻现补`() {
        val l = ledger()
        val row = l.recordFullTurn(
            turnId = "t2", isQuestion = true, rawText = "你好",
            createdAtMs = 1_700_000_000_000L, scene = null,
            speaker = Speaker.adult, origin = "phone",
        )!!
        assertEquals(FullTurn.dayKeyOf(1_700_000_000_000L), row.dayKey)
        assertEquals(1_700_000_000_000L, row.createdAtMs)
    }

    @Test
    fun `C4 红线：凭据健康轨迹换占位、车牌掩码，原值一个字都不进库`() {
        val l = ledger()
        l.recordFullTurn("t3", true, "我的 key 是 sk-abcdefgh12345678", 1L, "assistant", Speaker.adult, "phone")
        l.recordFullTurn("t4", true, "我血压 130/85 有点高", 2L, "assistant", Speaker.adult, "phone")
        l.recordFullTurn("t5", true, "住在红螺路18号", 3L, "assistant", Speaker.adult, "phone")
        l.recordFullTurn("t6", true, "车牌是沪A12345，明天用车", 4L, "assistant", Speaker.adult, "phone")
        val rows = l.fullTurns.value
        val blob = rows.joinToString("\n") { it.question + (it.answer ?: "") }
        assertFalse(blob.contains("sk-abcdefgh12345678"), "凭据原值进了 memory_turn")
        assertFalse(blob.contains("130/85"), "健康数值原值进了 memory_turn")
        assertFalse(blob.contains("红螺路18号"), "精确门牌进了 memory_turn")
        assertFalse(blob.contains("沪A12345"), "车牌原值进了 memory_turn")
        assertTrue(blob.contains("沪A·****5") || blob.contains(MemoryRedlines.MEMORY_PLACEHOLDER) || rows.any { it.redacted })
        rows.filter { it.turnId in setOf("t3", "t4", "t5") }.forEach {
            assertEquals(MemoryRedlines.MEMORY_PLACEHOLDER, it.question)
            assertTrue(it.redacted)
        }
    }

    @Test
    fun `STUB 之外真实轮次恒 USER_EXPLICIT，敏感轮标 SENSITIVE`() {
        val l = ledger()
        val clean = l.recordFullTurn("t7", true, "今天天气不错", 1L, "assistant", Speaker.adult, "phone")!!
        val dirty = l.recordFullTurn("t8", true, "密钥是 abcdefgh123456", 2L, "assistant", Speaker.adult, "phone")!!
        assertEquals(MemorySource.USER_EXPLICIT.name, clean.source)
        assertFalse(clean.redacted)
        assertEquals(MemorySensitivity.PERSONAL.name, clean.sensitivity)
        assertTrue(dirty.redacted)
        assertEquals(MemorySensitivity.SENSITIVE.name, dirty.sensitivity)
    }

    @Test
    fun `C5-A 只沉底不自动删：没有 trim，条数只增；单条删与全清都要显式调`() {
        val l = ledger()
        repeat(5) { l.recordFullTurn("x$it", true, "第 $it 轮", it.toLong(), null, Speaker.adult, "phone") }
        assertEquals(5, l.fullTurnCount)         // 没有窗口淘汰，5 轮全在
        assertTrue(l.deleteFullTurn("x2"))
        assertEquals(4, l.fullTurnCount)
        assertFalse(l.deleteFullTurn("x2"))       // 删第二次返回 false
        l.clearFullTurns()
        assertEquals(0, l.fullTurnCount)
    }

    @Test
    fun `A-1 级联：clearAll 把全量原文连同 L2 L3 一起清（不留只清一半的缝）`() {
        val l = ledger()
        l.recordFullTurn("y1", true, "叫我王老板", 1L, null, Speaker.adult, "phone")
        l.recordFullTurn("y2", true, "我不吃香菜", 2L, null, Speaker.adult, "phone")
        l.mergeProfile(listOf(ProfileExtractor.ProfileFact(MemoryKind.FORM_OF_ADDRESS, "王老板", "y1")))
        assertEquals(2, l.fullTurnCount)
        l.clearAll()
        assertEquals(0, l.fullTurnCount)
        assertEquals(0, l.profileCount)
        assertNull(l.current())
    }

    @Test
    fun `C4-B speaker 只是标注：不存在按 speaker 拦上行的路径`() {
        // 上行判据只认 allowed + kidsFacing（域），没有 speaker 参数 —— 结构性事实，编译期钉死。
        val l = ledger()
        val a = l.recordFullTurn("a", true, "您好", 1L, "family", Speaker.child, "phone")!!
        val b = l.recordFullTurn("b", true, "您好", 2L, "family", Speaker.adult, "phone")!!
        assertEquals(Speaker.child, a.speaker)
        assertEquals(Speaker.adult, b.speaker)
        // 两条只是标签不同，上行路径 appendixFor(allowed, kidsFacing) 根本不接受 speaker
        assertEquals("", l.appendixFor(emptySet(), kidsFacing = true))
        assertEquals(a.speaker != b.speaker, true)
    }
}
