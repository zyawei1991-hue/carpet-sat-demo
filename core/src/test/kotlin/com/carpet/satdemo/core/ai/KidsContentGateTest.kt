package com.carpet.satdemo.core.ai

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * 儿童内容分级（家长端管控 A 项，owner 2026-12-12 拍板：默认标准档）的行为钉子。
 * 词表判定的三条线（恐怖/血腥暴力/成人向）各钉一条，替换句要过自己的词表
 *（自己拦自己 = 替换句永远出不去，等于把亲子对话全锁死）。
 */
class KidsContentGateTest {

    @Test
    fun `恐怖线 鬼 恐怖 吓死都拦`() {
        for (hit in listOf("从前有一只鬼", "这个故事很恐怖", "吓得吓死我了")) {
            assertTrue(!KidsContentGate.allow(hit), "应该拦：$hit")
        }
    }

    @Test
    fun `血腥暴力线 血 杀死 尸体 自杀都拦`() {
        for (hit in listOf("满地是血", "把坏人杀死了", "地上有具尸体", "他自杀了")) {
            assertTrue(!KidsContentGate.allow(hit), "应该拦：$hit")
        }
    }

    @Test
    fun `成人向线 色情 做爱 上床 生殖都拦`() {
        for (hit in listOf("讲个色情的", "他们做爱了", "一起上床", "生殖器官")) {
            assertTrue(!KidsContentGate.allow(hit), "应该拦：$hit")
        }
    }

    @Test
    fun `正常故事和英语问答都放行`() {
        for (ok in listOf(
            "小兔子去森林里采蘑菇",
            "从前有一座城堡，公主养了一只猫",
            "What is the weather like today?",
            "今天车况一切正常，卫星通信畅通",
        )) {
            assertTrue(KidsContentGate.allow(ok), "不该拦：$ok")
        }
    }

    @Test
    fun `替换句自己要过自己的词表 自己拦自己是事故`() {
        assertTrue(KidsContentGate.allow(KidsContentGate.REPLACEMENT), "REPLACEMENT 被自己的词表拦下：${KidsContentGate.REPLACEMENT}")
    }

    @Test
    fun `静默晚安句也要过词表`() {
        assertTrue(KidsContentGate.allow(KidsQuietHours.QUIET_REPLY), "QUIET_REPLY 被词表拦下：${KidsQuietHours.QUIET_REPLY}")
    }

    @Test
    fun `空串和纯标点放行`() {
        assertTrue(KidsContentGate.allow(""))
        assertTrue(KidsContentGate.allow("。！？"))
    }

    @Test
    fun `allow 返回布尔 不在这里做替换`() {
        // 单一职责：放不放是这里的事，换成什么是网关的事（AiGateway.guard）
        assertEquals(KidsContentGate.KIDS_BANNED.none { "这个故事有血".contains(it) }, KidsContentGate.allow("这个故事有血"))
        assertFalse(KidsContentGate.allow("血"))
        assertTrue(KidsContentGate.allow("雪"))
    }
}
