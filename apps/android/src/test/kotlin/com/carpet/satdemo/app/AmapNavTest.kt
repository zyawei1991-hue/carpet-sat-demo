package com.carpet.satdemo.app

import com.carpet.satdemo.core.protocol.GeodeticPosition
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 高德导航 URI 这两段是**照文档写的，没在真机装过高德**（这台发布机没连手机）。
 * 所以钉的是形状与坐标系口径，不是"高德一定会照这个画"—— 后者要 owner 现场按一次才算称过。
 */
class AmapNavTest {
    // 上海徐汇一个点（和数字钥匙那台设备的定位同一带），WGS-84
    private val wgs = GeodeticPosition.of(31.166096, 121.395203)

    @Test
    fun `native url is gcj zero-dev and carries no key`() {
        val url = AmapNav.nativeUrl(wgs)
        assertTrue(url, url.startsWith("androidamap://navi?sourceApplication=carpet-satdemo&"))
        assertTrue(url, url.contains("dev=0"))
        assertTrue(url, url.contains("style=2"))
        assertFalse(url, url.contains("key="))

        val gcj = AMapGeo.wgsToGcj(wgs)
        val lat = Regex("lat=([\\d.]+)").find(url)!!.groupValues[1].toDouble()
        val lon = Regex("lon=([\\d.]+)").find(url)!!.groupValues[1].toDouble()
        // 偏移量本身就是"有没有转换"的证据：这一带 GCJ 与 WGS 差百米量级，不该小于 0.0002 度
        assertTrue("没做 WGS→GCJ", kotlin.math.abs(lat - gcj.latitude.degrees) < 1e-6)
        assertTrue(kotlin.math.abs(lon - gcj.longitude.degrees) < 1e-6)
        assertTrue(kotlin.math.abs(lat - wgs.latitude.degrees) > 0.0002)
    }

    @Test
    fun `web url orders lon lat name and asks for native`() {
        val url = AmapNav.webUrl(wgs, "公司（临时）")
        assertTrue(url, url.startsWith("https://uri.amap.com/navigation?to="))
        assertTrue(url, url.contains("mode=car"))
        assertTrue(url, url.contains("coordinate=gaode"))
        assertTrue(url, url.contains("callnative=1"))
        assertFalse(url, url.contains("key="))
        val to = Regex("to=([^&]+)").find(url)!!.groupValues[1]
        val parts = to.split(',')
        assertEquals(to, 3, parts.size)
        val lon = parts[0].toDouble()
        val lat = parts[1].toDouble()
        val gcj = AMapGeo.wgsToGcj(wgs)
        assertTrue("to 里必须是 经度,纬度 而不是反过来", lon > lat)
        assertEquals(gcj.longitude.degrees, lon, 1e-6)
        assertEquals(gcj.latitude.degrees, lat, 1e-6)
        assertFalse("名称要编码，裸括号会截断 query", parts[2].contains("（"))
        assertTrue(parts[2], parts[2].contains("%E5%85%AC%E5%8F%B8"))
    }

    @Test
    fun `blank name falls back to a placeholder instead of an empty to field`() {
        val to = Regex("to=([^&]+)").find(AmapNav.webUrl(wgs, "   "))!!.groupValues[1]
        assertEquals(to.split(',')[2], "%E7%9B%AE%E7%9A%84%E5%9C%B0")
    }

    @Test
    fun `log line keeps four decimals but never the destination name`() {
        val line = AmapNav.logLine(wgs)
        assertTrue(line, line.startsWith("amap nav "))
        assertFalse(line, line.contains("http"))
        val coords = line.removePrefix("amap nav ")
        // 两位各 4 位小数（约 11 米，够现场对一眼），且整行只有这一对数字
        assertTrue(line, Regex("""^-?\d+\.\d{4},-?\d+\.\d{4}${'$'}""").matches(coords))
        assertEquals(line, 2, line.count { it == '.' })
    }
}
