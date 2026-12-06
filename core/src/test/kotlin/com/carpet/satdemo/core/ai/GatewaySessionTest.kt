package com.carpet.satdemo.core.ai

import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertContains
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * §5.2 两条口径的单测面：**历史按人格分道** + **会话窗口（120 秒内算同一段对话，出窗即新一轮）**。
 * 判的都是"发给模型的那份 history"——哨兵假源把每一轮收到的历史原样留下，比对口径就是模型口径。
 */
class GatewaySessionTest {

    private class Spy : AiProvider {
        override val label = "哨兵假源"
        override val live = true
        val seen = mutableListOf<List<ChatTurn>>()
        private var n = 0
        override suspend fun complete(f: String, h: List<ChatTurn>, q: String, p: Persona): String? = null
        override suspend fun completeStream(
            f: String, h: List<ChatTurn>, q: String, p: Persona, onSentence: (String) -> Unit,
        ): String? {
            seen += h
            return "第${++n}答。"
        }
    }

    private class Rig(sessionWindowMs: Long = 120_000) {
        var clock = 1_795_200_000_000L
        val logs = mutableListOf<String>()
        val spy = Spy()
        val gw = AiGateway(
            provider = spy,
            log = { logs += it },
            nowMs = { clock },
            sessionWindowMs = sessionWindowMs,
        )

        fun ask(q: String, scene: TurnScene? = null, turnId: String? = null) =
            runBlocking { gw.ask(q, SkillContext(scene = "车"), scene, turnId) }
    }

    @Test
    fun `亲子态的聊天的 不接在守护态历史后面`() {
        val r = Rig()
        r.ask("今天心情不错", TurnScene.family)
        r.ask("给我讲个故事", TurnScene.assistant)
        // 第二条人格收到的历史必须是空的 —— 串过去的表现就是"助手页接着娃的话题聊"
        assertTrue(r.spy.seen[1].isEmpty(), r.spy.seen[1].toString())
        // 各自道内还是连续的：同一人格第二问要能看见第一问
        r.ask("然后呢", TurnScene.family)
        assertEquals(listOf("user", "assistant"), r.spy.seen[2].map { it.role })
        assertEquals("今天心情不错", r.spy.seen[2][0].content)
    }

    @Test
    fun `窗口内追问带上前文 出窗即新一轮`() {
        val r = Rig()
        r.ask("你好呀")
        r.clock += 5_000
        r.ask("然后呢")
        assertEquals(2, r.spy.seen[1].size, "5 秒后追问，该带上一轮")
        r.clock += 121_000
        r.ask("你好呀")
        assertTrue(r.spy.seen[2].isEmpty(), "过了 120 秒窗，旧话不许陪跑：${r.spy.seen[2]}")
        assertContains(r.logs.joinToString(), "会话窗口过了")
    }

    /**
     * 12-06 问题 ③ 的钉子：**生产默认窗口是 600 秒**，练两句英语停几分钟回来，上下文必须还在。
     * owner 实测「你怎么没有回忆 → 记忆都是散的」，一半根因就是旧默认 120 秒把历史清光。
     * 机制本身由上面那条 120 秒的 Rig 钉着；这条钉的是**默认值本身**。
     */
    @Test
    fun `默认窗口放宽到十分钟 停五分钟回来上下文还在`() {
        val r = Rig(sessionWindowMs = 600_000)
        r.ask("let's practice english")
        r.clock += 300_000
        r.ask("what did we just say")
        assertTrue(r.spy.seen[1].isNotEmpty(), "隔了 5 分钟再问，历史不该被清（owner 实测的断裂点就在这）")
        r.clock += 700_000
        r.ask("hello again")
        assertTrue(r.spy.seen[2].isEmpty(), "隔到窗外的确该清：${r.spy.seen[2]}")
    }

    @Test
    fun `屏侧空闲窗内追问仍带前文`() {
        val r = Rig()
        r.ask("你好呀")
        r.clock += 45_000
        r.ask("然后呢")
        assertEquals(2, r.spy.seen[1].size, "屏侧 45 秒空闲窗内，App 不许先清历史")
    }

    @Test
    fun `出窗只清过期那条道 别的人格不受牵连`() {
        val r = Rig()
        r.ask("今天心情不错", TurnScene.family)
        r.clock += 121_000
        r.ask("你好呀")            // 守护道是空的，无从过期
        r.clock += 5_000
        // 家族道上一问距"现在"也过了窗（126 秒）——该被清；不是被守护道的动静保着
        r.ask("娃说了啥", TurnScene.family)
        assertTrue(r.spy.seen.last().isEmpty(), r.spy.seen.last().toString())
        assertFalse(r.logs.any { it.contains("守护") }, "过期日志只报清掉的那条道")
    }

    @Test
    fun `轮次 id 随历史每条进网关 正文里不掺前缀`() {
        val r = Rig()
        r.ask("你好呀", turnId = "t-1")
        r.ask("它刚才说什么了", turnId = "t-2")
        // 第二轮模型看到的上一轮：一问一答都带着 t-1，正文干净（前缀只在上线序列化时钉）
        assertEquals(listOf("t-1", "t-1"), r.spy.seen[1].map { it.turnId })
        assertEquals(listOf("你好呀", "第1答。"), r.spy.seen[1].map { it.content })
    }

    @Test
    fun `轮次 id 钉在发给模型的正文前`() {
        var sentBody = ""
        val p = OpenAiCompatProvider(
            AiEndpoint("https://gw.example/v1", "k", "m"),
            transport = { _, body, _ -> sentBody = body; """{"choices":[{"message":{"content":"好。"}}]}""" },
        )
        runBlocking {
            p.complete("事实", listOf(ChatTurn("user", "今天心情不错", "t-1"), ChatTurn("assistant", "那就好", "t-1")), "然后呢")
        }
        assertTrue(sentBody.contains("[t-1] 今天心情不错"), sentBody)
        assertTrue(sentBody.contains("[t-1] 那就好"), sentBody)
        // 本轮问句没带 id 就不许凭空钉
        assertFalse(sentBody.contains("[null] 然后呢"), sentBody)
    }

    /** 12-06 任务书 A §6：首趟一个字没回来重试 1 次 —— 现场最常吃的「要问两遍才答」在这里收 */
    @Test
    fun `首趟没回 第二趟回来答句照常`() {
        var calls = 0
        val logs = mutableListOf<String>()
        var clock = 1_795_200_000_000L
        val flaky = object : AiProvider {
            override val label = "抖一次的假源"
            override val live = true
            override val lastError: String? get() = null
            override suspend fun complete(f: String, h: List<ChatTurn>, q: String, p: Persona): String? = null
            override suspend fun completeStream(
                f: String, h: List<ChatTurn>, q: String, p: Persona, onSentence: (String) -> Unit,
            ): String? = if (++calls == 1) null else "第二趟答。"
        }
        val gw = AiGateway(provider = flaky, log = { logs += it }, nowMs = { clock })
        val r = runBlocking { gw.ask("你好呀", SkillContext(scene = "车")) }
        assertEquals("第二趟答。", r.text)
        assertEquals(2, calls, "失败该重试一次")
        assertTrue(logs.joinToString().contains("再试一次"))
    }

    /** 场景提示（任务书 §3 SceneProfile 的提示词）拼进事实表交给模型 */
    @Test
    fun `场景提示拼进给模型的那份事实`() {
        var seenFacts = ""
        var clock = 1_795_200_000_000L
        val spy2 = object : AiProvider {
            override val label = "收事实的假源"
            override val live = true
            override val lastError: String? get() = null
            override suspend fun complete(f: String, h: List<ChatTurn>, q: String, p: Persona): String? = "答。"
            override suspend fun completeStream(
                f: String, h: List<ChatTurn>, q: String, p: Persona, onSentence: (String) -> Unit,
            ): String? { seenFacts = f; return "答。" }
        }
        val gw = AiGateway(provider = spy2, log = {}, nowMs = { clock })
        runBlocking { gw.ask("胎压咋样", SkillContext(scene = "车"), hint = "现在按养车顾问的口吻回答") }
        assertContains(seenFacts, "对话场景提示：现在按养车顾问的口吻回答")
    }
}
