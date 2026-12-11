package com.carpet.satdemo.app.ui

import com.carpet.satdemo.app.AMapRoute
import com.carpet.satdemo.app.AppRuntime
import com.carpet.satdemo.app.DemoNavFeed
import com.carpet.satdemo.app.PhotoOutcome
import com.carpet.satdemo.app.PhotoReport
import com.carpet.satdemo.app.ui.Scene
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

    /**
     * 评审 #11（12-12）：对话场景改「分身」。App 切换器（Scene.Social.label）、
     * 镜像页名、镜像格子三处必须同一个词 —— 同一场景两端用同一套话（Scene.kt 的口径）。
     */
    @Test
    fun `分身场景两端同一个词`() {
        assertEquals("分身", Scene.Social.label)
        assertEquals("分身", screenPageLabel(ScreenPage.avatar))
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

    /**
     * 工程页 BLE 那一档：现场要的从来不是"一个状态"，是"下一步做什么"。
     * 名单必须和写入点同长（`BleBytePipe.state` 7 个 + `AppRuntime._bleState` 2 个 = 9）。
     */
    @Test
    fun `BLE 状态全部译成中文并带下一步`() {
        assertEquals(9, bleStateNames.size)
        bleStateNames.forEach { st ->
            assertTrue(bleStatusLabel(st) != st, "$st 没译，界面上会露出英文原文")
            assertTrue(!bleStatusLabel(st).matches(Regex("^[a-z-]+$")), "$st 译文里还夹着英文：${bleStatusLabel(st)}")
            assertTrue(!bleStatusNext(st).isNullOrBlank(), "$st 没有下一步说法")
        }
        assertEquals("已连上", bleStatusLabel("linked"))
        // 名单外的值宁可露出原文也不许编一句中文安慰：那说明代码里新增了状态而这里没跟上
        assertEquals("weird-state", bleStatusLabel("weird-state"))
        assertNull(bleStatusNext("weird-state"))
    }

    /** 复制这件事的"好了"只能建立在读回一致上；读不回来和读回来不对是两句不同的话 */
    @Test
    fun `复制全文按读回结果分三种说法`() {
        val order = "保养单 · 机油 / 滤芯"
        assertTrue(clipboardCopyLine(order, order).contains("复制好了"))
        assertTrue(clipboardCopyLine(order, order).contains("读回核对"))
        assertTrue(clipboardCopyLine(order, "$order\n").contains("复制好了"))   // 换行是系统加的，不算不一致
        val none = clipboardCopyLine(order, null)
        assertTrue(none.contains("读回来") && none.contains("粘贴"), none)
        assertTrue(!none.contains("复制好了"), "读不回来不许报成功")
        val other = clipboardCopyLine(order, "别人复制的手机号")
        assertTrue(other.contains("不是这张单") && other.contains("再点一次"), other)
    }

    /** 模型清单给不出来时的三句话：走扣子 / 端点没配 / 正常。任何一支都不许是沉默 */
    @Test
    fun `列不出清单时永远有一句解释`() {
        val coze = aiModelListNote(cozeLive = true, endpointConfigured = false, error = null)
        assertTrue(coze.contains("扣子") && coze.contains("控制台"), coze)
        val missing = aiModelListNote(cozeLive = false, endpointConfigured = false, error = "密钥空")
        assertTrue(missing.contains("密钥空") && missing.contains("补全"), missing)
        val plain = aiModelListNote(cozeLive = false, endpointConfigured = false, error = null)
        assertTrue(plain.isNotBlank() && plain != missing, "没有原因时也得有下一步：$plain")
        val ok = aiModelListNote(cozeLive = false, endpointConfigured = true, error = null)
        assertTrue(ok.contains("点一个就换"), ok)
        // 装了扣子的那台机器上，"点一个就换"是假话：界面念的必须是在答的那一路
        assertTrue(!coze.contains("点一个就换"), coze)
    }

    /**
     * 数字钥匙的读数缺失：**没查过 / 这轮没走完 / 查成了但设备不报** 三种必须分得开。
     * 合成一句"没拿到"，现场就会去点自检，而该做的是拿那句去问合作方。
     */
    @Test
    fun `车况缺数时分得清是没查查败还是设备不报`() {
        assertEquals("点火 · 外压 12.3V", dkVehicleLine(false, true, 123, null, true))
        assertTrue(dkVehicleLine(false, false, null, null, true).contains("外压这项没回"))
        assertTrue(dkVehicleLine(false, null, 123, null, true).contains("ACC 这项没回"))
        assertTrue(dkVehicleLine(true, null, null, null, false).contains("还没回来"))
        assertTrue(dkVehicleLine(false, null, null, "状态：合作方 HTTP 500", false).contains("没走完"))
        assertTrue(dkVehicleLine(false, null, null, null, false).contains("还没自检过"))
        val neverIssue = dkVehicleLine(false, null, null, null, true)
        assertTrue(neverIssue.contains("回包本身没带"), neverIssue)
        assertTrue(!neverIssue.contains("没拿到"), "不许退到那句笼统的原文")
    }

    /**
     * 语义色只给真读数。上一版值行整行跟着卡片状态取 `Tone.Ok`，
     * 于是"没数：这台还没自检过"是绿的 —— 绿色在这套色板里唯一的说法是"正常"。
     */
    @Test
    fun `没数的那一行不许是绿的`() {
        assertEquals(Tone.Ok, dkRowTone(true, false))
        assertEquals(Tone.Wait, dkRowTone(false, true))
        assertEquals(Tone.Neutral, dkRowTone(false, false))
    }

    @Test
    fun `定位行把只有坐标说成只有坐标`() {
        assertEquals("朝阳区望京街道", dkParkLine(false, "朝阳区望京街道", false, null, true))
        assertTrue(dkParkLine(false, "甲".repeat(40), true, null, true).length == 24)
        val onlyCoord = dkParkLine(false, null, true, null, true)
        assertTrue(onlyCoord.contains("只有经纬度") && onlyCoord.contains("解析"), onlyCoord)
        assertTrue(dkParkLine(true, null, false, null, false).contains("还没回来"))
        assertTrue(dkParkLine(false, null, false, "定位：鉴权失败", false).contains("没走完"))
        assertTrue(dkParkLine(false, null, false, null, false).contains("还没自检过"))
        assertTrue(dkParkLine(false, null, false, null, true).contains("要找合作方确认"))
    }

    @Test
    fun `电量油量不在没查过时替设备下结论`() {
        assertEquals("86% · 油 4.5 L", dkEnergyLine(false, 86, 4500, null, true))
        assertTrue(dkEnergyLine(false, null, 4500, null, true).contains("电量这项没回"))
        assertTrue(dkEnergyLine(true, null, null, null, false).contains("自检中"))
        // 关键一条：从没自检过时不许说"该型号不上报"，那是替合作方下的结论
        val cold = dkEnergyLine(false, null, null, null, false)
        assertTrue(cold.contains("还没自检过") && !cold.contains("不上报"), cold)
        val reported = dkEnergyLine(false, null, null, null, true)
        assertTrue(reported.contains("没回") && reported.contains("问合作方"), reported)
    }
}
