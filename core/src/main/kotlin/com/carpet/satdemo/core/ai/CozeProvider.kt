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
 * 传输从外面注入（[transportStream]）：单测喂假 SSE 就能验请求形状与解析，不需要真出网，
 * 和 [OpenAiCompatProvider] 同一条「桌面彩排台和手机跑同一份代码」的约束 —— HTTP 只走 OkHttp，
 * 不许用 Android 没有的 `java.net.http`（AppRuntime 在 onCreate 就装配这个类，用错包是点开即闪退）。
 */
class CozeProvider(
    private var token: String,
    private var botId: String,
    private var apiBase: String = DEFAULT_BASE,
    private val userId: String = DEFAULT_USER,
    /** 12-06 任务书 A §6：后端失败 12 秒超时，重试 1 次（重试在 [AiGateway.model] 那一层收口） */
    private val timeout: Duration = Duration.ofSeconds(12),
    /** 逐行回调 SSE。测试喂假流 */
    private val transportStream: (url: String, body: String, headers: Map<String, String>, onLine: (String) -> Unit) -> Unit =
        { u, b, h, onLine -> streamPost(u, b, h, timeout.toMillis(), onLine) },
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
        // 整段也走流式那一趟：扣子 v3 的 `stream:false` 不等生成完就返回，实测整段里只有
        // `data.status="in_progress"`、一个正文字节都没有（12-03 手机自检报「不是能认的正文」就是这么来的）。
        // onSentence 给空实现 = 一句都不提前交，等它跑完拿全文，和改造前 [complete] 的对外语义一致。
        return completeStream(facts, history, question, persona, onSentence = {})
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
            // —— 插件失败透传检测（12-05 P0：owner 实测「明天上海有啥活动」→ 答句 "gen fail"）——
            // 实探（同 token 直连）：bot 调「联网问答（抢先版）」complex_search，插件 tool_response
            // 原文就是 "gen fail"，bot 把它**一字不差当 answer 吐回来**。流式解析只认 answer，
            // 于是英文报错被当人话念出来。规矩：这次回答经过插件（见过 function_call/tool_response）
            // 就先扣住早到句；扣住的内容和 tool_response 原文**分道**了才放行 —— 那是模型自己的话；
            // 一直没分道（整段答句==插件原文）就是插件失败被透传，一个字都不许当答句交出去。
            var pluginTurn = false
            var toolOut: String? = null
            val toolAcc = StringBuilder()
            val held = StringBuilder()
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
                                "conversation.message.delta", "conversation.message.completed" -> {
                                    val o = runCatching { json.parseToJsonElement(payload) as? JsonObject }.getOrNull()
                                    if (o != null) {
                                        val t = (o["type"] as? JsonPrimitive)?.content
                                        val content = (o["content"] as? JsonPrimitive)?.takeIf { it.isString }?.content
                                        when (t) {
                                            "function_call" -> pluginTurn = true
                                            "tool_response" -> {
                                                pluginTurn = true
                                                if (content != null) {
                                                    if (curEvent == "conversation.message.completed") toolAcc.clear()
                                                    toolAcc.append(content)
                                                    toolOut = toolAcc.toString()
                                                }
                                            }
                                            else -> if (curEvent == "conversation.message.delta") {
                                                answerDelta(payload)?.let { piece ->
                                                    acc.append(piece)
                                                    if (pluginTurn && toolOut != null) {
                                                        held.append(piece)
                                                        val h = held.toString().trimStart()
                                                        if (!toolOut!!.trimStart().startsWith(h)) {
                                                            // 和插件原文分道了：这是真答句，把扣住的整段一次性放行
                                                            pluginTurn = false
                                                            splitter.feed(held.toString())
                                                            held.clear()
                                                        }
                                                    } else {
                                                        splitter.feed(piece)
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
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
                    // HTTP 状态单独说：限流/鉴权这类是 200 带错误码或非 2xx，和超时/DNS 的下一步动作完全不同
                    error = if (failure is HttpStatusException) {
                        "扣子 HTTP ${failure.code}：${failure.snippet.ifBlank { "没给原因" }}"
                    } else {
                        reasonOf(failure as? Exception ?: Exception(failure))
                    }
                    // 半句已出：把前半截交回去（不重打整段），一句没出则交回 null 让网关兜本机话术
                    if (emitted) text.takeIf { it.isNotEmpty() } else null
                }
                failed != null -> {
                    error = failed
                    if (emitted) text.takeIf { it.isNotEmpty() } else null
                }
                // 插件失败透传：整段答句和插件 tool_response 原文一字不差 —— 那是插件的失败输出
                // 不是回答。走这轮时一个早到句都没放行过（分道检测扣着），整条退回本机话术。
                toolOut?.trim() != null && text == toolOut!!.trim() -> {
                    error = "扣子的插件这趟没跑成（插件把「${toolOut!!.trim().take(40)}」当答句透传）：稍后再问，或先问不联网的事；根治要在扣子控制台换掉这个插件"
                    null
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
        // 12-06 实探（直连 /v3/chat）：「缺的就说缺」这条指令无条件挂在**所有**问句前，闲聊问
        // 活动/资讯时 bot 把「事实表里没有」当成了「这条我没有真数据源」的由头（owner 实测复现）。
        // 收窄成只约束**数字与状态**：车宠自身状态以外的问题（闲聊、资讯、活动）正常回答，
        // 联网能查就查 —— 诚实红线留在数字上，不再外溢成对整个话题的推辞。
        // 英语陪练/讲故事整条不喂：事实表对这两路只有干扰（陪练的「中英混杂」一半是它带出来的，
        // 讲故事根本用不上车况），历史各自按人格分道（AiGateway tracks）
        val composed = when (persona) {
            Persona.EnglishTutor, Persona.StoryTeller -> buildString {
                append(persona.identity).append('\n')
                append("本轮消息：").append(question)
            }
            else -> buildString {
                append(persona.identity).append('\n')
                append("车宠自身状态（数字只能来自这里，不要编；之外的闲聊、资讯、活动类问题正常回答，联网能查就查）：\n")
                    .append(facts).append('\n')
                append("用户问题：").append(question)
            }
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

    /**
     * `conversation.chat.failed` 的 data 里带的是 `last_error:{code,msg}` —— 实测两种：
     * 4028 是积分用完、4009 是请求过密被限流。原样贴 JSON 现场读不出下一步动作（等刷新、升级付费、
     * 还是改代码），所以这两个码翻成人话，其余仍照 payload 报。
     *
     * 4028 那句里的「每天登录领 120」是 owner 12-04 给的口径（不是我从报错里读出来的），
     * 所以下一步动作写的是"去扣子领当天积分"而不是"等明天"——领之前等是等不来的。
     */
    private fun failedLine(payload: String): String {
        val o = runCatching { json.parseToJsonElement(payload) as? JsonObject }.getOrNull()
        val err = o?.get("last_error") as? JsonObject
        val code = (err?.get("code") as? JsonPrimitive)?.content
        val known = when (code) {
            "4028" -> "扣子当天积分用完了（每天登录领 120）：去扣子领一下，或升级付费版"
            "4009" -> "扣子把这个请求限流了（请求太频繁），稍等一下再问"
            null -> null
            else -> "扣子报错 $code：${(err?.get("msg") as? JsonPrimitive)?.content ?: "没给原因"}"
        }
        if (known != null) return known
        // JsonNull 上取 content 会抛，这里照旧兜住：认不出原因就贴原文前 80 字，不许把解析异常冒到流式回调里
        val msg = runCatching {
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

        /** 非流错误体里的业务码：`{"code":4009,"msg":"API Request limit"}` → 「业务码 4009：API Request limit」 */
        internal fun apiErrorOf(text: String): String? = runCatching {
            val obj = json.parseToJsonElement(text) as? JsonObject ?: return null
            val code = (obj["code"] as? JsonPrimitive)?.content ?: return null
            if (code == "0") return null
            "业务码 $code：${(obj["msg"] as? JsonPrimitive)?.content?.ifBlank { "没给原因" } ?: "没给原因"}"
        }.getOrNull()

        private fun streamPost(
            url: String,
            body: String,
            headers: Map<String, String>,
            readMs: Long,
            onLine: (String) -> Unit,
        ) {
            assertRealAiNetworkAllowed() // 测试进程禁真出网（见 Providers.kt 同名护栏；扣子这跳就是烧积分那跳）
            val builder = Request.Builder().url(url).post(body.toRequestBody("application/json".toMediaType()))
            headers.forEach { (k, v) -> builder.header(k, v) }
            val call = client.newBuilder().readTimeout(readMs.coerceIn(1_000, 60_000), TimeUnit.MILLISECONDS)
                .build().newCall(builder.build())
            call.execute().use { resp ->
                if (!resp.isSuccessful) {
                    throw HttpStatusException(resp.code, resp.body?.string().orEmpty().take(160).replace('\n', ' '))
                }
                // 扣子失败也回 HTTP 200，只是正文是一坨 JSON 而不是流（12-03 实测限流：
                // `{"code":4009,"msg":"API Request limit"}`）。不认这一层，界面只能说「回了空正文」，
                // 现场分不清是限流、额度、Bot 没发布还是鉴权过期 —— 这几种下一步动作完全不同。
                if (!resp.header("Content-Type").orEmpty().contains("text/event-stream")) {
                    val text = resp.body?.string().orEmpty()
                    throw HttpStatusException(resp.code, apiErrorOf(text) ?: text.take(160).replace('\n', ' '))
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
