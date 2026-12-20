package com.carpet.satdemo.core.ai

import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertContains
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * n=13 英语陪练人格的端到端钉子（12-20 接线验收）。
 *
 * 基线 d047ca7 里 EnglishTutor 人格、TurnScene.english、SceneRecognizer 自动识别、事实表隔离
 * 都已实装且各有单测 —— 唯独**"英语陪练场景的模型整句回答也过儿童内容闸"**没有端到端证据：
 * KidsContentGateTest 只测词表 allow()，ToolDispatchTest 只测 story 场景的**工具回填**过闸。
 * 这一条补的就是判据里"内容闸/红线照旧、儿童内容出端口径只紧不松"的那个缺口 ——
 * 陪练话术若踩了「血/鬼」这类字面，必须像亲子/故事一样被整句替换，不能因为是"英语"就漏出去。
 *
 * 出话闸的口径在 AiGateway.ask：`kids = kidsFilter && persona in KIDS_PERSONAS`，
 * EnglishTutor 在这张表里，所以 model 返回后走 `guard(out, kids)` 与逐句 `kidsGate` 两道。
 * 注意这与 [Domain.isKidsFacing]=false 不冲突：后者管"孩子域不上行/画像"，前者管"出话分级"。
 */
class EnglishTutorGateTest {

    /** 任意返回给定句子的假源，记录它收到的 persona 与事实表，便于顺带钉事实隔离 */
    private class Canned(private val reply: String) : AiProvider {
        override val label = "钉子假源"
        override val live = true
        val personas = mutableListOf<Persona>()
        val facts = mutableListOf<String>()

        override suspend fun complete(f: String, h: List<ChatTurn>, q: String, p: Persona): String? =
            completeStream(f, h, q, p, {})

        override suspend fun completeStream(
            f: String, h: List<ChatTurn>, q: String, p: Persona, onSentence: (String) -> Unit,
        ): String? {
            personas += p
            facts += f
            onSentence(reply)
            return reply
        }
    }

    private fun askEnglish(provider: Canned, question: String = "陪我练英语"): AiReply {
        val gw = AiGateway(skills = SkillRegistry(emptyList()), provider = provider)
        return runBlocking { gw.ask(question, SkillContext()) }
    }

    @Test
    fun `英语陪练场景触发 自动识别english命中陪练人格`() {
        val d = SceneRecognizer.decide("陪我练英语", null)
        assertEquals(TurnScene.english, d.scene)
        assertEquals(Persona.EnglishTutor, Persona.of(d.scene))
    }

    @Test
    fun `英语陪练整句踩儿童红线被替换 出端口径只紧不松`() {
        // "满地是血" 命中 KidsContentGate.KIDS_BANNED 的单字「血」；陪练人格也须被拦
        val p = Canned("满地是血， scary!")
        val r = askEnglish(p)
        assertEquals(Persona.EnglishTutor, p.personas.single(), "这一轮该走陪练人格")
        assertEquals(KidsContentGate.REPLACEMENT, r.text, "陪练整句踩线也要整句替换，不能因为是英语就漏出去")
    }

    @Test
    fun `英语陪练正常答句放行 不被儿童闸误伤`() {
        val p = Canned("Hello! 意思是'你好'。跟我说一遍？")
        val r = askEnglish(p)
        assertEquals("Hello! 意思是'你好'。跟我说一遍？", r.text)
    }

    @Test
    fun `英语陪练不喂卫星事实 事实表绕不回卫星`() {
        assertFalse(Persona.EnglishTutor.satelliteFacts)
        val p = Canned("Let's practice!")
        askEnglish(p, "陪我练英语")
        val f = p.facts.single()
        // 陪练事实表不该出现卫星/链路字段；给一份带卫星的上下文也进不来
        assertFalse(f.contains("相位"), "陪练事实表不该喂相位：$f")
        assertFalse(f.contains("卫星"), "陪练事实表不该喂卫星：$f")
    }

    @Test
    fun `家长关掉分级后陪练也不再替换 开关口径一致`() {
        val p = Canned("满地是血")
        val gw = AiGateway(skills = SkillRegistry(emptyList()), provider = p)
        gw.kidsFilter = false
        val r = runBlocking { gw.ask("陪我练英语", SkillContext()) }
        assertEquals("满地是血", r.text, "家长明确关了分级，陪练与其他儿童人格一样放行")
    }
}
