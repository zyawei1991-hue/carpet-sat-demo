package com.carpet.satdemo.core.vitals

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

/**
 * 真实协议端到端：SDK 回调(HashMap)→YuchengVitalSource→VitalBridge→持久化 Store
 * →RCS 事实表 / 卡片。把"真机到货只需换一个 Port 实现"用真实协议实现验一遍。
 */
class YuchengChainTest {

    @TempDir
    lateinit var dir: Path

    @Test
    fun `假SDK回调一路走到事实表卡片和本地盘`() {
        val path = dir.resolve("vitals.json").toString()
        val store = VitalStore(JsonFileVitalPersistence(path))
        val source = YuchengVitalSource()

        // App 层把 YCBT 回调 HashMap 转成 RawRecord enqueue 进来（type2 心率 + type4 组合）
        val now = 1_700_000_000L
        source.enqueueAll(
            listOf(
                YuchengProtocol.RawRecord(
                    YuchengProtocol.TYPE_HEART_RATE,
                    mapOf("heartRate" to 72, "startTimeStamp" to now),
                ),
                YuchengProtocol.RawRecord(
                    YuchengProtocol.TYPE_COMBINED,
                    mapOf("bloodOxygen" to 98, "temperature" to 36.6, "startTimeStamp" to now),
                ),
            ),
        )

        // 同步循环：VitalBridge 抽象没变
        assertEquals(3, VitalBridge.sync(store, source))

        // RCS 事实表：真源进正文
        val prefix = VitalContextNotation.prefix(store.trustworthy(), nowMs = now * 1000L, maxAgeMs = 30 * 60 * 1000L)
        assertEquals("([vital hr=72,spo2=98,temp=36.6])", prefix)

        // 卡片：真值无角标
        val rows = VitalCardModel.rows(store.current(), nowMs = now * 1000L, maxAgeMs = 30 * 60 * 1000L)
        assertTrue(rows.first { it.kind == VitalKind.HeartRate }.hasValue)
        assertEquals(null, rows.first { it.kind == VitalKind.HeartRate }.badge)

        // 本地盘：重启后读回
        val reopened = VitalStore(JsonFileVitalPersistence(path))
        assertEquals(72.0, reopened.byKind(VitalKind.HeartRate)?.value)
        assertEquals(98.0, reopened.byKind(VitalKind.BloodOxygen)?.value)
    }

    @Test
    fun `空回调队列返回0不当0读数`() {
        val store = VitalStore()
        val source = YuchengVitalSource()
        assertEquals(0, VitalBridge.sync(store, source))
        assertTrue(store.current().isEmpty())
    }

    @Test
    fun `切到云端只需换Store实现链路不动`() {
        // 证明"未来转云端只换 Store 实现"：同一个 source，换成内存 Store 也跑得通
        val store = VitalStore() // 换成云端实现时这里换一行
        val source = YuchengVitalSource()
        source.enqueue(
            YuchengProtocol.RawRecord(
                YuchengProtocol.TYPE_HEART_RATE,
                mapOf("heartRate" to 66, "startTimeStamp" to 1_700_000_000L),
            ),
        )
        VitalBridge.sync(store, source)
        assertEquals(
            "([vital hr=66])",
            VitalContextNotation.prefix(store.trustworthy(), nowMs = 1_700_000_000_000L, maxAgeMs = 30 * 60 * 1000L),
        )
    }
}
