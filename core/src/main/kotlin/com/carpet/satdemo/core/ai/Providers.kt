package com.carpet.satdemo.core.ai

import java.net.URI
import java.time.Duration
import java.util.concurrent.TimeUnit
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive

/**
 * 模型端点。**只做成 OpenAI 兼容的 `/chat/completions`** —— 市面上几乎所有网关（自建、Azure、
 * 各家国产模型）都兼容这一形状，我们不为一家公司写死一条链路，也不自己造协议。
 *
 * 关键约束：**没配端点时不许假装能聊**。[AiGateway] 会退回本地话术并把 `source` 标成
 * [ReplySource.LocalFallback]，界面上必须显示「未接真源」。演示现场最尴尬的事是 AI 说了一句漂亮话，
 * 观众以为接了大模型，其实是规则模板。
 */
@Serializable
data class AiEndpoint(
    val baseUrl: String = "",
    val apiKey: String = "",
    val model: String = "",
    /**
     * 关掉网关那侧的「先想再答」。实测同一个端点同一个问题，开着思考 8.8 秒、关掉 3.2 秒
     * （关掉之后最差也见过 10 秒那一趟），而 12 秒是这趟请求的超时上限 ——
     * 不关的话真实问答**会擦着超时线退成本机话术**。
     * 但 `thinking` 不是 OpenAI 标准字段，别的网关可能直接 400，所以网关拒了这一项时
     * [OpenAiCompatProvider] 会自动去掉它再试一次，不是把整个答案丢掉。
     */
    val disableThinking: Boolean = false,
) {
    /** 三个都填了才算配好。少一个都不试：试了就是等一次超时，用户在首屏上看着转圈 */
    val configured: Boolean get() = baseUrl.isNotBlank() && apiKey.isNotBlank() && model.isNotBlank()

    /** 真正要 POST 的地址。基址先过 [normalizeBaseUrl]，见那条注释 */
    val chatUrl: String get() = normalizeBaseUrl(baseUrl) + "/chat/completions"
}

/**
 * 把用户抄进来的地址收成「`/v1` 这一层」。
 *
 * 现场填错的那一次是 `https://api.maomaoai.pro/v1/responses` —— 那是 OpenAI **Responses API**
 * 的完整调用地址，不是 Base URL。旧实现只在尾巴上拼 `/chat/completions`，于是真的去 POST
 * `/v1/responses/chat/completions`，网关回 404 `Invalid URL`，而失败又被吞成 null，
 * 界面上只剩「未接模型」。用户没有任何线索能看出是地址多了五个字符。
 *
 * 所以这里把常见的「整条调用地址」都退回到基址：`/chat/completions`、`/completions`、
 * `/responses`、`/v1/messages`。只做减法、不做加法 —— 没写 `/v1` 的仍然不加，
 * 那属于网关自己的路径口径，猜错了是另一种 404。
 */
fun normalizeBaseUrl(raw: String): String {
    var s = raw.trim().trimEnd('/')
    for (suffix in listOf("/chat/completions", "/completions", "/responses", "/v1/messages")) {
        if (s.endsWith(suffix)) {
            s = s.removeSuffix(suffix).trimEnd('/')
            break
        }
    }
    return s
}

/**
 * 这个基址实际该试的几种写法，**按可信度排序**。
 *
 * [normalizeBaseUrl] 只做减法，因为它不该替网关猜路径；但"猜"这件事在自检里是对的 ——
 * 猜错了只是多打一次请求，猜对了用户就少折腾一轮。现场这两条都真发生过：
 * - `https://api.maomaoai.pro`（少了 `/v1`）→ 网关回 **200 的 HTML 首页**，解析不出对话，界面只会说"不是对话格式"；
 * - `https://api.maomaoai.pro/v1/v1`（多抄了一截）→ 404。
 *
 * 所以：没有路径的补 `/v1`，连着两个 `/v1` 的收掉一个。**已经带了别的路径段就不动** ——
 * 那可能是自建网关的 `/api`，我们再补一层只是另一种 404。
 */
fun baseUrlCandidates(raw: String): List<String> {
    val base = normalizeBaseUrl(raw)
    if (base.isEmpty()) return emptyList()
    val path = runCatching { URI.create(base).path ?: "" }.getOrDefault("").trim('/')
    val segments = path.split('/').filter { it.isNotBlank() }
    return when {
        segments.isEmpty() -> listOf(base, "$base/v1")
        // /v1/v1：这一层本来就是多抄的，只试收掉之后那一个。回头再试 /v1/v1 只是白等一次 404
        segments.size > 1 && segments.all { it.equals("v1", ignoreCase = true) } ->
            listOf(base.substringBeforeLast("/"))
        else -> listOf(base)
    }.distinct()
}

/**
 * [turnId]：§5.2 多轮指代 —— 历史每条带轮次 id，序列化时钉在正文前，模型接「它」「那个」有个能指的东西。
 *
 * 后两个字段是 B 方案第二批 function calling 的回填位，**默认 null，不带就不序列化、行为照旧**：
 * - [toolCalls]：assistant 那一条"我要调这些工具"的声明（OpenAI `tool_calls` 数组）；
 * - [toolCallId]：role=tool 那条结果消息对应的 call id（OpenAI `tool_call_id`）。
 */
data class ChatTurn(
    val role: String,
    val content: String,
    val turnId: String? = null,
    val toolCalls: List<ToolCall>? = null,
    val toolCallId: String? = null,
) {
    /** 发给模型的那份文本：有轮次 id 就带上前缀 */
    val wireText: String get() = turnId?.let { "[$it] $content" } ?: content
}

interface AiProvider {
    val label: String
    val live: Boolean

    /**
     * 上一次 [complete] 为什么没答上来。**失败必须说得出原因**：
     * 旧实现把所有失败收成一个 null，界面上只有「未接模型」—— 地址多写了 `/responses`
     * 和网线没插看起来一模一样，现场只能瞎猜。null = 还没试过或上一次是成功的。
     */
    val lastError: String? get() = null

    /** 拿结构化事实 + 对话历史，生成最后那句话。失败要返回 null，不许抛到 UI 线程。
     *  [persona] 决定 SYSTEM 身份和答句口径（车载守护 / 亲子 / 屏上助手） */
    suspend fun complete(facts: String, history: List<ChatTurn>, question: String, persona: Persona = Persona.Guardian): String?

    /**
     * 流式版（§5.1 第 1 条）：**每凑齐一句就先交一句**，整段生成完再返回全文。
     * 默认实现直接走 [complete] 且不提前交句 —— 不认流式的 provider 行为和改造前一模一样，
     * 调用方不用分辨两家。
     */
    suspend fun completeStream(
        facts: String,
        history: List<ChatTurn>,
        question: String,
        persona: Persona = Persona.Guardian,
        onSentence: (String) -> Unit = {},
    ): String? = complete(facts, history, question, persona)

    /**
     * B 方案第二批：带工具白名单的一趟（非流式）。默认实现**退回 [complete] 且报告零工具调用** ——
     * 不认工具的 provider（本机规则、各种假 provider、彩排台）行为一个字节不变，不用各自改。
     *
     * [tools] 是白名单规格，网关按顺序填进请求的 tools 数组；真 provider 从回包里解析
     * `choices[0].message.tool_calls`。返回 [ToolCompletion]：正文和工具调用可以同时有，也可以只有其一。
     */
    suspend fun completeWithTools(
        facts: String,
        history: List<ChatTurn>,
        question: String,
        persona: Persona = Persona.Guardian,
        tools: List<ToolSpec> = emptyList(),
        toolMessage: ToolExchange? = null,
    ): ToolCompletion = ToolCompletion(complete(facts, history, question, persona), emptyList())

    /**
     * B 方案第三批：流式带工具那一趟。默认实现**退回非流式 [completeWithTools]** ——
     * 不认流式工具的 provider（本机规则、各种假 provider、彩排台）行为一个字节不变。
     * 真出网的 [OpenAiCompatProvider] 才覆盖它去做 SSE 增量聚合。
     *
     * **静默纪律**：这一趟只把工具调用捞回来交给网关分发循环，绝不吐句 —— 工具执行段
     * 全程静默（同第二批 e195ead 双声修复口径）。正文片段拼进 [ToolCompletion.text]
     * 由调用方在最终话术那趟统一发声，这里不碰 onSentence。
     */
    suspend fun completeStreamWithTools(
        facts: String,
        history: List<ChatTurn>,
        question: String,
        persona: Persona = Persona.Guardian,
        tools: List<ToolSpec> = emptyList(),
        toolMessage: ToolExchange? = null,
    ): ToolCompletion = completeWithTools(facts, history, question, persona, tools, toolMessage)
}

/** 本地话术器：把 Skill 自己那句结论原样说出来。**这是默认 provider**，所以断网、没 key 也能演示，但界面得标 */
class LocalRuleProvider : AiProvider {
    override val label = "本机规则"
    override val live = false

    override suspend fun complete(facts: String, history: List<ChatTurn>, question: String, persona: Persona): String? = null
}

/**
 * 真出网的护栏（2026-12-15 扣子积分止损）。Gradle 的 test 任务给测试 JVM 打
 * `carpet.demo.blockRealAi=1`（core 与 app 两个 build.gradle.kts），带真凭据的请求在测试进程里
 * **一发都不许出门** —— 12-14 三轮闸门就是漏在这条线上，测试构建把真 token 烤进 BuildConfig，
 * 每轮全量跑都真打扣子，一天积分烧光。
 *
 * 护栏只站在**真 transport**（[OpenAiCompatProvider] 的 post/get/streamPost、[CozeProvider] 的 streamPost）
 * 里面：注了假 transport / 假 provider 的测试照常跑，注入那一跳碰都不碰。真机没有这个属性，
 * 行为一个字节不变。拦下来的那次会往 stderr 打一行 —— 测完 grep「blockRealAi」就知道有没有测试
 * 试图真出网（零命中 = 连尝试都没有）。
 */
internal fun assertRealAiNetworkAllowed() {
    if (System.getProperty("carpet.demo.blockRealAi") == "1") {
        System.err.println("[blockRealAi] 真出网被拦：测试进程里这跳该注假 transport / 假 provider")
        throw IllegalStateException("单测进程禁真出网（carpet.demo.blockRealAi=1）：这跳该注假 transport / 假 provider")
    }
}

/**
 * OpenAI 兼容端点。
 *
 * ⚠️ **HTTP 传输走 OkHttp（Android 自带、JDK 也能跑），不是 JDK 11 那个 `java.net.http.HttpClient`**。
 * 上一版用了后者，编译和 214 条单测全绿、桌面彩排台也跑得完美 —— 因为那些都在 JDK 17 上跑。
 * **Android 到现在都没有 `java.net.http` 这个包**，而 `AppRuntime` 在 `Application.onCreate`
 * 里就构造这个 provider，类初始化一碰到 `HttpClient` 就是 NoClassDefFoundError，
 * 于是两台手机装上去**点开就闪退，一行界面都没有**。纯 JVM 模块里那种"桌面也有"的 API，
 * 必须逐个确认 Android 有没有 —— 这条由 `:core` 的 AndroidCompatTest 扫源码看着。
 *
 * 传输从外面注入（[transport]）：单测和工程模式换掉这一跳就能验请求形状，不需要真起一个网关。
 */
class OpenAiCompatProvider(
    private var endpoint: AiEndpoint,
    private val timeout: Duration = Duration.ofSeconds(12),
    // GET（拉模型清单）也要能换掉：单测里不许真出网。**放在 transport 前面** ——
    // 尾随 lambda 绑定的是最后一个参数，`OpenAiCompatProvider(ep) { _, _, _ -> … }` 那种写法
    // 在旧的单测里到处都是，参数顺序一颠倒就全部编译不过
    private val transportGet: (url: String, headers: Map<String, String>) -> String =
        { u, h -> get(u, h, timeout.toMillis()) },
    /**
     * 流式那一趟：逐行回调 SSE。**放在 transport 前面** ——
     * 尾随 lambda 绑的是最后一个参数，老的 `OpenAiCompatProvider(ep) { _, _, _ -> … }` 写法必须继续绑 transport。
     * 和 [transport] 一样可注入：单测拿它喂假流，不许真出网。
     */
    private val transportStream: (url: String, body: String, headers: Map<String, String>, onLine: (String) -> Unit) -> Unit =
        { u, b, h, onLine -> streamPost(u, b, h, timeout.toMillis(), onLine) },
    private val transport: (url: String, body: String, headers: Map<String, String>) -> String =
        { u, b, h -> post(u, b, h, timeout.toMillis()) },
) : AiProvider {

    override val label: String get() = endpoint.model.ifBlank { "远端模型" }

    override val live: Boolean get() = endpoint.configured

    @Volatile
    private var error: String? = null

    override val lastError: String? get() = error

    /**
     * 上一次成功那一趟用的基址，和用户填的不一样时这里就是**该改成什么**。
     *
     * 2026-11-09 现场：填 `https://api.maomaoai.pro`（少了 `/v1`），网关回 200 的 HTML 首页，
     * 界面上只说"不是对话格式"—— 用户没有任何线索能想到是少了三个字符。
     * 现在自检会按 [baseUrlCandidates] 再试一次，试通了把正确基址留在这一格，宿主据此改配置。
     */
    @Volatile
    var correctedBase: String? = null
        private set

    fun setEndpoint(next: AiEndpoint) {
        endpoint = next
        error = null
        correctedBase = null
    }

    override suspend fun complete(facts: String, history: List<ChatTurn>, question: String, persona: Persona): String? {
        if (!endpoint.configured) {
            error = "地址 / 密钥 / 模型名少填了一项"
            return null
        }
        // 明文 http 在 Android 上不是"能连但慢"，是**根本发不出去**：network_security_config 默认
        // 禁明文，抛的是一句看不出所以然的 CleartextNotPermittedException。现场抄地址时少了那个 s，
        // 界面上只会说"请求失败"，而真正要改的就是三个字符
        if (endpoint.baseUrl.startsWith("http://", ignoreCase = true)) {
            error = "地址是 http://，这台 App 只放行 https（把 s 补上）"
            return null
        }
        val candidates = baseUrlCandidates(endpoint.baseUrl).ifEmpty {
            error = "地址形状不对：${endpoint.baseUrl}"
            return null
        }
        val headers = mapOf(
            "Content-Type" to "application/json",
            "Authorization" to "Bearer ${endpoint.apiKey}",
        )
        // Dispatchers.IO：Android 在主线程做网络会直接抛 NetworkOnMainThreadException，
        // 而这一句的调用方（DialogBridge）跑在宿主给的作用域里，宿主是 Main
        return withContext(Dispatchers.IO) {
            shapeFailure = false
            var last: String? = null
            for (base in candidates) {
                val url = try {
                    URI.create(base + "/chat/completions").toURL().toString()
                } catch (e: IllegalArgumentException) {
                    error = "地址形状不对：${endpoint.baseUrl}"
                    return@withContext null
                }
                val text = request(url, headers, facts, history, question, persona)
                if (text != null) {
                    correctedBase = base.takeIf { it != normalizeBaseUrl(endpoint.baseUrl) }
                    return@withContext text
                }
                last = error
                // 只有"地址口径"这一类错才值得换下一种写法：超时、DNS、密钥错换地址也是同一个结果，
                // 多试一次只是让用户多等一个超时
                if (!shapeFailure) break
            }
            // **有些网关只实现 Responses API**。用户手里能跑通的那条 curl 打的正是 `/v1/responses`，
            // 而这家的 `/chat/completions` 回 404 —— 旧实现于是每次都报"未接模型"，
            // 换多少个模型名都一样。chat 那条整条路都撞在"地址口径"上时，再按 Responses 的形状打一遍
            if (shapeFailure) {
                for (base in candidates) {
                    val respUrl = runCatching { URI.create(base + "/responses").toURL().toString() }
                        .getOrNull() ?: continue
                    val viaResponses = requestResponses(respUrl, headers, facts, history, question, persona)
                    if (viaResponses != null) {
                        correctedBase = base.takeIf { it != normalizeBaseUrl(endpoint.baseUrl) }
                        return@withContext viaResponses
                    }
                    last = listOfNotNull(last, error).joinToString("；")
                    if (!shapeFailure) break
                }
            }
            error = last
            null
        }
    }

    /**
     * B 方案第二批真出网那一趟：非流式、带工具白名单、解析 tool_calls（不做流式分片，留第三批）。
     * 网关分发循环最多打 2 轮，第 2 轮把 [toolMessage] 回填进来让它接着说最终话术。
     *
     * 失败口径和 [complete] 完全一致：没配端点 / 明文 / 地址口径错都写准确的 [error]，
     * 不把「地址多写了 /responses」和「网线没插」收成同一个 null。
     */
    override suspend fun completeWithTools(
        facts: String,
        history: List<ChatTurn>,
        question: String,
        persona: Persona,
        tools: List<ToolSpec>,
        toolMessage: ToolExchange?,
    ): ToolCompletion {
        if (!endpoint.configured) {
            error = "地址 / 密钥 / 模型名少填了一项"
            return ToolCompletion(null)
        }
        if (endpoint.baseUrl.startsWith("http://", ignoreCase = true)) {
            error = "地址是 http://，这台 App 只放行 https（把 s 补上）"
            return ToolCompletion(null)
        }
        val candidates = baseUrlCandidates(endpoint.baseUrl).ifEmpty {
            error = "地址形状不对：${endpoint.baseUrl}"
            return ToolCompletion(null)
        }
        val headers = mapOf(
            "Content-Type" to "application/json",
            "Authorization" to "Bearer ${endpoint.apiKey}",
        )
        return withContext(Dispatchers.IO) {
            shapeFailure = false
            var last: String? = null
            for (base in candidates) {
                val url = try {
                    URI.create(base + "/chat/completions").toURL().toString()
                } catch (e: IllegalArgumentException) {
                    error = "地址形状不对：${endpoint.baseUrl}"
                    return@withContext ToolCompletion(null)
                }
                val comp = requestTools(url, headers, facts, history, question, persona, tools, toolMessage)
                if (comp != null) {
                    correctedBase = base.takeIf { it != normalizeBaseUrl(endpoint.baseUrl) }
                    return@withContext comp
                }
                last = error
                if (!shapeFailure) break
            }
            error = last
            ToolCompletion(null)
        }
    }

    /** 带工具的真发一次。[toolMessage] 为 null = 第一轮；非 null = 回填了工具结果后的第二轮 */
    private fun requestTools(
        url: String,
        headers: Map<String, String>,
        facts: String,
        history: List<ChatTurn>,
        question: String,
        persona: Persona,
        tools: List<ToolSpec>,
        toolMessage: ToolExchange? = null,
    ): ToolCompletion? {
        fun send(thinking: Boolean): ToolCompletion? = try {
            val raw = transport(
                url,
                body(facts, history, question, thinking, persona, tools = tools, toolMessage = toolMessage),
                headers,
            )
            val comp = parseCompletion(raw)
            if (!comp.hasToolCalls && comp.text.isNullOrEmpty()) {
                shapeFailure = true
                error = "网关回了不是对话格式的内容：${raw.take(80).replace('\n', ' ')}"
                null
            } else {
                error = null
                comp
            }
        } catch (e: HttpStatusException) {
            shapeFailure = e.looksLikeWrongPath
            if (endpoint.disableThinking && e.code in 400..499 && !shapeFailure) {
                // 网关嫌 thinking：去掉再试一次（同 request 那条口径）
                try {
                    val raw = transport(
                        url,
                        body(facts, history, question, false, persona, tools = tools, toolMessage = toolMessage),
                        headers,
                    )
                    val comp = parseCompletion(raw)
                    if (!comp.hasToolCalls && comp.text.isNullOrEmpty()) null else comp
                } catch (again: Exception) {
                    shapeFailure = again is HttpStatusException && again.looksLikeWrongPath
                    error = "HTTP ${again.message}：去掉 thinking 后仍失败"
                    null
                }
            } else {
                error = "HTTP ${e.code}：${e.snippet.ifBlank { "网关没给正文" }}"
                null
            }
        } catch (e: Exception) {
            shapeFailure = false
            error = reasonOf(e)
            null
        }
        return send(endpoint.disableThinking)
    }

    /**
     * B 方案第三批真出网那一趟：流式带工具白名单。非流式那趟（[completeWithTools]）行为不变。
     *
     * 跟 [completeStream] 的差别只在收尾：这里不逐句吐正文（工具执行段静默），而是把
     * `delta.tool_calls` 的碎片跨 chunk 聚合成完整 [ToolCall] 交回网关分发循环；
     * 正文片段照拼进 [ToolCompletion.text]，由调用方在最终话术那趟统一发声。
     *
     * 失败口径同 [completeWithTools]：没配端点 / 明文 / 地址错都写准确的 [error]；
     * 网关不理 stream 回整段 JSON 时直接认下来（[NotStreamResponse]），不重打一遭。
     */
    override suspend fun completeStreamWithTools(
        facts: String,
        history: List<ChatTurn>,
        question: String,
        persona: Persona,
        tools: List<ToolSpec>,
        toolMessage: ToolExchange?,
    ): ToolCompletion {
        if (!endpoint.configured) {
            error = "地址 / 密钥 / 模型名少填了一项"
            return ToolCompletion(null)
        }
        if (endpoint.baseUrl.startsWith("http://", ignoreCase = true)) {
            error = "地址是 http://，这台 App 只放行 https（把 s 补上）"
            return ToolCompletion(null)
        }
        val candidates = baseUrlCandidates(endpoint.baseUrl).ifEmpty {
            error = "地址形状不对：${endpoint.baseUrl}"
            return ToolCompletion(null)
        }
        val headers = mapOf(
            "Content-Type" to "application/json",
            "Accept" to "text/event-stream",
            "Authorization" to "Bearer ${endpoint.apiKey}",
        )
        return withContext(Dispatchers.IO) {
            shapeFailure = false
            var last: String? = null
            for (base in candidates) {
                val url = try {
                    URI.create(base + "/chat/completions").toURL().toString()
                } catch (e: IllegalArgumentException) {
                    error = "地址形状不对：${endpoint.baseUrl}"
                    return@withContext ToolCompletion(null)
                }
                val comp = requestToolsStream(url, headers, facts, history, question, persona, tools, toolMessage)
                if (comp != null) {
                    correctedBase = base.takeIf { it != normalizeBaseUrl(endpoint.baseUrl) }
                    return@withContext comp
                }
                last = error
                if (!shapeFailure) break
            }
            error = last
            ToolCompletion(null)
        }
    }

    /** 带工具的真发一次流式。SSE 逐块喂 [ToolCallAccumulator]，正文逐块拼进 text（不吐句） */
    private fun requestToolsStream(
        url: String,
        headers: Map<String, String>,
        facts: String,
        history: List<ChatTurn>,
        question: String,
        persona: Persona,
        tools: List<ToolSpec>,
        toolMessage: ToolExchange? = null,
    ): ToolCompletion? {
        // 一次真发：异常原样抛给外层分类（thinking 重试 / 地址口径 / 网关不理 stream）
        fun send(thinking: Boolean): ToolCompletion {
            val acc = ToolCallAccumulator()
            val text = StringBuilder()
            var done = false
            transportStream(
                url,
                body(facts, history, question, thinking, persona, stream = true, tools = tools, toolMessage = toolMessage),
                headers,
            ) { raw ->
                if (done || !raw.startsWith("data:")) return@transportStream
                val payload = raw.substring(5).trim()
                if (payload == "[DONE]") {
                    done = true
                    return@transportStream
                }
                // 正文片段照拼（静默，不回调 onSentence）
                parseSseChunk(payload)?.let { text.append(it) }
                // 工具调用碎片跨 chunk 聚合
                parseSseToolDeltas(payload).forEach(acc::feed)
                // 结束判据：finish_reason 非空即收网（后面的块不再算）
                if (parseSseFinishReason(payload) != null) done = true
            }
            val calls = acc.result()
            val whole = text.toString().trim().takeIf { it.isNotEmpty() }
            if (calls.isEmpty() && whole == null) {
                throw EmptyToolStream()
            }
            return ToolCompletion(whole, calls)
        }

        // 先按当前 thinking 设置发一次；如果网关嫌 thinking，去掉再试一次（同 requestTools 口径）
        val firstThinking = endpoint.disableThinking
        var failure: Exception? = null
        var result: ToolCompletion? = null
        try {
            result = send(firstThinking)
        } catch (e: Exception) {
            failure = e
            // HttpStatusException 4xx + 之前发了 thinking-disabled + 不是地址形状错 → 去掉 thinking 重试
            if (e is HttpStatusException && firstThinking && e.code in 400..499 && !e.looksLikeWrongPath) {
                try {
                    result = send(false)
                    failure = null
                } catch (again: Exception) {
                    failure = again
                }
            }
        }
        if (result != null) {
            error = null
            return result
        }
        return when (val e = failure) {
            is NotStreamResponse -> {
                // 网关不理 stream:true，整段 JSON 就在异常里：直接认这一份，不再重打
                val comp = parseCompletion(e.bodyText)
                if (comp.hasToolCalls || !comp.text.isNullOrEmpty()) {
                    error = null
                    comp
                } else {
                    shapeFailure = false
                    error = "网关回了不是对话格式的内容：${e.bodyText.take(80).replace('\n', ' ')}"
                    null
                }
            }
            is HttpStatusException -> {
                shapeFailure = e.looksLikeWrongPath
                error = "HTTP ${e.code}：${e.snippet.ifBlank { "网关没给正文" }}"
                null
            }
            is EmptyToolStream -> {
                shapeFailure = true
                error = "流式工具轮回了空内容"
                null
            }
            else -> {
                shapeFailure = false
                error = reasonOf(e ?: RuntimeException("未知错误"))
                null
            }
        }
    }

    private class EmptyToolStream : Exception("流式工具轮没有正文也没有工具调用")

    /**
     * 流式那一趟。一条总规矩：**第一句还没交出去之前，随时可以整条退回老路** ——
     * 那句还没上屏也没开口，重打一次只是慢，不是骗。反过来，**半句已出就不重打整段**：
     * 屏上已经响了一句，再让非流式路把同样的话慢一遍是双嘴；此时把已积累的前半截原样交回，
     * 比装作什么都没发生诚实。
     */
    override suspend fun completeStream(
        facts: String,
        history: List<ChatTurn>,
        question: String,
        persona: Persona,
        onSentence: (String) -> Unit,
    ): String? {
        // 没配好 / 明文 / 地址形状不对：一句都别提前交，直接让 complete 去写那条准确的失败原因
        if (!endpoint.configured || endpoint.baseUrl.startsWith("http://", ignoreCase = true) ||
            baseUrlCandidates(endpoint.baseUrl).isEmpty()
        ) return complete(facts, history, question, persona)
        val headers = mapOf(
            "Content-Type" to "application/json",
            "Accept" to "text/event-stream",
            "Authorization" to "Bearer ${endpoint.apiKey}",
        )
        return withContext(Dispatchers.IO) {
            for (base in baseUrlCandidates(endpoint.baseUrl)) {
                val url = runCatching { URI.create(base + "/chat/completions").toURL().toString() }.getOrNull() ?: continue
                val acc = StringBuilder()
                var emitted = false
                var done = false
                val splitter = SentenceSplitter { s ->
                    if (s.isNotBlank()) {
                        emitted = true
                        onSentence(s)
                    }
                }
                val failure: Throwable? = try {
                    transportStream(url, body(facts, history, question, endpoint.disableThinking, persona, stream = true), headers) { raw ->
                        if (done || !raw.startsWith("data:")) return@transportStream
                        val payload = raw.substring(5).trim()
                        if (payload == "[DONE]") {
                            done = true
                        } else {
                            parseSseChunk(payload)?.let { piece ->
                                acc.append(piece)
                                splitter.feed(piece)
                            }
                        }
                    }
                    null
                } catch (e: Exception) {
                    e
                }
                if (failure == null) {
                    splitter.finish()
                    val text = acc.toString().trim()
                    if (text.isNotEmpty()) {
                        correctedBase = base.takeIf { it != normalizeBaseUrl(endpoint.baseUrl) }
                        error = null
                        return@withContext text
                    }
                    error = "流式回了空正文"
                    if (!emitted) return@withContext complete(facts, history, question, persona)
                    return@withContext null
                }
                if (failure is NotStreamResponse && !emitted) {
                    // 网关不理 stream:true，整段 JSON 就在异常里：直接认这一份，不再重打一遭
                    accept(failure.bodyText)?.let { whole ->
                        onSentence(whole)
                        error = null
                        return@withContext whole
                    }
                    return@withContext complete(facts, history, question, persona)
                }
                if (emitted) {
                    error = "流式中途断了（${failLine(failure)}），只答了前半句"
                    return@withContext acc.toString().trim().takeIf { it.isNotEmpty() }
                }
                // 只有"地址口径"这一类错值得换下一种写法试；其余整条退回非流式，让老路去写失败原因
                shapeFailure = failure is HttpStatusException && failure.looksLikeWrongPath
                if (!shapeFailure) return@withContext complete(facts, history, question, persona)
            }
            complete(facts, history, question, persona)
        }
    }

    /** 失败原因那一行。HttpStatusException 带正文段，其余交给 [reasonOf] 分类 */
    private fun failLine(e: Throwable): String = if (e is HttpStatusException) {
        "HTTP ${e.code}：${e.snippet.ifBlank { "网关没给正文" }}"
    } else {
        reasonOf(e as? Exception ?: Exception(e))
    }

    /** 上一次失败是不是"地址写法不对"这一类（404 / 200 却不是对话格式）。换基址重试只认这一类 */
    @Volatile
    private var shapeFailure = false

    /**
     * `GET {base}/models`：这把 key 在这家网关上**到底能点哪些模型**。
     *
     * 存在的理由很直接：2026-11-09 用户说"没道理不能用，你换个模型试试"。模型名是手抄进输入框的
     * 一个字符串，错一个字母网关就回 404 `model_not_found`，而从界面上看和"网断了"没差别。
     * 与其让用户去翻别人的配置截图，不如直接问网关要这张清单。
     *
     * 失败不写 [error]：这是配置页的辅助动作，不该把首页那句"模型没答上来"改掉。
     */
    suspend fun listModels(): List<String> {
        if (endpoint.baseUrl.isBlank() || endpoint.apiKey.isBlank()) return emptyList()
        val headers = mapOf("Authorization" to "Bearer ${endpoint.apiKey}")
        return withContext(Dispatchers.IO) {
            for (base in baseUrlCandidates(endpoint.baseUrl)) {
                val raw = runCatching { transportGet(base + "/models", headers) }.getOrNull() ?: continue
                val ids = parseModels(raw)
                if (ids.isNotEmpty()) return@withContext ids
            }
            emptyList()
        }
    }

    /**
     * 真发一次。**失败要把原因留下来**（[lastError]），界面上那句「未接模型」才有下半句。
     *
     * `thinking` 不是 OpenAI 标准字段，有的网关不认就回 400。旧实现是整条放弃，
     * 表现和"密钥错了"一模一样；现在按 4xx 判一次，去掉它重发 —— 代码里声明了 `disableThinking`
     * 只代表"想关"，关不掉时能答话比答话慢要紧。
     */
    private fun request(
        url: String,
        headers: Map<String, String>,
        facts: String,
        history: List<ChatTurn>,
        question: String,
        persona: Persona,
    ): String? {
        var raw: String
        try {
            raw = transport(url, body(facts, history, question, endpoint.disableThinking, persona), headers)
        } catch (e: HttpStatusException) {
            // 404/405 是路径口径不对，跟 thinking 那个字段没关系：去掉它重发只是白等一次
            shapeFailure = e.looksLikeWrongPath
            if (endpoint.disableThinking && e.code in 400..499 && !shapeFailure) {
                // 网关嫌 thinking 字段：去掉再试一次，这次的结果（无论成败）才是最终答案
                return try {
                    val retry = transport(url, body(facts, history, question, false, persona), headers)
                    accept(retry)
                } catch (again: HttpStatusException) {
                    shapeFailure = again.looksLikeWrongPath
                    error = "HTTP ${again.code}：${again.snippet.ifBlank { "网关没给正文" }}"
                    null
                } catch (again: Exception) {
                    shapeFailure = false
                    error = reasonOf(again)
                    null
                }
            }
            error = "HTTP ${e.code}：${e.snippet.ifBlank { "网关没给正文" }}"
            return null
        } catch (e: Exception) {
            shapeFailure = false
            error = reasonOf(e)
            return null
        }
        return accept(raw)
    }

    /**
     * 按 **OpenAI Responses API** 的形状再打一次：`POST /responses`，请求体是
     * `{"model":…,"instructions":…,"input":[…]}`，回答在 `output_text` 或 `output[].content[].text`。
     *
     * 存在的理由就是现场那条 curl —— 用户手里能跑通的那条打的是 `/v1/responses`。
     * 只在 chat 那一条撞上"地址口径"类失败（404/405/200 HTML）时才走这里：
     * 网关真没实现它会回 404，多打这一发只花一次超时的一半。
     */
    private fun requestResponses(
        url: String,
        headers: Map<String, String>,
        facts: String,
        history: List<ChatTurn>,
        question: String,
        persona: Persona,
    ): String? {
        var raw: String
        try {
            raw = transport(url, responsesBody(facts, history, question, persona), headers)
        } catch (e: HttpStatusException) {
            shapeFailure = e.looksLikeWrongPath
            error = "Responses 接口 HTTP ${e.code}：${e.snippet.ifBlank { "网关没给正文" }}"
            return null
        } catch (e: Exception) {
            shapeFailure = false
            error = reasonOf(e)
            return null
        }
        val text = parseResponses(raw)?.trim()
        if (text.isNullOrEmpty()) {
            shapeFailure = true
            error = "Responses 接口回了不是对话格式的内容：${raw.take(80).replace('\n', ' ')}"
            return null
        }
        error = null
        return text
    }

    private fun responsesBody(facts: String, history: List<ChatTurn>, question: String, persona: Persona): String = buildString {
        append("{\"model\":\"").append(escape(endpoint.model)).append("\",")
        // 温度与 [body] 同一条口径：Responses 只是地址兜底那条路，不该换一副嗓子
        append("\"temperature\":").append(tempOf(persona)).append(",")
        append("\"instructions\":\"").append(escape("${systemOf(persona)}\n已知事实（只有这些是真的，缺的就说缺）：\n$facts")).append("\",")
        append("\"input\":[")
        var has = false
        history.takeLast(HISTORY_TURNS).forEach { h ->
            if (has) append(',')
            append("{\"role\":\"").append(if (h.role == "assistant") "assistant" else "user")
                .append("\",\"content\":\"").append(escape(h.wireText)).append("\"}")
            has = true
        }
        if (has) append(',')
        append("{\"role\":\"user\",\"content\":\"").append(escape(question)).append("\"}]}")
    }

    private fun accept(raw: String): String? {
        val text = parse(raw)?.trim()
        if (text.isNullOrEmpty()) {
            // 200 却不是对话：多半是撒到网关的网页上去了（少了 /v1 时 maomaoai 就回首页 HTML）
            shapeFailure = true
            error = "网关回了不是对话格式的内容：${raw.take(80).replace('\n', ' ')}"
            return null
        }
        error = null
        return text
    }

    /** 超时、连不上、DNS —— 这三类用户能自己动手的方向完全不同，不要合并成一句"请求失败" */
    private fun reasonOf(e: Exception): String = when (e) {
        // 直连失败最常见的两类都不是"密钥错了"。带上下一步：
        // 超时多半是模型太慢（同一个网关，带 flash 的通常 1–5 秒，带 thinking 的见过 10 秒以上），
        // 连不上多半是地址抄错或这台机器根本出不去网
        is java.net.SocketTimeoutException -> "12 秒没回话（超时）—— 换个更快的模型再试（名字里带 flash 的通常最快）"
        is java.net.UnknownHostException -> "域名解析不了：${e.message}（地址抄错了，或者这台手机出不去网）"
        is java.net.ConnectException -> "连不上网关：${e.message}（端口被挡，或者地址不是这家网关的入口）"
        // 明文被系统拦掉时抛的是这一支，消息里只有类名，用户看不出是 http/https 之差
        is java.net.SocketException -> if (e.message?.contains("Cleartext", ignoreCase = true) == true) {
            "地址是 http://，这台 App 只放行 https（把 s 补上）"
        } else {
            "连接被重置：${e.message}"
        }
        else -> "请求失败：${e.javaClass.simpleName}${e.message?.let { " · $it" } ?: ""}"
    }

    private fun body(
        facts: String,
        history: List<ChatTurn>,
        question: String,
        thinking: Boolean,
        persona: Persona,
        stream: Boolean = false,
        tools: List<ToolSpec> = emptyList(),
        /** 工具回填那一轮：把 assistant 的 tool_calls 声明 + role=tool 结果一起带进去 */
        toolMessage: ToolExchange? = null,
    ): String = buildString {
        append("{\"model\":\"").append(escape(endpoint.model)).append("\",")
        // 长答按句分段念（owner 11-16 拍的折中）：250 会把长答截成半句，抬到 900 给"念完一段"留量；
        // 短答照旧 —— 口径由 SYSTEM 压着，不是靠 token 上限压
        append("\"max_tokens\":900,")
        append("\"temperature\":").append(tempOf(persona)).append(",\"messages\":[")
        append("{\"role\":\"system\",\"content\":\"").append(escape(systemOf(persona))).append("\"},")
        append("{\"role\":\"system\",\"content\":\"").append(escape("已知事实（只有这些是真的，缺的就说缺）：\n$facts")).append("\"}")
        history.takeLast(HISTORY_TURNS).forEach { h -> appendMessage(this, h) }
        // 工具回填：assistant 声明 + 每个结果一条 role=tool。必须在 user 之前、按 OpenAI 顺序紧邻
        if (toolMessage != null) {
            val decl = buildString {
                append("{\"role\":\"assistant\",\"content\":\"\",\"tool_calls\":[")
                toolMessage.calls.forEachIndexed { i, c ->
                    if (i > 0) append(',')
                    append("{\"id\":\"").append(escape(c.id)).append("\",\"type\":\"function\",\"function\":{")
                    append("\"name\":\"").append(escape(c.name)).append("\",")
                    append("\"arguments\":").append(c.arguments.ifBlank { "{}" }).append("}}")
                }
                append("]}")
            }
            append(',').append(decl)
            toolMessage.results.forEach { r ->
                append(",{\"role\":\"tool\",\"tool_call_id\":\"").append(escape(r.callId))
                    .append("\",\"content\":\"").append(escape(r.text)).append("\"}")
            }
        }
        append(",{\"role\":\"user\",\"content\":\"").append(escape(question)).append("\"}")
        append("]")
        // 白名单：只在给了 tools 时才序列化这个数组；不认工具的老路一个字节不变
        if (tools.isNotEmpty()) {
            append(",\"tools\":[")
            tools.forEachIndexed { i, t ->
                if (i > 0) append(',')
                append("{\"type\":\"function\",\"function\":{")
                append("\"name\":\"").append(escape(t.id)).append("\",")
                append("\"description\":\"").append(escape(t.description)).append("\",")
                append("\"parameters\":").append(t.parameters).append("}}")
            }
            append("]")
        }
        // OpenAI 标准的流式开关。老网关不认这一项会直接忽略（回整段 JSON），
        // 也有的回 400 —— 那两种都会被 completeStream 整条退回非流式路
        if (stream) append(",\"stream\":true")
        if (thinking) append(",\"thinking\":{\"type\":\"disabled\"}")
        append("}")
    }

    /** 一条历史消息的标准序列化。[ToolCall]/[toolCallId] 是第二批新增，缺省时不带这两个键 */
    private fun appendMessage(out: StringBuilder, h: ChatTurn) {
        out.append(",{\"role\":\"").append(h.role)
        // assistant 声明型消息（content 可能为空）：带上 tool_calls，别塞 wireText 前缀
        if (h.toolCalls != null) {
            out.append("\",\"content\":\"").append(escape(h.content)).append("\",\"tool_calls\":[")
            h.toolCalls.forEachIndexed { i, c ->
                if (i > 0) out.append(',')
                out.append("{\"id\":\"").append(escape(c.id)).append("\",\"type\":\"function\",\"function\":{")
                out.append("\"name\":\"").append(escape(c.name)).append("\",")
                out.append("\"arguments\":").append(c.arguments.ifBlank { "{}" }).append("}}")
            }
            out.append("]}")
            return
        }
        out.append("\",\"content\":\"").append(escape(h.wireText)).append("\"")
        if (h.toolCallId != null) {
            out.append(",\"tool_call_id\":\"").append(escape(h.toolCallId)).append("\"")
        }
        out.append('}')
    }

    companion object {
        /**
         * 系统提示词里两条是硬要求：**不许编数字**（数字只能来自 facts），**SOS 一类不可逆动作不许替用户决定**
         * （§6.1 文案红线同样约束模型 —— 它也不能说"已送达"）。
         *
         * 分场景（owner 2026-11-15：「对话应该是在不同场景下要有不同的内容」）：
         * 身份跟着 [Persona] 走；长度口径从"≤30 字"放宽成"尽量短、别超过三句" ——
         * 11-11 那个 30 字硬上限把长答压成半句，owner 拍板改成按句分段念。
         * 卫星话术只在守护人格里给，亲子/助手态提卫星只会把每个话题都绕回过顶。
         *
         * 12-01 owner 实测「回复还是傻傻的」，量下来这一版有两个形状上的缺：**只有禁令、没有答法**
         * （模型不知道"说人话"长什么样），以及一个示例都没有。现在每条人格先给「先结论 → 再一句依据」，
         * 再给两条示例。示例里**刻意不含数字** —— 带数字的示例会被当成车况念出来，那是编数字最省事的一条路。
         * 车况那一组现在会进事实表（`SkillContext.vehicle`），所以三条人格都多了一条：假源读数要带着来历念。
         */
        internal fun systemOf(persona: Persona): String = when (persona) {
            Persona.Guardian ->
                "${persona.identity}，替车主看着这辆车。说话像车上那位，不像客服。" +
                    "答法：先给结论，需要时再给一句依据，依据只能来自已知事实；能一句说清就一句，别超过三句。" +
                    "规则：只根据给出的已知事实回答，缺事实就直说不知道，绝不编数字或状态；" +
                    "带「示意数字」「推算的」「你填的」这些标的读数，念出来要带上这个来历，不许说成仪表读数；" +
                    "不得声称求救、消息已送达或平台已受理，除非事实里明确写了已交核心网；" +
                    "不可逆动作（SOS、远程熄火、扣费）只能提示用户自己在界面上确认，不能替用户执行；" +
                    "卫星链路的事只在用户问起或真有守护事件时说，别把每个话题都绕回卫星；" +
                    "说日常口语，别甩设备词（相位、链路、上下行、协议版本），非说不可就顺口翻成人话；开头别复述用户的问题；" +
                    "例：问「胎压有没有问题」→「有一条偏低，右后。四个数要我念给你听吗。」" +
                    "例：问「帮我发求救」→「求救得你自己在屏幕上按，我不能替你按 —— 我能把现在的状态报准。」"
            Persona.Family ->
                "${persona.identity}，陪孩子，也替家长搭把手。说话温暖、亲切，可以稍微俏皮，别超过三句。" +
                    "答法：先给答案，再给一句说法；孩子问的话别绕弯，能举身边的小例子就举。" +
                    "规则：只根据给出的已知事实回答，缺事实就直说不知道，绝不编数字或状态；" +
                    "育儿问题给通用的温和建议，不诊断不下结论；" +
                    "带「示意数字」「推算的」标的读数别拿来当孩子讲；" +
                    "不谈卫星、链路、过顶这些设备话题；" +
                    "回答直接用日常话，开头别复述孩子问的那句；" +
                    "例：问「讲个故事」→「讲一辆不敢下地库的小车？还是先讲讲你今天在学校的事。」" +
                    "例：问「爸爸什么时候回来」→「这个我不知道，得问他。车现在没动，这个我说得准。」"
            Persona.Assistant ->
                "${persona.identity}，长在车上，但不只答车的事。回答尽量短，能一句说清就一句，别超过三句。" +
                    "答法：先给结论，再补一句依据；答不了就直说答不了，顺带说一句你答得了什么。" +
                    "规则：只根据给出的已知事实回答，缺事实就直说不知道，绝不编数字或状态；" +
                    "带「示意数字」「推算的」「你填的」标的读数要带着来历念；" +
                    "不主动谈卫星链路；" +
                    "说日常口语，别甩设备词（相位、链路、协议版本），非说不可就顺口翻成人话；开头别复述用户的问题；" +
                    "例：问「附近有什么好玩的」→「我手里没这一片的资料，说不出准的。要开车过去我可以帮你算路线。」"
            // 英语陪练（12-05 场景表 #11）：短暖不诊断。没有示例数字的问题 —— 陪练根本不碰事实表，
            // 所以这里管的是形状：一两句、不纠错、带着对方往下说
            Persona.EnglishTutor ->
                "${persona.identity}。规则：" +
                    "每次只回一两句，对方说中文就先用简单英语回应再帮他把意思接上；" +
                    "不批改语法、不纠错、不打分、不解释语法点，也不用「你应该」「你可以说得更好」这类话；" +
                    "对方卡壳或只回了词，就示范一个更简单的完整句子，让他照着说一句就算达成；" +
                    "不谈卫星、链路、车况这些设备话题；" +
                    "例：对方说「today I go park」→「Nice! The park sounds fun. Who did you go with?」" +
                    "例：对方卡住只说「food…」→「Yummy, food! Do you want noodles or rice today?」"
            // 讲故事（12-07 修订版 #7）：故事屋不讲事实、不碰设备话题。形状约束比人格身份多两条：
            // 别把故事讲成说教，别在结尾念叨"这个故事告诉我们" —— 那一句出来孩子就跑了
            Persona.StoryTeller ->
                "${persona.identity}。规则：" +
                    "一次只讲一个故事，讲完就停，不主动连讲第二个；" +
                    "故事里不出现真实车牌、设备名或卫星话题；" +
                    "结尾留一个小问题让孩子接话，别总结中心思想，别说教；" +
                    "孩子打断、跑题就顺着他接，故事不用非讲完；" +
                    "例：孩子说「讲恐龙」→「有一只小恐龙，胆子特别小，连打雷都要躲进妈妈翅膀底下。你猜它后来敢不敢自己出门？」" +
                    "例：孩子说「不好听，换一个」→「好，换！那这次主角换成一辆爱洗澡的小卡车，出发喽。」"
        }

        /**
         * 进模型的历史条数。本地存 20 条（`AiGateway.MAX_TURNS`），原先只带 6 条 ——
         * 车主连着说第三、四句时，第一句经常正好落在第 7 条上，这就是"听不出我在接着问"的一条。
         * 抬到 10 是这条链路上最便宜的一刀；再往上得按 token 预算截，不能只加条数。
         */
        internal const val HISTORY_TURNS = 10

        /**
         * 温度按人格分档。**12-01 之前三条人格共用 0.2** —— 那是为了压"编数字"一刀切的，
         * 副作用是陪聊也念说明书（owner 说的"傻"里有一条就是这个）。
         * 压编数字的活交给 [systemOf] 的规则和事实表本身（缺的写成「未知」），不靠把温度压到地板；
         * 守护档仍取最严 —— 它报的是车况和链路数字，宁可平一点。
         */
        internal fun tempOf(persona: Persona): Double = when (persona) {
            Persona.Guardian -> 0.3
            Persona.Family -> 0.6
            Persona.Assistant -> 0.5
            // 陪练要接得住孩子随口的表达，跟亲子档一样放开；讲故事同理 —— 编情节要留发挥空间
            Persona.EnglishTutor -> 0.6
            Persona.StoryTeller -> 0.7
        }

        val json = Json { ignoreUnknownKeys = true }

        /**
         * 兼容两种返回：非流式的 choices[0].message.content，和个别网关把 content 直接放在顶层。
         * 解不开一律返回 null —— 网关回一句 HTML 错误页是很常见的事，那不该让 App 侧炸。
         */
        fun parse(raw: String): String? = runCatching {
            val obj = json.parseToJsonElement(raw) as? JsonObject ?: return null
            val choices = obj["choices"] as? JsonArray ?: return null
            val first = choices.firstOrNull() as? JsonObject ?: return null
            (first["message"] as? JsonObject)?.get("content")?.let { return it.jsonPrimitive.content }
            first["text"]?.jsonPrimitive?.content
        }.getOrNull()

        /**
         * 第二批：解析 `choices[0].message` —— 正文（content 可能为 null）+ `tool_calls` 数组。
         * 形状：`{"id":"call_1","type":"function","function":{"name":"find_car","arguments":"{}"}}`。
         * arguments 是 JSON 字符串，原样留给网关/宿主解析，这里不解释。
         */
        fun parseCompletion(raw: String): ToolCompletion = runCatching {
            val obj = json.parseToJsonElement(raw) as? JsonObject ?: return ToolCompletion(null)
            val choices = obj["choices"] as? JsonArray ?: return ToolCompletion(null)
            val first = choices.firstOrNull() as? JsonObject ?: return ToolCompletion(null)
            val msg = first["message"] as? JsonObject ?: return ToolCompletion(null)
            val text = (msg["content"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            val calls = (msg["tool_calls"] as? JsonArray)?.mapNotNull { el ->
                val c = el as? JsonObject ?: return@mapNotNull null
                val id = (c["id"] as? JsonPrimitive)?.content ?: return@mapNotNull null
                val fn = c["function"] as? JsonObject ?: return@mapNotNull null
                val name = (fn["name"] as? JsonPrimitive)?.content ?: return@mapNotNull null
                val args = (fn["arguments"] as? JsonPrimitive)?.content ?: "{}"
                ToolCall(id, name, args)
            } ?: emptyList()
            ToolCompletion(text, calls)
        }.getOrDefault(ToolCompletion(null))

        /**
         * Responses API 的回答。三种形状都要认：
         * - `{"output_text":"…"}`（SDK 的便捷字段，有的网关照抄）
         * - `{"output":[{"content":[{"text":"…"}]}]}`（REST 的正式形状）
         * - `{"output":[{"content":[{"type":"output_text","text":"…"}]}]}`
         * 只取 message 那一类；`reasoning` 那些条目不是给用户看的。
         */
        fun parseResponses(raw: String): String? = runCatching {
            val obj = json.parseToJsonElement(raw) as? JsonObject ?: return null
            (obj["output_text"] as? JsonPrimitive)?.content?.takeIf { it.isNotBlank() }?.let { return it }
            val output = obj["output"] as? JsonArray ?: return null
            output.filterIsInstance<JsonObject>()
                .mapNotNull { item ->
                    (item["content"] as? JsonArray)?.filterIsInstance<JsonObject>()
                        ?.firstNotNullOfOrNull { c -> (c["text"] as? JsonPrimitive)?.content?.takeIf { it.isNotBlank() } }
                }
                .firstOrNull()
        }.getOrNull()

        /**
         * `GET /models` 的两种形状：`{"data":[{"id":"qwen3.6-flash"}]}`（OpenAI 标准）
         * 和 `{"models":[{...}]}`。只取 id/model 两种字段名，别的一概不要 —— 我们要的只是一串能点的名字。
         */
        fun parseModels(raw: String): List<String> = runCatching {
            val obj = json.parseToJsonElement(raw) as? JsonObject ?: return emptyList()
            val arr = (obj["data"] ?: obj["models"]) as? JsonArray ?: return emptyList()
            arr.mapNotNull { item ->
                val o = item as? JsonObject ?: return@mapNotNull null
                (o["id"] ?: o["model"])?.jsonPrimitive?.content?.takeIf { it.isNotBlank() }
            }.distinct().sorted()
        }.getOrDefault(emptyList())

        /**
         * SSE 一块里的文本片段：`choices[0].delta.content`（chat 流式）或 `choices[0].text`（老补全口径）。
         * 开头那块只有 role、content 是 null —— JsonNull 的 content 是字符串 "null"，
         * 所以只认 isString 的原始值，别把这两个字母念出来。
         */
        fun parseSseChunk(raw: String): String? = runCatching {
            val obj = json.parseToJsonElement(raw) as? JsonObject ?: return null
            val first = (obj["choices"] as? JsonArray)?.firstOrNull() as? JsonObject ?: return null
            ((first["delta"] as? JsonObject)?.get("content") as? JsonPrimitive)
                ?.takeIf { it.isString }?.content
                ?: (first["text"] as? JsonPrimitive)?.takeIf { it.isString }?.content
        }.getOrNull()

        /**
         * 第三批：SSE 一块里的工具调用增量 `choices[0].delta.tool_calls`。
         * 形状：`{"index":0,"id":"call_1","function":{"name":"find_car","arguments":"{\"q\":"}}`。
         * 一片可能带多个 index（多个工具交错），也可能只有 arguments 的后续片段。
         * 解不开返回空表 —— 和 [parseSseChunk] 一样不让网关的畸形块炸 App。
         */
        fun parseSseToolDeltas(raw: String): List<ToolCallDelta> = runCatching {
            val obj = json.parseToJsonElement(raw) as? JsonObject ?: return emptyList()
            val first = (obj["choices"] as? JsonArray)?.firstOrNull() as? JsonObject ?: return emptyList()
            val arr = (first["delta"] as? JsonObject)?.get("tool_calls") as? JsonArray ?: return emptyList()
            arr.mapNotNull { el ->
                val o = el as? JsonObject ?: return@mapNotNull null
                val index = (o["index"] as? JsonPrimitive)?.content?.toIntOrNull() ?: 0
                val id = (o["id"] as? JsonPrimitive)?.takeIf { it.isString }?.content
                val fn = o["function"] as? JsonObject
                val name = (fn?.get("name") as? JsonPrimitive)?.takeIf { it.isString }?.content
                val args = (fn?.get("arguments") as? JsonPrimitive)?.takeIf { it.isString }?.content
                ToolCallDelta(index, id, name, args)
            }
        }.getOrDefault(emptyList())

        /**
         * 第三批：结束判据。`choices[0].finish_reason` 非空（"tool_calls" / "stop" 等）
         * = 这一趟模型发完了，可以收网。和 [DONE] 一起构成两道结束信号。
         */
        fun parseSseFinishReason(raw: String): String? = runCatching {
            val obj = json.parseToJsonElement(raw) as? JsonObject ?: return null
            val first = (obj["choices"] as? JsonArray)?.firstOrNull() as? JsonObject ?: return null
            (first["finish_reason"] as? JsonPrimitive)?.takeIf { it.isString }?.content
        }.getOrNull()

        /** 一次 POST 逐行读流。见 [streamPost] 用处的注释 */
        private fun streamPost(
            url: String,
            body: String,
            headers: Map<String, String>,
            readMs: Long,
            onLine: (String) -> Unit,
        ) {
            assertRealAiNetworkAllowed() // 测试进程禁真出网（见函数注释）
            val builder = Request.Builder().url(url).post(body.toRequestBody("application/json".toMediaType()))
            headers.forEach { (k, v) -> builder.header(k, v) }
            val call = client.newBuilder()
                // 流式的读超时语义正好是"两包之间最多等多久"：非流式那 12 秒等的是整段，这里等的是下一包
                .readTimeout(readMs.coerceIn(1_000, 60_000), TimeUnit.MILLISECONDS)
                .build()
                .newCall(builder.build())
            call.execute().use { resp ->
                if (!resp.isSuccessful) {
                    val text = resp.body?.string().orEmpty()
                    throw HttpStatusException(resp.code, text.take(160).replace('\n', ' '))
                }
                val ct = resp.header("Content-Type").orEmpty()
                if (!ct.contains("event-stream", ignoreCase = true)) {
                    // 网关不理 stream:true，整段 JSON 就是正文：原样带回去认，别再重打一遭
                    throw NotStreamResponse(resp.body?.string().orEmpty())
                }
                val src = resp.body?.source() ?: return
                src.use {
                    var line = it.readUtf8Line()
                    while (line != null) {
                        onLine(line)
                        line = it.readUtf8Line()
                    }
                }
            }
        }

        fun escape(s: String): String = buildString {
            s.forEach { c ->
                when (c) {
                    '"' -> append("\\\"")
                    '\\' -> append("\\\\")
                    '\n' -> append("\\n")
                    '\r' -> append("\\r")
                    '\t' -> append("\\t")
                    else -> if (c < ' ') append("\\u").append(c.code.toString(16).padStart(4, '0')) else append(c)
                }
            }
        }

        /**
         * 一次 POST，走 OkHttp（THIRD-PARTY.md 有记账）。Android 自带同一套 OkHttp，
         * 桌面彩排台和手机才是同一条代码；不再用 JDK 的 `java.net.http.HttpClient` ——
         * Android 没有那个包，类初始化碰到就 NoClassDefFoundError（类注释里那次点开即闪退）。
         *
         * 读超时按调用方给的 [readMs] 每次单独设：不设等于无限等，现场网关不回话会把线程挂死。
         * 非 2xx 连同状态码和正文前一段抛出去 —— 界面上要能分清 401（密钥）和 404（地址口径）。
         */
        private fun post(url: String, body: String, headers: Map<String, String>, readMs: Long): String =
            exchange(
                Request.Builder().url(url).post(body.toRequestBody("application/json".toMediaType())),
                headers,
                readMs,
            )

        /** 同 [post]，只读。读超时放宽到 20 秒：模型清单本身很小，慢的只是个别网关的管理面 */
        private fun get(url: String, headers: Map<String, String>, readMs: Long): String =
            exchange(Request.Builder().url(url).get(), headers, readMs)

        /** connect 6 秒是本地网络的经验值；读超时 coerce 在 1–60 秒，跟旧 HttpURLConnection 口径一致 */
        private val client = OkHttpClient.Builder()
            .connectTimeout(Duration.ofSeconds(6))
            .retryOnConnectionFailure(true)
            .build()

        private fun exchange(builder: Request.Builder, headers: Map<String, String>, readMs: Long): String {
            assertRealAiNetworkAllowed() // 测试进程禁真出网（post/get 都从这走，见函数注释）
            headers.forEach { (k, v) -> builder.header(k, v) }
            val call = client.newBuilder()
                .readTimeout(readMs.coerceIn(1_000, 60_000), TimeUnit.MILLISECONDS)
                .build()
                .newCall(builder.build())
            call.execute().use { resp ->
                // 错误响应体在同一个 body 里拿（errorStream 之分是 HttpURLConnection 的）
                val text = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    throw HttpStatusException(resp.code, text.take(160).replace('\n', ' '))
                }
                return text
            }
        }
    }
}

/** 网关明确回了非 2xx。带上状态码，调用方才能判断"是不是 thinking 那项被拒" */
class HttpStatusException(val code: Int, val snippet: String) : Exception("http $code") {
    /**
     * 这一次是不是"这个 URL 在网关那边不存在"。
     *
     * 不只认 404/405：有的网关对没实现的路由回 **400 + `Invalid URL` / `unknown endpoint`**
     * （maomaoai 对 `/chat/completions` 就是这一类）。只认状态码会把这种 400 当"参数错了"，
     * 于是 Responses 那条备份路永远走不到，用户看到的原因还是含糊的一句 HTTP 400。
     */
    val looksLikeWrongPath: Boolean
        get() {
            if (code == 404 || code == 405) return true
            if (code !in 400..403) return false
            val s = snippet.lowercase()
            return listOf("invalid url", "unknown url", "unknown endpoint", "unsupported endpoint", "no route", "路径")
                .any { s.contains(it) }
        }
}

/** 连上了、也回了 200，但正文不是 SSE（网关不理 `stream:true`）。[bodyText] 就是那份整段 JSON */
class NotStreamResponse(val bodyText: String) : Exception("not an event-stream response")

/**
 * 把流式增量按句切开。**标点集和 ScreenVoice.splitSentences 是同一套**（。！？；换行）——
 * 两边切法不一样，语音层收到的"一句"就会再被它自己切一遍，首句到底哪句算首句都说不清。
 * 改任何一边都要看着另一边。
 */
internal class SentenceSplitter(private val emit: (String) -> Unit) {
    private val buf = StringBuilder()

    fun feed(text: String) {
        text.forEach { ch ->
            buf.append(ch)
            if (ch in "。！？；\n") flush()
        }
    }

    /** 流收尾：没有句号的尾段也算一句，别吞掉 */
    fun finish() = flush()

    private fun flush() {
        val s = buf.toString().trim()
        buf.setLength(0)
        if (s.isNotEmpty()) emit(s)
    }
}
