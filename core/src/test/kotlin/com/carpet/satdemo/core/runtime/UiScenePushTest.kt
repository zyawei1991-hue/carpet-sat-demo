package com.carpet.satdemo.core.runtime

import com.carpet.satdemo.core.engine.DemoEngine
import com.carpet.satdemo.core.link.CellStatus
import com.carpet.satdemo.core.modem.MonoClock
import com.carpet.satdemo.core.modem.SimulatedModem
import com.carpet.satdemo.core.protocol.FenceState
import com.carpet.satdemo.core.protocol.GnssSource
import com.carpet.satdemo.core.protocol.GnssState
import com.carpet.satdemo.core.protocol.LinkPrimary
import com.carpet.satdemo.core.protocol.LinkState
import com.carpet.satdemo.core.protocol.MsgType
import com.carpet.satdemo.core.protocol.SatPhase
import com.carpet.satdemo.core.protocol.SatState
import com.carpet.satdemo.core.protocol.ScreenMessage
import com.carpet.satdemo.core.protocol.SosLevel
import com.carpet.satdemo.core.protocol.SosState
import com.carpet.satdemo.core.protocol.StatePayload
import com.carpet.satdemo.core.protocol.UiCard
import com.carpet.satdemo.core.protocol.UiState
import com.carpet.satdemo.core.screen.ScreenLinkServer
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * 变装 state.scene 远程推送（12-24 owner 拍板立项，台账 reczz28kGMyWgdSe）的 App/core 侧行为钉子。
 *
 * 屏侧入口是 `muse_pixel_set_scene(int)`，on_state 只需一行接线；本侧负责把场景识别给出的
 * 稳定 outfit 结果以加性 `state.ui.scene` 随状态帧推下去，且安全卡面（SOS / 越界）强制归 0
 * —— 不能让换装抢了呼救和围栏的视觉优先级。
 */
class UiScenePushTest {

    private class Clock(var now: Long) : MonoClock {
        override fun nowMs(): Long = now
        fun advance(ms: Long) { now += ms }
    }

    private class Harness {
        val clock = Clock(1_795_200_000_000L)
        val modem = SimulatedModem(
            clock = clock,
            passPeriodMs = 720_000,
            passWindowMs = 240_000,
            txLatencyMs = 0,
            sleep = { },
        )
        val runtime = DemoRuntime(
            engine = DemoEngine(modem, DemoRuntime.DEFAULT_OWNER_ID),
            server = ScreenLinkServer(),
            clockMs = { clock.now },
        )

        init {
            runtime.onCellSample(CellStatus(hasInternetCapability = true, validated = true, signalLevel = 4))
        }

        fun ui(): UiState = runBlocking {
            runtime.tickOnce()
            runtime.status.value.snapshot?.ui
                ?: throw AssertionError("1Hz 那一帧没带 ui —— 策略没跑")
        }
    }

    @Test
    fun `场景识别写入后 state ui scene 随帧推送 且与 outfit 同源`() {
        val h = Harness()
        assertEquals(0, h.ui().scene, "默认日常场景应是 0，别让屏一开机就乱换装")

        assertTrue(h.runtime.setOutfit(3), "场景从 0 变 3 要报翻变，宿主才能立刻推帧")
        val ui = h.ui()
        assertEquals(3, ui.scene, "屏侧 muse_pixel_set_scene 读的 scene 没跟上场景识别结果")
        assertEquals(ui.outfit, ui.scene, "scene 与 outfit 应同源，避免屏上两处语义打架")

        assertFalse(h.runtime.setOutfit(3), "同值重复喂不该报翻变，免得屏反复重绘")
        assertEquals(3, h.ui().scene)
    }

    @Test
    fun `场景回落到日常 scene 跟着归 0`() {
        val h = Harness()
        h.runtime.setOutfit(2)
        assertEquals(2, h.ui().scene)
        assertTrue(h.runtime.setOutfit(0))
        assertEquals(0, h.ui().scene, "场景退回日常时屏要换回默认装扮")
    }

    @Test
    fun `SOS 进行中 scene 强制归 0 不换装`() = runBlocking {
        val h = Harness()
        h.runtime.setOutfit(3)
        assertEquals(3, h.ui().scene)
        h.runtime.engine.onFix(30.2741, 120.1551, GnssSource.phone, hdop = 2.0, fixAgeSec = 1.0)
        h.runtime.pressSos().join()
        val ui = h.ui()
        assertEquals(0, ui.scene, "呼救进行中还在给屏推故事装，是视觉优先级事故")
        assertEquals(0, ui.outfit)
    }

    @Test
    fun `越界没回来 scene 强制归 0 不换装`() {
        val h = Harness()
        h.runtime.setOutfit(1)
        assertEquals(1, h.ui().scene)
        h.runtime.setFence(active = true, name = "西湖景区", centerLat = 30.2741, centerLon = 120.1551, radiusM = 10.0)
        h.runtime.engine.onFix(30.2831, 120.1551, GnssSource.phone, hdop = 2.0, fixAgeSec = 1.0)
        val ui = h.ui()
        assertEquals(0, ui.scene, "越界告警时不能让换装抢画面")
        assertEquals(0, ui.outfit)
    }

    @Test
    fun `scene 这枚字段在协议编解码往返不丢`() {
        val frame = ScreenMessage(
            t = MsgType.state,
            seq = 1,
            ts = 1_795_200_000_000L,
            state = StatePayload(
                link = LinkState(primary = LinkPrimary.cell, cellOk = true, satOk = false),
                sat = SatState(phase = SatPhase.idle, nextPassInS = 900, moduleOk = true, queuePending = 0),
                gnss = GnssState(30.2741, 120.1551, source = GnssSource.phone),
                fence = FenceState(active = false, inside = true),
                sos = SosState(level = SosLevel.normal),
                ui = UiState(card = UiCard.clock, scene = 4, outfit = 4),
            ),
        ).encode()
        val decoded = ScreenMessage.decode(frame)
        assertEquals(4, decoded.state?.ui?.scene, "契约里没有 scene 键，屏端 on_state 接不到远程换装")
        assertTrue(frame.contains("\"scene\":4"), "JSON 里没落到 scene 键")
    }
}
