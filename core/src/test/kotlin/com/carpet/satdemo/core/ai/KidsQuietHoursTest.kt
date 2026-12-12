package com.carpet.satdemo.core.ai

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * 夜间静默（家长端管控 B 项，owner 2026-12-12 拍板：默认 21:30–06:30）的行为钉子。
 * 口径钉在"今天第几分钟"一个数上：真钟、彩排假钟、单测注入全走同一个口子。
 */
class KidsQuietHoursTest {

    @Test
    fun `静默窗边界 21-29 不静默 21-30 起静默`() {
        assertTrue(!KidsQuietHours.inQuiet(21 * 60 + 29), "21:29 还不该拦")
        assertTrue(KidsQuietHours.inQuiet(KidsQuietHours.START_MIN), "21:30 整开始拦（含）")
    }

    @Test
    fun `静默窗边界 06-29 还静默 06-30 放行`() {
        assertTrue(KidsQuietHours.inQuiet(6 * 60 + 29), "06:29 还在静默里")
        assertTrue(!KidsQuietHours.inQuiet(KidsQuietHours.END_MIN), "06:30 整放行（不含）")
    }

    @Test
    fun `窗跨午夜 半夜三点在静默里 白天中午不在`() {
        assertTrue(KidsQuietHours.inQuiet(3 * 60), "03:00 在窗里（跨午夜段）")
        assertTrue(KidsQuietHours.inQuiet(23 * 60 + 59), "23:59 在窗里")
        assertTrue(!KidsQuietHours.inQuiet(12 * 60), "12:00 中午不在窗里")
        assertTrue(!KidsQuietHours.inQuiet(7 * 60), "07:00 已放行")
    }

    @Test
    fun `isQuietNow 由 nowMs 推分钟 真钟口径可注入`() {
        // 2026-12-12 是真实存在的日子；取 UTC 毫秒要小心时区 —— 这里用"某天 21:30:00.000 本地"不好造，
        // 换成直接算：先造一个确定 21:30 的毫秒不好跨时区，所以钉行为而不是钉具体时刻：
        // 对同一个毫秒，isQuietNow 与 inQuiet(分钟换算) 必须一致
        for (nowMs in listOf(
            1_765_500_000_000L,
            1_795_200_000_000L,
            System.currentTimeMillis(),
        )) {
            val t = java.time.LocalTime.of(((nowMs / 3_600_000) % 24).toInt(), ((nowMs / 60_000) % 60).toInt())
            assertEquals(
                KidsQuietHours.inQuiet(t.hour * 60 + t.minute),
                KidsQuietHours.isQuietNow(nowMs),
                "nowMs=$nowMs 两路判定不一致",
            )
        }
    }

    @Test
    fun `亲子三档都拦 Guardian 不拦`() {
        // 亲子档：陪伴/故事/英语
        for (p in listOf(Persona.Family, Persona.StoryTeller, Persona.EnglishTutor)) {
            assertEquals(KidsQuietHours.QUIET_REPLY, KidsQuietHours.replyOrNull(enabled = true, nowQuiet = true, persona = p))
        }
        // 车载守护不受拦（拍板原文：夜间无限聊是孩子的事，车主半夜查车况被顶回来是事故）
        assertNull(KidsQuietHours.replyOrNull(enabled = true, nowQuiet = true, persona = Persona.Guardian))
        assertNull(KidsQuietHours.replyOrNull(enabled = true, nowQuiet = true, persona = Persona.Assistant))
    }

    @Test
    fun `开关关了不拦 钟不在窗里不拦`() {
        assertNull(KidsQuietHours.replyOrNull(enabled = false, nowQuiet = true, persona = Persona.Family), "家长关了静默就该放行")
        assertNull(KidsQuietHours.replyOrNull(enabled = true, nowQuiet = false, persona = Persona.Family), "不在窗里就不拦")
    }

    @Test
    fun `晚安话术是人话 不是管理口径`() {
        val t = KidsQuietHours.QUIET_REPLY
        assertTrue(t.contains("睡觉时间"), "孩子听得懂的口径：$t")
        assertTrue(!t.contains("家长") && !t.contains("管控") && !t.contains("时段"), "不许露出管理术语：$t")
    }
}
