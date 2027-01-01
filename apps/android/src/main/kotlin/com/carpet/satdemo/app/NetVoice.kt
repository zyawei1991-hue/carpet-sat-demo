package com.carpet.satdemo.app

import android.media.MediaCodec
import android.media.MediaDataSource
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaPlayer
import com.carpet.satdemo.core.ai.AudioChunks
import com.carpet.satdemo.core.ai.AzureSpeech
import com.carpet.satdemo.core.ai.EdgeSpeech
import com.carpet.satdemo.core.ai.EdgeSpeechPolicy
import com.carpet.satdemo.core.ai.SynthLru
import com.carpet.satdemo.core.ai.VoiceCatalog
import java.io.ByteArrayOutputStream
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * 网络合成：这台手机的第二张嘴。
 *
 * 为什么要有它：2026-11-09 真机反馈"试听没声、对话没声、屏上也没声"。查下来网关
 * `api.maomaoai.pro` 的 31 个模型里一个语音合成都没有（20 个常见 TTS 型号逐条试过，
 * 全是 503 model_not_found），所以声音只能在手机里造；而只指望系统 TTS，就等于把
 * "这台机装没装中文语音包"变成"有没有声音"——现场那台显然没装成。
 *
 * **第一选择是 Azure 的晓伊**（[AzureSpeech]，配了订阅 key 才参与）：走微软公开 REST 契约，
 * 不吃"Edge 接口改算法"那种险（D13 记的正路）。**第二选择是 Edge 的晓伊**（[EdgeSpeech]）：
 * 桌面彩排台一直是这个声音，它要 WebSocket + 时间令牌，比百度脆 —— 单③加固后走
 * [EdgeSpeechPolicy] 的节流 + 指数退避重试，只有 Edge 整轮都失败才退百度那条无 key 的
 * HTTP 口（来源格如实写 baidu），再不通才退本机引擎。
 *
 * 两条路都只负责"有声音"，MP3 解码走 `MediaCodec`，解出来的 PCM 交给
 * [AudioChunks.toMono16k] 收成 16k 单声道 —— 和 WAV 那条路落到同一个形状，
 * 屏那侧不需要知道声音从哪来。
 */
internal object NetVoice {
    /** connect 6 秒跟 core 那几条 HTTP 路同一口径；读超时 15 秒是旧实现的口径 */
    private val client = OkHttpClient.Builder()
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .followRedirects(true)
        .build()

    /**
     * **一句**的上限。§4 之后答句先按句拆开、每句单独进来合成，这个数管的是一句而不是整轮。
     * 原来是 30：那是"整轮 ≤30 字"时代的数，按句拆分后长答案的第一句照样超 30 字，
     * `take(30)` 把话拦腰砍断（owner 2026-11-16「长对话第一句只会念一半」的手机侧之一）。
     * 120 字 ≈ 27 秒 ≈ 860 KB PCM(16k)：单句撞不穿屏侧 2 MB 缓冲，整轮的账由
     * core 的 `AudioChunks.MAX_TOTAL_BYTES` 在切块时兜底。
     */
    private const val MAX_CHARS = 120

    /** 晓伊的基频，把音色档的音高倍数换算成 prosody 的赫兹偏移 */
    private const val XIAOYI_BASE_HZ = 324.0

    /** 这句是谁念的：`azure` = Azure 晓伊，`edge` = Edge 晓伊，`baidu` = 百度那条兜底；带 `·缓存` = §5.1-3 命中的旧合成 */
    @Volatile
    var lastSource: String? = null
        private set

    /**
     * §5.1-3 + 单③缓存扩容评估（台账 reczz28r03bEWmMy）：24 MB 按字节 LRU。
     *
     * 原来 6 MB 只够固定提醒；长回复 10 句+ 逐句合成后，重复出现的固定句与短应答
     * 命中率上升，扩到 24 MB（≈ 70~150 句常见 MP3）仍只占内存、不落盘，
     * 不引入跨进程失效与旧 key 残留问题；超出照旧挤最久未用的那条。
     */
    private val cache = SynthLru(24L * 1024 * 1024)

    /**
     * 语音预流水并行取句时，串行化合成入口：
     *  - `lastSource` 是进程级全局状态，两趟合成同跑会互相覆盖来源格；
     *  - `EdgeSpeechPolicy.run` 本来就是全局 synchronized 的节流闸，在这里串行不会额外损失并行度
     *    （回放期间后台仍有整段 pacer 时间可以合成后续句），反而避免两趟抢同一条节流窗口。
     */
    private val synthLock = Any()

    /** 一句合成结果 + 这一句自己的来源格（预流水不能被别句的 lastSource 串味） */
    data class SynthResult(val mp3: ByteArray, val source: String)

    /** 固定句预合成清单（主动播报/高频短应答），工程页可一键预热，不占启动时间 */
    val fixedPhrases = listOf(
        "好的，我记下了",
        "我在呢，请说",
        "稍等，我看一下",
        "车况都正常，放心",
        "电量快满了，该充电了",
        "到了，我已经记下这次行程",
    )

    /** Edge 免费口的节流 + 指数退避策略；工程页可看实时统计 */
    val edgePolicy = EdgeSpeechPolicy()

    fun cacheStats(): Pair<Int, Long> = cache.size() to cache.totalBytes()

    /** 工程页一键预热固定句（在当前线程按节流节拍逐句合成，失败不计入缓存） */
    fun prewarmFixedPhrases(tone: VoiceTone = VoiceTone.Normal, voiceId: String = VoiceCatalog.DEFAULT_ID): Int {
        var ok = 0
        for (phrase in fixedPhrases) {
            val key = cacheKey(phrase, tone, voiceId)
            if (cache.get(key) != null) { ok++; continue }
            val mp3 = synthesize(phrase, tone, VoiceCatalog.normalizeId(voiceId)) ?: continue
            cache.put(key, SynthLru.Entry(mp3, lastSource ?: "-"))
            ok++
        }
        return ok
    }

    /**
     * 合成一句，拿回 MP3 字节（null = 三条路都不通）。
     * 同一句 + 同一音色档 + 同一音色只走一趟云端：冷却到点原样再来的主动播报从这里开始不再重打。
     * 重试交给 [EdgeSpeechPolicy] 的节流+指数退避，本层不再叠加重试。
     *
     * 单④：缓存键带上所选音色 id（换音色不串缓存）。
     */
    fun fetch(text: String, tone: VoiceTone, voiceId: String = VoiceCatalog.DEFAULT_ID): ByteArray? =
        fetchWithSource(text, tone, voiceId)?.mp3

    /**
     * 同 [fetch]，但把这一句自己的来源格一并带回来。
     * 缓存键仍为 `text|tone.rate|tone.pitch|voiceId`（1.29.101 VoiceCatalog 口径不变），
     * 重试/节流仍完全由 [EdgeSpeechPolicy] 负责，预流水不多加一层重试。
     */
    fun fetchWithSource(
        text: String,
        tone: VoiceTone,
        voiceId: String = VoiceCatalog.DEFAULT_ID,
    ): SynthResult? = synchronized(synthLock) {
        val body = text.trim().take(MAX_CHARS)
        if (body.isEmpty()) return@synchronized null
        val id = VoiceCatalog.normalizeId(voiceId)
        val key = cacheKey(body, tone, id)
        cache.get(key)?.let { hit ->
            // 报"哪条路给的"时带上·缓存：日志里这一格不许冒充这现打了一趟
            val source = "${hit.source}·缓存"
            lastSource = source
            return@synchronized SynthResult(hit.bytes, source)
        }
        val mp3 = synthesize(body, tone, id) ?: return@synchronized null
        val source = lastSource ?: "-"
        cache.put(key, SynthLru.Entry(mp3, source))
        SynthResult(mp3, source)
    }

    internal fun cacheKey(text: String, tone: VoiceTone, voiceId: String): String =
        "$text|${tone.rate}|${tone.pitch}|$voiceId"

    /**
     * 真打一趟云端。Azure（D13 的正路，配了 key 才参与）排在 Edge 前面：同一个晓伊，
     * 但走的是微软公开契约，不吃"接口改算法"那种整条翻车的险。
     *
     * 单④回落链：Azure 固定只有晓伊那一档，所以**只有所选音色=晓伊时**它才参与；
     * Edge 用同一个所选音色名对应；百度无音色参数，保持末位且来源格如实写 baidu；
     * 全不通才返回 null 让上层退本机引擎。
     *
     * Edge 现在走 [EdgeSpeechPolicy]：最小间隔节流 + 最多 4 趟指数退避，撞到 429
     * 自适应拉大间隔。
     */
    private fun synthesize(body: String, tone: VoiceTone, voiceId: String): ByteArray? {
        val ratePercent = Math.round((tone.rate - 1f) * 100f)
        val pitchHz = Math.round(XIAOYI_BASE_HZ * (tone.pitch - 1.0)).toInt()

        val isDefaultVoice = voiceId == VoiceCatalog.DEFAULT_ID
        if (AzureSpeech.configured && isDefaultVoice) {
            lastSource = "azure"
            val azure = try {
                AzureSpeech.synthesize(text = body, ratePercent = ratePercent, pitchHz = pitchHz)
            } catch (e: Exception) {
                null
            }
            if (azure != null) return azure
        }

        lastSource = "edge"
        val edge = edgePolicy.run { _ ->
            var reason: String? = null
            val bytes = try {
                EdgeSpeech.synthesize(
                    text = body,
                    voice = voiceId,
                    ratePercent = ratePercent,
                    pitchHz = pitchHz,
                    onFailureReason = { reason = it },
                )
            } catch (e: Exception) {
                reason = e.message ?: e.javaClass.simpleName
                null
            }
            EdgeSpeechPolicy.Attempt(bytes, edgePolicy.isRateLimit(reason))
        }
        if (edge != null) return edge

        lastSource = "baidu"
        return baidu(body, tone.rate).also { if (it == null) lastSource = null }
    }

    private fun baidu(body: String, rate: Float): ByteArray? {
        // spd 是倍速，5 是常速。音色档的 rate 只映射到这三档，音高接口给不了
        val spd = when {
            rate >= 1.05f -> 6
            rate <= 0.92f -> 4
            else -> 5
        }
        val url = HttpUrl.Builder()
            .scheme("https")
            .host("fanyi.baidu.com")
            .encodedPath("/gettts")
            .addQueryParameter("lan", "zh")
            .addQueryParameter("text", body)
            .addQueryParameter("spd", spd.toString())
            .addQueryParameter("source", "web")
            .build()
        return try {
            client.newCall(
                Request.Builder()
                    .url(url)
                    .header("User-Agent", "Mozilla/5.0")
                    .get()
                    .build(),
            ).execute().use { resp ->
                if (resp.code != 200) return null
                if (!resp.header("Content-Type").orEmpty().startsWith("audio/")) return null
                resp.body?.bytes()?.takeIf { it.size > 512 }
            }
        } catch (e: Exception) {
            null
        }
    }

    /** 直接在这台手机里播（不经过屏）。prepare 在调用线程上做完，失败返回 null */
    fun playerFor(mp3: ByteArray): MediaPlayer? = try {
        MediaPlayer().apply {
            setDataSource(BytesSource(mp3))
            prepare()
        }
    } catch (e: Exception) {
        null
    }

    /**
     * MP3 → 屏要的 16k / 单声道 / s16le。任何一步不成立都返回 null，
     * 由调用方把"为什么没送到屏"说出来。
     */
    fun pcm16k(mp3: ByteArray): ByteArray? {
        val source = BytesSource(mp3)
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        return try {
            extractor.setDataSource(source)
            val track = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)
                    ?.startsWith("audio/") == true
            } ?: return null
            extractor.selectTrack(track)
            val fmt = extractor.getTrackFormat(track)
            val mime = fmt.getString(MediaFormat.KEY_MIME) ?: return null
            var rate = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var channels = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)

            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(fmt, null, null, 0)
            codec.start()

            val out = ByteArrayOutputStream(mp3.size * 4)
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            val deadline = System.currentTimeMillis() + 20_000
            while (!outputDone) {
                if (System.currentTimeMillis() > deadline) return null
                if (!inputDone) {
                    val idx = codec.dequeueInputBuffer(10_000)
                    if (idx >= 0) {
                        val buf = codec.getInputBuffer(idx) ?: return null
                        val n = extractor.readSampleData(buf, 0)
                        if (n < 0) {
                            codec.queueInputBuffer(idx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(idx, 0, n, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                when (val idx = codec.dequeueOutputBuffer(info, 10_000)) {
                    MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val f = codec.outputFormat
                        rate = f.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        channels = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        // 有的解码器会吐 float PCM；那条路这里不接，宁可退回本机引擎
                        if (f.containsKey(MediaFormat.KEY_PCM_ENCODING) &&
                            f.getInteger(MediaFormat.KEY_PCM_ENCODING) != 2
                        ) return null
                    }
                    MediaCodec.INFO_TRY_AGAIN_LATER -> Unit
                    else -> if (idx >= 0) {
                        val buf = codec.getOutputBuffer(idx)
                        if (buf != null && info.size > 0) {
                            val chunk = ByteArray(info.size)
                            buf.position(info.offset)
                            buf.limit(info.offset + info.size)
                            buf.get(chunk)
                            out.write(chunk)
                        }
                        codec.releaseOutputBuffer(idx, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                    }
                }
            }
            val pcm = out.toByteArray()
            if (pcm.size < AudioChunks.SAMPLE_RATE / 10 * 2) return null
            return if (channels == 1 && rate == AudioChunks.SAMPLE_RATE) pcm
            else AudioChunks.toMono16k(pcm, channels, rate)
        } catch (e: Exception) {
            null
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { extractor.release() }
        }
    }

    /** 让 MediaExtractor / MediaPlayer 直接读内存里的 MP3，不落临时文件 */
    private class BytesSource(private val data: ByteArray) : MediaDataSource() {
        override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
            if (position >= data.size) return -1
            val n = minOf(size.toLong(), data.size - position).toInt()
            System.arraycopy(data, position.toInt(), buffer, offset, n)
            return n
        }

        override fun getSize(): Long = data.size.toLong()

        override fun close() {}
    }
}
