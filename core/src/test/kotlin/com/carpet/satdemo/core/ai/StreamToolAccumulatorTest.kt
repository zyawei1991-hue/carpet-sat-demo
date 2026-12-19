package com.carpet.satdemo.core.ai

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * B 方案第三批：流式 tool_calls 增量聚合的纯逻辑钉子（分片聚合 / 跨 chunk 边界 / 结束判据）。
 * 全部是纯函数，不碰网络、不碰网关分发 —— 那些在 StreamToolDispatchTest 里钉。
 */
class StreamToolAccumulatorTest {

    @Test
    fun `单个工具调用的name与arguments跨chunk拼接`() {
        val acc = ToolCallAccumulator()
        // 首片带完整 id + name 的首半 + arguments 首半
        acc.feed(ToolCallDelta(0, "call_1", "find", "{\"query\":"))
        acc.feed(ToolCallDelta(0, name = "_car", arguments = "\"老婆\"}"))
        acc.feed(ToolCallDelta(0, arguments = ""))

        val calls = acc.result()
        assertEquals(1, calls.size)
        assertEquals("call_1", calls[0].id)
        assertEquals("find_car", calls[0].name, "name 跨片拼接")
        assertEquals("{\"query\":\"老婆\"}", calls[0].arguments, "arguments 跨片拼接")
    }

    @Test
    fun `多个工具调用按index交错也各归各家并稳定排序`() {
        val acc = ToolCallAccumulator()
        // index 1 先来一片，index 0 后到 —— 结果仍按 index 升序
        acc.feed(ToolCallDelta(1, "call_b", "memory_recall", "{\"q"))
        acc.feed(ToolCallDelta(0, "call_a", "find_car", "{}"))
        acc.feed(ToolCallDelta(1, arguments = "uery\":\"x\"}"))

        val calls = acc.result()
        assertEquals(listOf("call_a", "call_b"), calls.map { it.id })
        assertEquals(listOf("find_car", "memory_recall"), calls.map { it.name })
        assertEquals("{\"query\":\"x\"}", calls[1].arguments)
    }

    @Test
    fun `每片重复带完整id时只取首个不被拼重`() {
        val acc = ToolCallAccumulator()
        acc.feed(ToolCallDelta(0, "call_x", "find_car", "{\"a\""))
        acc.feed(ToolCallDelta(0, "call_x", arguments = ":1}"))
        assertEquals("call_x", acc.result().single().id, "重复的 id 不能变成 call_xcall_x")
    }

    @Test
    fun `缺id时用index兜底且空arguments给空对象`() {
        val acc = ToolCallAccumulator()
        acc.feed(ToolCallDelta(2, name = "report_vehicle_status"))
        val call = acc.result().single()
        assertEquals("call_2", call.id)
        assertEquals("{}", call.arguments)
        assertEquals("report_vehicle_status", call.name)
    }

    @Test
    fun `空聚合产出空列表`() {
        val acc = ToolCallAccumulator()
        assertTrue(acc.isEmpty)
        assertTrue(acc.result().isEmpty())
    }

    @Test
    fun `parseSseToolDeltas解析一片多调用与后续片段`() {
        val first = """{"choices":[{"delta":{"tool_calls":[
            {"index":0,"id":"c1","type":"function","function":{"name":"find_car","arguments":""}},
            {"index":1,"id":"c2","type":"function","function":{"name":"memory_recall","arguments":"{\"q"}}
        ]}}]}"""
        val deltas = OpenAiCompatProvider.parseSseToolDeltas(first)
        assertEquals(2, deltas.size)
        assertEquals(0, deltas[0].index)
        assertEquals("find_car", deltas[0].name)
        assertEquals("memory_recall", deltas[1].name)
        assertEquals("{\"q", deltas[1].arguments)

        val tail = """{"choices":[{"delta":{"tool_calls":[{"index":1,"function":{"arguments":"uery\":\"老婆\"}"}}]}}]}"""
        val tailD = OpenAiCompatProvider.parseSseToolDeltas(tail)
        assertEquals(1, tailD.size)
        assertEquals(1, tailD[0].index)
        assertEquals(null, tailD[0].id)
        assertEquals(null, tailD[0].name)
        assertEquals("uery\":\"老婆\"}", tailD[0].arguments)
    }

    @Test
    fun `parseSseToolDeltas畸形块安全返回空`() {
        assertTrue(OpenAiCompatProvider.parseSseToolDeltas("<html>404</html>").isEmpty())
        assertTrue(OpenAiCompatProvider.parseSseToolDeltas("""{"choices":[]}""").isEmpty())
        // 首块只有 role、没有 tool_calls
        assertTrue(OpenAiCompatProvider.parseSseToolDeltas("""{"choices":[{"delta":{"role":"assistant"}}]}""").isEmpty())
    }

    @Test
    fun `parseSseFinishReason识别结束判据`() {
        val calling = """{"choices":[{"delta":{},"finish_reason":"tool_calls"}]}"""
        assertEquals("tool_calls", OpenAiCompatProvider.parseSseFinishReason(calling))
        val stop = """{"choices":[{"delta":{},"finish_reason":"stop"}]}"""
        assertEquals("stop", OpenAiCompatProvider.parseSseFinishReason(stop))
        val mid = """{"choices":[{"delta":{"content":"hi"},"finish_reason":null}]}"""
        assertEquals(null, OpenAiCompatProvider.parseSseFinishReason(mid))
        assertEquals(null, OpenAiCompatProvider.parseSseFinishReason("garbage"))
    }
}
