package com.carpet.satdemo.core.ai

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * 单③ Edge 限流兜底加固：节流 + 指数退避的纯 JVM 时序验证（台账 reczz28r03bEWmMy）。
 * 虚拟时钟 + 睡眠采集，不靠真 sleep，也不碰网络。
 */
class EdgeSpeechPolicyTest {
    private class Clock {
        var now = 1_000L
        val sleeps = mutableListOf<Long>()
        fun advance() { now += sleeps.sum() }
    }

    private fun policy(clock: Clock) = EdgeSpeechPolicy(
        sleep = { clock.sleeps.add(it); clock.now += it },
        nowMs = { clock.now },
        baseGapMs = 350L,
        maxGapMs = 3_000L,
        backoffBaseMs = 250L,
        backoffCapMs = 2_000L,
        maxAttempts = 4,
    )

    @Test
    fun `连续 12 句每句之间都守最小节流间隔`() {
        val clock = Clock()
        val p = policy(clock)
        repeat(12) { i ->
            val out = p.run { EdgeSpeechPolicy.Attempt("句$i".toByteArray()) }
            assertEquals("句$i".toByteArray().toList(), out?.toList())
        }
        val st = p.stats()
        assertEquals(12, st.requests)
        assertEquals(0, st.retries)
        assertEquals(0, st.failures)
        // 第一趟不等，之后 11 趟每趟至少 350ms
        assertEquals(11 * 350L, st.throttleWaitsMs)
        assertTrue("长回复请求节流应生效") { st.throttleWaitsMs >= 11 * p.baseGapMs }
    }

    @Test
    fun `临时失败按指数退避重试成功 整句不跌本机`() {
        val clock = Clock()
        val p = policy(clock)
        var calls = 0
        val out = p.run {
            calls++
            EdgeSpeechPolicy.Attempt(if (calls >= 3) "ok".toByteArray() else null)
        }
        assertEquals("ok".toByteArray().toList(), out?.toList())
        assertEquals(3, calls)
        assertEquals(2, p.stats().retries)
        assertEquals(250L + 500L, p.stats().backoffWaitsMs)
        // 退避睡眠已经把请求间隔撑到 250/500ms，节流只补足到 350ms 的部分（不重复等待）：
        // 第 2 趟补 100ms，第 3 趟 500ms 已超过 350ms 不再等
        assertEquals(100L, p.stats().throttleWaitsMs)
        assertEquals(1, p.stats().successes)
    }

    @Test
    fun `429 限流拉大节流窗口并加倍退避 上限不失控`() {
        val clock = Clock()
        val p = policy(clock)
        // 首趟成功后立刻撞 429：节流窗口 350 -> 700，退避 250 -> 500 -> 1000
        p.run { EdgeSpeechPolicy.Attempt("warm".toByteArray()) }
        var calls = 0
        val out = p.run {
            calls++
            if (calls == 1) EdgeSpeechPolicy.Attempt(null, rateLimited = true)
            else EdgeSpeechPolicy.Attempt("recovered".toByteArray())
        }
        assertEquals("recovered".toByteArray().toList(), out?.toList())
        assertEquals(2, calls)
        assertEquals(1, p.stats().rateLimitHits)
        assertTrue("撞限流后节流窗口必须比下限大") { p.stats().gapMs > p.baseGapMs }
        // 429 那趟退避 500ms（250 加一档），节流窗口 350→700 再按成功回落到 525
        assertEquals(500L, p.stats().backoffWaitsMs)
        // 后续连续成功后窗口缓慢回落，但不低于下限
        repeat(6) { p.run { EdgeSpeechPolicy.Attempt("s".toByteArray()) } }
        assertEquals(p.baseGapMs, p.stats().gapMs)
    }

    @Test
    fun `全失败止于 maxAttempts 上限 统计如实`() {
        val clock = Clock()
        val p = policy(clock)
        var calls = 0
        val out = p.run {
            calls++
            EdgeSpeechPolicy.Attempt(null, rateLimited = calls == 1)
        }
        assertNull(out)
        assertEquals(4, calls)
        assertEquals(3, p.stats().retries)
        assertEquals(1, p.stats().rateLimitHits)
        assertEquals(1, p.stats().failures)
        // 退避 500 + 1000 + 2000（上限 2000）
        assertEquals(3_500L, p.stats().backoffWaitsMs)
    }

    @Test
    fun `限流识别不把普通断网误判成 429`() {
        val p = policy(Clock())
        assertTrue(p.isRateLimit("close=1008 reason=429 Too Many Requests"))
        assertTrue(p.isRateLimit("service rate limit exceeded"))
        assertTrue(p.isRateLimit("quota exhausted"))
        assertFalse(p.isRateLimit("connect-timeout"))
        assertFalse(p.isRateLimit("close=1006"))
        assertFalse(p.isRateLimit(null))
    }
}
