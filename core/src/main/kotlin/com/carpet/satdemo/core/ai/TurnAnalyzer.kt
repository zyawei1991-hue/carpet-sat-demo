package com.carpet.satdemo.core.ai

/**
 * 「这句说完了没有」的判定接缝。
 *
 * 形状照上游 `pipecat/audio/turn/smart_turn/base_smart_turn.py` 的 `BaseSmartTurn`
 * （本轮实读原文件核对）：喂音频 + 主动问一次 + 记 VAD 起点 + 清空。方法名一一对齐，
 * 将来换实现时不用改调用方。
 *
 * 为什么要这个接缝：现在「说完」这件事**只有时间一个依据**（按住松手 / 尾静音到点），
 * 所以「我还没说完它抢答」和「我说完了它还在等」两种错都没法分别治。语义判停模型
 * （Smart Turn v3，≈8M 参数、int8 量化 8 MB）落地时只加一个实现，不改这条链的形状。
 *
 * **core 一行都不引外部 SDK**：这个文件只有接口和纯时间逻辑，`onnxruntime` 只允许出现在
 * `:app` 的实现里。
 */

/** 判定档位。`CLOSED` = 允许发「用户说完了」（RTVI 2.x 里对应 `user-stopped-speaking`）。 */
enum class TurnState { OPEN, PROBABLE, CLOSED }

interface TurnAnalyzer {

    /**
     * 追加一段采集音频：16k / 单声道 / s16le 裸 PCM。
     * `isSpeech` = 这一段 VAD 判为人声；`nowMs` 是相对本轮起点的毫秒。
     */
    fun appendAudio(pcm: ByteArray, isSpeech: Boolean, nowMs: Long): TurnState

    /** 不问音频、只问现在：到点了没有（定时器回调走这条路）。 */
    fun analyzeEndOfTurn(nowMs: Long): TurnState

    /** 上游同名钩子：把 VAD 起点告诉分析器，pre-speech 的那几百毫秒不该算进本轮。 */
    fun updateVadStartMs(vadStartMs: Long) {}

    /** 换一轮：清空状态。 */
    fun clear()
}

object TurnLimits {
    /** 上游 `PRE_SPEECH_MS = 500`：起点前 0.5 秒的音频留作首字，不算「说完了」的证据 */
    const val PRE_SPEECH_MS = 500L

    /** 上游 `STOP_SECS = 3`：尾静音到 3 秒，无论语义怎么说都得收 */
    const val HARD_STOP_MS = 3_000L

    /**
     * 上游 `MAX_DURATION_SECONDS = 8`，和我们屏侧那条硬上限是同一个数
     * （`MicUplink.MAX_FRAMES = 100` × 2560 B @16k = 8 秒 / 256 KB）。超了整段作废，不收半段。
     */
    const val MAX_SEGMENT_MS = 8_000L

    /** 喂进来的粒度：16k 单声道 16bit 下 2560 字节 = 80 ms，就是上行那一块的尺寸 */
    const val CHUNK_BYTES = 2560
}

/**
 * 现状口径的显式化：**只看尾静音到没到点**。
 * 它同时也是双路里的兜底那一路 —— 语义路挂了/没起来，时间路必须还能收口。
 */
class TimeGateTurnAnalyzer(
    private val tailSilenceMs: Long = 700L,
    private val maxSegmentMs: Long = TurnLimits.MAX_SEGMENT_MS,
) : TurnAnalyzer {

    private var lastSpeechAtMs = -1L
    private var startedAtMs = -1L
    private var vadStartMs = -1L
    private var closed = false

    override fun appendAudio(pcm: ByteArray, isSpeech: Boolean, nowMs: Long): TurnState {
        if (pcm.isEmpty()) return analyzeEndOfTurn(nowMs)
        if (isSpeech) {
            if (lastSpeechAtMs < 0) startedAtMs = nowMs
            lastSpeechAtMs = nowMs
        }
        return analyzeEndOfTurn(nowMs)
    }

    override fun analyzeEndOfTurn(nowMs: Long): TurnState {
        if (closed) return TurnState.CLOSED
        if (lastSpeechAtMs < 0) return TurnState.OPEN       // 还没听到人声，不判
        if (nowMs - lastSpeechAtMs >= TurnLimits.HARD_STOP_MS ||
            nowMs - startedAtMs >= maxSegmentMs
        ) {
            closed = true
            return TurnState.CLOSED
        }
        if (nowMs - lastSpeechAtMs >= tailSilenceMs) {
            closed = true
            return TurnState.CLOSED
        }
        return TurnState.OPEN
    }

    override fun updateVadStartMs(vadStartMs: Long) {
        this.vadStartMs = vadStartMs
    }

    /** VAD 起点之前的静音不算尾静音（否则首字还没出口就被判完） */
    fun preSpeechMs(nowMs: Long): Long =
        if (vadStartMs < 0) 0L else (vadStartMs - nowMs).coerceAtLeast(0L)

    override fun clear() {
        lastSpeechAtMs = -1L
        startedAtMs = -1L
        vadStartMs = -1L
        closed = false
    }
}

/**
 * 双路先到先判：语义路（将来的模型）和时间路（兜底）同时在跑，谁先说 `CLOSED` 听谁的。
 *
 * `lastDecider` 是给现场看的：**判早了还是判晚了必须能分清是谁判的**，
 * 否则「体感不对」在日志里查不到根因（口径那条「失败原因必须可分辨」）。
 */
class TwoPathTurnAnalyzer(
    private val semantic: TurnAnalyzer,
    private val timeout: TurnAnalyzer = TimeGateTurnAnalyzer(),
) : TurnAnalyzer {

    enum class Decider { NONE, SEMANTIC, TIMEOUT }

    var lastDecider: Decider = Decider.NONE
        private set

    override fun appendAudio(pcm: ByteArray, isSpeech: Boolean, nowMs: Long): TurnState {
        val s = semantic.appendAudio(pcm, isSpeech, nowMs)
        val t = timeout.appendAudio(pcm, isSpeech, nowMs)
        return settle(s, t)
    }

    override fun analyzeEndOfTurn(nowMs: Long): TurnState =
        settle(semantic.analyzeEndOfTurn(nowMs), timeout.analyzeEndOfTurn(nowMs))

    private fun settle(semState: TurnState, timeState: TurnState): TurnState {
        if (semState == TurnState.CLOSED) {
            lastDecider = Decider.SEMANTIC
            return TurnState.CLOSED
        }
        if (timeState == TurnState.CLOSED) {
            lastDecider = Decider.TIMEOUT
            return TurnState.CLOSED
        }
        lastDecider = Decider.NONE
        return if (semState == TurnState.PROBABLE || timeState == TurnState.PROBABLE) {
            TurnState.PROBABLE
        } else {
            TurnState.OPEN
        }
    }

    override fun updateVadStartMs(vadStartMs: Long) {
        semantic.updateVadStartMs(vadStartMs)
        timeout.updateVadStartMs(vadStartMs)
    }

    override fun clear() {
        semantic.clear()
        timeout.clear()
        lastDecider = Decider.NONE
    }
}
