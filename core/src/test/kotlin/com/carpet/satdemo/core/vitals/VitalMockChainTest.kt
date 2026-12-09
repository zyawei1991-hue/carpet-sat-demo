package com.carpet.satdemo.core.vitals

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * BLE 源接口 mock 的端到端链路：假 BLE 源 → Port 适配层 → 台账 → RCS 事实表 → 卡片。
 *
 * 这一条把"真机到货后只要换一个 VitalSourcePort 实现、其余不动"的承诺测成可验证的事实：
 * 假源可以实现成 SDK 回调式，也可以实现成 BLE 轮询式，链路往后一模一样。
 * 全程没有 UUID、没有帧格式、没有厂商名 —— 协议细节留给 owner 文档到位后的那个实现。
 */
class VitalMockChainTest {

    /** 假 BLE 源：模拟一次回调同时给心率+血氧。接口 mock，非协议实现 */
    private class MockBleSource : VitalSourcePort {
        override val label: String = "mock-ble-ring"
        private val now = 5_000L
        override fun read(): List<VitalReading> = listOf(
            VitalReading(VitalKind.HeartRate, 72.0, VitalSource.Device, now),
            VitalReading(VitalKind.BloodOxygen, 98.0, VitalSource.Device, now),
        )
    }

    @Test
    fun `真源数据从假BLE源一路走到事实表和卡片`() {
        val store = VitalStore()
        val source = MockBleSource()

        // 1) 适配层落库
        assertEquals(2, VitalBridge.sync(store, source))

        // 2) RCS 事实表：心率/血氧进正文
        val prefix = VitalContextNotation.prefix(store.trustworthy(), nowMs = 5_000L, maxAgeMs = 30 * 60 * 1000L)
        assertEquals("([vital hr=72,spo2=98])", prefix)

        // 3) 问句前面挂上记法
        assertEquals(
            "([vital hr=72,spo2=98]) 我现在状态怎么样",
            VitalContextNotation.prepend("我现在状态怎么样", store.trustworthy(), nowMs = 5_000L, maxAgeMs = 30 * 60 * 1000L),
        )

        // 4) 卡片：真值、无角标
        val rows = VitalCardModel.rows(store.current(), nowMs = 5_000L, maxAgeMs = 30 * 60 * 1000L)
        val hr = rows.first { it.kind == VitalKind.HeartRate }
        assertTrue(hr.hasValue)
        assertEquals("72 bpm", hr.value)
        assertEquals(null, hr.badge)
    }

    @Test
    fun `换一个SDK式假源实现链路不变`() {
        // 证明接口无关：SDK 式实现只是换了个 read() 的来源，后面的链路完全一样
        val sdkStyle = object : VitalSourcePort {
            override val label: String = "mock-sdk"
            override fun read(): List<VitalReading> = listOf(
                VitalReading(VitalKind.HeartRate, 66.0, VitalSource.Device, 7_000L),
            )
        }
        val store = VitalStore()
        VitalBridge.sync(store, sdkStyle)

        assertEquals(
            "([vital hr=66])",
            VitalContextNotation.prefix(store.trustworthy(), nowMs = 7_000L, maxAgeMs = 30 * 60 * 1000L),
        )
    }
}
