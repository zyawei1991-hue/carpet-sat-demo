package com.carpet.satdemo.core.ai

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class TurnAnalyzerTest {

    /** 假实现：按脚本一口一口吐状态，用来称「先到先判」这条规则本身 */
    private class ScriptedTurnAnalyzer(private val script: MutableList<TurnState>) : TurnAnalyzer {
        var calls = 0
        override fun appendAudio(pcm: ByteArray, isSpeech: Boolean, nowMs: Long): TurnState {
            calls++
            return if (script.isEmpty()) TurnState.OPEN else script.removeAt(0)
        }

        override fun analyzeEndOfTurn(nowMs: Long): TurnState = TurnState.OPEN
        override fun clear() { script.clear() }
    }

    private fun chunk(bytes: Int = TurnLimits.CHUNK_BYTES) = ByteArray(bytes) { (it % 97).toByte() }

    @Test
    fun `尾静音到点就判完，没到点就一直等`() {
        val a = TimeGateTurnAnalyzer(tailSilenceMs = 700L)
        assertEquals(TurnState.OPEN, a.appendAudio(chunk(), true, 0L))
        assertEquals(TurnState.OPEN, a.appendAudio(chunk(), true, 800L))
        assertEquals(TurnState.OPEN, a.appendAudio(chunk(), false, 1200L), "静音才 400ms，不该收")
        assertEquals(TurnState.CLOSED, a.analyzeEndOfTurn(1500L), "静音满 700ms，该收了")
    }

    @Test
    fun `没听到人声之前不判完（否则空白段会被当成一句话）`() {
        val a = TimeGateTurnAnalyzer(tailSilenceMs = 200L)
        repeat(50) { assertEquals(TurnState.OPEN, a.appendAudio(chunk(), false, it * 80L)) }
        assertEquals(TurnState.OPEN, a.analyzeEndOfTurn(5_000L))
    }

    @Test
    fun `说到 8 秒硬闸就收，不收半段`() {
        val a = TimeGateTurnAnalyzer(tailSilenceMs = 10_000L)  // 尾静音闸故意拉到不可能到，只剩硬闸
        var t = 0L
        while (t < 7_920L) {
            assertEquals(TurnState.OPEN, a.appendAudio(chunk(), true, t), "一直在说，硬闸之前不该收")
            t += 80L
        }
        assertEquals(TurnState.CLOSED, a.analyzeEndOfTurn(8_000L))
    }

    @Test
    fun `中途喘口气会把尾静音计时推回去，不是从第一秒算`() {
        val a = TimeGateTurnAnalyzer(tailSilenceMs = 700L)
        a.appendAudio(chunk(), true, 0L)
        a.appendAudio(chunk(), false, 500L)
        a.appendAudio(chunk(), true, 600L)          // 又开口了
        assertEquals(TurnState.OPEN, a.analyzeEndOfTurn(1_100L), "离上一次人声才 500ms")
        assertEquals(TurnState.CLOSED, a.analyzeEndOfTurn(1_300L))
    }

    @Test
    fun `语义路先说完了就听语义，来源记成 SEMANTIC`() {
        val semantic = ScriptedTurnAnalyzer(mutableListOf(TurnState.OPEN, TurnState.CLOSED))
        val slow = TimeGateTurnAnalyzer(tailSilenceMs = 700L)
        val two = TwoPathTurnAnalyzer(semantic, slow)
        assertEquals(TurnState.OPEN, two.appendAudio(chunk(), true, 0L))
        assertEquals(TurnState.CLOSED, two.appendAudio(chunk(), false, 80L), "模型说完了，时间路还没到点")
        assertEquals(TwoPathTurnAnalyzer.Decider.SEMANTIC, two.lastDecider)
    }

    @Test
    fun `语义路不吭声时时间路兜底，来源记成 TIMEOUT`() {
        val silent = ScriptedTurnAnalyzer(mutableListOf())     // 模型没起来 / 一直判不完
        val two = TwoPathTurnAnalyzer(silent, TimeGateTurnAnalyzer(tailSilenceMs = 700L))
        two.appendAudio(chunk(), true, 0L)
        two.appendAudio(chunk(), true, 80L)
        assertEquals(TurnState.CLOSED, two.analyzeEndOfTurn(1_500L))
        assertEquals(TwoPathTurnAnalyzer.Decider.TIMEOUT, two.lastDecider)
        assertEquals(2, silent.calls, "两路都要真的被喂到，兜底才不是空话")
    }

    @Test
    fun `两边都判不完时，probable 只是提示不算收口`() {
        val probable = ScriptedTurnAnalyzer(mutableListOf(TurnState.PROBABLE))
        val two = TwoPathTurnAnalyzer(probable, TimeGateTurnAnalyzer(tailSilenceMs = 5_000L))
        assertEquals(TurnState.PROBABLE, two.appendAudio(chunk(), true, 0L))
        assertEquals(TwoPathTurnAnalyzer.Decider.NONE, two.lastDecider)
    }

    @Test
    fun `clear 之后下一轮从零开始，不把上一轮的静音带过来`() {
        val a = TimeGateTurnAnalyzer(tailSilenceMs = 300L)
        a.appendAudio(chunk(), true, 0L)
        assertEquals(TurnState.CLOSED, a.analyzeEndOfTurn(400L))
        a.clear()
        assertEquals(TurnState.OPEN, a.analyzeEndOfTurn(5_000L), "清完再问不该还是 CLOSED")
        assertEquals(TurnState.OPEN, a.appendAudio(chunk(), true, 5_100L))
    }

    @Test
    fun `pre-speech 窗口能算出来，起点前的静音不计进本轮`() {
        val a = TimeGateTurnAnalyzer()
        a.updateVadStartMs(500L)
        assertEquals(500L, a.preSpeechMs(0L))
        assertEquals(0L, a.preSpeechMs(900L), "已经过了 VAD 起点，就是 0")
    }

    @Test
    fun `一块音频 80 毫秒：分块尺寸和屏侧上行那一块必须同源`() {
        val ms = 1000.0 * TurnLimits.CHUNK_BYTES / (AudioChunks.SAMPLE_RATE * 2)
        assertEquals(80L, ms.toLong())
        assertTrue(TurnLimits.MAX_SEGMENT_MS / ms.toInt().toLong() == 100L, "8 秒正好是屏侧那 100 帧")
    }
}
