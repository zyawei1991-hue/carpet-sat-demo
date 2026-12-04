package com.carpet.satdemo.app.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 动效规格里的**纯函数**部分。动画本身在 Robolectric 里量不出来（帧由测试时钟驱动），
 * 但这两条是"界面看起来卡了一半"的成因，能钉就钉住。
 */
class MotionSpecTest {

    @Test
    fun enterDelayCapsAtFiveSlots() {
        assertEquals(0, Motion.enterDelayMs(0))
        assertEquals(45, Motion.enterDelayMs(1))
        assertEquals(225, Motion.enterDelayMs(5))
        // 一屏 8 张若每张都推，最后一张要 360ms 才开始动 —— 上限就为了拦住这个
        assertEquals(225, Motion.enterDelayMs(6))
        assertEquals(225, Motion.enterDelayMs(99))
    }

    @Test
    fun enterDelayTreatsNegativeIndexAsFirst() {
        assertEquals(0, Motion.enterDelayMs(-3))
    }

    @Test
    fun enterDelayIsMonotonic() {
        for (i in 0..9) assertTrue(
            "第 ${i + 1} 张比第 $i 张先出现",
            Motion.enterDelayMs(i + 1) >= Motion.enterDelayMs(i),
        )
    }

    @Test
    fun durHonoursThePerCallFloor() {
        // 这条钉的是"下限由调用方给"这个约定本身：状态变化那几处（tweenSpec/pressSpec/enterSpec）
        // 传的是非零 min，所以减动效后仍有时长；位移类传 min=0，允许真的不动
        assertEquals(260, Motion.dur(Motion.Normal, reduce = false, min = 90))
        assertEquals(90, Motion.dur(Motion.Normal, reduce = true, min = 90))
        assertEquals(0, Motion.dur(Motion.Normal, reduce = true, min = 0))
    }
}
