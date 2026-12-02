package com.carpet.satdemo.app

import com.carpet.satdemo.core.protocol.GeodeticPosition
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * 高德静态图 URL 构造层。**只验纯函数**：坐标进、字符串出，不发网络、不碰真 key。
 * 这一层最该盯的两件事：
 * ① 坐标系——WGS 没折成 GCJ，整张图偏几十到几百米而接口照样 200（[坐标系已折回] 那条盯着）；
 * ② key 不进日志——日志行里出现 key 就等于把凭据写进运行日志（[日志不含key] 那条盯着）。
 */
class AMapStaticTest {

    // 杭州一带：WGS→GCJ 有明显偏移，能当"折没折"的判据
    private val vehicle = GeodeticPosition.of(30.274100, 120.155100)
    private val dest = GeodeticPosition.of(30.280000, 120.160000)
    private val key = "TESTKEY123"

    @Test
    fun `无key不发图`() {
        assertNull(AMapStatic.requestUrl("", listOf(AMapStatic.Marker(vehicle, "V"))))
    }

    @Test
    fun `无点无线不发空图`() {
        assertNull(AMapStatic.requestUrl(key, emptyList(), null))
    }

    @Test
    fun `坐标系已折回`() {
        val url = AMapStatic.requestUrl(key, listOf(AMapStatic.Marker(vehicle, "V")), null)!!
        val gcj = AMapGeo.wgsToGcj(vehicle)
        val want = "%.6f,%.6f".format(gcj.longitude.degrees, gcj.latitude.degrees)
        // 经度在前、逗号分隔，且用的是折回后的值而非原始 120.155100,30.274100
        assertTrue(url.contains(want), "URL 应含 GCJ 坐标 $want：$url")
        assertFalse(url.contains("120.155100,30.274100"), "URL 不该出现未折回的 WGS 原值")
    }

    @Test
    fun `小数位不超六位`() {
        val url = AMapStatic.requestUrl(
            key,
            emptyList(),
            AMapStatic.Path(listOf(vehicle, dest, GeodeticPosition.of(30.27, 120.15))),
        )!!
        // 抓所有 "数字.数字" 片段，小数部分长度 ≤6
        Regex("""\d+\.\d+""").findAll(url).forEach { m ->
            val frac = m.value.substringAfter('.')
            assertTrue(frac.length <= 6, "坐标小数位超 6：${m.value}")
        }
    }

    @Test
    fun `每个标记各一段且标签已净化`() {
        val url = AMapStatic.requestUrl(
            key,
            listOf(
                AMapStatic.Marker(vehicle, "车", AMapStatic.COLOR_VEHICLE), // 中文标签要裁成兜底 A
                AMapStatic.Marker(dest, "D", AMapStatic.COLOR_DEST),
            ),
            null,
        )!!
        assertEquals(2, Regex("&markers=").findAll(url).count(), "两个标记应是两段 markers=")
        assertFalse(url.contains("车"), "中文标签不该进 URL")
        assertTrue(url.contains("mid,${AMapStatic.COLOR_VEHICLE},A:"), "非法标签应净化为 A")
        assertTrue(url.contains("mid,${AMapStatic.COLOR_DEST},D:"))
    }

    @Test
    fun `折线用下划线连点`() {
        val url = AMapStatic.requestUrl(
            key,
            emptyList(),
            AMapStatic.Path(listOf(vehicle, dest)),
        )!!
        val paths = url.substringAfter("&paths=")
        assertTrue(paths.contains("_"), "paths 内点应以 _ 分隔")
        assertTrue(paths.startsWith("6,${AMapStatic.COLOR_ROUTE},0xcc:"))
    }

    @Test
    fun `单点给城市级zoom`() {
        assertEquals(14, AMapStatic.zoomToFit(listOf(vehicle), 640, 400))
        assertEquals(14, AMapStatic.zoomToFit(emptyList(), 640, 400))
    }

    @Test
    fun `跨度越大zoom越小且夹在范围内`() {
        val near = AMapStatic.zoomToFit(listOf(vehicle, dest), 640, 400)
        val far = AMapStatic.zoomToFit(
            listOf(GeodeticPosition.of(30.2, 120.1), GeodeticPosition.of(31.5, 121.5)),
            640, 400,
        )
        val huge = AMapStatic.zoomToFit(
            listOf(GeodeticPosition.of(20.0, 100.0), GeodeticPosition.of(40.0, 130.0)),
            640, 400,
        )
        assertTrue(near > far, "近距离 zoom 应大于远距：near=$near far=$far")
        assertTrue(far > huge, "远距 zoom 应大于跨省：far=$far huge=$huge")
        assertTrue(huge >= 3 && near <= 17, "zoom 应夹在 3..17：near=$near huge=$huge")
    }

    @Test
    fun `中心是均值`() {
        val c = AMapStatic.centerOf(listOf(vehicle, dest))!!
        assertEquals(30.277050, c.latitude.degrees, 1e-6)
        assertEquals(120.157550, c.longitude.degrees, 1e-6)
        assertNull(AMapStatic.centerOf(emptyList()))
    }

    @Test
    fun `日志不含key`() {
        val line = AMapStatic.logLine(
            listOf(AMapStatic.Marker(vehicle, "V")),
            AMapStatic.Path(listOf(vehicle, dest)),
        )
        assertFalse(line.contains(key), "日志行绝不能带 key：$line")
        // 也不该带任何坐标原值，只报计数
        assertFalse(line.contains("30.2"), "日志只报计数，不报坐标：$line")
        assertTrue(line.contains("markers=1"))
        assertTrue(line.contains("points=2"))
    }
}
