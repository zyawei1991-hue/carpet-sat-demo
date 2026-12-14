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
}
