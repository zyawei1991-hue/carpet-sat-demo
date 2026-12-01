package com.carpet.satdemo.core.ai

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * 称法本身的自证：一致率、判停延迟、误判收口这三样算得对不对。
 * 这里的数据是**合成的**，只证明骨架没算错，**不是车内结论** —— 结论要等 in-car.tsv 填上真录的轮次。
 */
class TurnCompletionHarnessTest {

    private val gate = TimeGateTurnAnalyzer(tailSilenceMs = 700L)

    @Test
    fun `说完了的轮次被收到口，延迟就是尾静音那一档`() {
        val s = TurnSample(id = "c1", wantClosed = true, speechMs = 1_800L, observeMs = 2_000L)
        val o = TurnCompletionHarness.replay(s, gate)
        assertTrue(o.agreed, "说完 1.8s、尾静音 700ms，该收到口")
        assertEquals(680L, o.judgeLatencyMs, "80ms 一格，尾静音 700ms 落在 2480ms 收口")
        assertFalseish(o.missingRecording)
    }

    @Test
    fun `句中喘口气不该被当成说完`() {
        val s = TurnSample(id = "i1", wantClosed = false, speechMs = 2_000L, observeMs = 200L, midPauseMs = 500L)
        val o = TurnCompletionHarness.replay(s, gate)
        assertTrue(o.agreed, "停顿只有 500ms，尾静音闸在 700ms，不该误判")
        assertEquals(null, o.firedAtMs)
    }

    @Test
    fun `尾静音闸调得比句中停顿还短，就该称出误判（这条证明称法能抓错）`() {
        val twitchy = TimeGateTurnAnalyzer(tailSilenceMs = 300L)
        val s = TurnSample(id = "i2", wantClosed = false, speechMs = 2_000L, observeMs = 200L, midPauseMs = 500L)
        val o = TurnCompletionHarness.replay(s, twitchy)
        assertEquals(false, o.agreed)
        assertTrue((o.firedAtMs ?: -1L) in 1_000L..1_250L, "误判该落在句中停顿里（750–1250ms），实称 fired=${o.firedAtMs}")
    }

    /** 语义路：人声一停满 200ms 就收（比尾静音 700ms 快），或在 1200ms 处瞎收（抢答） */
    private fun semanticClosingAt(ms: Long) = object : TurnAnalyzer {
        override fun appendAudio(pcm: ByteArray, isSpeech: Boolean, nowMs: Long) =
            if (nowMs >= ms) TurnState.CLOSED else TurnState.OPEN

        override fun analyzeEndOfTurn(nowMs: Long) = TurnState.OPEN
        override fun clear() {}
    }

    @Test
    fun `语义路在人声段里就收口 = 抢答，称法必须判它不一致`() {
        val two = TwoPathTurnAnalyzer(semanticClosingAt(1_200L), TimeGateTurnAnalyzer(tailSilenceMs = 700L))
        val s = TurnSample(id = "c2", wantClosed = true, speechMs = 1_800L, observeMs = 2_000L)
        val o = TurnCompletionHarness.replay(s, two)
        assertEquals(1_200L, o.firedAtMs)
        assertEquals(false, o.agreed, "1.2s 就收口，可用户说到 1.8s —— 这就是「我还没说完它抢答」")
        assertEquals("SEMANTIC", o.decider, "现场要能分清是谁判的")
        assertTrue(TurnCompletionHarness.report(listOf(s to o)).contains("1 条被提前收口"))
    }

    @Test
    fun `语义路在真说完之后先收口，判停延迟短于纯时间路且算一致`() {
        val two = TwoPathTurnAnalyzer(semanticClosingAt(2_000L), TimeGateTurnAnalyzer(tailSilenceMs = 700L))
        val s = TurnSample(id = "c3", wantClosed = true, speechMs = 1_800L, observeMs = 2_000L)
        val o = TurnCompletionHarness.replay(s, two)
        assertTrue(o.agreed)
        assertEquals(200L, o.judgeLatencyMs, "比尾静音那一路快了 480ms")
        assertEquals("SEMANTIC", o.decider)
        assertEquals(680L, TurnCompletionHarness.replay(s, gate).judgeLatencyMs, "同一条样本纯靠时间要等到 2480ms")
    }

    @Test
    fun `TSV 认注释、认表头、认缺列的宽容，但 label 写错必须炸`() {
        val rows = TurnCompletionHarness.parse(
            listOf(
                "# 这是注释",
                "id\tlabel\tspeech_ms\tobserve_ms",
                "a\tcomplete\t1500\t2000\t0\t\t说一句找钥匙",
                "b\tincomplete\t2200\t400\t600\t/tmp/x.wav",
            )
        )
        assertEquals(2, rows.size)
        assertEquals("说一句找钥匙", rows[0].note)
        assertTrue(rows[1].wantClosed == false && rows[1].midPauseMs == 600L)
        assertThrowsAny { TurnCompletionHarness.parse(listOf("c\tsorted\t1\t1")) }
        assertThrowsAny { TurnCompletionHarness.parse(listOf("c\tcomplete\t1")) }
    }

    @Test
    fun `没有样本时如实写未称，不许报出一个看起来像结论的数`() {
        val r = TurnCompletionHarness.report(emptyList())
        assertTrue(r.contains("未称"), r)
    }

    @Test
    fun `车内真录那批：文件在就读，没录就跳过（跳过不算通过）`() {
        val lines = runCatching {
            requireNotNull(javaClass.classLoader.getResourceAsStream("turn_completion/in-car.tsv"))
                .reader(Charsets.UTF_8).readLines()
        }.getOrElse { emptyList() }
        val samples = TurnCompletionHarness.parse(lines)
        if (samples.isEmpty()) {
            println("in-car.tsv 还没有样本 —— 判停这条**未称**，先按 docs/PIPECAT-EVAL-2026-12-01.md §8 录 20–30 条车内轮次")
            return
        }
        val report = TurnCompletionHarness.report(samples.map { it to TurnCompletionHarness.replay(it, gate) })
        println(report)
    }

    private fun assertFalseish(v: Boolean) = assertTrue(!v, "期望 false，实得 true")

    private fun assertThrowsAny(block: () -> Unit) {
        val threw = try { block(); false } catch (_: Throwable) { true }
        assertTrue(threw, "这种输入必须炸，不能悄悄吞掉")
    }
}
