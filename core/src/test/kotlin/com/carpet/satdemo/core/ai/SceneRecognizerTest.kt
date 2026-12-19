package com.carpet.satdemo.core.ai

import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * 场景自动识别第一批（方案 docs/SCENE-RECOGNITION-PLAN-2026-12-12 §2/§4）：
 * 词表命中、三道兜底闸、滞回、手动锁优先 —— 全走纯函数 + 人格哨兵实拍。
 *
 * 红线口径（§2.3）：车况被抢代价最大 → 车况词短路；混合句不抢；
 * 单句识别不许把车主钉的页翻掉。验收原文：「log 里三行自动识别可读，人格道各归各位」。
 */
class SceneRecognizerTest {

    // —— L1 词表 ——

    @Test
    fun `非车况三档各自命中各走各道`() {
        assertEquals(TurnScene.story, SceneRecognizer.decide("给我讲个恐龙故事", null).scene)
        assertEquals(TurnScene.english, SceneRecognizer.decide("陪我练英语", null).scene)
        assertEquals(TurnScene.family, SceneRecognizer.decide("宝宝睡不着", null).scene)
        // 故事沿用 12-08 那张表（含「讲.{0,6}故事」复合问法），不另起词表
        assertEquals(TurnScene.story, SceneRecognizer.decide("想听故事了", null).scene)
    }

    @Test
    fun `引用句不算要听新故事`() {
        val d = SceneRecognizer.decide("这个故事不好听，换一个话题", null)
        assertEquals(Recognized.Silent, d.from)
        assertNull(d.scene)
    }

    // —— 三道兜底闸 ——

    @Test
    fun `兜底闸1 车况词短路 盖过故事说法`() {
        // 一句话里既有故事说法又有车况词：油量不能被抢去故事屋（代价最大那条）
        val d = SceneRecognizer.decide("给我讲个故事，顺便看下油量", null)
        assertEquals(TurnScene.vehicle, d.scene)
        assertEquals(Recognized.VehicleKeyword, d.from)
        // 裸「车」不进词表：「讲个小羊坐车故事」不被拽进车况，照常走故事
        val soft = SceneRecognizer.decide("讲个小羊坐车故事", null)
        assertEquals(TurnScene.story, soft.scene)
    }

    @Test
    fun `兜底闸1 车况词清空滞回道`() {
        // 上一轮刚识别到 family，这一轮问油量：短路回车况且不留滞回尾巴，
        // 免得下一句「那附近哪能加油」又被粘回亲子人格
        val d = SceneRecognizer.decide("油量还剩多少", null, Lane(TurnScene.family, 0))
        assertNull(d.lane)
    }

    @Test
    fun `兜底闸2 两个场景词同现 维持现路由不抢`() {
        val d = SceneRecognizer.decide("用英语讲个故事", null)
        assertNull(d.scene)
        assertEquals(Recognized.MixedGuard, d.from)
    }

    @Test
    fun `兜底闸3 手动锁的页不被自动识别翻掉`() {
        val d = SceneRecognizer.decide("给我讲个故事", TurnScene.vehicle)
        assertEquals(TurnScene.vehicle, d.scene)
        assertEquals(Recognized.Locked, d.from)
        // assistant 兜底算自动档（12-08 B3 同口径），页归 null 不变
        assertEquals(TurnScene.story, SceneRecognizer.decide("讲个睡前故事", TurnScene.assistant).scene)
    }

    // —— L3 滞回（§2.3「换道后 3 轮内不回切」） ——

    @Test
    fun `换道后模糊接话沿用该道`() {
        val d = SceneRecognizer.decide("现在呢", null, Lane(TurnScene.family, 0))
        assertEquals(TurnScene.family, d.scene)
        assertEquals(Recognized.Hold, d.from)
    }

    @Test
    fun `沿用满三轮后回默认`() {
        // age 已到 HOLD_ROUNDS → 不再粘着，交回原路由
        val d = SceneRecognizer.decide("随便聊聊吧", null, Lane(TurnScene.english, SceneRecognizer.HOLD_ROUNDS))
        assertEquals(Recognized.Silent, d.from)
        assertNull(d.scene)
    }

    // —— L3 投票 + 三道闸合成（设计稿 §2.3/§6，台账 reczz28kGMyWgdSe）——

    @Test
    fun `L3 投票 五轮取多数 平票与空窗不赌`() {
        assertEquals(SceneKey.story, SceneRecognizer.vote(
            listOf(SceneKey.story, SceneKey.story, SceneKey.english, SceneKey.story, SceneKey.auto)))
        // 平票（2:2）→ 不赌
        assertNull(SceneRecognizer.vote(
            listOf(SceneKey.story, SceneKey.english, SceneKey.story, SceneKey.english)))
        // 空 / 全 auto → 没识别出来
        assertNull(SceneRecognizer.vote(emptyList()))
        assertNull(SceneRecognizer.vote(listOf(SceneKey.auto, SceneKey.assistant)))
        // 弱信号 2/5 不过半 → 不换
        assertNull(SceneRecognizer.vote(
            listOf(SceneKey.family, SceneKey.family, SceneKey.story, SceneKey.english, SceneKey.auto)))
    }

    @Test
    fun `三道闸 安全卡面强制归零 车况钉CAR 混合句维持`() {
        // 安全卡面（SOS/越界）压过一切识别结果 → DAILY
        assertEquals(SceneKey.OUTFIT_DAILY, SceneRecognizer.recognizeOutfit(SceneKey.family, safeCard = true))
        assertEquals(SceneKey.OUTFIT_DAILY, SceneRecognizer.recognizeOutfit(SceneKey.vehicle, safeCard = true))
        // 车况词短路 → 钉 CAR，盖过模型标注
        assertEquals(SceneKey.OUTFIT_CAR, SceneRecognizer.recognizeOutfit(SceneKey.story, vehicleHit = true))
        // 混合句 → 维持不换 → DAILY
        assertEquals(SceneKey.OUTFIT_DAILY, SceneRecognizer.recognizeOutfit(SceneKey.story, mixed = true))
        // 正常稳定结果 → 映射
        assertEquals(SceneKey.OUTFIT_FAMILY, SceneRecognizer.recognizeOutfit(SceneKey.family))
        assertEquals(SceneKey.OUTFIT_STORY, SceneRecognizer.recognizeOutfit(SceneKey.story))
        // 没稳定 → DAILY，不猜
        assertEquals(SceneKey.OUTFIT_DAILY, SceneRecognizer.recognizeOutfit(null))
    }

    @Test
    fun `生产路径三参数恒默认_判据同源`() {
        // review② 入口对应表判据：生产唯一调用（AiGateway.learn -> recognizeOutfit(stable)）只传 scene，
        // safeCard/mixed/vehicleHit 恒默认。三闸各自在别处落过同一判据，本函数与上游当同源共守。
        // ① scene：生产唯一非默认参数 —— vote 稳定才映射，null 回 DAILY
        val stable = SceneRecognizer.vote(listOf(SceneKey.story, SceneKey.story, SceneKey.story))
        assertEquals(SceneKey.story, stable)
        assertEquals(SceneKey.OUTFIT_STORY, SceneRecognizer.recognizeOutfit(stable))
        assertEquals(SceneKey.OUTFIT_DAILY, SceneRecognizer.recognizeOutfit(null))

        // ② safeCard：生产由屏侧 noteScreenCard 强制 0，网关恒传默认；直接传 true 时本函数同样强制 0
        assertEquals(SceneKey.OUTFIT_DAILY, SceneRecognizer.recognizeOutfit(SceneKey.story, safeCard = true))

        // ③ mixed：生产由 learn() 的 mixedSceneCount(q)>=2 分支「维持」短路，恒传默认；
        //    同源判据——本函数 mixed=true 与上游「维持」都不得换装
        val mixedQ = "用英语讲个故事"
        assertTrue(SceneRecognizer.mixedSceneCount(mixedQ) >= 2)
        assertEquals(SceneKey.OUTFIT_DAILY, SceneRecognizer.recognizeOutfit(SceneKey.story, mixed = true))

        // ④ vehicleHit：生产由 learn() 的 isVehicleQuestion(q) 分支直接钉 CAR，恒传默认；
        //    同源判据——本函数 vehicleHit=true 与上游短路都钉 CAR
        val vehicleQ = "油量还剩多少"
        assertTrue(SceneRecognizer.isVehicleQuestion(vehicleQ))
        assertEquals(SceneKey.OUTFIT_CAR, SceneRecognizer.recognizeOutfit(SceneKey.story, vehicleHit = true))

        // 三参数全默认时与只传 scene 完全等价（生产路径形态）
        assertEquals(
            SceneRecognizer.recognizeOutfit(stable),
            SceneRecognizer.recognizeOutfit(stable, safeCard = false, mixed = false, vehicleHit = false),
        )
    }

    @Test
    fun `车况词与混合句判据 供L2短路用`() {
        assertTrue(SceneRecognizer.isVehicleQuestion("油量还剩多少"))
        assertTrue(SceneRecognizer.isVehicleQuestion("看下胎压"))
        assertFalse(SceneRecognizer.isVehicleQuestion("讲个小羊坐车故事")) // 裸「车」不进词表
        assertEquals(2, SceneRecognizer.mixedSceneCount("用英语讲个故事"))
        assertEquals(0, SceneRecognizer.mixedSceneCount("油量还剩多少"))
    }

    // —— 网关实拍：人格道真的换了 ——

    private class PersonaSpy : AiProvider {
        override val label = "人格哨兵"
        override val live = true
        val seen = mutableListOf<Persona>()
        override suspend fun complete(f: String, h: List<ChatTurn>, q: String, p: Persona) = completeStream(f, h, q, p, {})
        override suspend fun completeStream(
            f: String, h: List<ChatTurn>, q: String, p: Persona, onSentence: (String) -> Unit,
        ): String? {
            seen += p
            return "答。"
        }
    }

    private fun gw(p: PersonaSpy, sink: MutableList<String> = mutableListOf()) =
        AiGateway(skills = SkillRegistry(emptyList()), provider = p, log = { sink.add(it) })

    @Test
    fun `网关实拍 英语词走陪练人格 下一句模糊接话还在陪练道`() {
        val p = PersonaSpy()
        val g = gw(p)
        runBlocking {
            g.ask("let's practice english", SkillContext())
            g.ask("what did we just say", SkillContext()) // 滞回：仍走 EnglishTutor，历史不断
        }
        assertEquals(listOf(Persona.EnglishTutor, Persona.EnglishTutor), p.seen)
    }

    @Test
    fun `网关实拍 连问亲子后模糊接话仍走亲子 车况词当场拉回`() {
        val p = PersonaSpy()
        val notes = mutableListOf<String>()
        val g = gw(p, notes)
        runBlocking {
            g.ask("宝宝今天乖不乖", SkillContext())   // family 命中
            g.ask("那现在情况怎么样呢", SkillContext()) // 无说法 → 滞回沿用 family
            g.ask("油量还剩多少", SkillContext())      // 车况短路 → Guardian
        }
        assertEquals(listOf(Persona.Family, Persona.Family, Persona.Guardian), p.seen)
        // 验收 §4：现场要能在日志里读出「哪轮被自动识别、为什么」
        assertTrue(notes.any { it.startsWith("自动识别 family") })
        assertTrue(notes.any { it.contains("沿用上一轮识别的 family") })
        assertTrue(notes.any { it.startsWith("自动识别 vehicle") })
    }

    @Test
    fun `网关实拍 换到故事道后窗跟着走 不被上一条亲子黏住`() {
        val p = PersonaSpy()
        val g = gw(p)
        runBlocking {
            g.ask("陪娃玩一会儿", SkillContext())   // family
            g.ask("给我讲个睡前故事", SkillContext()) // story 命中（关键词优先于滞回）
        }
        assertEquals(listOf(Persona.Family, Persona.StoryTeller), p.seen)
    }

    @Test
    fun `网关实拍 新开话题把滞回一起清掉`() {
        val p = PersonaSpy()
        val g = gw(p)
        runBlocking {
            g.ask("宝宝睡了没", SkillContext())
            g.newSession()
            g.ask("那现在呢", SkillContext()) // 滞回清了 → 不再黏 family
        }
        assertEquals(listOf(Persona.Family, Persona.Guardian), p.seen)
    }
}
