package com.carpet.satdemo.core.vitals

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * 真实协议解析的看护。字段名/时间戳样本取自 API文档-戒指.md §3.1 与 YuchengRingPlugin.java，
 * 不是编造的格式 —— 保证 App 层接真 SDK 回调时口径一致。
 */
class YuchengProtocolTest {

    private fun rec(type: Int, vararg kv: Pair<String, Any?>) =
        YuchengProtocol.RawRecord(type, kv.toMap())

    @Test
    fun `type2 心率用真实字段别名解析且打真源`() {
        // startTimeStamp 是 Unix 秒；heartRate 主字段缺省时退 heartValue
        val out = YuchengProtocol.parse(
            rec(YuchengProtocol.TYPE_HEART_RATE, "heartValue" to 72, "startTimeStamp" to 1_700_000_000L),
        )
        assertEquals(1, out.size)
        assertEquals(VitalKind.HeartRate, out[0].kind)
        assertEquals(72.0, out[0].value)
        assertEquals(VitalSource.Device, out[0].source)
        assertEquals(1_700_000_000_000L, out[0].takenAtMs)
    }

    @Test
    fun `type0 步数取endTime且排除非正数`() {
        val ok = YuchengProtocol.parse(
            rec(YuchengProtocol.TYPE_STEP, "step" to 4120, "endTimeStamp" to 1_700_000_600L),
        )
        assertEquals(1, ok.size)
        assertEquals(VitalKind.Steps, ok[0].kind)
        assertEquals(4120.0, ok[0].value)

        // 步数 0 是无效读数，不产出（不把 0 当"读到 0 步"）
        val zero = YuchengProtocol.parse(
            rec(YuchengProtocol.TYPE_STEP, "step" to 0, "endTimeStamp" to 1_700_000_600L),
        )
        assertTrue(zero.isEmpty())
    }

    @Test
    fun `毫秒时间戳归一到秒再转毫秒`() {
        // SDK 有的固件给毫秒（>1e11），照 YuchengRingPlugin 除以 1000
        val out = YuchengProtocol.parse(
            rec(YuchengProtocol.TYPE_HEART_RATE, "heartRate" to 80, "startTimeStamp" to 1_700_000_000_000L),
        )
        assertEquals(1_700_000_000_000L, out[0].takenAtMs)
    }

    @Test
    fun `相对时间戳补2000年基准`() {
        // 小于 946684800 的是"从 2000-01-01 起的秒"，照插件加基准
        val out = YuchengProtocol.parse(
            rec(YuchengProtocol.TYPE_HEART_RATE, "heartRate" to 66, "startTimeStamp" to 1000L),
        )
        assertEquals((946_684_800L + 1000L) * 1000L, out[0].takenAtMs)
    }

    @Test
    fun `type1 睡眠按end减start算分钟`() {
        val out = YuchengProtocol.parse(
            rec(
                YuchengProtocol.TYPE_SLEEP,
                "startTimeStamp" to 1_700_000_000L,
                "endTimeStamp" to 1_700_000_000L + 7 * 3600L, // 7 小时
            ),
        )
        assertEquals(1, out.size)
        assertEquals(VitalKind.SleepMinutes, out[0].kind)
        assertEquals(420.0, out[0].value)
        assertEquals((1_700_000_000L + 7 * 3600L) * 1000L, out[0].takenAtMs)
    }

    @Test
    fun `type1 睡眠退化到三段之和`() {
        val out = YuchengProtocol.parse(
            rec(
                YuchengProtocol.TYPE_SLEEP,
                "endTimeStamp" to 1_700_000_000L,
                "deepSleepTotal" to 3600,   // 1h
                "lightSleepTotal" to 7200,  // 2h
                "rapidEyeMovementTotal" to 1800, // 0.5h
            ),
        )
        assertEquals(1, out.size)
        assertEquals(210.0, out[0].value) // 3.5h = 210min
    }

    @Test
    fun `type4 组合数据一次给血氧和皮温`() {
        val out = YuchengProtocol.parse(
            rec(
                YuchengProtocol.TYPE_COMBINED,
                "bloodOxygen" to 98,
                "temperature" to 36.5,
                "startTimeStamp" to 1_700_000_000L,
            ),
        )
        assertEquals(2, out.size)
        assertEquals(VitalKind.BloodOxygen, out[0].kind)
        assertEquals(98.0, out[0].value)
        assertEquals(VitalKind.SkinTemperature, out[1].kind)
        assertEquals(36.5, out[1].value)
    }

    @Test
    fun `type4 皮温兼容整数加小数两字段`() {
        val out = YuchengProtocol.parse(
            rec(
                YuchengProtocol.TYPE_COMBINED,
                "tempIntValue" to 36,
                "tempFloatValue" to 8, // 36.8
                "startTimeStamp" to 1_700_000_000L,
            ),
        )
        assertEquals(1, out.size)
        assertEquals(36.8, out[0].value, 1e-9)
    }

    @Test
    fun `type3 血压拆收缩舒张两条且共用同一测量时刻`() {
        // 12-10 拍板：拆两个单值 Kind，一条记录出两条读数、takenAtMs 相等
        val out = YuchengProtocol.parse(
            rec(
                YuchengProtocol.TYPE_BLOOD_PRESSURE,
                "systolicBloodPressure" to 120,
                "diastolicBloodPressure" to 80,
                "startTimeStamp" to 1_700_000_000L,
            ),
        )
        assertEquals(2, out.size)
        assertEquals(VitalKind.SystolicPressure, out[0].kind)
        assertEquals(120.0, out[0].value)
        assertEquals("mmHg", out[0].kind.unit) // unit 挂在 Kind 上，不跟读数走
        assertEquals(VitalKind.DiastolicPressure, out[1].kind)
        assertEquals(80.0, out[1].value)
        assertTrue(out.all { it.source == VitalSource.Device })
        assertEquals(out[0].takenAtMs, out[1].takenAtMs) // 共用同一时刻
        assertEquals(1_700_000_000_000L, out[0].takenAtMs)
    }

    @Test
    fun `type3 血压兼容别名回退与缺一压`() {
        // 别名回退：SBPValue/DBPValue + bloodStartTime
        val viaAlias = YuchengProtocol.parse(
            rec(
                YuchengProtocol.TYPE_BLOOD_PRESSURE,
                "SBPValue" to 118,
                "DBPValue" to 76,
                "bloodStartTime" to 1_700_000_100L,
            ),
        )
        assertEquals(2, viaAlias.size)
        assertEquals(118.0, viaAlias[0].value)
        assertEquals(76.0, viaAlias[1].value)

        // 只给一压：只出一条，不臆造另一条
        val onlySys = YuchengProtocol.parse(
            rec(YuchengProtocol.TYPE_BLOOD_PRESSURE, "systolicBloodPressure" to 130, "startTimeStamp" to 1_700_000_200L),
        )
        assertEquals(1, onlySys.size)
        assertEquals(VitalKind.SystolicPressure, onlySys[0].kind)
    }

    @Test
    fun `type3 血压无可靠时刻整条丢弃不补now`() {
        val out = YuchengProtocol.parse(
            rec(YuchengProtocol.TYPE_BLOOD_PRESSURE, "systolicBloodPressure" to 120, "diastolicBloodPressure" to 80),
        )
        assertTrue(out.isEmpty())
    }

    @Test
    fun `没有可靠时间戳的读数丢弃不现场补now`() {
        val out = YuchengProtocol.parse(
            rec(YuchengProtocol.TYPE_HEART_RATE, "heartRate" to 72), // 无时间戳
        )
        assertTrue(out.isEmpty())
    }

    @Test
    fun `字符串数字也收`() {
        val out = YuchengProtocol.parse(
            rec(YuchengProtocol.TYPE_HEART_RATE, "heartRate" to "75", "startTimeStamp" to 1_700_000_000L),
        )
        assertEquals(75.0, out[0].value)
    }
}
