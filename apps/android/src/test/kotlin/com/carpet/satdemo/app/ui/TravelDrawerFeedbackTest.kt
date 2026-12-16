package com.carpet.satdemo.app.ui

import com.carpet.satdemo.app.AppRuntime
import com.carpet.satdemo.app.AMapRoute
import com.carpet.satdemo.core.protocol.NavFlags
import com.carpet.satdemo.core.protocol.NavManeuver
import com.carpet.satdemo.core.protocol.NavState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 批次 C 四项判据的纯函数验收（口径＝抽屉内可见 + 可证伪，全 JVM、零网络）。
 * 不伪造现场数值；只钉「这行字在抽屉里会不会说对、说全、互不串台」。
 */
class TravelDrawerFeedbackTest {

    // ① 搜索三态分因：没查成 / 查成但空 / 有结果（+ 搜索中），各自一句话
    @Test
    fun searchThreeStatesAreDistinctAndDoNotMerge() {
        val searching = searchFeedbackLine(SearchPhase.Searching, null, 0)!!
        val noResult = searchFeedbackLine(SearchPhase.NoResult, "没找到叫「金茂大厦」的地方：换个词，或把城市写上", 0)!!
        val keyFail = searchFeedbackLine(
            SearchPhase.Failed,
            AMapRoute.Reason.NO_KEY.line(), // 借同一套分因文案；搜索侧 note 由 AppRuntime 落地，这里只验不合并
            0,
        )!!
        val found = searchFeedbackLine(SearchPhase.Found, "按离你最近排，第 1 条最近；点一条才去，不会自作主张挑第一条", 6)!!

        assertEquals(4, listOf(searching, noResult, keyFail, found).distinct().size)
        assertNull(searchFeedbackLine(SearchPhase.Idle, null, 0))
        assertTrue(found.contains("6"))
        assertTrue(found.contains("点一条"))
        // 「没找到」与「没配 key」指向不同下一步，不许并成同一句
        assertTrue(noResult.contains("换个词"))
        assertTrue(keyFail.contains("amap.key"))
    }

    @Test
    fun searchPhaseClassifierKeepsThreeApart() {
        assertEquals(SearchPhase.Searching, searchPhase(null, 0, planning = true))
        assertEquals(SearchPhase.NoResult, searchPhase("没找到叫「X」的地方", 0, planning = false))
        assertEquals(SearchPhase.Failed, searchPhase(AMapRoute.Reason.NETWORK.line(), 0, planning = false))
        assertEquals(SearchPhase.Found, searchPhase("按离你最近排", 3, planning = false))
        assertEquals(SearchPhase.Idle, searchPhase(null, 0, planning = false))
    }

    // ② 算路六张脸：六种失败各一句下一步，不并成「算路失败」
    @Test
    fun routeSixFacesPointToSixDifferentNextSteps() {
        val reasons = listOf(
            AMapRoute.Reason.INVALID_KEY, AMapRoute.Reason.DAILY_QUOTA, AMapRoute.Reason.QPS_LIMIT,
            AMapRoute.Reason.NO_ROUTE, AMapRoute.Reason.STEPS_EMPTY, AMapRoute.Reason.NETWORK,
        )
        val lines = reasons.map { routeStatusLine(AppRuntime.RoutePlan.Failed(it.line("probe=1", "42")))!! }
        assertEquals(6, lines.distinct().size)
        assertTrue(lines[0].contains("Android 平台"))
        assertTrue(lines[1].contains("提额"))
        assertTrue(lines[2].contains("42"))
        assertTrue(lines[3].contains("没有可行车"))
        assertTrue(lines[4].contains("extensions=all"))
        assertTrue(lines[5].contains("网络不通"))
        assertEquals("在算路线…", routeStatusLine(AppRuntime.RoutePlan.Planning))
        assertNull(routeStatusLine(AppRuntime.RoutePlan.Idle))
    }

    // ③ 偏航 / 到达清空：先空动作码与路名，宁可空一格也不报旧路口
    private fun nav(flags: Int, road: String? = "文一西路"): NavState = NavState(
        maneuver = NavManeuver.turn_right, segM = 30, routeM = 1200, etaMin = 3,
        flags = flags, road = road, shapeId = "s-1",
    )

    @Test
    fun yawAndArrivedNeverEchoTheOldRoad() {
        val yaw = navGuidanceLine(nav(NavFlags.YAWING))!!
        val arrived = navGuidanceLine(nav(NavFlags.ARRIVED))!!
        assertTrue(yaw.contains("重新规划"))
        assertTrue(arrived.contains("已到达"))
        // 关键：偏航/到达那两格绝不能带着旧路口的路名出来
        assertFalse(yaw.contains("文一西路"))
        assertFalse(arrived.contains("文一西路"))
        assertEquals(2, listOf(yaw, arrived).distinct().size)
    }

    @Test
    fun normalGuidanceShowsDistanceAndRoadAndZeroMeansNow() {
        val line = navGuidanceLine(nav(0))!!
        assertTrue(line.contains("30 米"))
        assertTrue(line.contains("文一西路"))
        val now = navGuidanceLine(nav(0, road = null).copy(segM = 0))!!
        assertEquals("即刻", now)
        assertNull(navGuidanceLine(null))
    }

    // ④ 拉高德兜底：装高德 / 浏览器兜底 / 没人接，三档各一句 + 诚实边界
    @Test
    fun amapLaunchThreeOutcomesAreDistinctAndHonest() {
        val opened = amapLaunchLine("已交给高德 App 导航去「X」；圆屏那一拍仍是我们自己算的路线")!!
        val browser = amapLaunchLine("这台手机没人接导航链接（高德没装、浏览器也打不开）：卡上这条路线照走")!!
        val rejected = amapLaunchLine("发出去那一下失败了（系统拒了这条 Intent）：卡上这条路线照走")!!
        assertEquals(3, listOf(opened, browser, rejected).distinct().size)
        // 诚实边界：不冒充「高德说的话」
        assertTrue(opened.contains("我们自己算的"))
        assertTrue(browser.contains("没人接"))
        assertNull(amapLaunchLine(null))
        assertNull(amapLaunchLine("  "))
    }
}
