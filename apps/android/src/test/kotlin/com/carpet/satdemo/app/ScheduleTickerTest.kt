package com.carpet.satdemo.app

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * 定时到点判定的单测（台账 reczz28dbAZs6PIy，owner 12-16 Q3 宽限窗 5 分钟）。
 *
 * [ScheduleTicker] 是纯函数、假钟驱动，这里把 Q2/Q3 的四条判据钉死：
 * 未到点不动 / 到点触发 / 短逾期(≤5min)照发标延迟 / 长逾期(>5min)标 Missed；
 * 以及状态已定(Fired/Missed/Cancelled)后重复 tick 一律不动——幂等。
 */
class ScheduleTickerTest {

    private val due = 1_796_550_000_000L

    @Test
    fun `未到点不触发`() {
        assertEquals(ScheduleTicker.Decision.Wait, ScheduleTicker.decide(ScheduleStatus.Pending, due, due - 1))
        assertEquals(ScheduleTicker.Decision.Wait, ScheduleTicker.decide(ScheduleStatus.Pending, due, due - 60_000))
    }

    @Test
    fun `准点触发不标延迟`() {
        val d = ScheduleTicker.decide(ScheduleStatus.Pending, due, due)
        assertTrue(d is ScheduleTicker.Decision.Fire)
        assertEquals(false, (d as ScheduleTicker.Decision.Fire).delayed)
        assertEquals(0L, d.overMs)
    }

    @Test
    fun `短逾期五分钟内照发并标延迟`() {
        val at5m = ScheduleTicker.decide(ScheduleStatus.Pending, due, due + ScheduleTicker.GRACE_MS)
        assertTrue(at5m is ScheduleTicker.Decision.Fire, "恰好 5 分钟边界应照发")
        assertEquals(true, (at5m as ScheduleTicker.Decision.Fire).delayed)

        val at1m = ScheduleTicker.decide(ScheduleStatus.Pending, due, due + 60_000)
        assertTrue(at1m is ScheduleTicker.Decision.Fire)
        assertEquals(true, (at1m as ScheduleTicker.Decision.Fire).delayed)
    }

    @Test
    fun `长逾期超过五分钟标Missed`() {
        val d = ScheduleTicker.decide(ScheduleStatus.Pending, due, due + ScheduleTicker.GRACE_MS + 1)
        assertEquals(ScheduleTicker.Decision.MarkMissed, d)
    }

    @Test
    fun `状态已定后重复tick一律不动即幂等`() {
        val now = due + 60_000
        for (status in listOf(ScheduleStatus.Fired, ScheduleStatus.Missed, ScheduleStatus.Cancelled)) {
            assertEquals(ScheduleTicker.Decision.Settled, ScheduleTicker.decide(status, due, now), "$status 不该再触发")
        }
    }
}
