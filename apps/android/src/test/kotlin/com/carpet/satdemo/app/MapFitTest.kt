package com.carpet.satdemo.app

import com.carpet.satdemo.core.protocol.GeodeticPosition
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * 地图卡的两把尺子：**锚点 ENU 折回经纬度**与**离得太远的东西别硬塞进同一张图**。
 *
 * 后者是 12-03 那句「地图也没有」里能提前堵住的一半：合作方那台设备的最后定位一直在上海，
 * 人在别处时同框只会得到一张中国地图 —— 参数没错、请求 200，看起来却像图坏了。
 * 宁可不画那个点，但**不画必须点名**，悄悄少画一个点比画糊更糟。
 */
class MapFitTest {

    private val shanghai = GeodeticPosition.of(31.180400, 121.530800)
    private val nearBy = GeodeticPosition.of(31.190400, 121.540800)
    private val hangzhou = GeodeticPosition.of(30.274100, 120.155100)

    @Test
    fun `enu 折回与投影同一条尺子`() {
        // RouteNavFeed 的投影口径：east = Δlon · 111320 · cos(lat)，north = Δlat · 111320
        val back = AMapGeo.enuToWgs(shanghai, 1000.0, 2000.0)
        val cosLat = Math.cos(Math.toRadians(shanghai.latitude.degrees))
        assertEquals(2000.0 / 111_320.0, back.latitude.degrees - shanghai.latitude.degrees, 1e-9)
        assertEquals(1000.0 / (111_320.0 * cosLat), back.longitude.degrees - shanghai.longitude.degrees, 1e-9)
        // 零偏移必须回到原点，否则整条线会被静悄悄推走
        val zero = AMapGeo.enuToWgs(shanghai, 0.0, 0.0)
        assertEquals(shanghai.latitude.degrees, zero.latitude.degrees, 1e-12)
        assertEquals(shanghai.longitude.degrees, zero.longitude.degrees, 1e-12)
    }

    @Test
    fun `远处的点被挑出去`() {
        val markers = listOf(
            AMapStatic.Marker(nearBy, "M"),
            AMapStatic.Marker(hangzhou, "C"),
            AMapStatic.Marker(shanghai, "D"),
        )
        val (keep, _) = AMapStatic.fitAround(shanghai, markers, null)
        assertTrue(keep.any { it.label == "M" } && keep.any { it.label == "D" }, "同框的必须留下：$keep")
        assertFalse(keep.any { it.label == "C" }, "200 公里外的车标不该进这张图：$keep")
    }

    @Test
    fun `远处的整条线不画半条`() {
        val path = AMapStatic.Path(listOf(hangzhou, GeodeticPosition.of(30.28, 120.16)))
        val (markers, kept) = AMapStatic.fitAround(shanghai, listOf(AMapStatic.Marker(shanghai, "M")), path)
        assertEquals(1, markers.size)
        assertEquals(null, kept, "线整体在别处时宁可不画：画半条会被读成'路通了'")
    }

    @Test
    fun `近处的线照画`() {
        val path = AMapStatic.Path(listOf(shanghai, nearBy))
        val (_, kept) = AMapStatic.fitAround(shanghai, emptyList(), path)
        assertEquals(2, kept?.points?.size)
    }

    @Test
    fun `全部同框时一个不少`() {
        val markers = listOf(AMapStatic.Marker(shanghai, "M"), AMapStatic.Marker(nearBy, "D"))
        val (keep, _) = AMapStatic.fitAround(shanghai, markers, null)
        assertEquals(markers.size, keep.size)
    }
}
