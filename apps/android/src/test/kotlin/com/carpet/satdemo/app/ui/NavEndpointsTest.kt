package com.carpet.satdemo.app.ui

import com.carpet.satdemo.app.AppRuntime
import com.carpet.satdemo.core.protocol.GeodeticPosition
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * 导航卡上「起点/终点」那两行（owner 12-03 14:32 评论：「导航起终点根本不对，地图也没有」）。
 *
 * 这两行唯一的职责是**让那句评论可核**：来源写出来，才能一眼看出错的是起点、终点，还是算路本身。
 * 最要盯的一条是兜底点：演示折线在没有定位时锚在杭州，卡上若不写"不是你现在的地方"，
 * 那一格就是在拿一个假点冒充车此刻的位置 —— 这仓库的诚实纪律里最重的那一条。
 */
class NavEndpointsTest {

    private val shanghai = GeodeticPosition.of(31.180400, 121.530800)
    private val hangzhou = GeodeticPosition.of(30.274100, 120.155100)

    @Test
    fun `没起导航时不摆空行`() {
        assertTrue(navEndpointLines(null).isEmpty(), "没这一轮就别占两格")
    }

    @Test
    fun `真路线：两点都带坐标和来源`() {
        val lines = navEndpointLines(
            AppRuntime.NavEndpoints(
                start = shanghai, startFrom = "手机定位（高德就是按它算的）", startIsFallback = false,
                dest = hangzhou, destFrom = "浙江省杭州市西湖区某路",
            ),
        )
        assertEquals(2, lines.size)
        val (k0, start) = lines[0]
        assertEquals("起点", k0)
        assertTrue(start.contains("31.1804, 121.5308"), "起点要给到能对一眼的坐标：$start")
        assertTrue(start.contains("手机定位"), "要说出这个点是从哪来的：$start")
        assertTrue(lines[1].second.contains("浙江省杭州市西湖区某路"), "终点给目的地那行地址：${lines[1].second}")
    }

    @Test
    fun `兜底点必须说自己不是当前位置`() {
        val lines = navEndpointLines(
            AppRuntime.NavEndpoints(
                start = hangzhou, startFrom = "兜底点（杭州）：这台机既没有手机定位也没有车的位置", startIsFallback = true,
                dest = null, destFrom = "这一段是写死的演示折线：没有真终点，走完 1,850 米自动收",
            ),
        )
        val start = lines[0].second
        assertTrue(start.contains("不是你现在的地方"), "兜底点不点破就是冒充定位：$start")
        assertTrue(lines[1].second.contains("写死的演示折线"), "演示没有真终点，得说明白：${lines[1].second}")
    }

    @Test
    fun `没有起点时说不清就是没锚点`() {
        val lines = navEndpointLines(
            AppRuntime.NavEndpoints(
                start = null, startFrom = "", startIsFallback = false,
                dest = shanghai, destFrom = "车位 徐汇",
            ),
        )
        assertTrue(lines[0].second.contains("没有"), "起点缺失要说'没有'，不许留空让人以为是对的：${lines[0].second}")
    }
}
