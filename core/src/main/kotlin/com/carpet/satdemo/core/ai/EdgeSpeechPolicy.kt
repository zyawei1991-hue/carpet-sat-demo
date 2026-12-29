package com.carpet.satdemo.core.ai

/**
 * Edge 免费口稳态策略（台账 reczz28r03bEWmMy）：节流 + 指数退避重试。
 *
 * 背景：Azure 订阅级 401 失效后 Edge 免费口升主声源，长回复（10 句+）逐句连发时
 * 会撞 429/限流。原来的实现是「失败就立刻重一次、再失败退百度」，一撞限流整句就跌
 * 到百度（来源格从 edge 变 baidu，听感换声），再差就跌本机引擎。
 *
 * 两条机制：
 * 1. **请求节流**：相邻两趟 Edge 请求之间至少留 [baseGapMs]，撞到限流时自适应翻倍
 *    到 [maxGapMs]；连续成功再缓慢回落。对 10 句以上的连续合成，这是「别自己把口子打爆」。
 * 2. **失败指数退避**：[backoffBaseMs] 起倍增至 [backoffCapMs]，最多 [maxAttempts] 趟；
 *    服务端显式限流（429 / rate limit）再多给一档退避。整轮一句失败不许停，由上层
 *    ScreenVoice 的逐句循环继续往下念（按下一条的节拍走）。
 *
 * 时钟和睡眠都可注入，所以退避/节流时序全部由纯 JVM 单测钉死，不依赖真网络也不靠 sleep 蒙。
 */
class EdgeSpeechPolicy(
    private val sleep: (Long) -> Unit = { Thread.sleep(it) },
    private val nowMs: () -> Long = { System.currentTimeMillis() },
    val baseGapMs: Long = 350L,
    val maxGapMs: Long = 3_000L,
    val backoffBaseMs: Long = 250L,
    val backoffCapMs: Long = 2_000L,
    val maxAttempts: Int = 4,
) {
    /** 一次合成的观测结果 */
    data class Attempt<T>(
        val value: T?,
        /** 服务端明确限流（429 / rate limited / quota），需要更长退避 */
        val rateLimited: Boolean = false,
    )

    data class Stats(
        val gapMs: Long,
        val requests: Int,
        val retries: Int,
        val rateLimitHits: Int,
        val throttleWaitsMs: Long,
        val backoffWaitsMs: Long,
        val successes: Int,
        val failures: Int,
    )

    @Volatile
    private var gapMs = baseGapMs
    private var lastRequestAtMs = 0L
    private var requests = 0
    private var retries = 0
    private var rateLimitHits = 0
    private var throttleWaitsMs = 0L
    private var backoffWaitsMs = 0L
    private var successes = 0
    private var failures = 0

    fun stats(): Stats = synchronized(this) {
        Stats(gapMs, requests, retries, rateLimitHits, throttleWaitsMs, backoffWaitsMs, successes, failures)
    }

    /** 只用于工程页/单测复位自适应窗口，不动节流下限 */
    fun resetStats() = synchronized(this) {
        gapMs = baseGapMs
        lastRequestAtMs = 0L
        requests = 0
        retries = 0
        rateLimitHits = 0
        throttleWaitsMs = 0L
        backoffWaitsMs = 0L
        successes = 0
        failures = 0
    }

    /**
     * 跑一趟合成：先等节流窗口，再逐次尝试，失败按指数退避。
     * 返回第一个非空结果；全失败返回 null。
     */
    fun <T> run(attempt: (attemptIndex: Int) -> Attempt<T>): T? = synchronized(this) {
        var backoff = backoffBaseMs
        for (i in 0 until maxAttempts) {
            // 节流：任何一趟（含重试）出队前都要守最小间隔，避免重试本身变成连发
            val wait = if (lastRequestAtMs == 0L) 0L
            else (gapMs - (nowMs() - lastRequestAtMs)).coerceAtLeast(0L)
            if (wait > 0L) {
                throttleWaitsMs += wait
                sleep(wait)
            }
            lastRequestAtMs = nowMs()
            requests++
            val res = attempt(i)
            if (res.value != null) {
                successes++
                // 连续成功后自适应窗口缓慢回落到下限
                gapMs = maxOf(baseGapMs, gapMs * 3 / 4)
                return@synchronized res.value
            }
            if (res.rateLimited) {
                rateLimitHits++
                // 撞限流：把节流窗口翻倍，给后面那些句子留出余量
                gapMs = minOf(maxGapMs, maxOf(baseGapMs, gapMs * 2))
                backoff = minOf(backoffCapMs, backoff * 2)
            }
            if (i + 1 < maxAttempts) {
                retries++
                val pause = minOf(backoffCapMs, backoff)
                backoffWaitsMs += pause
                sleep(pause)
                backoff = minOf(backoffCapMs, backoff * 2)
            }
        }
        failures++
        null
    }

    /**
     * 从 WebSocket 关闭原因/异常文本里认限流。只做保守匹配，不把普通断网误判成限流。
     */
    fun isRateLimit(reason: String?): Boolean {
        if (reason.isNullOrBlank()) return false
        val r = reason.lowercase()
        return r.contains("429") || r.contains("rate limit") || r.contains("too many") ||
            r.contains("quota") || r.contains("throttl")
    }
}
