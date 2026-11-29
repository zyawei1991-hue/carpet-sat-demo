package com.carpet.satdemo.app.ui

import com.carpet.satdemo.app.PhotoOutcome
import com.carpet.satdemo.app.PhotoReport
import com.carpet.satdemo.core.protocol.NavFlags
import com.carpet.satdemo.core.protocol.NavManeuver
import com.carpet.satdemo.core.protocol.NavState
import com.carpet.satdemo.core.protocol.ScreenPage
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * 导航卡与相册卡的取词口径。**这些函数同时是圆屏那侧的同款尺子**（§5.4 三档距离、
 * PhotoOutcome 一支因一句话）：手机和屏各算各的、算出两个说法，就是"两只嘴念不成的那句"。
 */
class NavAndPhotoLabelsTest {

    @Test
    fun `距离三档与置信度打杠`() {
        assertEquals("--", navSegLabel(120, lowConf = true))
        assertEquals("即刻", navSegLabel(30, lowConf = false))
        assertEquals("300 米", navSegLabel(347, lowConf = false))
        assertEquals("240 米", navSegLabel(247, lowConf = false))
        assertEquals("1000 米", navSegLabel(1049, lowConf = false))
    }

    @Test
    fun `动作表写满 NavManeuver 每一个值`() {
        NavManeuver.entries.forEach {
            val label = navManeuverLabel(it)
            assertTrue(it == NavManeuver.none || label.isNotBlank(), "$it 没有中文说法")
        }
        assertEquals("右转", navManeuverLabel(NavManeuver.turn_right))
        assertEquals("到达终点", navManeuverLabel(NavManeuver.destination))
    }

    @Test
    fun `flags 行按位拼接，无位则空`() {
        assertNull(navFlagsLine(0))
        assertEquals("偏航重算中 · 定位置信度低", navFlagsLine(NavFlags.YAWING or NavFlags.LOW_CONF))
        assertEquals("已到终点", navFlagsLine(NavFlags.ARRIVED))
    }

    @Test
    fun `指引行吃的是协议字段而不是现编`() {
        val st = NavState(
            maneuver = NavManeuver.turn_right,
            segM = 120,
            routeM = 2400,
            etaMin = 7,
            flags = NavFlags.LOW_CONF,
            nextMan = NavManeuver.slight_left,
            nextM = 800,
            road = "文一西路",
            shapeId = "demo-x",
        )
        // 卡片渲染要能在低置信度下把距离打成杠，而不是续上一个值
        assertEquals("--", navSegLabel(st.segM, st.flags and NavFlags.LOW_CONF != 0))
        assertEquals("定位置信度低", navFlagsLine(st.flags))
        assertTrue(navIdleLine(running = false).contains("开始一段演示"))
        assertTrue(navIdleLine(running = true).contains("第一帧"))
    }

    private fun report(o: PhotoOutcome, version: Int = 3, detail: String? = null, tsMs: Long = 1_000L) =
        PhotoReport(o, version = version, detail = detail, tsMs = tsMs)

    @Test
    fun `推图回声：每支因一句话且给出下一步`() {
        assertEquals("小墨 正在看这张", albumPushLine(report(PhotoOutcome.pushed), ScreenPage.photo, 2_000, "小墨"))
        assertEquals("照片已推给 小墨", albumPushLine(report(PhotoOutcome.pushed), ScreenPage.gallery, 2_000 + 5_000, "小墨"))
        assertTrue(albumPushLine(report(PhotoOutcome.pushed), null, 1_000 + 60_000, "小墨")!!.contains("11-27"))
        assertTrue(albumPushLine(report(PhotoOutcome.notConnected, version = 0), null, 2_000, "它")!!.contains("没连上"))
        assertTrue(albumPushLine(report(PhotoOutcome.firmwareTooOld, version = 2), null, 2_000, "它")!!.contains("v2"))
        assertTrue(albumPushLine(report(PhotoOutcome.tooBig), null, 2_000, "它")!!.contains("太大"))
        assertTrue(albumPushLine(report(PhotoOutcome.unreadable), null, 2_000, "它")!!.contains("云端相册"))
        assertTrue(albumPushLine(report(PhotoOutcome.failed, detail = "boom"), null, 2_000, "它")!!.contains("boom"))
        assertNull(albumPushLine(null, null, 2_000, "它"))
    }
}
