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
import com.carpet.satdemo.core.protocol.SatPhase
import com.carpet.satdemo.core.protocol.SatState
import com.carpet.satdemo.core.screen.ScreenLinkServer
import com.carpet.satdemo.core.protocol.SosLevel
import com.carpet.satdemo.core.protocol.SosState
import com.carpet.satdemo.core.protocol.StatePayload
import com.carpet.satdemo.core.protocol.UiCard
import com.carpet.satdemo.core.protocol.UiEmotion
import com.carpet.satdemo.core.protocol.UiState
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * P0「思考中」表情上屏（台账 reczz28kGMyWhlSp）的行为钉子。
 *
 * 口径是**换脸不换卡**：等待感只把圆屏那张脸换成 [UiEmotion.thinking]，
 * CardPolicy 定下的卡面（SOS 倒计时、越界、时钟）一动不动 —— 把整块屏换成对话卡
 * 会劫走倒计时/越界，台账要的是"表情反馈"，不是切卡。
 * 两条不让路的红线也在这里钉死：呼救没走完、越界没回来，担心脸比等待脸要紧。
 */
class ThinkingFaceTest {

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
            // 满格蜂窝 + 窗口还远：策略落在兜底那两张，thinking 的换脸才看得清
            runtime.onCellSample(CellStatus(hasInternetCapability = true, validated = true, signalLevel = 4))
        }

        /** 走一整拍，拿这一帧推出去的 ui */
        fun ui(): UiState = runBlocking {
            runtime.tickOnce()
            runtime.status.value.snapshot?.ui
                ?: throw AssertionError("1Hz 那一帧没带 ui —— 策略没跑")
        }
    }

    @Test
    fun `thinking 打开 圆屏换 THINKING 脸 卡面不动`() {
        val h = Harness()
        val before = h.ui()
        assertFalse(before.emotion == UiEmotion.thinking, "还没问就画等待脸，屏上一动不动变成常态")

        assertTrue(h.runtime.setThinking(true), "翻变要报 true（宿主好立刻 pushState）")
        val during = h.ui()
        assertEquals(UiEmotion.thinking, during.emotion, "问句出去后屏要画等待脸：${during.emotion}")
        // 只换脸：兜底卡（clock/status）还是策略挑的那张，没有整块屏被对话卡劫走
        assertTrue(during.card != UiCard.dialog, "等待感不该把卡换成对话卡（换脸不换卡）：${during.card}")
    }

    @Test
    fun `thinking 关掉 立刻回原来的脸`() {
        val h = Harness()
        val before = h.ui().emotion
        h.runtime.setThinking(true)
        assertEquals(UiEmotion.thinking, h.ui().emotion)
        assertTrue(h.runtime.setThinking(false), "关也要报翻变")
        assertEquals(before, h.ui().emotion, "答句落地后要回到原来的脸")
    }

    @Test
    fun `重复喂同一个值不报翻变 宿主就不会多推一帧`() {
        val h = Harness()
        h.runtime.setThinking(true)
        assertFalse(h.runtime.setThinking(true), "已经是 true 再喂 true 不是状态变化")
        h.runtime.setThinking(false)
        assertFalse(h.runtime.setThinking(false), "已经是 false 再喂 false 也不是")
    }

    @Test
    fun `手动钉的脸优先 等待感不顶掉演示脚本摆好的脸`() {
        val h = Harness()
        // 演示脚本手动钉一张 happy（App 设置页「跟随场景」那条路走 setScreenStyle）
        h.runtime.setScreenStyle(emotion = UiEmotion.happy)
        h.runtime.setThinking(true)
        assertEquals(UiEmotion.happy, h.ui().emotion, "手动钉脸 > thinking：${h.ui().emotion}")
        // 手动钉一撤，thinking 的脸才顶上来
        h.runtime.setScreenStyle(emotion = null)
        assertEquals(UiEmotion.thinking, h.ui().emotion)
    }

    @Test
    fun `越界没回来 担心脸不让位给等待脸`() {
        val h = Harness()
        h.runtime.setFence(active = true, name = "西湖景区", centerLat = 30.2741, centerLon = 120.1551, radiusM = 10.0)
        // 人已经飘出圈（在圈外别的点上）：定位改到 1km 外
        h.runtime.engine.onFix(30.2831, 120.1551, GnssSource.phone, hdop = 2.0, fixAgeSec = 1.0)
        h.runtime.setThinking(true)
        val ui = h.ui()
        assertEquals(UiEmotion.worried, ui.emotion, "越界时 thinking 不抢脸：${ui.emotion}")
    }

    @Test
    fun `呼救没走完 等待脸不抢倒计时的担心脸`() = runBlocking {
        val h = Harness()
        h.runtime.engine.onFix(30.2741, 120.1551, GnssSource.phone, hdop = 2.0, fixAgeSec = 1.0)
        h.runtime.setThinking(true)
        // pressSos 是个 Job：join 它，SOS 才真的落进 pending/sent
        h.runtime.pressSos().join()
        val ui = h.ui()
        assertEquals(UiEmotion.worried, ui.emotion, "SOS 在路上时 thinking 不抢脸：${ui.emotion}")
        assertEquals(UiCard.sat, ui.card, "倒计时卡也还在：${ui.card}")
    }

    /** 序列化往返再 decode 一遍：屏固件按契约枚举画脸，这枚值得真的能上屏 */
    @Test
    fun `thinking 这枚在协议里真的存在 编解码往返不丢`() {
        val frame = com.carpet.satdemo.core.protocol.ScreenMessage(
            t = com.carpet.satdemo.core.protocol.MsgType.state,
            seq = 1,
            ts = 1_795_200_000_000L,
            state = StatePayload(
                link = LinkState(primary = LinkPrimary.cell, cellOk = true, satOk = false),
                sat = SatState(phase = SatPhase.idle, nextPassInS = 900, moduleOk = true, queuePending = 0),
                gnss = GnssState(30.2741, 120.1551, source = GnssSource.phone),                fence = FenceState(active = false, inside = true),
                sos = SosState(level = SosLevel.normal),
                ui = UiState(card = UiCard.clock, emotion = UiEmotion.thinking, tzMin = null, page = null),
            ),
        ).encode()
        val decoded = com.carpet.satdemo.core.protocol.ScreenMessage.decode(frame)
        assertEquals(UiEmotion.thinking, decoded.state?.ui?.emotion, "契约里没有这枚，屏固件只会画兜底脸")
    }
}
