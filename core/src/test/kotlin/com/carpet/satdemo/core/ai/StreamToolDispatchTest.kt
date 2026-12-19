package com.carpet.satdemo.core.ai

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

/**
 * 第三批网关层判据：流式聚合出来的 tool_calls 必须走现有 88aaf2e 分发循环 ——
 * 白名单外拒、loop cap 2、四红线不弱化、工具执行段静默（只有最终话术发声）。
 *
 * 假 provider 覆写 [completeStreamWithTools] 按脚本逐轮返回，并记录是否走流式口子；
 * 非流式 [completeWithTools] 故意抛错，确保 stream=true 那趟真的没碰老路。
 */
class StreamToolDispatchTest {

    private class StreamScriptedProvider(private val script: List<ToolCompletion>) : AiProvider {
        val streamMessages = mutableListOf<ToolExchange?>()
        var streamCalls = 0
        override val label = "stream-script"
        override val live = true
        override suspend fun complete(facts: String, history: List<ChatTurn>, question: String, persona: Persona): String? = null
        override suspend fun completeWithTools(
            facts: String, history: List<ChatTurn>, question: String, persona: Persona,
            tools: List<ToolSpec>, toolMessage: ToolExchange?,
        ): ToolCompletion = throw IllegalStateException("stream=true 不该走非流式 completeWithTools")
        override suspend fun completeStreamWithTools(
            facts: String, history: List<ChatTurn>, question: String, persona: Persona,
            tools: List<ToolSpec>, toolMessage: ToolExchange?,
        ): ToolCompletion {
            streamMessages += toolMessage
            return script.getOrNull(streamCalls++).let { it ?: ToolCompletion("兜底") }
        }
    }

    private val base = SkillContext(scene = "车载守护", phoneBattery = 60)
    private fun call(id: String, name: String, args: String = "{}") = ToolCall(id, name, args)

    @Test
    fun `流式聚合出的白名单外工具被拒且executor零调用`() = runBlocking {
        val p = StreamScriptedProvider(
            listOf(
                ToolCompletion(null, listOf(call("c9", "delete_all_data"))),
                ToolCompletion("我不能做那个"),
            ),
        )
        var invoked = 0
        val g = AiGateway(provider = p)
        g.toolExecutor = { id, args -> invoked++; ToolResult(id, "不该执行") }
        val reply = g.askWithTools("删数据", base, stream = true)

        assertEquals(2, p.streamCalls, "流式两轮：分发 + 最终话术")
        assertEquals(0, invoked, "流式聚合出的幻觉工具名同样零执行")
        assertEquals("没有这个动作。", p.streamMessages[1]!!.results.single().text)
        assertEquals("我不能做那个", reply.text)
    }

    @Test
    fun `流式下loop cap两轮到顶不再分发`() = runBlocking {
        val p = StreamScriptedProvider(
            listOf(
                ToolCompletion(null, listOf(call("c1", "find_car"))),
                ToolCompletion("到顶了", listOf(call("c2", "find_car"))),
                ToolCompletion("第三趟不该发生"),
            ),
        )
        var invoked = 0
        val g = AiGateway(provider = p)
        g.toolExecutor = { id, args -> invoked++; ToolResult(id, "结果") }
        val reply = g.askWithTools("车在哪", base, stream = true)

        assertEquals(2, p.streamCalls, "最多两轮，没有第三次请求")
        assertEquals(1, invoked, "第二轮到顶不再分发")
        assertEquals("到顶了", reply.text)
    }

    @Test
    fun `流式下send_preset默认只读档零调用红线不弱化`() = runBlocking {
        val p = StreamScriptedProvider(
            listOf(
                ToolCompletion(null, listOf(call("c1", "send_preset", "{\"text\":\"报个平安\"}"))),
                ToolCompletion("没法发"),
            ),
        )
        var invoked = 0
        val g = AiGateway(provider = p) // 默认 ReadLocal
        g.toolExecutor = { id, args -> invoked++; ToolResult(id, "发了") }
        g.askWithTools("报平安", base, stream = true)
        assertEquals(0, invoked, "流式路径同样：send_preset 默认拒，执行器零调用")
        assertTrue(p.streamMessages[1]!!.results.single().denied)
    }

    @Test
    fun `流式下工具执行段静默只有最终话术发声一次`() = runBlocking {
        val p = StreamScriptedProvider(
            listOf(
                ToolCompletion("模型中间话不该吐", listOf(call("c1", "find_car"), call("c2", "report_vehicle_status"))),
                ToolCompletion("车在地库B2，续航还有三百公里。"),
            ),
        )
        val g = AiGateway(provider = p)
        g.toolExecutor = { id, args -> ToolResult(id, "工具中间话-$id") }
        val spoken = mutableListOf<String>()
        val reply = g.askWithTools("车怎么样", base, stream = true, onSentence = { spoken += it })

        assertTrue(spoken.none { it.contains("工具中间话") || it.contains("模型中间话") }, "工具段与中间话都静默")
        assertEquals(listOf("车在地库B2，续航还有三百公里。"), spoken, "最终话术只吐一次")
        assertEquals("车在地库B2，续航还有三百公里。", reply.text)
    }

    @Test
    fun `非流式默认路径一个字节不变仍走completeWithTools`() = runBlocking {
        // default stream=false：流式口子抛错、非流式口子正常工作 → 必须走非流式
        val p = object : AiProvider {
            override val label = "nonstream"
            override val live = true
            var normalCalls = 0
            override suspend fun complete(facts: String, history: List<ChatTurn>, question: String, persona: Persona): String? = null
            override suspend fun completeWithTools(
                facts: String, history: List<ChatTurn>, question: String, persona: Persona,
                tools: List<ToolSpec>, toolMessage: ToolExchange?,
            ): ToolCompletion {
                normalCalls++
                return if (toolMessage == null) {
                    ToolCompletion(null, listOf(call("c1", "find_car")))
                } else ToolCompletion("非流式最终话术")
            }
            override suspend fun completeStreamWithTools(
                facts: String, history: List<ChatTurn>, question: String, persona: Persona,
                tools: List<ToolSpec>, toolMessage: ToolExchange?,
            ): ToolCompletion = throw IllegalStateException("默认路径不该走流式")
        }
        val g = AiGateway(provider = p)
        g.toolExecutor = { id, args -> ToolResult(id, "结果") }
        val reply = g.askWithTools("车在哪", base) // 不传 stream → false
        assertEquals("非流式最终话术", reply.text)
        assertEquals(2, p.normalCalls)
    }
}
