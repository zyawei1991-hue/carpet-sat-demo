package com.carpet.satdemo.core.ai

import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * provider 层：流式带工具那一趟（第三批）。真出网用注入的 [transportStream] 喂假 SSE 流，
 * 验请求形状（stream:true + tools + 第二轮 tool 回填）、跨 chunk 聚合、结束判据、断流兜底。
 */
class StreamToolProviderTest {

    private val ep = AiEndpoint("https://gw.example/v1", "k", "m")

    private fun sseDelta(vararg objs: String): String =
        "data: {\"choices\":[{\"delta\":{\"tool_calls\":[${objs.joinToString(",")}]}}]}"

    @Test
    fun `流式跨chunk聚合出完整工具调用且请求带stream与tools`() {
        var sentBody = ""
        val p = OpenAiCompatProvider(
            ep,
            transportStream = { _, body, _, onLine ->
                sentBody = body
                onLine("""data: {"choices":[{"delta":{"role":"assistant"}}]}""")
                onLine(sseDelta("""{"index":0,"id":"c1","function":{"name":"find","arguments":"{\"q"}}"""))
                onLine(sseDelta("""{"index":0,"function":{"name":"_car","arguments":"uery\":\"老婆\"}"}}"""))
                onLine("""data: {"choices":[{"delta":{},"finish_reason":"tool_calls"}]}""")
                onLine("data: [DONE]")
                // DONE 之后的块不算
                onLine(sseDelta("""{"index":9,"id":"late","function":{"name":"ghost","arguments":"{}"}}"""))
            },
        )
        val comp = runBlocking {
            p.completeStreamWithTools("facts", emptyList(), "车在哪", tools = ToolRegistry.WHITELIST)
        }
        assertTrue(sentBody.contains("\"stream\":true"), "请求带 stream:true")
        assertTrue(sentBody.contains("\"tools\":["), "请求带 tools 数组")
        assertEquals(1, comp.toolCalls.size, "DONE 之后的干扰块不算")
        assertEquals("c1", comp.toolCalls[0].id)
        assertEquals("find_car", comp.toolCalls[0].name)
        assertEquals("{\"query\":\"老婆\"}", comp.toolCalls[0].arguments)
    }

    @Test
    fun `finish_reason后即使没有DONE也收网`() {
        val p = OpenAiCompatProvider(
            ep,
            transportStream = { _, _, _, onLine ->
                onLine(sseDelta("""{"index":0,"id":"c1","function":{"name":"find_car","arguments":"{}"}}"""))
                onLine("""data: {"choices":[{"delta":{},"finish_reason":"tool_calls"}]}""")
                // 没有 [DONE]，但 finish_reason 已收网 —— 后面再来的块不算
                onLine(sseDelta("""{"index":1,"id":"c2","function":{"name":"send_preset","arguments":"{}"}}"""))
            },
        )
        val comp = runBlocking {
            p.completeStreamWithTools("f", emptyList(), "q", tools = ToolRegistry.WHITELIST)
        }
        assertEquals(listOf("c1"), comp.toolCalls.map { it.id })
    }

    @Test
    fun `正文与工具调用同时回来时正文进text不吐句`() {
        val p = OpenAiCompatProvider(
            ep,
            transportStream = { _, _, _, onLine ->
                onLine("""data: {"choices":[{"delta":{"content":"我先查一下"}}]}""")
                onLine(sseDelta("""{"index":0,"id":"c1","function":{"name":"find_car","arguments":"{}"}}"""))
                onLine("data: [DONE]")
            },
        )
        // 没有 onSentence 参数 —— 这趟天然静默；正文只进 ToolCompletion.text
        val comp = runBlocking {
            p.completeStreamWithTools("f", emptyList(), "q", tools = ToolRegistry.WHITELIST)
        }
        assertEquals("我先查一下", comp.text)
        assertEquals("find_car", comp.toolCalls.single().name)
    }

    @Test
    fun `第二轮把tool消息回填进请求`() {
        var secondBody = ""
        var round = 0
        val p = OpenAiCompatProvider(
            ep,
            transportStream = { _, body, _, onLine ->
                round++
                if (round == 1) {
                    onLine(sseDelta("""{"index":0,"id":"c1","function":{"name":"find_car","arguments":"{}"}}"""))
                    onLine("data: [DONE]")
                } else {
                    secondBody = body
                    onLine("""data: {"choices":[{"delta":{"content":"车在地库"},"finish_reason":"stop"}]}""")
                    onLine("data: [DONE]")
                }
            },
        )
        val first = runBlocking { p.completeStreamWithTools("f", emptyList(), "车在哪", tools = ToolRegistry.WHITELIST) }
        val exchange = ToolExchange(first.toolCalls, listOf(ToolResult("c1", "车在地库B2")))
        runBlocking { p.completeStreamWithTools("f", emptyList(), "车在哪", tools = ToolRegistry.WHITELIST, toolMessage = exchange) }
        assertTrue(secondBody.contains("\"role\":\"tool\""), "第二轮作 role=tool 回填")
        assertTrue(secondBody.contains("车在地库B2"))
        assertTrue(secondBody.contains("\"stream\":true"))
    }

    @Test
    fun `网关不理stream回整段JSON时直接认不重打`() {
        var streamCalled = 0
        var normalCalled = 0
        val p = OpenAiCompatProvider(
            ep,
            transport = { _, _, _ -> normalCalled++; "{}" },
            transportStream = { _, _, _, _ ->
                streamCalled++
                throw NotStreamResponse("""{"choices":[{"message":{"tool_calls":[{"id":"c1","function":{"name":"find_car","arguments":"{}"}}]}}]}""")
            },
        )
        val comp = runBlocking { p.completeStreamWithTools("f", emptyList(), "q", tools = ToolRegistry.WHITELIST) }
        assertEquals(1, streamCalled)
        assertEquals(0, normalCalled, "直接认整段 JSON，不再打非流式路")
        assertEquals("find_car", comp.toolCalls.single().name)
    }

    @Test
    fun `空流标shapeFailure让候选基址换写法重试`() {
        val p = OpenAiCompatProvider(
            ep,
            transportStream = { _, _, _, onLine -> onLine("data: [DONE]") }, // 啥也没有
        )
        val comp = runBlocking { p.completeStreamWithTools("f", emptyList(), "q", tools = ToolRegistry.WHITELIST) }
        assertTrue(comp.text == null || comp.text.isNullOrEmpty())
        assertFalse(comp.hasToolCalls)
        assertTrue(p.lastError?.contains("空内容") == true, "给出准确的空内容原因：${p.lastError}")
    }

    @Test
    fun `不认流式工具的provider默认退回非流式零变化`() = runBlocking {
        val p = object : AiProvider {
            override val label = "plain"
            override val live = true
            override suspend fun complete(facts: String, history: List<ChatTurn>, question: String, persona: Persona) = "老路答案"
        }
        val c = p.completeStreamWithTools("f", emptyList(), "q", tools = ToolRegistry.WHITELIST)
        assertEquals("老路答案", c.text)
        assertFalse(c.hasToolCalls)
    }
}
