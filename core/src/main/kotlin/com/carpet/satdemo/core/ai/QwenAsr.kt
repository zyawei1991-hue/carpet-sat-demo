package com.carpet.satdemo.core.ai

import java.util.Base64
import java.util.concurrent.TimeUnit
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * 阿里云百炼 Qwen3-ASR-Flash（12-07 owner 拍板换掉的转写服务，替代余额耗尽的硅基流动）。
 *
 * 跟硅基流动的 `/v1/audio/transcriptions` **不是一种接口**：这里走 DashScope 的
 * OpenAI 兼容 chat/completions（官方 API 参考 2026-11 版），一段 base64 Data URI 音频
 * 塞进 `input_audio`，转写文本在 `choices[0].message.content`。请求形态：
 *
 * ```
 * POST https://{WorkspaceId}.cn-beijing.maas.aliyuncs.com/compatible-mode/v1/chat/completions
 * Authorization: Bearer <dashscope key>
 * {"model":"qwen3-asr-flash","stream":false,
 *  "messages":[{"role":"user","content":[
 *      {"type":"input_audio","input_audio":{"data":"data:audio/wav;base64,..."}}]}],
 *  "asr_options":{"enable_itn":false}}
 * ```
 *
 * 限制（官方 usage limits 表）：单音频 ≤10MB、≤5 分钟，wav 原生支持——我们 16k/16bit/mono
 * 的整段短句远在限内。**不流式**：现有链路喂进来的就是已完结整段，stream=false 一次拿全文。
 *
 * key 不在仓库里（local.properties `dashscope.apiKey`，gitignore，烧 BuildConfig）；
 * 业务空间 ID `dashscope.workspaceId` 可选——**不填走默认空间主域 `dashscope.aliyuncs.com`**
 * （官方推荐迁 `{WorkspaceId}.cn-beijing.maas.aliyuncs.com` 业务空间专属域，但默认空间没有
 * WorkspaceId 可填，两个域名都实现，配置说了算）。失败分类同 [SiliconFlowAsr]，
 * 用同一套顶层 [AsrResult]，App 侧 when 分支共用。
 */
object QwenAsr : AsrClient {
    const val MODEL = "qwen3-asr-flash"

    /** 默认业务空间（没配 workspaceId）的主域端点 */
    const val DEFAULT_URL = "https://dashscope.aliyuncs.com/compatible-mode/v1/chat/completions"

    /** 没配 key 时为空串；调用方 `configured` 不过就降级 */
    var apiKey: String = ""

    /** 业务空间 ID（百炼控制台的业务空间页可查）；空 = 默认空间主域 */
    var workspaceId: String = ""

    /** 业务空间专属域优先：官方说性能更稳，但前提是真配了 workspaceId */
    val endpoint: String
        get() = workspaceId.trim().takeIf { it.isNotBlank() }?.let {
            "https://$it.cn-beijing.maas.aliyuncs.com/compatible-mode/v1/chat/completions"
        } ?: DEFAULT_URL

    override val configured: Boolean get() = apiKey.isNotBlank()

    /** connect 6 秒跟其它几条 HTTP 路同一口径；读超时按每次转写单独设 */
    private val client = OkHttpClient.Builder()
        .connectTimeout(6, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    /**
     * 转写一段 WAV。残缺判别走顶层 [asrIsFragment]（调用方用），这里只管 HTTP 与解析。
     * 失败不重试，按 [AsrResult] 四分类让调用方给一句人话提示。
     */
    override fun transcribe(wav: ByteArray, timeoutMs: Long): AsrResult {
        if (!configured) return AsrResult.NoKey
        if (wav.isEmpty()) return AsrResult.Empty
        // 官方上限 10MB（Base64 编码前）。我们的录音是 32KB/s，越限即音频超 5 分钟——
        // 这种段不该出现（录音闸在 0.4s~分钟级），真出现就明确拒绝而不是赌服务端报错文案
        if (wav.size > 10_000_000) {
            return AsrResult.Rejected(413, "音频 ${(wav.size / 1024)}KB 超过 qwen3-asr-flash 的 10MB 上限")
        }
        val b64 = Base64.getEncoder().encodeToString(wav)
        val body = """
            {"model":"$MODEL","stream":false,
             "messages":[{"role":"user","content":[
                 {"type":"input_audio","input_audio":{"data":"data:audio/wav;base64,$b64"}}]}],
             "asr_options":{"enable_itn":false}}
        """.trimIndent().replace("\n", "")
        val request = Request.Builder()
            .url(endpoint)
            .header("Authorization", "Bearer $apiKey")
            .header("User-Agent", "CarpetSatDemo")
            .post(body.toRequestBody("application/json".toMediaType()))
            .build()
        return try {
            client.newBuilder()
                .readTimeout(timeoutMs, TimeUnit.MILLISECONDS)
                .build()
                .newCall(request)
                .execute()
                .use { resp ->
                    val text = resp.body?.string().orEmpty()
                    if (resp.code != 200) {
                        return AsrResult.Rejected(resp.code, text.take(200))
                    }
                    extractTranscript(text)?.takeIf { it.isNotBlank() }?.let { AsrResult.Text(it) }
                        ?: AsrResult.Empty
                }
        } catch (e: Exception) {
            AsrResult.Network
        }
    }

    /**
     * 从非流式回包里挑 `choices[0].message.content`（成功回包里唯一的字符串 content；
     * annotations 是对象数组不携带同名键）。手解不引 JSON 库，跟 [SiliconFlowAsr.extractText]
     * 同一套纪律：转写结果直接进对话，解错就问错问题，所以用手测钉住。
     */
    internal fun extractTranscript(json: String): String? {
        // content 在 message 对象里；从 "message" 起找，避开请求回显类字段
        val m = json.indexOf("\"message\"")
        val from = if (m >= 0) m else 0
        val key = "\"content\""
        var k = json.indexOf(key, from)
        // 官方回包 message.content 是字符串；个别错误路径回 {"error":{"message":{...}}}
        // 这类没有字符串 content，落到循环外返回 null → 调用方按 Empty 报"没听清"
        while (k >= 0) {
            var i = k + key.length
            while (i < json.length && json[i] != ':') i++
            i++
            while (i < json.length && json[i].isWhitespace()) i++
            if (i < json.length && json[i] == '"') return readJsonString(json, i)
            k = json.indexOf(key, k + key.length)
        }
        return null
    }

    /** 从位置 [openQuote]（content 值的开引号）读一个 JSON 字符串，处理常见转义 */
    private fun readJsonString(json: String, openQuote: Int): String? {
        val sb = StringBuilder()
        var i = openQuote + 1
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
}
