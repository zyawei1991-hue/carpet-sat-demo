package com.carpet.satdemo.core.ai

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * B 方案第④批「SceneKey 进 prompt」的判据（台账 reczz28mSZzS5TRV）：
 * hint 拼接单测 + 多场景各一条断言 + 礼貌与红线不变。全 JVM、零网络。
 */
class SceneKeyTest {

    // ── 多场景各一条断言 ──────────────────────────────────────────────
    @Test
    fun `vehicle 追加车载守护口吻行`() {
        val h = SceneKey.promptHint(SceneKey.vehicle)!!
        assertTrue(h.contains("车载守护"), h)
        assertTrue(h.contains("事实表"), "数字来自事实表这条纪律要在")
    }

    @Test
    fun `family 追加亲子陪伴口吻行`() {
        val h = SceneKey.promptHint(SceneKey.family)!!
        assertTrue(h.contains("亲子陪伴"), h)
        assertTrue(h.contains("不说教") && h.contains("不讲恐怖内容"), "亲子礼貌口径要在")
    }

    @Test
    fun `story 只换口吻不改人格：不重述身份串`() {
        val h = SceneKey.promptHint(SceneKey.story)!!
        assertTrue(h.contains("讲故事的口吻"), h)
        assertTrue(h.contains("按当前故事人格的要求"), "story 只按当前人格讲，不另立身份")
        // 人格身份串归 Persona.StoryTeller.identity 唯一管，hint 不许重写"你是故事屋"
        assertFalse(h.contains("你是"), "hint 不得改写人格身份")
    }

    @Test
    fun `english 只换口吻不改人格：不重述身份串`() {
        val h = SceneKey.promptHint(SceneKey.english)!!
        assertTrue(h.contains("英语陪练的口吻"), h)
        assertTrue(h.contains("按当前陪练人格的要求"), "english 只按当前人格练，不另立身份")
        assertFalse(h.contains("你是"), "hint 不得改写人格身份")
    }

    @Test
    fun `assistant 与 auto 不加口吻行`() {
        assertNull(SceneKey.promptHint(SceneKey.assistant))
        assertNull(SceneKey.promptHint(SceneKey.auto))
    }

    @Test
    fun `TurnScene 到 SceneKey 映射齐全含 null 归 auto`() {
        assertEquals(SceneKey.vehicle, SceneKey.of(TurnScene.vehicle))
        assertEquals(SceneKey.family, SceneKey.of(TurnScene.family))
        assertEquals(SceneKey.story, SceneKey.of(TurnScene.story))
        assertEquals(SceneKey.english, SceneKey.of(TurnScene.english))
        assertEquals(SceneKey.assistant, SceneKey.of(TurnScene.assistant))
        assertEquals(SceneKey.auto, SceneKey.of(null))
    }

    // ── hint 拼接 ─────────────────────────────────────────────────────
    @Test
    fun `没有手动 hint 时用自动场景口吻行`() {
        assertEquals(SceneKey.promptHint(SceneKey.story), SceneHint.merge(null, SceneKey.story))
    }

    @Test
    fun `手动 hint 优先于自动场景（手动锁压过自动识别）`() {
        val manual = "现在用养车顾问的口吻"
        assertEquals(manual, SceneHint.merge(manual, SceneKey.story))
    }

    @Test
    fun `手动 hint 是空白时退回自动场景`() {
        assertEquals(SceneKey.promptHint(SceneKey.vehicle), SceneHint.merge("   ", SceneKey.vehicle))
    }

    // ── 礼貌与红线不变 ────────────────────────────────────────────────
    @Test
    fun `所有口吻行都礼貌：不催不命令不承诺求救`() {
        SceneKey.entries.forEach { k ->
            SceneKey.promptHint(k)?.let { h ->
                assertFalse(h.contains("救援已在路上"), "$k 踩了求救红线：$h")
                assertFalse(h.contains("保证") && h.contains("一定"), "$k 做了不该做的承诺：$h")
                assertFalse(h.contains("快一点") || h.contains("赶紧"), "$k 语气在催：$h")
            }
        }
    }

    // ── 场景 → outfit 映射表（设计稿 §3）─────────────────────────────
    @Test
    fun `五档 outfit 映射逐条对表`() {
        assertEquals(SceneKey.OUTFIT_DAILY, SceneKey.outfitOf(SceneKey.assistant))
        assertEquals(SceneKey.OUTFIT_DAILY, SceneKey.outfitOf(SceneKey.auto))
        assertEquals(SceneKey.OUTFIT_CAR, SceneKey.outfitOf(SceneKey.vehicle))
        assertEquals(SceneKey.OUTFIT_FAMILY, SceneKey.outfitOf(SceneKey.family))
        assertEquals(SceneKey.OUTFIT_STORY, SceneKey.outfitOf(SceneKey.story))
        assertEquals(SceneKey.OUTFIT_ENGLISH, SceneKey.outfitOf(SceneKey.english))
    }

    // ── L2 模型标注解析与剥离（设计稿 §2.2）───────────────────────────
    @Test
    fun `解析首行 SCENE 标注 五档齐全`() {
        assertEquals(SceneKey.vehicle, SceneKey.parseModelTag("[SCENE:vehicle]\n车况正常"))
        assertEquals(SceneKey.family, SceneKey.parseModelTag("[SCENE:family] 宝宝乖"))
        assertEquals(SceneKey.story, SceneKey.parseModelTag("[SCENE:story]\n从前有座山"))
        assertEquals(SceneKey.english, SceneKey.parseModelTag("[SCENE:english]\nLet's go"))
        assertEquals(SceneKey.assistant, SceneKey.parseModelTag("[SCENE:assistant]\n你好"))
    }

    @Test
    fun `解析失败 auto 未知词正文夹带一律不改场景`() {
        assertNull(SceneKey.parseModelTag("[SCENE:auto]\n随便答"))
        assertNull(SceneKey.parseModelTag("[SCENE:klingon]\n外星语"))
        assertNull(SceneKey.parseModelTag("没有标注的正常回答"))
        // 正文里夹带不算：只认首行
        assertNull(SceneKey.parseModelTag("正常回答\n[SCENE:story]"))
        // 标注不在行首（前面有字）不算
        assertNull(SceneKey.parseModelTag("前缀 [SCENE:story]\n正文"))
    }

    @Test
    fun `剥离首行标注正文原样 无标注不动`() {
        assertEquals("从前有座山\n第二句", SceneKey.stripModelTag("[SCENE:story]\n从前有座山\n第二句"))
        assertEquals("宝宝乖", SceneKey.stripModelTag("[SCENE:family] 宝宝乖"))
        assertEquals("正常回答", SceneKey.stripModelTag("正常回答"))
        // 整行只有标注 → 剥成空
        assertEquals("", SceneKey.stripModelTag("[SCENE:auto]"))
    }
}
