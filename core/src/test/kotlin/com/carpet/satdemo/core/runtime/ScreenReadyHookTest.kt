package com.carpet.satdemo.core.runtime

import com.carpet.satdemo.core.engine.DemoEngine
import com.carpet.satdemo.core.modem.MonoClock
import com.carpet.satdemo.core.modem.SimulatedModem
import com.carpet.satdemo.core.protocol.HelloPayload
import com.carpet.satdemo.core.protocol.MsgType
import com.carpet.satdemo.core.protocol.ScreenMessage
import com.carpet.satdemo.core.screen.ScreenLinkServer
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * 屏 hello 过闸之后的补发钩子（12-06 导航联调：几何整轮只在起导航第一拍广播一次，
 * 屏中途掉线重连手里就永远没有那条线 —— hello 这一刻是唯一的补发窗口）。
 *
 * 不走 [DemoRuntime.start]：start 会 bind 真 8443 口，为测一个回调占端口不值当。
 * [DemoRuntime.handleHello] 抽成方法就是为了让这里能直调。
 */
class ScreenReadyHookTest {

    private class Clock(var now: Long) : MonoClock {
        override fun nowMs(): Long = now
    }

    private fun runtime(): DemoRuntime {
        val clock = Clock(1_795_200_000_000L)
        return DemoRuntime(
            engine = DemoEngine(
                SimulatedModem(
                    clock = clock,
                    passPeriodMs = 720_000,
                    passWindowMs = 240_000,
                    txLatencyMs = 0,
                    sleep = { },
                ),
                DemoRuntime.DEFAULT_OWNER_ID,
            ),
            server = ScreenLinkServer(),
            clockMs = { clock.now },
        )
    }

    private fun hello(protocols: List<Int>?) = ScreenMessage(
        t = MsgType.hello,
        seq = 1,
        hello = HelloPayload(screenId = "WS-TEST", fw = "test", protocols = protocols),
    )

    @Test
    fun `hello 过闸后 onScreenReady 带着编号和契约版本被叫`() {
        val r = runtime()
        val seen = mutableListOf<Pair<String, Int>>()
        r.onScreenReady = { id, ver -> seen += id to ver }
        r.handleHello(hello(listOf(2, 4)))
        assertEquals(listOf("WS-TEST" to 4), seen, "hello 过了闸，补发钩子却没被叫到 —— 重连的屏拿不回导航几何")
    }

    @Test
    fun `没申报协议的老固件也照样进钩子，版本按 v1`() {
        val r = runtime()
        val seen = mutableListOf<Pair<String, Int>>()
        r.onScreenReady = { id, ver -> seen += id to ver }
        r.handleHello(hello(null))
        assertEquals(listOf("WS-TEST" to 1), seen, "v1 屏也要过钩子：宿主要不要补发由 broadcast 的版本过滤自己判")
    }

    // 「缺字段的 hello」没有对应用例：协议层构造器和解码器都强制 t=hello 必须带载荷
    // （ScreenLink.kt:621），handleHello 里的空值守卫是纯防御分支，正常途径造不出那一帧。
}
