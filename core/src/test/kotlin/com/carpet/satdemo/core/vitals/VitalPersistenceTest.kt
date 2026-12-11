package com.carpet.satdemo.core.vitals

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

/**
 * 本地持久化落点的看护：本阶段体征落 APP 本地（PM 12-10 拍板），不依赖网络。
 * 验证"落盘→重启读回→坏文件不崩"三件事，且 Port→Store 抽象不变。
 */
class VitalPersistenceTest {

    @TempDir
    lateinit var dir: Path

    private fun file() = dir.resolve("vitals.json").toString()

    private fun store(path: String) = VitalStore(JsonFileVitalPersistence(path))

    @Test
    fun `落盘后新Store读回同一份快照`() {
        val path = file()
        val s1 = store(path)
        s1.upsertAll(
            listOf(
                VitalReading(VitalKind.HeartRate, 72.0, VitalSource.Device, 1_700_000_000_000L),
                VitalReading(VitalKind.BloodOxygen, 98.0, VitalSource.Device, 1_700_000_000_000L),
            ),
        )

        // 模拟 App 重启：全新 Store 指同一个文件
        val s2 = store(path)
        assertEquals(72.0, s2.byKind(VitalKind.HeartRate)?.value)
        assertEquals(98.0, s2.byKind(VitalKind.BloodOxygen)?.value)
        assertEquals(VitalSource.Device, s2.byKind(VitalKind.HeartRate)?.source)
        assertEquals(1_700_000_000_000L, s2.byKind(VitalKind.HeartRate)?.takenAtMs)
    }

    @Test
    fun `每类只留最新一条也体现在落盘上`() {
        val path = file()
        val s1 = store(path)
        s1.upsert(VitalReading(VitalKind.HeartRate, 70.0, VitalSource.Device, 1_000L))
        s1.upsert(VitalReading(VitalKind.HeartRate, 80.0, VitalSource.Device, 2_000L))

        val s2 = store(path)
        assertEquals(80.0, s2.byKind(VitalKind.HeartRate)?.value)
        assertEquals(1, s2.current().size)
    }

    @Test
    fun `坏文件当作没有不崩App`() {
        val path = file()
        Files.writeString(dir.resolve("vitals.json"), "{ this is not json")

        val s = store(path)
        assertTrue(s.current().isEmpty())
    }

    @Test
    fun `没文件时正常启动`() {
        val s = store(file())
        assertTrue(s.current().isEmpty())
    }

    @Test
    fun `默认Store仍只在内存不落盘`() {
        // 老调用点 VitalStore() 行为不变
        val s = VitalStore()
        s.upsert(VitalReading(VitalKind.HeartRate, 72.0, VitalSource.Device, 1_000L))
        assertEquals(1, s.current().size)
    }
}
