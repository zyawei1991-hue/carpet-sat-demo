package com.carpet.satdemo.core.ai

import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * 扣子后端的形状。transportStream/transport 全程是假流 —— **单测不许真出网**（同 [ProvidersStreamTest] 的注入约定）。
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
        // 人格身份 + 已知事实 + 问题都塞进了那条 user 正文
        assertTrue(sentBody.contains("你是车宠守护助手"))
        assertTrue(sentBody.contains("已知事实"))
        assertTrue(sentBody.contains("胎压右后偏低"))
        assertTrue(sentBody.contains("用户问题：胎压咋样"))
    }

    @Test
    fun `历史按有限条数摊进 additional_messages`() {
        var sentBody = ""
        val p = CozeProvider("t", "b", transport = { _, body, _ -> sentBody = body; "{}" })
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
    fun `非流式整段认 data 里 type answer 顶层 code 非零不算正文`() {
        val ok = """{"code":0,"data":[{"type":"answer","content":"整段答。"},{"type":"verbose","content":"噪声"}]}"""
        val pOk = CozeProvider("t", "b", transport = { _, _, _ -> ok })
        assertEquals("整段答。", runBlocking { pOk.complete("f", emptyList(), "q") })

        val err = """{"code":72001210,"msg":"invalid token","data":[]}"""
        val pErr = CozeProvider("t", "b", transport = { _, _, _ -> err })
        assertNull(runBlocking { pErr.complete("f", emptyList(), "q") })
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
