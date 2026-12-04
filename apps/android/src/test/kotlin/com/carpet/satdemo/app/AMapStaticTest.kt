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
    fun `所有标记挤在一个markers参数里用竖线分组`() {
        val url = AMapStatic.requestUrl(
            key,
            listOf(
                AMapStatic.Marker(vehicle, "车", AMapStatic.COLOR_VEHICLE), // 中文只留一个字
                AMapStatic.Marker(dest, "D", AMapStatic.COLOR_DEST),
            ),
            null,
        )!!
        // 实测：重复 &markers= 参数高德只认其中一颗（回 200/png 但图上少点），必须 | 分组
        assertEquals(1, Regex("&markers=").findAll(url).count(), "markers 只该有一段：$url")
        val seg = url.substringAfter("&markers=")
        assertEquals(2, seg.split("|").size, "两个标记应是两组：$seg")
        assertTrue(seg.contains("mid,${AMapStatic.COLOR_VEHICLE},车:"), "单个中文字标签要原样留下：$seg")
        assertTrue(seg.contains("|mid,${AMapStatic.COLOR_DEST},D:"))
    }

    /**
     * 12-03 本机 curl 级称出来的：`paths=` 这一参数现在一律被判 20003（连官方文档自己那条示例
     * 连同它贴的 key 也一样），而 `markers=` 正常回 png。所以这条 URL 里**一个 paths= 都不该有**，
     * 路线改用沿路小点表达。这条钉住"别又把它加回去，加了整张图就没了"。
     */
    @Test
    fun `URL 不含 paths`() {
        val url = AMapStatic.requestUrl(
            key,
            listOf(AMapStatic.Marker(vehicle, "C")),
            AMapStatic.Path(listOf(vehicle, GeodeticPosition.of(30.277, 120.157), dest)),
        )!!
        assertFalse(url.contains("paths="), "paths 会被高德判 20003，绝不能进 URL：$url")
        assertTrue(url.contains("small,${AMapStatic.COLOR_ROUTE},:"), "路线应以小点 markers 出现：$url")
    }

    /** 实测 8 位（带 alpha）颜色直接 20003，6 位才回图——这条钉住颜色写法 */
    @Test
    fun `颜色必须是六位十六进制`() {
        val url = AMapStatic.requestUrl(
            key,
            listOf(AMapStatic.Marker(vehicle, "C"), AMapStatic.Marker(dest, "D")),
            AMapStatic.Path(listOf(vehicle, GeodeticPosition.of(30.277, 120.157), dest)),
        )!!
        Regex("0x[0-9a-fA-Z]+").findAll(url).forEach { m ->
            assertEquals(8, m.value.length, "颜色段应是 0x + 6 位（共 8 字符），实得 ${m.value}")
        }
    }

    /** 文档写死标注最大 10 个；超了整条请求被判错，所以拼 URL 时自己夹 */
    @Test
    fun `标记总数不超十个`() {
        val many = (0 until 24).map { i ->
            GeodeticPosition.of(30.274100 + i * 0.00001, 120.155100 + i * 0.00001)
        }
        val labeled = many.take(4).map { AMapStatic.Marker(it, "C") }
        val url = AMapStatic.requestUrl(key, labeled, AMapStatic.Path(many))!!
        val points = url.substringAfter("&markers=").split("|").sumOf { it.substringAfter(":").split(";").size }
        assertEquals(AMapStatic.MAX_MARKERS, points, "markers 点数应正好夹在上限")
        assertTrue(url.length < 800, "URL 长 ${url.length}，没必要这么长")
    }

    @Test
    fun `取中间点不留首尾`() {
        val two = listOf(vehicle, dest)
        assertEquals(emptyList<com.carpet.satdemo.core.protocol.GeodeticPosition>(), AMapStatic.sample(two),
            "首尾留给带标签的起点/终点标记，不重复占配额")
        val many = (0 until 300).map { i -> GeodeticPosition.of(30.27 + i * 0.0001, 120.15 + i * 0.0001) }
        val picked = AMapStatic.sample(many)
        assertEquals(AMapStatic.MAX_BREADCRUMBS, picked.size)
        assertTrue(many.first() !in picked && many.last() !in picked, "首尾不该出现在小点里")
        assertEquals(3, AMapStatic.sample(many, 3).size)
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
