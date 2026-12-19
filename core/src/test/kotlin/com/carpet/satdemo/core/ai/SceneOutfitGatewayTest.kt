package com.carpet.satdemo.core.ai

import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * 场景识别 → 变装（设计稿 SCENE-OUTFIT-INTEGRATION-DESIGN §2/§6，台账 reczz28kGMyWgdSe）网关实拍：
 * L2 标注进事实表、首行解析/剥离、三道闸、autoOutfit 状态更新 —— 全 JVM、假 provider、零网络。
 */
class SceneOutfitGatewayTest {

    /** 回答固定吐一段带 [SCENE:xxx] 首行标注的话，记录每次 facts 里有没有带标注指令 */
    private class TaggedProvider(var reply: String) : AiProvider {
        override val label = "标注桩"
        override val live = true
        var sawInstruction = false
        val sentFacts = mutableListOf<String>()
        override suspend fun complete(f: String, h: List<ChatTurn>, q: String, p: Persona) = f
        override suspend fun completeStream(
            f: String, h: List<ChatTurn>, q: String, p: Persona, onSentence: (String) -> Unit,
        ): String? {
            sawInstruction = SceneKey.TAG_INSTRUCTION in f
            sentFacts += f
            return reply
        }
    }

    private fun gw(p: AiProvider, sink: MutableList<String> = mutableListOf()) =
        AiGateway(skills = SkillRegistry(emptyList()), provider = p, log = { sink.add(it) })

    /**
     * review① 真流式桩：首句经 onSentence 吐带标注的一行（走 sceneGate），整段返回值也带同一标注（走 learnScene）。
     * 旧的 [TaggedProvider] 只回整段、从不吐 onSentence，恰好漏掉「标注首句 + learnScene 同轮两票」这条真流式路径。
     */
    private class StreamingTaggedProvider(private val reply: String) : AiProvider {
        override val label = "真流式标注桩"
        override val live = true
        override suspend fun complete(f: String, h: List<ChatTurn>, q: String, p: Persona) = f
        override suspend fun completeStream(
            f: String, h: List<ChatTurn>, q: String, p: Persona, onSentence: (String) -> Unit,
        ): String? {
            // 真流式：把首行标注当第一句吐出去（TTS 消音由 sceneGate 负责），正文第二句吐；整段仍带标注
            reply.lineSequence().filter { it.isNotBlank() }.forEach { onSentence(it) }
            return reply
        }
    }

    @Test
    fun `L2 标注指令进了事实表 调用侧三条路都覆盖`() {
        val p = TaggedProvider("[SCENE:story]\n从前有座山")
        runBlocking { gw(p).ask("讲个故事", SkillContext()) }
        assertTrue(p.sawInstruction, "标注指令没进 facts，模型不会吐 [SCENE:]，变装永远不触发")
    }

    @Test
    fun `整段标注被剥掉 正文不含标注行 单轮弱信号不换装`() {
        val p = TaggedProvider("[SCENE:family]\n宝宝乖乖睡觉")
        val g = gw(p)
        val reply = runBlocking { g.ask("讲讲宝宝", SkillContext()) }
        assertFalse(reply.text.contains("[SCENE"), "标注行漏进正文，会被 TTS 念出来")
        assertEquals("宝宝乖乖睡觉", reply.text)
        // 单轮标注不足 MIN_STABLE_VOTES，L3 抑制抖动不换装（换装由「五轮投票」用例覆盖）
        assertEquals(SceneKey.OUTFIT_DAILY, g.autoOutfit)
    }

    @Test
    fun `五轮投票稳定后才换装 单轮标注不立即翻盘`() {
        val p = TaggedProvider("[SCENE:story]\n故事正文")
        val g = gw(p)
        runBlocking {
            // 第 1 轮：1 票 story，不过半 → 不换（DAILY）
            g.ask("讲个故事", SkillContext())
            assertEquals(SceneKey.OUTFIT_DAILY, g.autoOutfit)
            // 连续到第 3 轮：3/3 story 过半 → 换 STORY
            g.ask("再讲一个", SkillContext())
            g.ask("还要听", SkillContext())
            assertEquals(SceneKey.OUTFIT_STORY, g.autoOutfit)
        }
    }

    @Test
    fun `兜底闸1 车况词短路 模型标注成故事也不抢装`() {
        val p = TaggedProvider("[SCENE:story]\n油量正常")
        val g = gw(p)
        runBlocking { g.ask("油量还剩多少", SkillContext()) }
        assertEquals(SceneKey.OUTFIT_CAR, g.autoOutfit, "车况问句被模型标注抢成故事屋，是事故级红线")
    }

    @Test
    fun `解析失败或 auto 一律回日常不猜测 正文照常`() {
        val p = TaggedProvider("[SCENE:auto]\n随便聊聊")
        val g = gw(p)
        val reply = runBlocking { g.ask("今天天气不错", SkillContext()) }
        assertEquals("随便聊聊", reply.text)
        assertEquals(SceneKey.OUTFIT_DAILY, g.autoOutfit)
    }

    @Test
    fun `真流式同轮两票去重 首句与整段标注只记一票 三轮才换装`() {
        // review①：真流式下首句（sceneGate）与整段（learnScene）各带一次 [SCENE:story]。
        // 若两处都记票，一次问答投两票 → 两轮就够 MIN_STABLE_VOTES=3，会把门槛砍半。
        // 去重后一轮一票：第 2 轮仍 DAILY，第 3 轮才 STORY。
        val spoken = mutableListOf<String>()
        val p = StreamingTaggedProvider("[SCENE:story]\n故事正文")
        val g = AiGateway(skills = SkillRegistry(emptyList()), provider = p, log = {})
        runBlocking {
            // 第 1、2 轮：各只记 1 票 → 不过半，维持 DAILY
            g.ask("讲个故事", SkillContext(), onSentence = { spoken.add(it) })
            assertEquals(SceneKey.OUTFIT_DAILY, g.autoOutfit)
            g.ask("再讲一个", SkillContext(), onSentence = { spoken.add(it) })
            assertEquals(SceneKey.OUTFIT_DAILY, g.autoOutfit, "同轮两票未去重：2 轮就翻 STORY 了")
            // 第 3 轮：3 票过半 → STORY
            g.ask("还要听", SkillContext(), onSentence = { spoken.add(it) })
            assertEquals(SceneKey.OUTFIT_STORY, g.autoOutfit)
        }
        // 标注行被 sceneGate 剥掉，不进 TTS
        assertTrue(spoken.none { it.contains("[SCENE") }, "标注行漏进 TTS：${spoken}")
        assertEquals(listOf("故事正文", "故事正文", "故事正文"), spoken)
    }

    @Test
    fun `新开话题把变装投票窗一起归零`() {
        val p = TaggedProvider("[SCENE:family]\n宝宝乖")
        val g = gw(p)
        runBlocking {
            repeat(3) { g.ask("讲讲宝宝", SkillContext()) }
            assertEquals(SceneKey.OUTFIT_FAMILY, g.autoOutfit)
            g.newSession()
            assertEquals(SceneKey.OUTFIT_DAILY, g.autoOutfit)
        }
    }
}
