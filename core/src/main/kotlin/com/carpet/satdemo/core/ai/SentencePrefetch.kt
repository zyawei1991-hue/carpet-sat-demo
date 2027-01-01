package com.carpet.satdemo.core.ai

import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executor
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** 一句的云端合成结果：MP3 字节 + 这一句自己的来源格（避免并行预流水串了 `lastSource`） */
data class SynthAudio(val mp3: ByteArray, val source: String)

/** 合成器抽象：App 侧接 NetVoice，单测接可控假源（不依赖 Android / 真网络） */
fun interface SentenceSynthesizer {
    fun synthesize(text: String): SynthAudio?
}

/**
 * 长答语音预流水（pos 1639 / 12-30 owner 拍 B 方案）：
 * 当前句推屏并按节拍播放期间，后台前瞻合成后续 [lookahead] 句，消除句边界的合成空窗。
 *
 * 屏侧 2 MB / 64 秒缓冲吃得下，但「下一句合成完才发」那 1~2 秒的空窗只有 App 能消：
 * 发送侧原本是 `fetch(第 i 句) → 推屏 → pacer(播完这句) → fetch(第 i+1 句)`，
 * 屏在 pacer 结束到下一句首帧抵达之间干等一次完整云端合成（owner 12-23「一句一句间隔挺长」）。
 * 现在把 `fetch(i+1..i+lookahead)` 挪进 pacer 这段时间并行跑，播完 i 时 i+1 已经在手。
 *
 * 纪律：
 *  - 只管「提前把 MP3 备好」，**不碰** [TurnAudioLedger] 的换轮/续 seq、不碰 pacer 时长、
 *    不碰重试退避（退避仍在合成器内部，如 `NetVoice` 的 `EdgeSpeechPolicy`）；
 *  - 合成失败只把那一句记成失败，不抛给播放循环、更不阻塞当前句；轮到它时由播放侧按原路径补合成；
 *  - 换轮/用户起新问时 [cancel] 作废全部在途预合成；
 *  - 纯 Kotlin，时钟与合成器都可注入，由 JVM 单测钉死前瞻窗口与 gap_ms 下降。
 *
 * @param lookahead 前瞻句数，默认 2（"并行/前瞻 2 句起步"）
 * @param executor  后台合成线程；默认 daemon 单线程，和 EdgeSpeechPolicy 的全局节流同拍，不叠请求
 */
class SentencePrefetch(
    private val synthesizer: SentenceSynthesizer,
    private val lookahead: Int = 2,
    private val executor: Executor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "voice-prefetch").apply { isDaemon = true }
    },
    private val ownsExecutor: Boolean = true,
    private val onFailure: (Int, Throwable) -> Unit = { _, _ -> Unit },
) : AutoCloseable {

    /** [take] 的返回：ready=预合成在等待窗口内完成；audio=null 表示这一句合成失败或未命中 */
    data class Take(val audio: SynthAudio?, val ready: Boolean)

    private val futures = ConcurrentHashMap<Int, CompletableFuture<SynthAudio?>>()
    private val cancelled = AtomicBoolean(false)

    @Volatile
    private var scheduled = 0

    /** 已派发出去的预合成句数（日志/单测观测用） */
    fun scheduledCount(): Int = scheduled

    /**
     * 消费推进到第 [currentIndex] 句后，把窗口 `[currentIndex+1, currentIndex+lookahead]` 派给后台。
     * 已派过的下标不重复派（幂等）：播放侧每句都调，窗口自然向前滑。
     */
    fun advance(currentIndex: Int, sentences: List<String>) {
        if (cancelled.get() || lookahead <= 0) return
        val end = minOf(sentences.size, currentIndex + 1 + lookahead)
        for (i in (currentIndex + 1) until end) {
            val future = CompletableFuture<SynthAudio?>()
            if (futures.putIfAbsent(i, future) != null) continue
            val text = sentences[i]
            try {
                executor.execute {
                    if (cancelled.get()) {
                        future.complete(null)
                        return@execute
                    }
                    val audio = try {
                        synthesizer.synthesize(text)
                    } catch (t: Throwable) {
                        onFailure(i, t)
                        null
                    }
                    future.complete(audio)
                }
                scheduled++
            } catch (e: RejectedExecutionException) {
                futures.remove(i, future)
            }
        }
    }

    /**
     * 取第 [index] 句：预合成完成就直接用；在 [waitMs] 内没完成或失败就返回 not-ready，
     * 由播放侧按现路径补一次（失败重试仍走合成器内部的退避，绝不卡当前句）。
     */
    fun take(index: Int, waitMs: Long): Take {
        val future = futures.remove(index) ?: return Take(null, ready = false)
        return try {
            val audio = if (waitMs > 0L) {
                future.get(waitMs, TimeUnit.MILLISECONDS)
            } else {
                if (future.isDone) future.getNow(null) else return Take(null, ready = false)
            }
            Take(audio, ready = true)
        } catch (_: Exception) {
            future.cancel(true)
            Take(null, ready = false)
        }
    }

    /** 新一轮开始 / 释放：作废未消费结果、停掉后台队列 */
    fun cancel() {
        cancelled.set(true)
        futures.values.forEach { it.cancel(true) }
        futures.clear()
        if (ownsExecutor && executor is ExecutorService) executor.shutdownNow()
    }

    override fun close() = cancel()
}
