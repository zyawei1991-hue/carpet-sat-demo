package com.carpet.satdemo.core.vitals

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Phase A 补强 · 字段别名兼容全覆盖。
 *
 * 别名来源（权威，非编造）：owner 老工程
 *   - `YuchengRingPlugin.java` `appendHealthRecords` case0-4 的 getFirstNumber/getResolvedTime 别名表
 *   - `API文档-戒指.md` §3.1
 * 逐个别名单独喂进去，验证都能解析；同时锁定"已知但不纳入 7 类"的字段不误产出。
 * 真机固件若给出这里没有的新别名，实测时只补差异项，链路不动。
 */
class YuchengAliasCoverageTest {

    private val T = 1_700_000_000L // Unix 秒基准

    private fun parse(type: Int, vararg kv: Pair<String, Any?>) =
        YuchengProtocol.parse(YuchengProtocol.RawRecord(type, kv.toMap()))

    // ---------- type0 步数：值别名 3 + 时间别名 5 ----------

    @Test
    fun `type0 步数三个值别名都识别`() {
        listOf("step", "sportStep", "stepValue").forEach { key ->
            val out = parse(YuchengProtocol.TYPE_STEP, key to 321, "startTimeStamp" to T)
            assertEquals(1, out.size, "别名 $key")
            assertEquals(VitalKind.Steps, out[0].kind)
            assertEquals(321.0, out[0].value)
        }
    }

    @Test
    fun `type0 步数五个时间别名都识别含sportStartTime`() {
        listOf("startTimeStamp", "startTime", "endTimeStamp", "endTime", "sportStartTime").forEach { key ->
            val out = parse(YuchengProtocol.TYPE_STEP, "step" to 100, key to T)
            assertEquals(1, out.size, "时间别名 $key 应产出")
            assertEquals(T * 1000L, out[0].takenAtMs, "时间别名 $key")
        }
    }

    // ---------- type1 睡眠：起止别名 + 三段别名 ----------

    @Test
    fun `type1 睡眠起止时间四别名组合都能算分钟`() {
        val starts = listOf("startTimeStamp" to T, "startTime" to T)
        val ends = listOf("endTimeStamp" to T + 3600, "endTime" to T + 3600)
        starts.forEach { s ->
            ends.forEach { e ->
                val out = parse(YuchengProtocol.TYPE_SLEEP, s, e)
                assertEquals(1, out.size, "$s + $e")
                assertEquals(60.0, out[0].value, "$s + $e")
            }
        }
    }

    @Test
    fun `type1 睡眠三段别名都计入时长`() {
        // 单独给每段：deep/light/REM 各 3600/1800/600 秒 → 100 分钟
        listOf("deepSleepTotal", "lightSleepTotal", "rapidEyeMovementTotal").forEach { key ->
            val out = parse(YuchengProtocol.TYPE_SLEEP, key to 3600, "endTimeStamp" to T)
            assertEquals(1, out.size, "段别名 $key")
            assertEquals(60.0, out[0].value, "段别名 $key")
        }
        val all = parse(
            YuchengProtocol.TYPE_SLEEP,
            "deepSleepTotal" to 3600,
            "lightSleepTotal" to 1800,
            "rapidEyeMovementTotal" to 600,
            "endTimeStamp" to T,
        )
        assertEquals(100.0, all[0].value)
    }

    // ---------- type2 心率：值别名 2 + 时间别名 3（含 heartStartTime） ----------

    @Test
    fun `type2 心率两个值别名都识别`() {
        listOf("heartRate", "heartValue").forEach { key ->
            val out = parse(YuchengProtocol.TYPE_HEART_RATE, key to 88, "startTimeStamp" to T)
            assertEquals(1, out.size, "别名 $key")
            assertEquals(VitalKind.HeartRate, out[0].kind)
            assertEquals(88.0, out[0].value)
        }
    }

    @Test
    fun `type2 心率时间别名含heartStartTime`() {
        listOf("startTimeStamp", "startTime", "heartStartTime").forEach { key ->
            val out = parse(YuchengProtocol.TYPE_HEART_RATE, "heartRate" to 66, key to T)
            assertEquals(1, out.size, "时间别名 $key")
            assertEquals(T * 1000L, out[0].takenAtMs, "时间别名 $key")
        }
    }

    // ---------- type3 血压：收缩 3 + 舒张 3 + 时间 3 ----------

    @Test
    fun `type3 收缩压三个别名都识别`() {
        listOf("systolicBloodPressure", "bloodSBP", "SBPValue").forEach { key ->
            val out = parse(YuchengProtocol.TYPE_BLOOD_PRESSURE, key to 120, "startTimeStamp" to T)
            assertEquals(1, out.size, "别名 $key")
            assertEquals(VitalKind.SystolicPressure, out[0].kind)
            assertEquals(120.0, out[0].value)
        }
    }

    @Test
    fun `type3 舒张压三个别名都识别`() {
        listOf("diastolicBloodPressure", "bloodDBP", "DBPValue").forEach { key ->
            val out = parse(YuchengProtocol.TYPE_BLOOD_PRESSURE, key to 80, "startTimeStamp" to T)
            assertEquals(1, out.size, "别名 $key")
            assertEquals(VitalKind.DiastolicPressure, out[0].kind)
            assertEquals(80.0, out[0].value)
        }
    }

    @Test
    fun `type3 血压三个时间别名都识别且两压共用时刻`() {
        listOf("startTimeStamp", "startTime", "bloodStartTime").forEach { key ->
            val out = parse(
                YuchengProtocol.TYPE_BLOOD_PRESSURE,
                "systolicBloodPressure" to 120,
                "diastolicBloodPressure" to 80,
                key to T,
            )
            assertEquals(2, out.size, "时间别名 $key")
            assertEquals(T * 1000L, out[0].takenAtMs, "时间别名 $key")
            assertEquals(out[0].takenAtMs, out[1].takenAtMs)
        }
    }

    // ---------- type4 组合：血氧 2 + 皮温 2 种形态 + 时间 2 ----------

    @Test
    fun `type4 血氧两个别名都识别`() {
        listOf("bloodOxygen", "OOValue").forEach { key ->
            val out = parse(YuchengProtocol.TYPE_COMBINED, key to 99, "startTimeStamp" to T)
            assertEquals(1, out.size, "别名 $key")
            assertEquals(VitalKind.BloodOxygen, out[0].kind)
            assertEquals(99.0, out[0].value)
        }
    }

    @Test
    fun `type4 皮温两种形态都识别`() {
        val direct = parse(YuchengProtocol.TYPE_COMBINED, "temperature" to 36.7, "startTimeStamp" to T)
        assertEquals(36.7, direct[0].value)
        val split = parse(
            YuchengProtocol.TYPE_COMBINED,
            "tempIntValue" to 36,
            "tempFloatValue" to 9,
            "startTimeStamp" to T,
        )
        assertEquals(36.9, split[0].value, 1e-9)
        assertEquals(VitalKind.SkinTemperature, split[0].kind)
    }

    @Test
    fun `type4 组合时间两别名都识别`() {
        listOf("startTimeStamp", "startTime").forEach { key ->
            val out = parse(YuchengProtocol.TYPE_COMBINED, "bloodOxygen" to 98, key to T)
            assertEquals(1, out.size, "时间别名 $key")
            assertEquals(T * 1000L, out[0].takenAtMs, "时间别名 $key")
        }
    }

    // ---------- 负向：老工程有、但我们 7 类之外的字段不误产出 ----------

    @Test
    fun `已知但未纳入七类的字段不误产出读数`() {
        // 老工程 case0 出 calories、case4 出 hrv/respirationRate/bloodGlucose/step/heartRate/血压
        // 我们的契约只收 7 类（§2.1）：卡路里/HRV/呼吸率/血糖不在其中，不得冒出来。
        val step = parse(
            YuchengProtocol.TYPE_STEP,
            "step" to 100,
            "calories" to 42,
            "sportCalorie" to 43,
            "startTimeStamp" to T,
        )
        assertEquals(1, step.size)
        assertEquals(VitalKind.Steps, step[0].kind)

        val combined = parse(
            YuchengProtocol.TYPE_COMBINED,
            "bloodOxygen" to 98,
            "hrv" to 60,
            "hrvValue" to 61,
            "respirationRate" to 16,
            "respiratoryRateValue" to 17,
            "bloodGlucose" to 5.6,
            "step" to 500,
            "heartRate" to 70,
            "startTimeStamp" to T,
        )
        // type4 只产出血氧(+皮温未给)，其余一律不进
        assertEquals(1, combined.size)
        assertEquals(VitalKind.BloodOxygen, combined[0].kind)

        // 未收类型 5/6/7 不产出
        assertTrue(parse(5, "heartRate" to 70, "startTimeStamp" to T).isEmpty())
        assertTrue(parse(6, "step" to 100, "startTimeStamp" to T).isEmpty())
        assertTrue(parse(7, "hrv" to 60, "startTimeStamp" to T).isEmpty())
    }
}
