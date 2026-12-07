package com.carpet.satdemo.core.ai

import java.util.concurrent.TimeUnit
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * 硅基流动的 ASR（12-07 起为**备选**：owner 拍板默认换 [QwenAsr]，它的账户 402 余额不足；
 * `local.properties` 里 `asr.provider=siliconflow` 可切回这条做对比）。AudioRecord 录出的
 * WAV 16k 单声道，一个 multipart POST 到 `/v1/audio/transcriptions`，回 JSON `{ "text": "..." }`。
 *
 * 和 [AzureSpeech] 同一条纪律：key 不在仓库里，从外面喂进来（App 侧烧在 BuildConfig，
 * 来源 `local.properties`，gitignore）。没配 key 整个 object 不参与，调用方按未配置降级。
 *
 * 失败不重试，按 [AsrResult] 四分类让调用方给一句人话提示。
 */
object SiliconFlowAsr : AsrClient {
    const val MODEL = "FunAudioLLM/SenseVoiceSmall"
    const val BASE_URL = "https://api.siliconflow.cn/v1/audio/transcriptions"

    /** 没配 key 时为空串；调用方 `configured` 不过就降级 */
    var apiKey: String = ""

    override val configured: Boolean get() = apiKey.isNotBlank()

    /** 残缺判别提为顶层 [asrIsFragment]，两个 ASR 供应商共用；这里留着旧入口 */
    fun isFragment(text: String, audioMs: Long): Boolean = asrIsFragment(text, audioMs)

    /** connect 6 秒跟其它几条 HTTP 路同一口径；读超时按每次转写单独设 */
    private val client = OkHttpClient.Builder()
        .connectTimeout(6, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    override fun transcribe(wav: ByteArray, timeoutMs: Long): AsrResult {
        if (!configured) return AsrResult.NoKey
        if (wav.isEmpty()) return AsrResult.Empty

        val request = Request.Builder()
            .url(BASE_URL)
            .header("Authorization", "Bearer $apiKey")
            .header("User-Agent", "CarpetSatDemo")
            .post(
                MultipartBody.Builder()
                    .setType(MultipartBody.FORM)
                    .addFormDataPart("model", MODEL)
                    .addFormDataPart(
                        "file",
                        "speech.wav",
                        wav.toRequestBody(guessMime("speech.wav").toMediaType()),
                    )
                    .build(),
            )
            .build()
        return try {
            client.newBuilder()
                .readTimeout(timeoutMs, TimeUnit.MILLISECONDS)
                .build()
                .newCall(request)
                .execute()
                .use { resp ->
                    val body = resp.body?.string().orEmpty()
                    if (resp.code != 200) {
                        return AsrResult.Rejected(resp.code, body.take(200))
                    }
                    extractText(body)?.takeIf { it.isNotBlank() }?.let { AsrResult.Text(it) }
                        ?: AsrResult.Empty
                }
        } catch (e: Exception) {
            AsrResult.Network
        }
    }

    /** 只挑 `"text"` 字段：demo 不引 JSON 库，:core 全程手解（同 Providers.kt 的口径） */
    internal fun extractText(json: String): String? {
        val key = "\"text\""
        val k = json.indexOf(key)
        if (k < 0) return null
        var i = k + key.length
        while (i < json.length && json[i] != ':') i++
        i++
        while (i < json.length && json[i].isWhitespace()) i++
        if (i >= json.length || json[i] != '"') return null
        val sb = StringBuilder()
        i++
        while (i < json.length) {
            val c = json[i]
            when {
                c == '"' -> return sb.toString()
                c == '\\' && i + 1 < json.length -> {
                    when (json[i + 1]) {
                        'n' -> sb.append('\n')
                        't' -> sb.append('\t')
                        'r' -> sb.append('\r')
                        '"' -> sb.append('"')
                        '\\' -> sb.append('\\')
                        '/' -> sb.append('/')
                        else -> sb.append(json[i + 1])
                    }
                    i += 2
                }
                else -> {
                    sb.append(c)
                    i++
                }
            }
        }
        return null
    }

    private fun guessMime(name: String): String {
        val map = mapOf(
            "wav" to "audio/wav",
            "mp3" to "audio/mpeg",
            "m4a" to "audio/mp4",
            "aac" to "audio/aac",
            "ogg" to "audio/ogg",
            "opus" to "audio/ogg",
            "flac" to "audio/flac",
        )
        val ext = name.substringAfterLast('.', "").lowercase()
        return map[ext] ?: "application/octet-stream"
    }
}
