package com.carpet.satdemo.core.ai

import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * 12-08 问题 B3「讲故事有时不触发」的人格路由：
 * 自动场景（scene=null）和屏上 assistant 兜底说的话里出现故事问法 → StoryTeller；
 * 手动锁死的其他场景（车辆/家人/英语）不被抢走；普通问题照旧守护人格。
 */
class StoryIntentTest {

    /** 只认人格的假源：把每轮收到的 persona 记下来 */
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

    private fun gw(p: PersonaSpy) = AiGateway(skills = SkillRegistry(emptyList()), provider = p)

    @Test
    fun `自动场景说讲个故事 走故事屋人格`() {
        val p = PersonaSpy()
        runBlocking { gw(p).ask("给我讲个故事", SkillContext()) }
        assertEquals(listOf(Persona.StoryTeller), p.seen)
    }

    @Test
    fun `屏上assistant兜底说睡前故事 也走故事屋`() {
        val p = PersonaSpy()
        runBlocking { gw(p).ask("讲个睡前故事", SkillContext(), TurnScene.assistant) }
        assertEquals(listOf(Persona.StoryTeller), p.seen)
    }

    @Test
    fun `手动车辆场景里提到故事 不抢人格`() {
        val p = PersonaSpy()
        runBlocking { gw(p).ask("给我讲个故事", SkillContext(), TurnScene.vehicle) }
        assertEquals(listOf(Persona.Guardian), p.seen)
    }

    @Test
    fun `普通问题照旧守护人格`() {
        val p = PersonaSpy()
        runBlocking { gw(p).ask("今天怎么样", SkillContext()) }
        assertEquals(listOf(Persona.Guardian), p.seen)
    }

    @Test
    fun `故事问法表 不把引用句当要听故事`() {
        assertTrue(isStoryAsk("讲个恐龙故事"))
        assertTrue(isStoryAsk("来个故事"))
        assertTrue(!isStoryAsk("这个故事不好听，换一个话题"))
    }
}
