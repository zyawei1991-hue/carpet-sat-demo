package com.carpet.satdemo.core.ai

import com.carpet.satdemo.core.protocol.DialogOrigin
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * B 方案 askWithTools **生产接线点**的行为判据（DialogBridge 层，不是 askWithTools 本身 ——
 * 后者由 ToolDispatchTest/StreamToolDispatchTest 钉循环与四红线）。
 *
 * 这个钉的是"接线"这件事本身：默认零变化、开关开才走工具、本机技能优先、开关关回去、
 * 以及接进来之后四红线（白名单外拒答/loop cap 2/红线照旧）确实经同一套 dispatchTool 生效。
 */
class ToolWiringBridgeTest {

    /** 按脚本逐轮回家的假 provider，记录每轮带的 toolMessage */
    private class ScriptedProvider(private val script: List<ToolCompletion>) : AiProvider {
        val messages = mutableListOf<ToolExchange?>()
        var calls = 0
        override val label = "script-model"
        override val live = true
        override suspend fun complete(facts: String, history: List<ChatTurn>, question: String, persona: Persona): String? = null
        override suspend fun completeWithTools(
            facts: String, history: List<ChatTurn>, question: String, persona: Persona,
            tools: List<ToolSpec>, toolMessage: ToolExchange?,
        ): ToolCompletion {
            messages += toolMessage
            return script.getOrNull(calls++).let { it ?: ToolCompletion("兜底话术") }
        }
    }

    private class Harness(
        provider: AiProvider,
        toolsOn: Boolean,
        initialGranted: PermissionTier = PermissionTier.ReadLocal,
        kids: Boolean = false,
    ) {
        var clock = 1_795_200_000_000L
        val gateway = AiGateway(
            provider = provider,
            initialGranted = initialGranted,
            log = {},
        ).apply {
            kidsFilter = kids
        }
        val bridge = DialogBridge(
            gateway = gateway,
            facts = { SkillContext(scene = "车", phoneBattery = 60) },
            push = {},
            launch = { body -> runBlocking { body() } },
            note = {},
            nowMs = { clock++ },
            toolWiring = ToolWiring(enabled = { toolsOn }),
        )
        fun texts() = bridge.log.turns.value.map { it.text }
    }

    private fun call(id: String, name: String, args: String = "{}") = ToolCall(id, name, args)

    @Test
    fun `默认没接工具开关时走原路径 工具执行器零调用`() = runBlocking {
        // 即便 provider 会回 tool_calls，没接 ToolWiring 的桥也只走 gateway.ask（LocalRuleProvider 那条），
        // 这里用一个会回 tool_calls 的假 provider 但**不注入 toolWiring**，验证 executor 从不被碰。
        val p = ScriptedProvider(listOf(ToolCompletion(null, listOf(call("c1", "find_car")))))
        val gateway = AiGateway(provider = p)
        var called = 0
        gateway.toolExecutor = { id, _ -> called++; ToolResult(id, "不该执行") }
        val bridge = DialogBridge(
            gateway = gateway,
            facts = { SkillContext(scene = "车") },
            push = {},
            launch = { body -> runBlocking { body() } },
        )
        bridge.ask("讲个笑话", DialogOrigin.phone)
        assertEquals(0, called, "没接工具开关：工具执行器零调用")
        assertEquals(0, p.calls, "没接工具开关：连 completeWithTools 都不调")
    }

    @Test
    fun `开关开且问题没命中技能时工具真被调到并走同一套分发`() = runBlocking {
        val p = ScriptedProvider(
            listOf(
                ToolCompletion(null, listOf(call("c1", "find_car"))),
                ToolCompletion("车在地库B2。"),
            ),
        )
        val h = Harness(p, toolsOn = true)
        val invoked = mutableListOf<String>()
        h.gateway.toolExecutor = { id, _ -> invoked += id; ToolResult(id, "车位结果") }
        h.bridge.ask("讲个笑话", DialogOrigin.phone)

        assertEquals(listOf("c1"), invoked, "工具真被调到，且只调白名单里的 find_car")
        assertEquals(2, p.calls, "两轮：分发一轮 + 最终话术一轮")
        assertEquals("车在地库B2。", h.texts().last(), "最终话术入账")
        // 回填那一轮带的是本轮调用 + 结果（同一套 dispatchTool 循环）
        val second = p.messages[1]!!
        assertEquals(listOf("c1"), second.calls.map { it.id })
        assertEquals(listOf("车位结果"), second.results.map { it.text })
    }

    @Test
    fun `开关开但问题命中本机技能时仍走技能路径 工具零调用`() = runBlocking {
        // "报平安"命中 msg.preset 技能（本机规则优先），即便工具开关开着也不进工具循环。
        // 这也守住了 send_preset 工具与 msg.preset 技能的重叠面：对话里的"报平安"由技能处置，
        // 技能口径是"不在对话里真发"，与工具侧 send_preset 需 NetworkOut 授权同一方向。
        val p = ScriptedProvider(listOf(ToolCompletion(null, listOf(call("c1", "send_preset")))))
        val h = Harness(p, toolsOn = true)
        var called = 0
        h.gateway.toolExecutor = { id, _ -> called++; ToolResult(id, "不该执行") }
        h.bridge.ask("报平安", DialogOrigin.phone)

        assertEquals(0, called, "命中本机技能 → 工具执行器零调用")
        assertEquals(0, p.calls, "命中本机技能 → 不进 completeWithTools")
        assertTrue(h.texts().last().contains("不替你按发送"), "走的是 msg.preset 技能话术")
    }

    @Test
    fun `开关关回去后下一句立即回到非流式路径`() = runBlocking {
        // enabled 每次现读：宿主把开关关掉，下一句就不走工具，无需重建桥。
        val p = ScriptedProvider(listOf(ToolCompletion(null, listOf(call("c1", "find_car")))))
        var on = true
        val gateway = AiGateway(provider = p)
        var called = 0
        gateway.toolExecutor = { id, _ -> called++; ToolResult(id, "结果") }
        val bridge = DialogBridge(
            gateway = gateway,
            facts = { SkillContext(scene = "车") },
            push = {},
            launch = { body -> runBlocking { body() } },
            toolWiring = ToolWiring(enabled = { on }),
        )
        bridge.ask("讲个笑话", DialogOrigin.phone) // 开：走工具
        assertEquals(1, called)

        on = false
        val callsBefore = p.calls
        bridge.ask("讲个笑话", DialogOrigin.phone) // 关：回原路径
        assertEquals(1, called, "关掉后 executor 调用数不再增加")
        assertEquals(callsBefore, p.calls, "关掉后不再打 completeWithTools")
    }

    @Test
    fun `接线后白名单外的幻觉工具仍被拒且执行器零调用`() = runBlocking {
        val p = ScriptedProvider(
            listOf(
                ToolCompletion(null, listOf(call("c9", "delete_all_data"))),
                ToolCompletion("我不能做那个。"),
            ),
        )
        val h = Harness(p, toolsOn = true)
        var called = 0
        h.gateway.toolExecutor = { id, _ -> called++; ToolResult(id, "不该执行") }
        h.bridge.ask("讲个笑话", DialogOrigin.phone)

        assertEquals(0, called, "白名单外工具名 → 执行器零调用")
        assertEquals("没有这个动作。", p.messages[1]!!.results.single().text, "回填的是拒绝话")
    }

    @Test
    fun `接线后loop cap仍为2轮 到顶不再分发`() = runBlocking {
        val p = ScriptedProvider(
            listOf(
                ToolCompletion(null, listOf(call("c1", "find_car"))),
                ToolCompletion("到顶了", listOf(call("c2", "find_car"))),
                ToolCompletion("第三趟不该发生"),
            ),
        )
        val h = Harness(p, toolsOn = true)
        var invoked = 0
        h.gateway.toolExecutor = { id, _ -> invoked++; ToolResult(id, "结果") }
        h.bridge.ask("讲个笑话", DialogOrigin.phone)

        assertEquals(2, p.calls, "最多两轮，没有第三次请求")
        assertEquals(1, invoked, "第二轮到顶不再分发")
        assertEquals("到顶了", h.texts().last())
    }

    @Test
    fun `接线后出网工具权限不够仍零调用 红线照旧`() = runBlocking {
        val p = ScriptedProvider(
            listOf(
                ToolCompletion(null, listOf(call("c1", "send_preset", "{\"text\":\"报个平安\"}"))),
                ToolCompletion("没法发。"),
            ),
        )
        val h = Harness(p, toolsOn = true, initialGranted = PermissionTier.ReadLocal)
        var called = 0
        h.gateway.toolExecutor = { id, _ -> called++; ToolResult(id, "发了") }
        h.bridge.ask("讲个笑话", DialogOrigin.phone)

        assertEquals(0, called, "默认只读档：send_preset 没授权，执行器零调用")
        assertTrue(p.messages[1]!!.results.single().denied)
    }

    @Test
    fun `接线点把流式开关透传到底 7309eb5聚合走流式口子而非非流式`() = runBlocking {
        // 覆写流式口子、非流式口子抛错：桥的 ToolWiring(stream=true) 必须透传到 askWithTools，
        // 证明第三批流式聚合确实接到了 App 侧实际调用点（不是只在 core 单测里活着）。
        val p = object : AiProvider {
            var streamCalls = 0
            override val label = "stream-wire"
            override val live = true
            override suspend fun complete(facts: String, history: List<ChatTurn>, question: String, persona: Persona): String? = null
            override suspend fun completeWithTools(
                facts: String, history: List<ChatTurn>, question: String, persona: Persona,
                tools: List<ToolSpec>, toolMessage: ToolExchange?,
            ): ToolCompletion = throw IllegalStateException("stream=true 不该走非流式口子")
            override suspend fun completeStreamWithTools(
                facts: String, history: List<ChatTurn>, question: String, persona: Persona,
                tools: List<ToolSpec>, toolMessage: ToolExchange?,
            ): ToolCompletion {
                streamCalls++
                return if (streamCalls == 1) ToolCompletion(null, listOf(call("c1", "find_car")))
                else ToolCompletion("流式聚合后的最终话术")
            }
        }
        val gateway = AiGateway(provider = p)
        var called = 0
        gateway.toolExecutor = { id, _ -> called++; ToolResult(id, "车位") }
        val bridge = DialogBridge(
            gateway = gateway,
            facts = { SkillContext(scene = "车") },
            push = {},
            launch = { body -> runBlocking { body() } },
            toolWiring = ToolWiring(enabled = { true }, stream = { true }),
        )
        bridge.ask("讲个笑话", DialogOrigin.phone)

        assertEquals(2, p.streamCalls, "走流式口子两轮")
        assertEquals(1, called, "流式聚合出的工具同样经同一套分发执行")
        assertEquals("流式聚合后的最终话术", bridge.log.turns.value.last().text)
    }

    @Test
    fun `接线后工具执行段静默 只有最终话术发声一次`() = runBlocking {
        val p = ScriptedProvider(
            listOf(
                ToolCompletion(null, listOf(call("c1", "find_car"), call("c2", "report_vehicle_status"))),
                ToolCompletion("车在地库B2，续航三百公里。"),
            ),
        )
        val h = Harness(p, toolsOn = true)
        h.gateway.toolExecutor = { id, _ -> ToolResult(id, "工具中间话-$id") }
        val spoken = mutableListOf<String>()
        val bridge = DialogBridge(
            gateway = h.gateway,
            facts = { SkillContext(scene = "车") },
            push = {},
            launch = { body -> runBlocking { body() } },
            note = {},
            nowMs = { h.clock++ },
            toolWiring = ToolWiring(enabled = { true }),
            onStreamSentence = { spoken += it.text },
        )
        bridge.ask("讲个笑话", DialogOrigin.phone)

        assertTrue(spoken.none { it.contains("工具中间话") }, "工具执行段静默，中间话不上屏")
        assertEquals(listOf("车在地库B2，续航三百公里。"), spoken, "最终话术只吐一次")
    }
}
