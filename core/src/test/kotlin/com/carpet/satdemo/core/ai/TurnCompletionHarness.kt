package com.carpet.satdemo.core.ai

/**
 * 判停离线评测骨架。
 *
 * 结构照上游 `evals/classifiers/measure_turn_completion.py`（本轮已读原文件）：
 * 把**带标注的用户轮次**逐条按真实轮次路径回放给判停器，报**与标注一致率**和**每条答复耗时**。
 * 差别两条，都记在账上：上游用 YAML，我们这里没有 YAML 依赖，改用 TSV；上游回的是概率，
 * 我们回的是「第几毫秒收的口」。
 *
 * **合成样本只能算台架自证**（证明这套称法本身算得对），不能当车内结论 ——
 * 结论要等 `turn_completion/in-car.tsv` 里填进真录的 20–30 条。
 */

data class TurnSample(
    val id: String,
    val wantClosed: Boolean,
    /** 人声段总时长（回放从 t=0 起算） */
    val speechMs: Long,
    /** 用户真说完之后再观察多久（车内样本里 = 到这段录音结束） */
    val observeMs: Long,
    /** 句中停顿：说完之前插这么长一段静音，用来构造「还没说完」 */
    val midPauseMs: Long = 0L,
    /** 真录音 WAV 路径；空 = 合成包络，只能算台架 */
    val pcmPath: String = "",
    val note: String = "",
)

data class TurnOutcome(
    val agreed: Boolean,
    val firedAtMs: Long?,
    /** 用户说完 → 判停器收口，多少毫秒 */
    val judgeLatencyMs: Long?,
    val decider: String?,
    val fromRecording: Boolean,
    /** 标了 WAV 路径但文件读不到：单独记一笔，绝不悄悄降级成合成数 */
    val missingRecording: Boolean = false,
)

object TurnCompletionHarness {

    const val CHUNK_MS = 80L

    /** TSV 列：id、label、speech_ms、observe_ms、mid_pause_ms、pcm、note；`#` 开头是注释 */
    fun parse(lines: List<String>): List<TurnSample> = lines
        .map { it.trimEnd() }
        .filter { it.isNotBlank() && !it.startsWith("#") }
        .filterNot { it.startsWith("id\t") || it.startsWith("id ") }
        .map { line ->
            val c = line.split("\t")
            require(c.size >= 4) { "这一行不到 4 列：$line" }
            TurnSample(
                id = c[0],
                wantClosed = when (c[1].trim().lowercase()) {
                    "complete", "true", "1" -> true
                    "incomplete", "false", "0" -> false
                    else -> error("label 只能是 complete/incomplete，写了 ${c[1]}")
                },
                speechMs = c[2].trim().toLong(),
                observeMs = c[3].trim().toLong(),
                midPauseMs = c.getOrNull(4)?.trim()?.toLongOrNull() ?: 0L,
                pcmPath = c.getOrNull(5)?.trim().orEmpty(),
                note = c.getOrNull(6)?.trim().orEmpty(),
            )
        }

    /** 真录音优先（WAV → 裸 PCM → 按峰值定「这段有没有人在说」），没录音就按时间轴合成 */
    fun replay(sample: TurnSample, analyzer: TurnAnalyzer): TurnOutcome {
        analyzer.clear()
        val real = if (sample.pcmPath.isBlank()) null else {
            val wav = runCatching { java.io.File(sample.pcmPath).readBytes() }.getOrNull()
            wav?.let { AudioChunks.wavToPcm(it) }
        }
        val missing = sample.pcmPath.isNotBlank() && real == null
        val total = if (real != null) (real.size * 1000L / (AudioChunks.SAMPLE_RATE * 2)).toLong()
        else sample.speechMs + sample.observeMs
        var t = 0L
        var fired: Long? = null
        while (t <= total) {
            val speaking = if (real != null) {
                val at = (t * AudioChunks.SAMPLE_RATE / 1000 * 2).toInt()
                val seg = if (at < real.size) real.copyOfRange(at, minOf(at + TurnLimits.CHUNK_BYTES, real.size)) else ByteArray(0)
                AudioChunks.peakAmp(seg) > SPEECH_PEAK
            } else {
                // 句中停顿放在人声段正中：停顿完还要接着说，这才叫「还没说完」
                val pauseStart = (sample.speechMs - sample.midPauseMs) / 2
                val inMidPause = sample.midPauseMs > 0L && t >= pauseStart && t < pauseStart + sample.midPauseMs
                t < sample.speechMs && !inMidPause
            }
            val state = analyzer.appendAudio(ByteArray(TurnLimits.CHUNK_BYTES), speaking, t)
            if (state == TurnState.CLOSED) {
                fired = t
                break
            }
            t += CHUNK_MS
        }
        return TurnOutcome(
            // 完整轮：收到口**且不早于真说完**才算一致 —— 在人声段里收口是抢答，不是快
            // 非完整轮：整窗内一次都不该收，收了就是误判
            agreed = !missing && if (sample.wantClosed) fired != null && fired >= sample.speechMs else fired == null,
            firedAtMs = fired,
            judgeLatencyMs = fired?.let { it - sample.speechMs }
                ?.takeIf { sample.wantClosed && it >= 0 },   // 负数 = 标注的说完时刻比录音还长，不进取数
            decider = (analyzer as? TwoPathTurnAnalyzer)?.lastDecider?.name,
            fromRecording = real != null,
            missingRecording = missing,
        )
    }

    /** 现场要看的三个数：一致率、判停延迟分布、误判收口发生得多早 */
    fun report(rows: List<Pair<TurnSample, TurnOutcome>>): String {
        if (rows.isEmpty()) return "判停样本 0 条 —— 未称（先录 `turn_completion/in-car.tsv` 那批车内轮次，别拿骨架自证数当结论）"
        val usable = rows.filterNot { it.second.missingRecording }
        val missing = rows.size - usable.size
        val complete = usable.filter { it.first.wantClosed }
        val incomplete = usable.filterNot { it.first.wantClosed }
        val hit = complete.count { it.second.agreed }
        val falseFire = incomplete.count { !it.second.agreed }
        val lat = complete.mapNotNull { it.second.judgeLatencyMs }.sorted()
        val early = complete.count { (it.second.firedAtMs ?: Long.MAX_VALUE) < it.first.speechMs }
        val bench = usable.count { !it.second.fromRecording }
        return buildString {
            appendLine("判停称法：一致率 / 判停延迟(ms) / 抢答 / 误判收口")
            appendLine("  完整轮 $hit/${complete.size} 判对（收到口**且不早于真说完**）；判停延迟 " +
                "median=${percentile(lat, 50)} p95=${percentile(lat, 95)} max=${lat.lastOrNull() ?: "∅"}")
            appendLine("  其中 $early 条被提前收口（「我还没说完它就抢答」那一格）")
            appendLine("  句中停顿轮 $falseFire/${incomplete.size} 被误判成说完" +
                (if (incomplete.isEmpty()) "（没这类样本，未称）" else ""))
            appendLine("  来源：真录音 ${usable.size - bench} 条 / 合成 $bench 条" +
                (if (bench > 0) " ← 合成那部分只是台架自证，不算车内结论" else ""))
            if (missing > 0) appendLine("  缺录音文件 $missing 条（标了路径但读不到，已剔出统计）")
        }
    }

    private fun percentile(sorted: List<Long>, p: Int): Long? =
        if (sorted.isEmpty()) null else sorted[((sorted.size - 1) * p / 100).coerceIn(0, sorted.size - 1)]

    /** 峰值阈值：16bit 满量程 32767，车底噪取到 3% 以上算有人在说话（真样本来了再按实测校） */
    const val SPEECH_PEAK = 1000
}
