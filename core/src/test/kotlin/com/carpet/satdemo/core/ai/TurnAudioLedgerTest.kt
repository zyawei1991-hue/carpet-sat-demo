package com.carpet.satdemo.core.ai

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * 长答音频账本：seq 接续 + 满轮换号。
 * 背景：固件单轮 `total` 硬上限 2 MB（64 秒），越线整段丢 —— 故事这种 5~12 句连播
 * 不换轮必被腰斩（12-10 现场实报「故事讲两句就停」）。账本的职责就是让每个子轮
 * 都压在保守线内，且换轮永远发生在推帧之前。
 */
class TurnAudioLedgerTest {

    /** 换轮线（1.6 MB）和一句的量级（20 秒 ≈ 640 KB）就地取数，别在测试里散魔法数 */
    private val safe = AudioChunks.SAFE_TURN_BYTES

    @Test
    fun `首句从零起账，不换轮`() {
        val book = TurnAudioLedger("t-1")
        assertEquals("t-1", book.beginSentence(640_000))
        assertFalse(book.rolledOver)
        assertEquals(0, book.seqStart)
        assertEquals(0, book.bytesBefore)
    }

    @Test
    fun `同轮各句 seq 接续、字节累计`() {
        val book = TurnAudioLedger("t-1")
        book.beginSentence(640_000)
        book.account(frames = 10, bytes = 640_000)
        assertEquals("t-1", book.beginSentence(640_000))
        assertFalse(book.rolledOver, "1.28 MB 还在线内，不该换轮")
        assertEquals(10, book.seqStart, "第二句的 seq 要从第一句断的地方接着数")
        assertEquals(640_000, book.bytesBefore, "total 是整轮累计，不是每句各报各的")
    }

    @Test
    fun `越过保守线就换轮，新轮从零起账`() {
        val book = TurnAudioLedger("t-1")
        book.beginSentence(1_200_000)
        book.account(frames = 20, bytes = 1_200_000)
        // 再推 640 KB 会到 1.84 MB，越过 1.6 MB 保守线 → 这句必须整句落在新轮上
        val id = book.beginSentence(640_000)
        assertTrue(book.rolledOver)
        assertEquals("t-1-c1", id)
        assertEquals(0, book.seqStart, "换轮后 seq 从 0 重新数（屏按 turn_id 对账，新轮新账）")
        assertEquals(0, book.bytesBefore)
    }

    @Test
    fun `贴线不换轮`() {
        val book = TurnAudioLedger("t-1")
        book.beginSentence(safe - 700_000)
        book.account(frames = 5, bytes = safe - 700_000)
        book.beginSentence(700_000)
        assertFalse(book.rolledOver, "恰好压线（≤ SAFE）不换：换轮有停顿代价，能不换就不换")
    }

    @Test
    fun `故事连播多句换号依次递增`() {
        val book = TurnAudioLedger("t-9")
        // 每句 900 KB：第一句 t-9；第二句 1.8 MB 越线 → t-9-c1；第三句在新轮再越线 → t-9-c2
        assertEquals("t-9", book.beginSentence(900_000))
        book.account(15, 900_000)
        assertEquals("t-9-c1", book.beginSentence(900_000))
        assertTrue(book.rolledOver)
        book.account(15, 900_000)
        assertEquals("t-9-c2", book.beginSentence(900_000))
        assertTrue(book.rolledOver)
        assertEquals(0, book.seqStart)
    }

    @Test
    fun `本机落点的句子不动账（bytes null 不触发换轮）`() {
        val book = TurnAudioLedger("t-1")
        book.beginSentence(1_500_000)
        book.account(24, 1_500_000)
        assertEquals("t-1", book.beginSentence(null), "这句不走屏，换不换轮轮不到它说话")
        assertTrue(book.rolledOver.not())
    }

    @Test
    fun `millisOf 按 16k 单声道 s16le 折算`() {
        assertEquals(1_000L, AudioChunks.millisOf(32_000), "32 KB = 1 秒")
        assertEquals(0L, AudioChunks.millisOf(0))
        assertEquals(2_500L, AudioChunks.millisOf(80_000))
    }
}
