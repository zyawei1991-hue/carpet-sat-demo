package com.carpet.satdemo.app.ui

import com.carpet.satdemo.core.link.SosCopy
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * 会话式·定时命令解析单测（台账 reczz28dbAZs6PIy，owner 12-16 Q1-Q4）。
 *
 * 钉三件事：
 * ① "明天9点发：报平安"认出时刻+正文，普通句子/空正文不误判——不把第一批那颗
 *    「发条报平安」Chip 吞成定时；
 * ② [ChatScheduleRouter.dueAtMs] 用注入 nowMs 换算，"今天9点"过了就顺延明天；
 * ③ 定时文案（已定时/延迟补发/错过/未发）全过 §6.1 红线，绝不替平台认领送达。
 */
class ChatScheduleRouterTest {

    @Test
    fun `带时刻的发送命令解析成定时草稿`() {
        val a = ChatScheduleRouter.parse("明天9点发：报平安")!!
        assertEquals(9, a.hour)
        assertEquals(0, a.minute)
        assertEquals(ScheduleDay.Tomorrow, a.day)
        assertEquals("报平安", a.text)

        val b = ChatScheduleRouter.parse("今晚20点30分发：到家的路上")!!
        assertEquals(20, b.hour)
        assertEquals(30, b.minute)
        assertEquals(ScheduleDay.Today, b.day)
        assertEquals("到家的路上", b.text)

        val c = ChatScheduleRouter.parse("21:05发一路顺利")!!
        assertEquals(21, c.hour)
        assertEquals(5, c.minute)
        assertEquals("一路顺利", c.text)
    }

    @Test
    fun `没有时刻或没有正文的不是定时命令`() {
        // 第一批的普通发送消息不能被吞成定时
        listOf(
            "给它发条消息：报平安",
            "发消息一路顺利",
            "明天见",             // 有时间词但无钟点
            "明天9点发",          // 有时刻无正文
            "明天9点发：",        // 正文是空
            "我9点吃的饭",        // 有时刻无发送动作
            "25点发：报平安",     // 非法时刻
            "9点88分发：报平安",  // 非法分钟
        ).forEach { input ->
            assertNull(ChatScheduleRouter.parse(input), "「$input」不应识别为定时命令")
        }
    }

    @Test
    fun `dueAtMs 今天过了顺延明天明天就是明天`() {
        // 固定一个 UTC 基准：2026-12-16 10:00:00Z，避免本机时区影响相对断言
        val now = 1_796_550_000_000L
        val todayPast = ChatScheduleRouter.parse("今天9点发：报平安")!!
        val dueToday = ChatScheduleRouter.dueAtMs(todayPast, now)
        assertTrue(dueToday > now, "今天9点已过，应顺延到明天9点")

        // 此刻已过今天9点：顺延后的"今天9点"与"明天9点"都落在明天9点，相等即正确
        val tomorrow = ChatScheduleRouter.parse("明天9点发：报平安")!!
        val dueTomorrow = ChatScheduleRouter.dueAtMs(tomorrow, now)
        assertEquals(dueToday, dueTomorrow, "今天9点已过时，顺延后与明天9点应同点")
    }

    @Test
    fun `定时全链路文案不许越红线`() {
        val at = 1_796_550_000_000L
        val lines = listOf(
            ChatScheduleRouter.scheduledLine("报平安", at),
            ChatScheduleRouter.lateNote(at),
            ChatScheduleRouter.missedLine(at),
            ChatScheduleRouter.missedActions.first,
            ChatScheduleRouter.missedActions.second,
            ChatScheduleRouter.productNote,
        )
        val taskBanned = listOf("对方收到", "已送达", "已读")
        for (line in lines) {
            assertTrue(taskBanned.none { line.contains(it) }, "越线文案: $line")
            assertTrue(SosCopy.BANNED.none { line.contains(it) }, "撞 §6.1 红线: $line")
        }
        // Q2 产品口径那句必须如实说"不承诺系统级闹钟"
        assertTrue(ChatScheduleRouter.productNote.contains("不承诺系统级闹钟"))
        assertTrue(ChatScheduleRouter.scheduledLine("报平安", at).contains("已定时"))
        assertTrue(ChatScheduleRouter.missedLine(at).contains("未发"))
    }
}
