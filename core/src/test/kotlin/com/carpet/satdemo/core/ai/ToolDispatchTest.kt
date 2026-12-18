package com.carpet.satdemo.core.ai

import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test

/**
 * 工具分发循环的判据钉子（B 方案第二批）：
 * ① 假 provider 的 tool_calls 按序分发；② 假 executor 的调用序列正确；
 * ③ 四条红线逐条；④ 双声静默 —— 工具执行段一个字都不许吐。
 */
class ToolDispatchTest {

    /** 按脚本逐轮回家的假 provider：每轮返回一份 ToolCompletion，并记录每次带的 toolMessage */
    private class ScriptedProvider(private val script: List<ToolCompletion>) : AiProvider {
        val messages = mutableListOf<ToolExchange?>()
        var calls = 0
        override val label = "script-model"
        override val live = true
        override suspend fun complete(facts: String, history: List<ChatTurn>, question: String, persona: Persona): String? = null
        override suspend fun completeWithTools(
            facts: String,
            history: List<ChatTurn>,
            question: String,
            persona: Persona,
            tools: List<ToolSpec>,
            toolMessage: ToolExchange?,
        ): ToolCompletion {
            messages += toolMessage
            return script.getOrNull(calls++).let { it ?: ToolCompletion("兜底") }
        }
    }

    private val base = SkillContext(scene = "车载守护", phoneBattery = 60)

    private fun call(id: String, name: String, args: String = "{}") = ToolCall(id, name, args)

    @Test
    fun `假provider的tool_calls按序分发且回填第二轮`() = runBlocking {
        val p = ScriptedProvider(
            listOf(
                ToolCompletion(null, listOf(call("c1", "find_car"), call("c2", "memory_recall", "{\"query\":\"老婆\"}"))),
                ToolCompletion("最终话术"),
            ),
        )
        val invoked = mutableListOf<Pair<String, String>>()
        val g = AiGateway(provider = p)
        g.toolExecutor = { id, args -> invoked += id to args; ToolResult(id, "结果-$id") }
        val reply = g.askWithTools("车在哪", base)

        assertEquals("最终话术", reply.text)
        assertEquals(2, p.calls, "两轮：分发一轮 + 最终话术一轮")
        assertEquals(listOf("c1" to "{}", "c2" to "{\"query\":\"老婆\"}"), invoked, "按 provider 给的顺序、参数原样执行")
        assertEquals(null, p.messages[0], "第一轮没有回填")
        val second = p.messages[1]!!
        assertEquals(listOf("c1", "c2"), second.calls.map { it.id })
        assertEquals(listOf("结果-c1", "结果-c2"), second.results.map { it.text })
    }

    @Test
    fun `不在白名单的工具名一律拒且executor零调用`() = runBlocking {
        val p = ScriptedProvider(
            listOf(
                ToolCompletion(null, listOf(call("c9", "delete_all_data"))),
                ToolCompletion("我不能做那个"),
            ),
        )
        var called = 0
        val g = AiGateway(provider = p)
        g.toolExecutor = { id, args -> called++; ToolResult(id, "不该执行") }
        g.askWithTools("删掉所有数据", base)
        assertEquals(0, called, "白名单外的幻觉工具名绝不执行")
        assertEquals("没有这个动作。", p.messages[1]!!.results.single().text)
    }

    @Test
    fun `权限不足时出网工具零调用`() = runBlocking {
        val p = ScriptedProvider(
            listOf(
                ToolCompletion(null, listOf(call("c1", "send_preset", "{\"text\":\"报个平安\"}"))),
                ToolCompletion("没法发"),
            ),
        )
        var called = 0
        val g = AiGateway(provider = p) // 默认 granted=ReadLocal
        g.toolExecutor = { id, args -> called++; ToolResult(id, "发了") }
        g.askWithTools("报平安", base)
        assertEquals(0, called, "默认只读档：send_preset 没授权，连取数都不做")
        assertTrue(p.messages[1]!!.results.single().denied)

        // 显式开到 NetworkOut 后才真正执行
        val p2 = ScriptedProvider(
            listOf(
                ToolCompletion(null, listOf(call("c1", "send_preset", "{\"text\":\"报个平安\"}"))),
                ToolCompletion("发了"),
            ),
        )
        var called2 = 0
        val g2 = AiGateway(provider = p2, initialGranted = PermissionTier.NetworkOut)
        g2.toolExecutor = { id, args -> called2++; ToolResult(id, "已登记：发给家人 · 报个平安") }
        g2.askWithTools("报平安", base)
        assertEquals(1, called2, "开了出网档才执行")
    }

    @Test
    fun `send_preset入参踩SOS红线时整条拒绝且零调用`() = runBlocking {
        val p = ScriptedProvider(
            listOf(
                ToolCompletion(null, listOf(call("c1", "send_preset", "{\"text\":\"救援已在路上，放心\"}"))),
                ToolCompletion("这条不能发"),
            ),
        )
        var called = 0
        val g = AiGateway(provider = p, initialGranted = PermissionTier.NetworkOut)
        g.toolExecutor = { id, args -> called++; ToolResult(id, "发了") }
        g.askWithTools("发求救", base)
        assertEquals(0, called, "args.text 含 BANNED『救援已在路上』→ 执行器零调用")
        val res = p.messages[1]!!.results.single()
        assertTrue(res.denied)
        assertFalse(res.text.contains("已送达"))
    }

    @Test
    fun `回填结果踩SOS红线被替换`() = runBlocking {
        val p = ScriptedProvider(
            listOf(
                ToolCompletion(null, listOf(call("c1", "find_car"))),
                ToolCompletion("最终"),
            ),
        )
        val g = AiGateway(provider = p)
        g.toolExecutor = { id, args -> ToolResult(id, "消息已送达") } // 工具自己吐了红线话
        g.askWithTools("车在哪", base)
        val res = p.messages[1]!!.results.single().text
        assertFalse(res.contains("已送达"), "回填结果也过 guard，不许替平台认领送达")
    }

    @Test
    fun `Irreversible档一律拒即使授予档开到顶`() = runBlocking {
        // 直接构造一条 needs=Irreversible 的 spec 走 dispatch 的判据：白名单当前没有这类工具，
        // 但用 byId 找不到时也会拒。这里验证"即使授予档是最高档，注册表里没有的也不认"。
        val p = ScriptedProvider(
            listOf(
                ToolCompletion(null, listOf(call("c1", "remote_engine_off"))),
                ToolCompletion("不做"),
            ),
        )
        var called = 0
        val g = AiGateway(provider = p, initialGranted = PermissionTier.Irreversible)
        g.toolExecutor = { id, args -> called++; ToolResult(id, "熄火了") }
        g.askWithTools("熄火", base)
        assertEquals(0, called, "白名单外+不可逆类动作一律零调用")
    }

    @Test
    fun `双声纪律工具执行段静默只有最终话术发声一次`() = runBlocking {
        val p = ScriptedProvider(
            listOf(
                ToolCompletion(null, listOf(call("c1", "find_car"), call("c2", "report_vehicle_status"))),
                ToolCompletion("车在地库B2，续航还有三百公里。"),
            ),
        )
        val g = AiGateway(provider = p)
        g.toolExecutor = { id, args -> ToolResult(id, "工具中间话-$id") }
        val spoken = mutableListOf<String>()
        val reply = g.askWithTools("车怎么样", base, onSentence = { spoken += it })

        // 工具返回的"工具中间话-c1/c2"绝不能出现在发声里；只有最终那句吐一次
        assertTrue(spoken.none { it.contains("工具中间话") }, "工具执行段静默，中间话不上屏")
        assertEquals(listOf("车在地库B2，续航还有三百公里。"), spoken, "最终话术只吐一次")
        assertEquals("车在地库B2，续航还有三百公里。", reply.text)
    }

    @Test
    fun `循环到上限仍有tool_calls则停止不再分发`() = runBlocking {
        // 两轮都返回 tool_calls：第 2 轮到顶必须停，不再打第 3 趟
        val p = ScriptedProvider(
            listOf(
                ToolCompletion(null, listOf(call("c1", "find_car"))),
                ToolCompletion("到顶了", listOf(call("c2", "find_car"))),
                ToolCompletion("第三趟不该发生"),
            ),
        )
        var invoked = 0
        val g = AiGateway(provider = p)
        g.toolExecutor = { id, args -> invoked++; ToolResult(id, "结果") }
        val reply = g.askWithTools("车在哪", base)
        assertEquals(2, p.calls, "最多两轮，没有第三次请求")
        assertEquals(1, invoked, "第二轮到顶不再分发")
        assertEquals("到顶了", reply.text)
    }

    @Test
    fun `儿童人格下工具回填踩分级红线被替换`() = runBlocking {
        // story 场景 → StoryTeller 人格 → kids=true；工具结果含「血」这类词要被 KidsContentGate 替换
        val p = ScriptedProvider(
            listOf(
                ToolCompletion(null, listOf(call("c1", "memory_recall", "{\"query\":\"故事\"}"))),
                ToolCompletion("最终"),
            ),
        )
        val g = AiGateway(provider = p)
        g.toolExecutor = { id, args -> ToolResult(id, "满地是血") }
        g.askWithTools("讲个故事", base, scene = TurnScene.story)
        val res = p.messages[1]!!.results.single().text
        assertEquals(KidsContentGate.REPLACEMENT, res, "儿童档工具结果过分级闸")
    }

    @Test
    fun `端点没配齐时工具轮也退回本机话术且不调executor`() = runBlocking {
        val p = object : AiProvider {
            override val label = "offline"
            override val live = false
            override suspend fun complete(facts: String, history: List<ChatTurn>, question: String, persona: Persona): String? = null
        }
        var called = 0
        val g = AiGateway(provider = p)
        g.toolExecutor = { id, args -> called++; ToolResult(id, "结果") }
        val reply = g.askWithTools("车在哪", base)
        assertEquals(0, called)
        assertEquals(ReplySource.LocalFallback, reply.source)
    }
}
