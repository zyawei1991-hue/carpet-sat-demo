package com.carpet.satdemo.core.ai

import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test

/**
 * provider 层：tools 数组进请求、tool_calls 出解析（B 方案第二批）。
 * 真出网一律用注入的假 transport 验形状，绝不碰 blockRealAi 那道闸。
 */
class ToolProviderTest {

    private val ep = AiEndpoint("https://x.test/v1", "k", "m")

    @Test
    fun `parseCompletion解析tool_calls与正文`() {
        val raw = """{"choices":[{"message":{"content":"我先查一下","tool_calls":[
            {"id":"call_1","type":"function","function":{"name":"find_car","arguments":"{}"}},
            {"id":"call_2","type":"function","function":{"name":"memory_recall","arguments":"{\"query\":\"老婆\"}"}}
        ]}}]}"""
        val c = OpenAiCompatProvider.parseCompletion(raw)
        assertEquals("我先查一下", c.text)
        assertEquals(2, c.toolCalls.size)
        assertEquals("call_1", c.toolCalls[0].id)
        assertEquals("find_car", c.toolCalls[0].name)
        assertEquals("memory_recall", c.toolCalls[1].name)
        assertTrue(c.toolCalls[1].arguments.contains("老婆"))
    }

    @Test
    fun `parseCompletion只有tool_calls时正文为null`() {
        val raw = """{"choices":[{"message":{"content":null,"tool_calls":[
            {"id":"c","function":{"name":"find_car","arguments":"{}"}}]}}]}"""
        val c = OpenAiCompatProvider.parseCompletion(raw)
        assertEquals(null, c.text)
        assertEquals("find_car", c.toolCalls.single().name)
    }

    @Test
    fun `parseCompletion非对话回包安全返回空`() {
        assertTrue(!OpenAiCompatProvider.parseCompletion("<html>404</html>").hasToolCalls)
        assertEquals(null, OpenAiCompatProvider.parseCompletion("<html>").text)
        assertTrue(!OpenAiCompatProvider.parseCompletion("""{"choices":[]}""").hasToolCalls)
    }

    @Test
    fun `不认工具的provider默认退回complete零工具调用`() = runBlocking {
        val p = object : AiProvider {
            override val label = "plain"
            override val live = true
            override suspend fun complete(facts: String, history: List<ChatTurn>, question: String, persona: Persona) = "老路答案"
        }
        val c = p.completeWithTools("f", emptyList(), "q", tools = ToolRegistry.WHITELIST)
        assertEquals("老路答案", c.text)
        assertFalse(c.hasToolCalls)
    }

    @Test
    fun `请求体带tools数组第二轮带tool消息回填`() = runBlocking {
        var round = 0
        val bodies = mutableListOf<String>()
        val p = OpenAiCompatProvider(
            ep,
            transport = { _, body, _ ->
                bodies += body
                round++
                if (round == 1) {
                    """{"choices":[{"message":{"tool_calls":[{"id":"c1","function":{"name":"find_car","arguments":"{}"}}]}}]}"""
                } else {
                    """{"choices":[{"message":{"content":"车在地库"}}]}"""
                }
            },
        )
        val first = p.completeWithTools("facts", emptyList(), "车在哪", tools = ToolRegistry.WHITELIST)
        assertEquals("find_car", first.toolCalls.single().name)

        val exchange = ToolExchange(first.toolCalls, listOf(ToolResult("c1", "车在地库B2")))
        val second = p.completeWithTools("facts", emptyList(), "车在哪", tools = ToolRegistry.WHITELIST, toolMessage = exchange)
        assertEquals("车在地库", second.text)

        assertEquals(2, bodies.size)
        assertTrue(bodies[0].contains("\"tools\":["), "第一轮带 tools 数组")
        assertTrue(bodies[0].contains("\"name\":\"send_preset\""))
        assertTrue(bodies[1].contains("\"role\":\"tool\""), "第二轮把结果作 role=tool 回填")
        assertTrue(bodies[1].contains("tool_call_id"))
        assertTrue(bodies[1].contains("车在地库B2"))
    }
}
