package com.carpet.satdemo.core.ai

import java.net.URI
import java.time.Duration
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * 扣子（Coze）智能体后端。**这是 owner 12-02 拍板「只接大模型跑不通那五项」之后加的一条链路**：
 * 语义理解、联网搜索、知识库、工具、记忆都住在扣子那个 Bot 里（插件/知识库/长期记忆在控制台勾上），
 * 我们这边只负责把「人格 + 已算好的事实 + 本轮问题 + 有限历史」发过去，收回它拼好的句子。
 *
 * 为什么单开一个 provider 而不是复用 [OpenAiCompatProvider]：扣子 `/v3/chat` 的请求体
 * （`bot_id`/`user_id`/`additional_messages`）和 SSE 事件名（`conversation.message.delta` 等）
 * 都不是 OpenAI 那套形状，硬套只会 404。接口 [AiProvider] 是稳的，换后端不改 [AiGateway]。
 *
 * **两条纪律照旧，不因换后端而松**（这是网关侧的，[CozeProvider] 管不着、也不该管）：
 *  - 文案红线仍由 [AiGateway.guard] 逐句过 —— 扣子说出一句「已送达」照样被换成不越界说法；
 *  - 不可逆动作（SOS、远程熄火）不住在扣子里。命中的永远是本地 [SkillRegistry]，
 *    扣子只接「本机技能没接上的那部分」，车控、扣费不经它决定。
 *
 * 传输从外面注入（[transportStream]/[transport]）：单测喂假 SSE 就能验请求形状与解析，不需要真出网，
 * 和 [OpenAiCompatProvider] 同一条「桌面彩排台和手机跑同一份代码」的约束 —— HTTP 只走 OkHttp，
 * 不许用 Android 没有的 `java.net.http`（AppRuntime 在 onCreate 就装配这个类，用错包是点开即闪退）。
 */
class CozeProvider(
    private var token: String,
    private var botId: String,
    private var apiBase: String = DEFAULT_BASE,
    private val userId: String = DEFAULT_USER,
    private val timeout: Duration = Duration.ofSeconds(20),
    /** 逐行回调 SSE。测试喂假流；放在 transport 前面是为了和 [OpenAiCompatProvider] 的参数次序一致 */
    private val transportStream: (url: String, body: String, headers: Map<String, String>, onLine: (String) -> Unit) -> Unit =
        { u, b, h, onLine -> streamPost(u, b, h, timeout.toMillis(), onLine) },
    private val transport: (url: String, body: String, headers: Map<String, String>) -> String =
        { u, b, h -> post(u, b, h, timeout.toMillis()) },
) : AiProvider {

    override val label: String get() = if (botId.isBlank()) "扣子智能体" else "扣子·${botId.takeLast(6)}"

    /** 没配 token 或 bot_id 就不算接上：[AiGateway] 据此退回本机话术并在界面标「未接真源」 */
    override val live: Boolean get() = token.isNotBlank() && botId.isNotBlank()

    @Volatile
    private var error: String? = null

    override val lastError: String? get() = error

    /** 工程模式里换 Bot / 换令牌 / 换区域（国内 api.coze.cn、海外 api.coze.com）走这里 */
    fun setConfig(token: String, botId: String, apiBase: String = this.apiBase) {
        this.token = token.trim()
        this.botId = botId.trim()
        this.apiBase = normalizeBase(apiBase)
        error = null
    }

    /** 历史条数与 [OpenAiCompatProvider] 同口径（§5.2 多轮指代）：本地存 20，带 10 进扣子 */
    private fun wireHistory(history: List<ChatTurn>): String {
        val tail = history.takeLast(HISTORY_TURNS)
        if (tail.isEmpty()) return ""
        return tail.joinToString("\n") { h ->
            (if (h.role == "assistant") "助手" else "用户") + "：" + h.wireText
        } + "\n"
    }

    override suspend fun complete(facts: String, history: List<ChatTurn>, question: String, persona: Persona): String? {
        if (!live) {
            error = "扣子没配齐（令牌 / Bot ID 少一项）"
            return null
        }
        return withContext(Dispatchers.IO) {
            val headers = headers()
            val body = body(facts, history, question, persona, stream = false)
            val raw = try {
                transport(url(), body, headers)
            } catch (e: HttpStatusException) {
                error = "扣子 HTTP ${e.code}：${e.snippet.ifBlank { "没给正文" }}"
                return@withContext null
            } catch (e: Exception) {
                error = reasonOf(e)
                return@withContext null
            }
            // 非流式这一趟：整段 JSON 里找 answer 消息拼起来（v3 的回复在 additional_messages / 需另拉 history，
            // demo 主用流式，这里保底能吃就能用；解析不出退 null，让网关的本机话术兜底，不假装成功）
            val text = parseWhole(raw)
            if (text.isNullOrEmpty()) {
                error = "扣子回了但不是能认的正文（可能没发布、没开 Agent-as-API，或鉴权过期）"
                return@withContext null
            }
            error = null
            text
        }
    }

    /**
     * 流式那一趟：`stream:true`，逐块认 `conversation.message.delta` 且 `type=answer`，
     * 用 [SentenceSplitter] 凑成整句再交（和 OpenAI 那条按句念的口径一致，TTS 收到的是完整句子不是碎字）。
     * 一条总规矩同 [OpenAiCompatProvider.completeStream]：**第一句没交出去前失败可以整条退回本机话术；
     * 半句已出就不重打**，此时把已积累的前半截原样交回，比装作没发生诚实。
     */
    override suspend fun completeStream(
        facts: String,
        history: List<ChatTurn>,
        question: String,
        persona: Persona,
        onSentence: (String) -> Unit,
    ): String? {
        if (!live) return complete(facts, history, question, persona)
        val headers = headers()
        return withContext(Dispatchers.IO) {
            val acc = StringBuilder()
            var emitted = false
            var done = false
            var failed: String? = null
            val splitter = SentenceSplitter { s -> if (s.isNotBlank()) { emitted = true; onSentence(s) } }
            var curEvent = ""
            val failure: Throwable? = try {
                transportStream(url(), body(facts, history, question, persona, stream = true), headers) { raw ->
                    val line = raw.trim()
                    when {
                        line.startsWith("event:") -> curEvent = line.substring(6).trim()
                        line.startsWith("data:") -> {
                            val payload = line.substring(5).trim()
                            if (payload == "[DONE]" || curEvent == "done") done = true
                            when (curEvent) {
                                "conversation.message.delta" ->
                                    answerDelta(payload)?.let { piece -> acc.append(piece); splitter.feed(piece) }
                                "conversation.chat.failed", "error" ->
                                    failed = failedLine(payload)
                            }
                        }
                    }
                }
                null
            } catch (e: Exception) {
                e
            }
            splitter.finish()
            val text = acc.toString().trim()
            when {
                failure != null -> {
                    error = reasonOf(failure as? Exception ?: Exception(failure))
                    // 半句已出：把前半截交回去（不重打整段），一句没出则交回 null 让网关兜本机话术
                    if (emitted) text.takeIf { it.isNotEmpty() } else null
                }
                failed != null -> {
                    error = failed
                    if (emitted) text.takeIf { it.isNotEmpty() } else null
                }
                text.isNotEmpty() -> { error = null; text }
                else -> {
                    error = if (done) "扣子结束了但没吐正文（多半 Bot 没发布或没开对话权限）" else "扣子回了空正文"
                    null
                }
            }
        }
    }

    private fun url(): String = normalizeBase(apiBase) + CHAT_PATH

    private fun headers(): Map<String, String> = mapOf(
        "Content-Type" to "application/json",
        "Accept" to "text/event-stream",
        // 扣子认的是 `Authorization: Bearer pat_xxx`，不是 OpenAI 那把 sk-
        "Authorization" to "Bearer $token",
    )

    /**
     * 请求体。人格与已知事实塞进最后那句 user 正文（v3 对 system role 的支持各家不一，塞进正文最稳），
     * 历史按有限条数摊成一组 user/assistant 消息放前面，让 Bot 有指代对象。
     * `auto_save_history=false`：历史由 [AiGateway] 那条按人格分道的 track 管，不让扣子再叠一层，
     * 否则两处记忆各记各的，"接上第二句时第一句到底算谁的"就说不清。
     */
    private fun body(facts: String, history: List<ChatTurn>, question: String, persona: Persona, stream: Boolean): String {
        val composed = buildString {
            append(persona.identity).append('\n')
            append("已知事实（只有这些是真的，缺的就说缺，绝不编数字）：\n").append(facts).append('\n')
            append("用户问题：").append(question)
        }
        return buildString {
            append("{\"bot_id\":\"").append(escape(botId)).append("\",")
            append("\"user_id\":\"").append(escape(userId)).append("\",")
            append("\"auto_save_history\":false,")
            if (stream) append("\"stream\":true,")
            append("\"additional_messages\":[")
            var has = false
            history.takeLast(HISTORY_TURNS).forEach { h ->
                val role = if (h.role == "assistant") "assistant" else "user"
                if (has) append(',')
                append("{\"role\":\"").append(role).append("\",\"content_type\":\"text\",\"content\":\"")
                    .append(escape(h.wireText)).append("\"}")
                has = true
            }
            if (has) append(',')
            append("{\"role\":\"user\",\"content_type\":\"text\",\"content\":\"").append(escape(composed)).append("\"}]}")
        }
    }

    /** delta 的 data 是一个 Message 对象：只认 assistant 的 answer 正文，function_call/tool_response 那些不是给用户看的 */
    private fun answerDelta(payload: String): String? = runCatching {
        val obj = json.parseToJsonElement(payload) as? JsonObject ?: return null
        if ((obj["type"] as? JsonPrimitive)?.content != "answer") return null
        if ((obj["role"] as? JsonPrimitive)?.content == "user") return null
        (obj["content"] as? JsonPrimitive)?.takeIf { it.isString }?.content
    }.getOrNull()

    /** 非流式那一趟从整段里捞 answer：认 v3 的 `data.additional_messages[]`（每条带 type/content） */
    private fun parseWhole(raw: String): String? = runCatching {
        val obj = json.parseToJsonElement(raw) as? JsonObject ?: return null
        // 顶层 code≠0 是业务失败（鉴权/参数），不当正文
        ((obj["code"] as? JsonPrimitive)?.content)?.let { if (it != "0") return null }
        val arr = obj["data"] as? kotlinx.serialization.json.JsonArray ?: return null
        arr.filterIsInstance<JsonObject>()
            .filter { (it["type"] as? JsonPrimitive)?.content == "answer" }
            .mapNotNull { (it["content"] as? JsonPrimitive)?.content?.takeIf { c -> c.isNotBlank() } }
            .lastOrNull()
    }.getOrNull()

    private fun failedLine(payload: String): String {
        val msg = runCatching {
            val o = json.parseToJsonElement(payload) as? JsonObject
            (o?.get("message") ?: o?.get("error_message"))?.jsonPrimitive?.content
        }.getOrNull()
        return "扣子报错：${msg ?: payload.take(80).replace('\n', ' ')}"
    }

    /** 超时/DNS/连不上分开说，理由同 [OpenAiCompatProvider.reasonOf]：现场下一步动作完全不同 */
    private fun reasonOf(e: Exception): String = when (e) {
        is java.net.SocketTimeoutException -> "扣子 ${timeout.seconds} 秒没回话（超时）"
        is java.net.UnknownHostException -> "域名解析不了：${e.message}（地址或网络问题）"
        is java.net.ConnectException -> "连不上扣子：${e.message}"
        else -> "请求失败：${e.javaClass.simpleName}${e.message?.let { " · $it" } ?: ""}"
    }

    /** 基址收成不带尾斜杠的一层；用户从控制台复制整条 /v3/chat 时退回到基址 */
    internal fun normalizeBase(raw: String): String {
        var s = raw.trim().trimEnd('/')
        if (s.endsWith(CHAT_PATH)) s = s.removeSuffix(CHAT_PATH).trimEnd('/')
        return s.ifBlank { DEFAULT_BASE }
    }

    companion object {
        const val DEFAULT_BASE = "https://api.coze.cn"
        const val CHAT_PATH = "/v3/chat"
        // 单台 demo 用一个稳定 user：扣子那侧的长期记忆按 user_id + conversation 记，
        // 装机的每台手机若要各自记忆，宿主在装配时传各自的 id（这里先给一个能跑的默认）
        const val DEFAULT_USER = "carpet-sat-demo"
        internal const val HISTORY_TURNS = 10

        val json = Json { ignoreUnknownKeys = true }

        private val client = OkHttpClient.Builder()
            .connectTimeout(Duration.ofSeconds(6))
            .retryOnConnectionFailure(true)
            .build()

        private fun escape(s: String): String = OpenAiCompatProvider.escape(s)

        private fun post(url: String, body: String, headers: Map<String, String>, readMs: Long): String {
            val builder = Request.Builder().url(url).post(body.toRequestBody("application/json".toMediaType()))
            headers.forEach { (k, v) -> builder.header(k, v) }
            val call = client.newBuilder().readTimeout(readMs.coerceIn(1_000, 60_000), TimeUnit.MILLISECONDS)
                .build().newCall(builder.build())
            call.execute().use { resp ->
                val text = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) throw HttpStatusException(resp.code, text.take(160).replace('\n', ' '))
                return text
            }
        }

        private fun streamPost(
            url: String,
            body: String,
            headers: Map<String, String>,
            readMs: Long,
            onLine: (String) -> Unit,
        ) {
            val builder = Request.Builder().url(url).post(body.toRequestBody("application/json".toMediaType()))
            headers.forEach { (k, v) -> builder.header(k, v) }
            val call = client.newBuilder().readTimeout(readMs.coerceIn(1_000, 60_000), TimeUnit.MILLISECONDS)
                .build().newCall(builder.build())
            call.execute().use { resp ->
                if (!resp.isSuccessful) {
                    throw HttpStatusException(resp.code, resp.body?.string().orEmpty().take(160).replace('\n', ' '))
                }
                val src = resp.body?.source() ?: return
                src.use {
                    var line = it.readUtf8Line()
                    while (line != null) {
                        if (line.isNotBlank()) onLine(line)
                        line = it.readUtf8Line()
                    }
                }
            }
        }

        /** URI 校验留给装配处；这里只保证 apiBase 是个能拼的绝对址（单测里注入 transport 不会真走到） */
        fun looksLikeUrl(base: String): Boolean = runCatching { URI.create(base).toURL() }.isSuccess
    }
}
