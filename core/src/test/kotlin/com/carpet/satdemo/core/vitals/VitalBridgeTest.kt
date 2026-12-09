package com.carpet.satdemo.core.vitals

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Port 适配层的看护：验证"空列表=没读到、不当 0、不清台账"这条契约。
 * 用假源（接口 mock）驱动，不碰任何 BLE/SDK 协议细节。
 */
class VitalBridgeTest {

    /** 接口 mock：按给定批次依次吐读数，吐完就空。没有任何 UUID/帧格式 */
    private class ScriptedSource(
        private vararg val batches: List<VitalReading>,
        override val label: String = "mock-ble",
    ) : VitalSourcePort {
        private var cursor = 0
        override fun read(): List<VitalReading> =
            if (cursor < batches.size) batches[cursor++] else emptyList()
    }

    private fun r(kind: VitalKind, v: Double, src: VitalSource, at: Long = 1_000L) =
        VitalReading(kind, v, src, at)

    @Test
    fun `空读数返回0且不清空已有台账`() {
        val store = VitalStore()
        store.upsert(r(VitalKind.HeartRate, 72.0, VitalSource.Device))
        val src = ScriptedSource(emptyList(), emptyList(), label = "mock-ble")

        assertEquals(0, VitalBridge.sync(store, src))
        assertEquals(0, VitalBridge.sync(store, src))
        // 两轮"没读到"后，昨天的真值还在，没被当成 0、也没被清掉
        assertEquals(72.0, store.byKind(VitalKind.HeartRate)?.value)
    }

    @Test
    fun `真源读数整批落库`() {
        val store = VitalStore()
        val src = ScriptedSource(
            listOf(
                r(VitalKind.HeartRate, 72.0, VitalSource.Device, 2_000),
                r(VitalKind.BloodOxygen, 98.0, VitalSource.Device, 2_000),
            ),
        )

        assertEquals(2, VitalBridge.sync(store, src))
        assertEquals(72.0, store.byKind(VitalKind.HeartRate)?.value)
        assertEquals(98.0, store.byKind(VitalKind.BloodOxygen)?.value)
    }

    @Test
    fun `Stub可进台账打角标但进不了事实表`() {
        val store = VitalStore()
        val src = ScriptedSource(
            listOf(r(VitalKind.HeartRate, 88.0, VitalSource.Stub)),
        )

        VitalBridge.sync(store, src)
        // 台账里在（UI 可以画"示意数字"角标）
        assertEquals(88.0, store.byKind(VitalKind.HeartRate)?.value)
        // 但事实表里没有（永远进不了发给模型的正文）
        assertTrue(store.trustworthy().isEmpty())
    }

    @Test
    fun `适配层不改来源不补时间戳`() {
        val store = VitalStore()
        val taken = 1_234_567L
        val src = ScriptedSource(
            listOf(r(VitalKind.SkinTemperature, 36.5, VitalSource.User, taken)),
        )

        VitalBridge.sync(store, src)
        val got = store.byKind(VitalKind.SkinTemperature)!!
        assertEquals(VitalSource.User, got.source)
        assertEquals(taken, got.takenAtMs)
    }
}
