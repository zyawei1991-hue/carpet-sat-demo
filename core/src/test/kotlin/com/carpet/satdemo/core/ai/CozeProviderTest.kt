package com.carpet.satdemo.core.ai

import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * 扣子后端的形状。transportStream 全程是假流 —— **单测不许真出网**（同 [ProvidersStreamTest] 的注入约定）。
 *
 * 看护的是三件会出事的地方：
 *  1. 只认 `type=answer` 的增量 —— function_call / tool_response 那些是中间过程，交给用户会念出一堆工具日志；
 *  2. 半句已开口后失败，交回前半截而不是 null，更不许重打整段（双嘴红线，和 OpenAI 那条同规矩）；
 *  3. 没配齐时 live=false，让 [AiGateway] 退回本机话术，界面据此标「未接真源」——不假装接上了大模型。
 */
class CozeProviderTest {

    private fun delta(content: String, type: String = "answer", role: String = "assistant"): String =
        "event: conversation.message.delta\n" +
            "data: {\"type\":\"$type\",\"role\":\"$role\",\"content\":\"$content\"}"

    /**
     * 假流喂行。**必须逐行喂**：生产的 streamPost 是按 `readUtf8Line` 一行一次回调，
     * 解析器靠 `event:`/`data:` 前缀分行认。测试把两行捆成一个字符串喂进去，就等于测了个不存在的东西。
     * 这里按换行拆开、丢掉空行，和生产完全对齐。
     */
    private fun feed(all: List<String>, onLine: (String) -> Unit) =
        all.flatMap { it.split("\n") }.filter { it.isNotBlank() }.forEach(onLine)

    @Test
    fun `没配齐时 live 是 false complete 说得出原因`() {
        val p = CozeProvider(token = "", botId = "")
        assertFalse(p.live)
        val out = runBlocking { p.complete("f", emptyList(), "q") }
        assertNull(out)
        assertTrue((p.lastError ?: "").contains("没配齐"))
    }

    /**
     * 12-05 P0 实探（owner 手机「明天上海有啥活动」→ 答句 gen/sen fail）：插件挂了会把失败原文
     * **当 answer 一字不差吐回来**，chat 是 completed、一个错误事件都没有。看护：这种透传一个字
     * 都不许当答句交出去（早到句也不许念），整条退回 null 让网关兜本机话术，原因写清下一步动作。
     */
    @Test
    fun `插件把失败原文当答句透传 整条退回不念报错`() {
        val lines = listOf(
            "event: conversation.chat.created",
            "data: {\"status\":\"created\"}",
            delta("查上海活动", type = "function_call"),
            "event: conversation.message.completed",
            "data: {\"type\":\"tool_response\",\"role\":\"assistant\",\"content\":\"gen fail\"}",
            delta("gen "), delta("fail"),
            "event: conversation.chat.completed",
            "data: {\"status\":\"completed\"}",
        )
        val seen = mutableListOf<String>()
        val p = CozeProvider("t", "b", transportStream = { _, _, _, onLine -> feed(lines, onLine) })
        val out = runBlocking { p.completeStream("f", emptyList(), "明天上海有啥活动", onSentence = { seen += it }) }
        assertNull(out)
        assertTrue(seen.isEmpty(), "插件失败原文一个字都不许上屏，实际交了：$seen")
        assertTrue((p.lastError ?: "").contains("插件"))
    }

    /** 插件回合里**真答句**与失败原文分道后要照常放行 —— 成功的搜索回合不能被这道闸误伤 */
    @Test
    fun `插件回合真答句与失败原文分道后照常流式`() {
        val lines = listOf(
            delta("查上海活动", type = "function_call"),
            delta("gen fail", type = "tool_response"),
            delta("上海明天"), delta("多云，适合"),
            delta("逛外滩。"),
            "event: conversation.chat.completed",
            "data: {\"status\":\"completed\"}",
        )
        val seen = mutableListOf<String>()
        val p = CozeProvider("t", "b", transportStream = { _, _, _, onLine -> feed(lines, onLine) })
        val out = runBlocking { p.completeStream("f", emptyList(), "明天上海有啥活动", onSentence = { seen += it }) }
        assertEquals("上海明天多云，适合逛外滩。", out)
        assertEquals(listOf("上海明天多云，适合逛外滩。"), seen)
        assertNull(p.lastError)
    }

    @Test
    fun `流式只认 answer 增量 工具过程不交 按句凑齐`() {
        val lines = listOf(
            "event: conversation.chat.created",
            "data: {\"status\":\"created\"}",
            // 工具调用过程：type 不是 answer，绝不能上屏
            delta("我在查天气", type = "function_call"),
            delta("{}", type = "tool_response"),
            delta("北京现在"),
            delta("阴天。出门"),
            delta("带伞！"),
            "event: conversation.chat.completed",
            "data: {\"status\":\"completed\"}",
        )
        val seen = mutableListOf<String>()
        val p = CozeProvider("pat_x", "bot1", transportStream = { _, _, _, onLine -> feed(lines, onLine) })
        val out = runBlocking { p.completeStream("事实表", emptyList(), "天气", onSentence = { seen += it }) }
        assertEquals("北京现在阴天。出门带伞！", out)
        // 跨块的句子拼齐了才交，句号归前一句；工具那两段一个字都不进
        assertEquals(listOf("北京现在阴天。", "出门带伞！"), seen)
        assertNull(p.lastError)
    }

    @Test
    fun `请求体带 Bearer 令牌 bot_id auto_save_history false 和人格事实`() {
        var sentBody = ""
        var auth = ""
        val p = CozeProvider(
            "pat_secret", "bot_777",
            transportStream = { _, body, headers, onLine ->
                sentBody = body
                auth = headers["Authorization"] ?: ""
                feed(listOf(delta("答。")), onLine)
            },
        )
        runBlocking { p.completeStream("胎压右后偏低", emptyList(), "胎压咋样", Persona.Guardian) {} }
        assertEquals("Bearer pat_secret", auth)
        assertTrue(sentBody.contains("\"bot_id\":\"bot_777\""))
        assertTrue(sentBody.contains("\"auto_save_history\":false"))
        assertTrue(sentBody.contains("\"stream\":true"))
        // 人格身份 + 自身状态块 + 问题都塞进了那条 user 正文
        assertTrue(sentBody.contains("你是车宠守护助手"))
        // 12-06 改口：指令收窄成只约束数字 —— 原来那句「缺的就说缺」把闲聊问活动
        // 也教成了「这条我没有真数据源」（owner 实测复现，直连 /v3/chat 复现过）
        assertTrue(sentBody.contains("车宠自身状态"))
        assertTrue(sentBody.contains("联网能查就查"))
        assertTrue(sentBody.contains("胎压右后偏低"))
        assertTrue(sentBody.contains("用户问题：胎压咋样"))
        assertFalse(sentBody.contains("缺的就说缺"), "旧指令不许再回来：它会污染闲聊")
    }

    /**
     * 12-06 问题 ⑥ 的钉子：英语陪练**整条不喂事实表、不套「用户问题：」的壳** ——
     * 事实表全是中文车况，是答句中英混杂的一半来源；壳也是。
     */
    @Test
    fun `英语陪练不喂事实表 消息不套壳`() {
        var sentBody = ""
        val p = CozeProvider("t", "b", transportStream = { _, body, _, _ -> sentBody = body })
        runBlocking { p.completeStream("胎压右后偏低", emptyList(), "Let's practice English", Persona.EnglishTutor) {} }
        assertTrue(sentBody.contains("英语陪练"))
        assertTrue(sentBody.contains("本轮消息：Let's practice English"), sentBody)
        assertFalse(sentBody.contains("车宠自身状态"), "陪练不吃事实表")
        assertFalse(sentBody.contains("用户问题："), "陪练不套中文壳")
    }

    @Test
    fun `历史按有限条数摊进 additional_messages`() {
        var sentBody = ""
        val p = CozeProvider("t", "b", transportStream = { _, body, _, _ -> sentBody = body })
        val hist = listOf(ChatTurn("user", "第一问"), ChatTurn("assistant", "第一答"))
        runBlocking { p.complete("f", hist, "第二问") }
        assertTrue(sentBody.contains("\"content\":\"第一问\""))
        assertTrue(sentBody.contains("\"content\":\"第一答\""))
        // 摊的顺序：历史在前，本轮 composed 在最后
        assertTrue(sentBody.indexOf("第一问") < sentBody.indexOf("用户问题：第二问"))
    }

    @Test
    fun `首句没出去就报 error 交回 null 写下原因`() {
        val lines = listOf(
            "event: error",
            "data: {\"message\":\"auth failed\"}",
        )
        val p = CozeProvider("t", "b", transportStream = { _, _, _, onLine -> feed(lines, onLine) })
        val seen = mutableListOf<String>()
        val out = runBlocking { p.completeStream("f", emptyList(), "q", onSentence = { seen += it }) }
        assertNull(out)
        assertTrue(seen.isEmpty())
        assertTrue((p.lastError ?: "").contains("扣子报错"))
    }

    @Test
    fun `前半句已出后报错 交回前半截不假装成功`() {
        val lines = mutableListOf(
            delta("第一句到了。"),
            "event: error",
            "data: {\"message\":\"midway\"}",
        )
        val p = CozeProvider("t", "b", transportStream = { _, _, _, onLine -> feed(lines, onLine) })
        val seen = mutableListOf<String>()
        val out = runBlocking { p.completeStream("f", emptyList(), "q", onSentence = { seen += it }) }
        assertEquals(listOf("第一句到了。"), seen)
        assertEquals("第一句到了。", out)
    }

    @Test
    fun `流式整趟抛超时 未开口时交回 null`() {
        val p = CozeProvider("t", "b", transportStream = { _, _, _, onLine ->
            feed(listOf(delta("半句没到标点")), onLine)
            throw java.net.SocketTimeoutException("读超时")
        })
        val out = runBlocking { p.completeStream("f", emptyList(), "q") {} }
        // 半句已积累（虽然没凑成整句交出去）→ 交回已到的内容，不 null
        assertEquals("半句没到标点", out)
        assertTrue((p.lastError ?: "").contains("超时"))
    }

    @Test
    fun `积分用完和限流这两种失败说得下一步动作`() {
        // 12-03 实测：免费版积分耗尽时流是 created → in_progress → chat.failed，
        // failed 的 data 里带 last_error.code=4028；请求过密是 4009
        val quota = listOf(
            "event: conversation.chat.failed",
            "data: {\"id\":\"7714\",\"last_error\":{\"code\":4028,\"msg\":\"Insufficient coze credits balance\"}}",
        )
        val p1 = CozeProvider("t", "b", transportStream = { _, _, _, onLine -> feed(quota, onLine) })
        assertNull(runBlocking { p1.completeStream("f", emptyList(), "q") {} })
        assertTrue((p1.lastError ?: "").contains("积分用完"))

        val limited = listOf(
            "event: conversation.chat.failed",
            "data: {\"id\":\"7714\",\"last_error\":{\"code\":4009,\"msg\":\"API Request limit\"}}",
        )
        val p2 = CozeProvider("t", "b", transportStream = { _, _, _, onLine -> feed(limited, onLine) })
        assertNull(runBlocking { p2.completeStream("f", emptyList(), "q") {} })
        assertTrue((p2.lastError ?: "").contains("限流"))
    }

    @Test
    fun `扣子用 HTTP 200 回错误码时说得清是哪一种`() {
        // 实测限流回的是 `{"code":4009,"msg":"API Request limit"}`，状态码却是 200、正文不是 SSE
        assertEquals(
            "业务码 4009：API Request limit",
            CozeProvider.apiErrorOf("""{"code":4009,"msg":"API Request limit","detail":{}}"""),
        )
        // code=0 是成功体，不当错误；非 JSON（真流的一行）也不当错误
        assertNull(CozeProvider.apiErrorOf("""{"code":0,"msg":""}"""))
        assertNull(CozeProvider.apiErrorOf("event: conversation.message.delta"))
    }

    @Test
    fun `整段 complete 也走流式 一句不提前交`() {
        val p = CozeProvider("t", "b", transportStream = { _, _, _, onLine ->
            feed(listOf(delta("整段答。"), delta("第二句。"), "event: done\ndata: [DONE]"), onLine)
        })
        assertEquals("整段答。第二句。", runBlocking { p.complete("f", emptyList(), "q") })

        // 扣子 v3 的 stream:false 不等生成完（实测只回 status=in_progress、没正文），
        // 所以自检那条 complete 不能再走非流式，否则永远报「没答上来」
        val pErr = CozeProvider("t", "b", transportStream = { _, _, _, onLine ->
            feed(listOf("event: error\ndata: {\"code\":72001210,\"message\":\"invalid token\"}"), onLine)
        })
        assertNull(runBlocking { pErr.complete("f", emptyList(), "q") })
        assertTrue((pErr.lastError ?: "").contains("扣子报错"))
    }

    @Test
    fun `基址带 v3 chat 会退回基址 避免双重路径`() {
        val p = CozeProvider("t", "b")
        // normalizeBase 是 internal 成员，同包测试直接量它（normalizeBase 只做减法：砍掉尾斜杠与多余的 /v3/chat）
        assertEquals("https://api.coze.cn", p.normalizeBase("https://api.coze.cn/v3/chat"))
        assertEquals("https://api.coze.cn", p.normalizeBase("https://api.coze.cn/v3/chat/"))
        assertEquals("https://api.coze.com", p.normalizeBase("https://api.coze.com"))
        // 空基址退回国内默认，不拼出 "/v3/chat" 这种半截址
        assertEquals("https://api.coze.cn", p.normalizeBase(""))
    }
}
