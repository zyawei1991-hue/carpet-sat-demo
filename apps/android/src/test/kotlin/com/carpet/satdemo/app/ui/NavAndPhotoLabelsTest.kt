package com.carpet.satdemo.app.ui

import com.carpet.satdemo.app.AMapRoute
import com.carpet.satdemo.app.AppRuntime
import com.carpet.satdemo.app.DemoNavFeed
import com.carpet.satdemo.app.PhotoOutcome
import com.carpet.satdemo.app.PhotoReport
import com.carpet.satdemo.core.protocol.GeodeticPosition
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
    fun `导航页标签与镜像页名一致`() {
        assertEquals("导航", screenPageLabel(ScreenPage.nav))
    }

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
        assertTrue(navIdleLine(running = false, planning = false).contains("开始一段演示"))
        assertTrue(navIdleLine(running = false, planning = false).contains("算路去车位"))
        assertTrue(navIdleLine(running = true, planning = false).contains("第一帧"))
        assertTrue(navIdleLine(running = false, planning = true).contains("在算路线"))
    }

    /** owner 11-30：「只有一个开始一段演示的按钮，并不能实际使用」——按下去之前就得知道这轮是什么 */
    @Test
    fun `导航卡把全程与节拍写在按钮旁边`() {
        assertEquals("全程 3860 米 · 约 5 分 48 秒 · 每 1 秒一拍，到终点自动收", navRunNote(3860, 348L))
        val demo = demoFeed()
        assertTrue(navRunNote(demo.totalM, demo.totalSec).contains(DemoNavFeed.routeTotalM().toString()))
    }

    /** 演示与真路线必须一眼分得开：卡上那句来源由源自己说，两边不许混成一句话 */
    @Test
    fun `演示路线与真路线的说法不共用一句`() {
        val demo = demoFeed()
        assertTrue(demo.sourceNote.startsWith("演示路线："))
        // 公里数从 LEGS 现算，改了路线这句话自己跟着变（原来那处 const 写死 3.8 就是隐患）
        assertTrue(demo.sourceNote.contains("${"%.1f".format(DemoNavFeed.routeTotalM() / 1000.0)} km"))
        assertNull(navRoutePlanLine(AppRuntime.RoutePlan.Idle))
        assertEquals("正在向高德算路线…", navRoutePlanLine(AppRuntime.RoutePlan.Planning))
        val failed = navRoutePlanLine(AppRuntime.RoutePlan.Failed(AMapRoute.Reason.INVALID_KEY.line()))
        assertTrue(failed.orEmpty().contains("10001"))
    }

    private fun demoFeed() = DemoNavFeed(GeodeticPosition.of(30.2741, 120.1551), "demo-y")

    @Test
    fun `屏那一半的三档说法互不混用`() {
        assertNull(navScreenLine(0, 4, on = false))
        assertTrue(navScreenLine(0, 4, on = true)!!.contains("没连"))
        assertTrue(navScreenLine(1, 3, on = true)!!.contains("11-25"))
        // 屏报了页才算互证。三档各说各的，不许在没报过时谎称"在导航页"，也不许谎称"不在"
        assertTrue(navScreenLine(1, 4, on = true)!!.contains("没报过"))
        assertTrue(navScreenLine(1, 4, on = true, page = ScreenPage.kids)!!.contains("亲子"))
        assertTrue(navScreenLine(1, 4, on = true, page = ScreenPage.nav)!!.contains("屏自己报了"))
    }

    @Test
    fun `数字钥匙接入状态与自检时效`() {
        assertTrue(dkAccessLine(false, false).contains("appid"))
        assertTrue(dkAccessLine(false, false).contains("不是应用里能生成的"))
        assertTrue(dkAccessLine(true, false).contains("已接入"))
        assertTrue(dkAccessLine(true, true).contains("自检中"))
        assertTrue(DK_SOURCE_NOTE.contains("合作方"))
        assertNull(dkProbeAgeLine(null, 10_000))
        assertNull(dkProbeAgeLine(20_000, 10_000))
        assertEquals("上次自检 45 秒前", dkProbeAgeLine(10_000 - 45_000, 10_000))
        assertEquals("上次自检 12 分钟前", dkProbeAgeLine(10_000 - 12 * 60_000, 10_000))
        assertEquals("上次自检 3 小时前", dkProbeAgeLine(10_000 - 3 * 3600_000, 10_000))
        assertEquals("上次自检 2 天前", dkProbeAgeLine(10_000 - 2 * 86400_000, 10_000))
    }

    private fun report(o: PhotoOutcome, version: Int = 3, detail: String? = null, tsMs: Long = 1_000L, writtenTo: Int = 1, frames: Int = 8) =
        PhotoReport(o, frames = frames, version = version, detail = detail, writtenTo = writtenTo, tsMs = tsMs)

    @Test
    fun `推图回声：每支因一句话且给出下一步`() {
        assertEquals("小墨 正在看这张", albumPushLine(report(PhotoOutcome.pushed), ScreenPage.photo, 2_000, "小墨"))
        // 「写进 N 台」而不是「N 台接住」：photo_chunk 这一层契约里不 ack，App 只能说自己写到哪儿
        assertTrue(albumPushLine(report(PhotoOutcome.pushed, writtenTo = 2), ScreenPage.gallery, 2_000 + 5_000, "小墨")!!.contains("写进了 2 台屏"))
        // 写进 0 台不许说成"已推过去"：owner 两次「发图圆屏收不到」就是查不下去在这一格
        assertTrue(albumPushLine(report(PhotoOutcome.notWritten), null, 2_000, "它")!!.contains("一块屏都没写进去"))
        assertTrue(albumPushLine(report(PhotoOutcome.notWritten), null, 2_000, "它")!!.contains("重推"))
        assertTrue(albumPushLine(report(PhotoOutcome.pushed), null, 1_000 + 60_000, "小墨")!!.contains("11-27"))
        assertTrue(albumPushLine(report(PhotoOutcome.notConnected, version = 0), null, 2_000, "它")!!.contains("没连上"))
        assertTrue(albumPushLine(report(PhotoOutcome.firmwareTooOld, version = 2), null, 2_000, "它")!!.contains("v2"))
        assertTrue(albumPushLine(report(PhotoOutcome.tooBig), null, 2_000, "它")!!.contains("太大"))
        assertTrue(albumPushLine(report(PhotoOutcome.unreadable), null, 2_000, "它")!!.contains("云端相册"))
        assertTrue(albumPushLine(report(PhotoOutcome.failed, detail = "boom"), null, 2_000, "它")!!.contains("boom"))
        assertNull(albumPushLine(null, null, 2_000, "它"))
    }
}
