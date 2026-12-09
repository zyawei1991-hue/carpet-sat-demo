package com.carpet.satdemo.core.vitals

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** RCS 记法的看护：假源不许进正文、字段顺序稳定、新鲜度闸生效。 */
class VitalContextNotationTest {

    private fun r(kind: VitalKind, v: Double, src: VitalSource = VitalSource.Device, at: Long = 1_000L) =
        VitalReading(kind, v, src, at)

    @Test
    fun `真源拼成 RCS 前缀 整数量不带小数点`() {
        val text = VitalContextNotation.prefix(
            listOf(r(VitalKind.HeartRate, 72.0), r(VitalKind.BloodOxygen, 98.0)),
        )
        assertEquals("([vital hr=72,spo2=98])", text)
    }

    @Test
    fun `字段顺序按枚举固定 和传入顺序无关`() {
        val a = VitalContextNotation.prefix(
            listOf(r(VitalKind.SleepMinutes, 420.0), r(VitalKind.HeartRate, 72.0)),
        )
        val b = VitalContextNotation.prefix(
            listOf(r(VitalKind.HeartRate, 72.0), r(VitalKind.SleepMinutes, 420.0)),
        )
        assertEquals("([vital hr=72,sleep=420])", a)
        assertEquals(a, b)
    }

    @Test
    fun `示意数字全被闸掉 一条都不进`() {
        val text = VitalContextNotation.prefix(
            listOf(r(VitalKind.HeartRate, 72.0, VitalSource.Stub), r(VitalKind.BloodOxygen, 99.0, VitalSource.Stub)),
        )
        assertEquals("", text, "示意数字就算传进来也不许发给模型")
    }

    @Test
    fun `真假混排只留真源`() {
        val text = VitalContextNotation.prefix(
            listOf(
                r(VitalKind.HeartRate, 72.0, VitalSource.Stub),
                r(VitalKind.BloodOxygen, 98.0, VitalSource.Device),
            ),
        )
        assertEquals("([vital spo2=98])", text)
    }

    @Test
    fun `用户填的可进 记录里仍留来源`() {
        val text = VitalContextNotation.prefix(listOf(r(VitalKind.HeartRate, 76.0, VitalSource.User)))
        assertEquals("([vital hr=76])", text)
    }

    @Test
    fun `过期的读数不进正文`() {
        val now = 10_000L
        val fresh = VitalContextNotation.prefix(
            listOf(r(VitalKind.HeartRate, 72.0, VitalSource.Device, at = 9_000)),
            nowMs = now, maxAgeMs = 2_000,
        )
        val stale = VitalContextNotation.prefix(
            listOf(r(VitalKind.HeartRate, 55.0, VitalSource.Device, at = 1_000)),
            nowMs = now, maxAgeMs = 2_000,
        )
        assertEquals("([vital hr=72])", fresh)
        assertEquals("", stale, "拿昨晚的静息心率说'现在偏低'是误导")
    }

    @Test
    fun `同一字段去重 只留一条`() {
        val text = VitalContextNotation.prefix(
            listOf(r(VitalKind.HeartRate, 72.0, at = 1_000), r(VitalKind.HeartRate, 80.0, at = 2_000)),
        )
        assertTrue(text.contains("hr=72"), "同一字段只留第一条；store 已保证唯一，这里防手拼 list")
        assertTrue(!text.contains("hr=80"))
    }

    @Test
    fun `prepend 没真源时原样返回问句`() {
        assertEquals("我心率多少", VitalContextNotation.prepend("我心率多少", emptyList()))
        assertEquals(
            "([vital hr=72]) 我心率多少",
            VitalContextNotation.prepend("我心率多少", listOf(r(VitalKind.HeartRate, 72.0))),
        )
    }

    @Test
    fun `小数保留一位`() {
        val text = VitalContextNotation.prefix(listOf(r(VitalKind.SkinTemperature, 36.55)))
        assertEquals("([vital temp=36.6])", text)
    }
}
