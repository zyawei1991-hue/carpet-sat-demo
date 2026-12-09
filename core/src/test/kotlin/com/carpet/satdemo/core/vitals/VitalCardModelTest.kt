package com.carpet.satdemo.core.vitals

import com.carpet.satdemo.core.devices.DeviceLink
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * 体征卡数据契约的看护：测的是"卡片不许编数字、不许把示意说成测出来的"。
 */
class VitalCardModelTest {

    private fun r(kind: VitalKind, v: Double, src: VitalSource, at: Long = 1_000L) =
        VitalReading(kind, v, src, at)

    @Test
    fun `没读到时每格都是破折号没有值`() {
        val rows = VitalCardModel.rows(emptyList())

        assertEquals(VitalKind.entries.size, rows.size)
        assertTrue(rows.all { !it.hasValue })
        assertTrue(rows.all { it.value == VitalCardModel.NO_VALUE })
        assertTrue(rows.all { it.badge == null })
    }

    @Test
    fun `真源显示真值且无角标`() {
        val rows = VitalCardModel.rows(
            listOf(r(VitalKind.HeartRate, 72.0, VitalSource.Device), r(VitalKind.Steps, 412.0, VitalSource.Device)),
        )
        val hr = rows.first { it.kind == VitalKind.HeartRate }
        val steps = rows.first { it.kind == VitalKind.Steps }

        assertTrue(hr.hasValue)
        assertEquals("72 bpm", hr.value)
        assertNull(hr.badge)
        assertEquals("412 步", steps.value) // 整数量不带 .0
    }

    @Test
    fun `Stub显示值但带示意角标`() {
        val rows = VitalCardModel.rows(listOf(r(VitalKind.HeartRate, 88.0, VitalSource.Stub)))
        val hr = rows.first { it.kind == VitalKind.HeartRate }

        assertEquals("88 bpm", hr.value)
        assertEquals(VitalSource.Stub.badge, hr.badge)
        assertTrue(hr.badge!!.contains("示意"))
    }

    @Test
    fun `过期读数当没读到不拿昨晚心率说现在`() {
        val rows = VitalCardModel.rows(
            listOf(r(VitalKind.HeartRate, 72.0, VitalSource.Device, at = 1_000L)),
            nowMs = 1_000L + 60 * 60 * 1000L, // 一小时后
            maxAgeMs = 30 * 60 * 1000L,       // 新鲜度上限 30 分钟
        )
        val hr = rows.first { it.kind == VitalKind.HeartRate }

        assertFalse(hr.hasValue)
        assertEquals(VitalCardModel.NO_VALUE, hr.value)
    }

    @Test
    fun `状态文案沿用设备四态`() {
        val now = 1_000L
        assertEquals("戒指已连接", VitalCardModel.statusText(DeviceLink.Online(now)))
        assertEquals("正在连接戒指", VitalCardModel.statusText(DeviceLink.Connecting(now)))
        assertEquals("戒指连接异常", VitalCardModel.statusText(DeviceLink.Degraded(now, "契约不匹配")))
        assertEquals("戒指已断开", VitalCardModel.statusText(DeviceLink.Offline(now, "掉了")))
        assertEquals("未接戒指", VitalCardModel.statusText(DeviceLink.Absent))
    }

    @Test
    fun `一行只取一条读数同字段多条也不叠加`() {
        val rows = VitalCardModel.rows(
            listOf(
                r(VitalKind.HeartRate, 70.0, VitalSource.Device, 1_000),
                r(VitalKind.HeartRate, 80.0, VitalSource.Device, 2_000),
            ),
        )
        val hrs = rows.filter { it.kind == VitalKind.HeartRate }

        assertEquals(1, hrs.size)
    }
}
