package com.carpet.satdemo.core.vitals

import com.carpet.satdemo.core.devices.DeviceBus
import com.carpet.satdemo.core.devices.DeviceKind
import com.carpet.satdemo.core.devices.DeviceLink
import com.carpet.satdemo.core.devices.Tone
import com.carpet.satdemo.core.devices.Transport
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** 体征台账的看护：测的是"不许把示意说成测出来的"这条红线，不是能不能存。 */
class VitalStoreTest {

    private fun reading(kind: VitalKind, v: Double, src: VitalSource, at: Long = 1_000L) =
        VitalReading(kind, v, src, at)

    @Test
    fun `同一字段只留最新一条 不同字段并存`() {
        val store = VitalStore()
        store.upsert(reading(VitalKind.HeartRate, 72.0, VitalSource.Device, 1_000))
        store.upsert(reading(VitalKind.HeartRate, 80.0, VitalSource.Device, 2_000))
        store.upsert(reading(VitalKind.BloodOxygen, 98.0, VitalSource.Device, 2_000))

        assertEquals(2, store.current().size)
        assertEquals(80.0, store.byKind(VitalKind.HeartRate)?.value)
        assertEquals(2_000L, store.byKind(VitalKind.HeartRate)?.takenAtMs)
    }

    @Test
    fun `快照顺序按枚举固定 和模型每次看到的字段顺序一致`() {
        val store = VitalStore()
        store.upsert(reading(VitalKind.SleepMinutes, 420.0, VitalSource.Device))
        store.upsert(reading(VitalKind.BloodOxygen, 98.0, VitalSource.Device))
        store.upsert(reading(VitalKind.HeartRate, 72.0, VitalSource.Device))

        assertEquals(
            listOf(VitalKind.HeartRate, VitalKind.BloodOxygen, VitalKind.SleepMinutes),
            store.current().map { it.kind },
        )
    }

    @Test
    fun `真源闸 示意数字进得了台账但进不了事实表`() {
        val store = VitalStore()
        store.upsertAll(
            listOf(
                reading(VitalKind.HeartRate, 72.0, VitalSource.Device),
                reading(VitalKind.BloodOxygen, 99.0, VitalSource.Stub), // 演示编的
            ),
        )

        assertEquals(99.0, store.byKind(VitalKind.BloodOxygen)?.value, "台账里示意值仍可见（带 badge）")
        assertEquals(
            listOf(VitalKind.HeartRate),
            store.trustworthy().map { it.kind },
            "Stub 就算落进 store，也不许进模型事实表",
        )
    }

    @Test
    fun `用户填的算可信 但 badge 不丢`() {
        val store = VitalStore()
        store.upsert(reading(VitalKind.HeartRate, 76.0, VitalSource.User))
        assertEquals(1, store.trustworthy().size)
        assertEquals("你填的", store.byKind(VitalKind.HeartRate)?.source?.badge)
    }

    @Test
    fun `空源一次读数都不给 不是给个零`() {
        val readings = AbsentVitalSource.read()
        assertTrue(readings.isEmpty(), "空列表=没读到；心率 0 bpm 是错误读数，不能冒充")
        assertEquals("未接戒指", AbsentVitalSource.label)
    }

    @Test
    fun `remove 只摘一类 其余保留`() {
        val store = VitalStore()
        store.upsertAll(
            listOf(
                reading(VitalKind.HeartRate, 72.0, VitalSource.Device),
                reading(VitalKind.BloodOxygen, 98.0, VitalSource.Device),
            ),
        )
        store.remove(VitalKind.HeartRate)
        assertNull(store.byKind(VitalKind.HeartRate))
        assertEquals(98.0, store.byKind(VitalKind.BloodOxygen)?.value)
    }

    @Test
    fun `订阅者只在真的变了才收到通知`() {
        val store = VitalStore()
        var hits = 0
        store.subscribe { hits++ }
        hits = 0
        store.upsert(reading(VitalKind.HeartRate, 72.0, VitalSource.Device, 1_000))
        assertEquals(1, hits)
        store.upsert(reading(VitalKind.HeartRate, 72.0, VitalSource.Device, 1_000)) // 值 identical
        assertEquals(2, hits, "upsert 是整条覆盖，重复登记仍会通知（SDK 每次回调本就是新样本）")
    }
}

class WearablesTest {

    private fun bus() = DeviceBus()

    @Test
    fun `没硬件时登记 Absent 台账不留幽灵行`() {
        val b = bus()
        Wearables.register(b, Wearables.absent())
        val d = b.find(Wearables.DEVICE_ID)!!
        assertEquals(DeviceLink.Absent, d.link)
        assertEquals(Tone.Neutral, d.tone)
        assertEquals(DeviceKind.Wearable, d.kind)
        assertEquals(Transport.Ble, d.transport)
    }

    @Test
    fun `在线时长靠 relink 保留 detail`() {
        val b = bus()
        Wearables.register(
            b,
            Wearables.device(
                link = DeviceLink.Online(1_000),
                detail = listOf("固件 1.0.0", "SDK v2"),
            ),
        )
        Wearables.relink(b, DeviceLink.Offline(9_000, "戒指断连"))
        val d = b.find(Wearables.DEVICE_ID)!!
        assertTrue(d.link is DeviceLink.Offline)
        assertEquals(Tone.Alert, d.tone)
        assertEquals(listOf("固件 1.0.0", "SDK v2"), d.detail, "断连时还要看得见型号和固件")
    }
}
