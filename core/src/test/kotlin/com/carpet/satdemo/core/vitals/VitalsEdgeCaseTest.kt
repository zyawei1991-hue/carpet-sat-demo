package com.carpet.satdemo.core.vitals

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Phase A 补强 · 异常/边界夹具。
 *
 * 把"真机来之前代码侧该稳的边"测死：乱序/重复、跨天时间戳、超大类值、NaN/Infinity、
 * 并发读写的整份快照原子性、坏文件不崩。全部纯 JVM，不依赖硬件、不碰 B/C。
 */
class VitalsEdgeCaseTest {

    @TempDir
    lateinit var dir: Path

    private fun hr(value: Number, at: Long) =
        YuchengProtocol.RawRecord(
            YuchengProtocol.TYPE_HEART_RATE,
            mapOf("heartRate" to value, "startTimeStamp" to at),
        )

    // ---------- 乱序 / 重复 ----------

    @Test
    fun `乱序回调后到覆盖先到且测量时刻随读数走不现场补now`() {
        // 台账语义 = 最后到达覆盖（不是按 takenAtMs 取最大）。先到的是"较新时刻"，后到的是"较早时刻"，
        // 后到仍覆盖；takenAtMs 跟着那条读数走，绝不拿 currentTimeMillis 冒充。
        val store = VitalStore()
        store.upsertAll(YuchengProtocol.parse(hr(80, 1_700_000_600L)))
        store.upsertAll(YuchengProtocol.parse(hr(66, 1_700_000_000L)))
        val got = store.byKind(VitalKind.HeartRate)!!
        assertEquals(66.0, got.value)
        assertEquals(1_700_000_000_000L, got.takenAtMs)
    }

    @Test
    fun `重复测量同kind整条覆盖不做字段拼合`() {
        val store = VitalStore()
        store.upsertAll(YuchengProtocol.parse(hr(72, 1_700_000_000L)))
        store.upsertAll(YuchengProtocol.parse(hr(75, 1_700_000_100L)))
        assertEquals(1, store.current().size)
        val got = store.byKind(VitalKind.HeartRate)!!
        assertEquals(75.0, got.value)
        assertEquals(1_700_000_100_000L, got.takenAtMs)
    }

    // ---------- 时间戳跨界 ----------

    @Test
    fun `毫秒秒相对秒三种时间戳边界归一`() {
        // 毫秒 (>1e11) 除 1000；Unix 秒原样；相对秒 (<946684800) 补 2000-01-01 基准
        val ms = YuchengProtocol.parse(hr(70, 1_700_000_000_000L))[0]
        assertEquals(1_700_000_000_000L, ms.takenAtMs)

        val sec = YuchengProtocol.parse(hr(71, 1_700_000_000L))[0]
        assertEquals(1_700_000_000_000L, sec.takenAtMs)

        val relative = YuchengProtocol.parse(hr(72, 1000L))[0]
        assertEquals((946_684_800L + 1000L) * 1000L, relative.takenAtMs)

        // 基准分界值本身按"已是 Unix 秒"处理，不重复补基准
        val boundary = YuchengProtocol.parse(hr(73, 946_684_800L))[0]
        assertEquals(946_684_800L * 1000L, boundary.takenAtMs)
    }

    // ---------- 超大类值 / 非数 ----------

    @Test
    fun `超大类值保留但NaN和Infinity两种形态都挡掉`() {
        // 超大正常值（如计步 21 亿）照收
        val big = YuchengProtocol.parse(
            YuchengProtocol.RawRecord(
                YuchengProtocol.TYPE_STEP,
                mapOf("step" to Int.MAX_VALUE, "startTimeStamp" to 1_700_000_000L),
            ),
        )
        assertEquals(Int.MAX_VALUE.toDouble(), big[0].value)

        // Number 形态 NaN/Infinity
        assertTrue(YuchengProtocol.parse(hr(Double.NaN, 1_700_000_000L)).isEmpty())
        assertTrue(YuchengProtocol.parse(hr(Double.POSITIVE_INFINITY, 1_700_000_000L)).isEmpty())
        // String 形态 —— toDoubleOrNull 会把 "NaN"/"Infinity" 解析成非数，必须同样挡住
        assertTrue(
            YuchengProtocol.parse(
                YuchengProtocol.RawRecord(
                    YuchengProtocol.TYPE_HEART_RATE,
                    mapOf("heartRate" to "NaN", "startTimeStamp" to 1_700_000_000L),
                ),
            ).isEmpty(),
        )
        assertTrue(
            YuchengProtocol.parse(
                YuchengProtocol.RawRecord(
                    YuchengProtocol.TYPE_HEART_RATE,
                    mapOf("heartRate" to "Infinity", "startTimeStamp" to 1_700_000_000L),
                ),
            ).isEmpty(),
        )
    }

    // ---------- 并发读写 ----------

    @Test
    fun `并发读写快照永远整份替换不出现半新半旧的错位`() {
        // 每批同时落心率+血氧且值相等（同代标记）。若 upsertAll 不是整份原子替换，
        // 读线程就会撞见"心率是新一代、血氧是上一代"的错位。
        val store = VitalStore()
        val mismatches = Collections.synchronizedList(mutableListOf<String>())
        val start = CountDownLatch(1)
        val writerDone = AtomicBoolean(false)
        val rounds = 800

        val writer = Thread {
            start.await()
            for (n in 1..rounds) {
                store.upsertAll(
                    listOf(
                        VitalReading(VitalKind.HeartRate, n.toDouble(), VitalSource.Device, n.toLong()),
                        VitalReading(VitalKind.BloodOxygen, n.toDouble(), VitalSource.Device, n.toLong()),
                    ),
                )
            }
            writerDone.set(true)
        }
        val readers = (1..4).map {
            Thread {
                start.await()
                while (!writerDone.get() || store.current().size < 2) {
                    val snap = store.current()
                    val h = snap.firstOrNull { it.kind == VitalKind.HeartRate }
                    val o = snap.firstOrNull { it.kind == VitalKind.BloodOxygen }
                    if (h != null && o != null && h.value != o.value) {
                        mismatches += "hr=${h.value.toLong()},spo2=${o.value.toLong()}"
                    }
                    if (writerDone.get() && h?.value == rounds.toDouble()) break
                }
            }
        }

        (listOf(writer) + readers).forEach { it.start() }
        start.countDown()
        (listOf(writer) + readers).forEach { it.join(10_000) }

        assertTrue(mismatches.isEmpty(), "出现半新半旧快照: ${mismatches.take(5)}")
        assertEquals(rounds.toDouble(), store.byKind(VitalKind.HeartRate)?.value)
    }

    @Test
    fun `空批次不发布不推送不落盘`() {
        val path = dir.resolve("empty.json")
        val store = VitalStore(JsonFileVitalPersistence(path.toString()))
        var pushes = 0
        store.subscribe { pushes++ } // 注册即推一次
        assertEquals(1, pushes)

        store.upsertAll(emptyList())
        assertEquals(1, pushes) // 空批次不推
        assertFalse(Files.exists(path)) // 也没落盘
    }

    // ---------- 坏文件 ----------

    @Test
    fun `半截JSON坏文件当空不崩且下次正常落盘覆盖`() {
        val path = dir.resolve("broken.json")
        Files.writeString(path, "[{\"kind\":\"HeartRate\",") // 半截
        val store = VitalStore(JsonFileVitalPersistence(path.toString()))
        assertTrue(store.current().isEmpty())
        // 一次正常写入后，坏文件被整份覆盖
        store.upsertAll(YuchengProtocol.parse(hr(70, 1_700_000_000L)))
        val reopened = VitalStore(JsonFileVitalPersistence(path.toString()))
        assertEquals(70.0, reopened.byKind(VitalKind.HeartRate)?.value)
    }
}
