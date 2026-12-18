package com.carpet.satdemo.core.ai

import com.carpet.satdemo.core.protocol.DialogDir
import com.carpet.satdemo.core.protocol.DialogOrigin
import com.carpet.satdemo.core.protocol.DialogPayload
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * §5.1-2 先答后补的形状：模型到点没吭声，技能那句本机话术先开口；
 * 模型流式已经吐过一句就绝不插嘴（双嘴红线）；
 * 模型最终没回来时整条只念一遍 —— 重播那句靠 answeredEarly 打标。
 * 12-08 问题 B2：桥侧把"模型回来再补一轮"收口成"就地替换" —— 一轮一答、只播一遍。
 */
/** 桩技能表。文件级：嵌套类看不见外层实例字段（同 DialogBridgeTest 的 CTX） */
private val REG = SkillRegistry(
    listOf(
        Skill(
            id = "s",
            title = "桩技能",
            keywords = listOf("链路"),
            needs = PermissionTier.ReadLocal,
        ) { SkillResult(skillId = "s", intent = "i", fields = emptyMap(), line = "本机：终端在线。") },
    ),
)

class GatewayLocalFirstTest {

    /** delayMs 后才回话的"模型"。answer=null 表示这回答不上来 */
    private class SlowProvider(private val delayMs: Long, private val answer: String?) : AiProvider {
        override val label = "慢半拍假源"
        override val live = true
        override suspend fun complete(f: String, h: List<ChatTurn>, q: String, p: Persona) =
            completeStream(f, h, q, p, {})

        override suspend fun completeStream(
            f: String, h: List<ChatTurn>, q: String, p: Persona, onSentence: (String) -> Unit,
        ): String? {
            delay(delayMs)
            return answer
        }
    }

    @Test
    fun `模型及时回来 本机那句不插嘴`() {
        val early = mutableListOf<AiReply>()
        val gw = AiGateway(skills = REG, provider = SlowProvider(10, "模型答。"), localFirstMs = 300)
        val reply = runBlocking { gw.ask("链路怎么样", SkillContext(), onLocalFirst = { early += it }) }
        assertTrue(early.isEmpty())
        assertEquals(ReplySource.Model, reply.source)
        assertFalse(reply.answeredEarly)
    }

    @Test
    fun `模型磨蹭 本机那句先交 模型回来照常补充`() {
        val early = mutableListOf<AiReply>()
        val gw = AiGateway(skills = REG, provider = SlowProvider(300, "模型补充。"), localFirstMs = 40)
        val reply = runBlocking { gw.ask("链路怎么样", SkillContext(), onLocalFirst = { early += it }) }
        assertEquals(1, early.size)
        assertEquals("本机：终端在线。", early[0].text)
        assertEquals(ReplySource.LocalRule, early[0].source)
        assertEquals("s", early[0].skill)
        // 模型后到的那句才是这一轮的正文，不再带早到标
        assertEquals("模型补充。", reply.text)
        assertEquals(ReplySource.Model, reply.source)
        assertFalse(reply.answeredEarly)
    }

    @Test
    fun `模型到点没回 早答算数 整段是重播不再开口`() {
        val early = mutableListOf<AiReply>()
        val gw = AiGateway(skills = REG, provider = SlowProvider(300, null), localFirstMs = 40)
        val reply = runBlocking { gw.ask("链路怎么样", SkillContext(), onLocalFirst = { early += it }) }
        assertEquals(1, early.size)
        // 文本与早到句相同 —— 宿主靠 answeredEarly 决定"入账但闭嘴"，不然屏上就是两句一样的
        assertEquals(early[0].text, reply.text)
        assertTrue(reply.answeredEarly)
        assertEquals(ReplySource.LocalFallback, reply.source)
    }

    @Test
    fun `模型流式已吐一句 本机那句永远不插嘴`() {
        val chatter = object : AiProvider {
            override val label = "话痨流式假源"
            override val live = true
            override suspend fun complete(f: String, h: List<ChatTurn>, q: String, p: Persona) = null
            override suspend fun completeStream(
                f: String, h: List<ChatTurn>, q: String, p: Persona, onSentence: (String) -> Unit,
            ): String? {
                delay(20)
                onSentence("模型第一句。")
                delay(200)
                return "模型第一句。第二句。"
            }
        }
        val early = mutableListOf<AiReply>()
        val seen = mutableListOf<String>()
        val gw = AiGateway(skills = REG, provider = chatter, localFirstMs = 60)
        val reply = runBlocking {
            gw.ask("链路怎么样", SkillContext(), onSentence = { seen += it }, onLocalFirst = { early += it })
        }
        assertTrue(early.isEmpty(), "首句 20ms 就出了，60ms 的闸不该放本机话术出去")
        assertEquals(listOf("模型第一句。"), seen)
        assertEquals(ReplySource.Model, reply.source)
    }

    @Test
    fun `定时发的是重播不是取消 模型后面那句照样进历史`() {
        val gw = AiGateway(skills = REG, provider = SlowProvider(300, "模型补充。"), localFirstMs = 40)
        runBlocking { gw.ask("链路怎么样", SkillContext(), onLocalFirst = {}) }
        // 定时器不是 withTimeout：在飞的那趟没被掐死，模型的答案要照常进历史
        assertTrue(gw.history.any { it.role == "assistant" && it.content == "模型补充。" })
    }

    // ── 桥侧：早到句必须自成一轮（去重键是 turnId:from，蹭 id 会把整段答案静默吃掉）──

    private class BridgeRig(private val provider: AiProvider) {
        val pushed = mutableListOf<DialogPayload>()
        val answered = mutableListOf<DialogPayload>()
        private var clock = 1_795_200_000_000L
        private val bridge = DialogBridge(
            gateway = AiGateway(skills = REG, provider = provider, localFirstMs = 40),
            facts = { SkillContext(scene = "车") },
            push = { pushed += it },
            launch = { body -> runBlocking { body() } },
            note = {},
            nowMs = { clock++ },
            onAnswer = { answered += it },
        )

        fun ask() = runBlocking { bridge.ask("链路怎么样", DialogOrigin.phone) }
        fun texts() = bridge.log.turns.value.map { it.text }
    }

    @Test
    fun `桥侧 早到句先开口 模型回来就地替换不再另起一轮`() {
        val r = BridgeRig(SlowProvider(300, "模型补充。"))
        r.ask()
        // 12-08 问题 B2：时间线一轮一答 —— 早到那条被整段答句就地替换，不再多出第二条
        assertEquals(listOf("链路怎么样", "模型补充。"), r.texts())
        // 回镜三帧：问句、早到句（先上屏）、替换帧（同 turn_id，屏按 id 把早到那句顶掉）
        assertEquals(listOf("链路怎么样", "本机：终端在线。", "模型补充。"), r.pushed.map { it.text })
        assertEquals(listOf(DialogDir.down, DialogDir.down, DialogDir.down), r.pushed.map { it.dir })
        // 替换帧和早到帧同一个 turn_id（都蹭 "-e" 尾巴），问句/替换文本各自的 id 不串
        val ids = r.pushed.map { it.turnId }
        assertTrue(ids[1].startsWith(ids[0]) && ids[1] != ids[0])
        assertEquals(ids[1], ids[2])
        // 声音只开一次：早到句那一遍就是这一轮唯一的 TTS（双嘴红线）
        assertEquals(listOf("本机：终端在线。"), r.answered.map { it.text })
    }

    @Test
    fun `桥侧 模型没回来 早答算数 不再重播第二条`() {
        val r = BridgeRig(SlowProvider(300, null))
        r.ask()
        // 12-08 问题 B2：整段与早到句同文案，不再入账第二条同文案的回答
        assertEquals(listOf("链路怎么样", "本机：终端在线。"), r.texts())
        assertEquals(listOf("链路怎么样", "本机：终端在线。"), r.pushed.map { it.text })
        // 嘴只开一次：早到句
        assertEquals(listOf("本机：终端在线。"), r.answered.map { it.text })
    }

    /**
     * 双声回归钉测（owner 2026-12-18 现场「手机上语音有两个声音」）。
     * 复现窗口：技能命中、首句晚于先答闸 —— 本机话术先开口念一遍，模型流式句随后才到。
     * 修前 onStreamSentence 照发 → 同一轮两只嘴；修后早到句已开口，流式句不再上屏/出声，
     * 文字仍由整段落地时的 replaceAiText 就地替换。
     */
    @Test
    fun `双声回归 先答已播后流式句到达不重复上屏`() {
        // 首句 300ms 才吐，先答闸 40ms：定时器先触发早到句（置 earlyId、念一遍），再吐流式句
        val lateStream = object : AiProvider {
            override val label = "晚吐流式假源"
            override val live = true
            override suspend fun complete(f: String, h: List<ChatTurn>, q: String, p: Persona) =
                completeStream(f, h, q, p, {})
            override suspend fun completeStream(
                f: String, h: List<ChatTurn>, q: String, p: Persona, onSentence: (String) -> Unit,
            ): String? {
                delay(300)
                onSentence("模型流式第一句。")
                return "模型流式第一句。第二句。"
            }
        }
        val pushed = mutableListOf<DialogPayload>()
        val answered = mutableListOf<DialogPayload>()
        val streamed = mutableListOf<DialogPayload>() // onStreamSentence 收集口
        var clock = 1_795_200_000_000L
        val bridge = DialogBridge(
            gateway = AiGateway(skills = REG, provider = lateStream, localFirstMs = 40),
            facts = { SkillContext(scene = "车") },
            push = { pushed += it },
            launch = { body -> runBlocking { body() } },
            note = {},
            nowMs = { clock++ },
            onAnswer = { answered += it },
            onStreamSentence = { streamed += it },
        )
        runBlocking { bridge.ask("链路怎么样", DialogOrigin.phone) }
        // 早到句念过一遍，是这一轮唯一的声音
        assertEquals(listOf("本机：终端在线。"), answered.map { it.text })
        // 核心钉测：先答已播后，模型流式句不再 onStreamSentence（不重复上屏/出声）
        assertTrue(streamed.isEmpty(), "先答已播后流式句又上屏＝双声：$streamed")
        // 文字照常落地：整段就地替换早到句，时间线仍是一轮一答
        assertEquals(listOf("链路怎么样", "模型流式第一句。第二句。"), bridge.log.turns.value.map { it.text })
        assertEquals("模型流式第一句。第二句。", pushed.last().text)
    }
}
