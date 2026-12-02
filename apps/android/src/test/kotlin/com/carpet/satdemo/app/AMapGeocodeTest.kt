package com.carpet.satdemo.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「怎么输入我的目的地」那一条的另一半：地址要变成一个点，而失败必须分得清是哪种失败。
 *
 * 语料是高德地理编码的真实形状（不是我们编的字段名）。坐标系那一跳单独钉：
 * 高德回的 `location` 是 GCJ-02，不折回 WGS-84 就整条路线偏出去几十米，而接口照样返回成功 ——
 * 这种"看起来正常但不对"最难在现场被发现。
 */
class AMapGeocodeTest {

    private val okBody = """
        {"status":"1","count":"1","info":"OK","infocode":"10000","geocodes":[
          {"formatted_address":"中东路111号","country":"中国","province":"上海市","city":"[]",
           "district":"黄浦区","adcode":"310101","citycode":"021","level":"兴趣点",
           "location":"121.473701,31.230416","precise":"1","building":"[]","number":"111"}]}
    """.trimIndent()

    @Test
    fun `地理编码回来的点会折回 WGS-84，地址用高德那一行说`() {
        val out = AMapGeocode.parse(okBody)
        assertTrue("解析失败了：${(out as? AMapGeocode.Outcome.Failed)?.reason}", out is AMapGeocode.Outcome.Ok)
        val ok = out as AMapGeocode.Outcome.Ok
        assertEquals("中东路111号", ok.display)
        // GCJ-02 → WGS-84 在上海这一带差 0.001~0.01 度量级：既不等于原值，也不许飞出去
        val lat = ok.position.latitude.degrees
        val lon = ok.position.longitude.degrees
        assertTrue("纬度没折回来：$lat", lat != 31.230416 && kotlin.math.abs(lat - 31.230416) < 0.05)
        assertTrue("经度没折回来：$lon", lon != 121.473701 && kotlin.math.abs(lon - 121.473701) < 0.05)
    }

    @Test
    fun `city 那个空数组字面量不许被当成城市名念出来`() {
        // 高德把空值序列化成 "[]"，直接拼会念成"上海市[]黄浦区"
        val out = AMapGeocode.parse(okBody.replace("\"formatted_address\":\"中东路111号\",", "")) as AMapGeocode.Outcome.Ok
        assertFalse("地址里混进了空数组字面量：${out.display}", out.display.contains("[]"))
        assertTrue(out.display.contains("上海市"))
    }

    @Test
    fun `查不到地址和算不出路线是两种病`() {
        val empty = """{"status":"1","count":"0","info":"OK","infocode":"10000","geocodes":[]}"""
        val f = AMapGeocode.parse(empty) as AMapGeocode.Outcome.Failed
        assertEquals(AMapGeocode.Reason.NOT_FOUND, f.reason)
        assertTrue(f.message().contains("写全一点"))

        val quota = """{"status":"0","info":"DAILY_REQUEST_OVER_QUOTA","infocode":"10003","geocodes":[]}"""
        val q = AMapGeocode.parse(quota) as AMapGeocode.Outcome.Failed
        assertEquals(AMapGeocode.Reason.DAILY_QUOTA, q.reason)
        assertTrue(q.message().contains("10003"))
    }

    @Test
    fun `每一档失败说的下一步都不一样`() {
        val lines = AMapGeocode.Reason.values().map { it.line("x", "9") }
        assertEquals("有两档说同一句话，现场就分不出下一步", lines.size, lines.toSet().size)
    }

    @Test
    fun `地址会 urlencode，日志行里不许出现 key`() {
        val url = AMapGeocode.requestUrl("KEYABC", "上海 世纪大道 100 号")
        assertTrue("中文没编码，URL 带不上去：$url", !url.contains('上') && url.contains("%E4%B8%8A%E6%B5%B7"))
        assertTrue(url.contains("key=KEYABC"))
        assertFalse(AMapGeocode.logLine("上海 世纪大道 100 号").contains("key"))
    }
}
