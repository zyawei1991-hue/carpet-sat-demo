package com.carpet.satdemo.app

import com.carpet.satdemo.core.protocol.GeodeticPosition
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 12-11「金茂大厦被导到大西北」那一跳的回归钉子。
 *
 * 语料是高德 inputtips 的真实形状：全国重名时它会把远处的同名 POI 排第一 ——
 * 这正是旧代码（geocode 取 geocodes[0]）踩的坑。这里钉住三件事：
 * ① 请求带 keywords + 当前定位（location，GCJ-02）；② 候选全收、坐标折回 WGS-84；
 * ③ [AMapInputTips.rankNearest] 把本地那条顶到第一，不管高德原本把它排第几。
 */
class AMapInputTipsTest {

    /** 用我们自己的正变换造 GCJ 串，语料自洽，不必手抄高德的坐标 */
    private fun gcj(latWgs: Double, lonWgs: Double): String {
        val p = AMapGeo.wgsToGcj(GeodeticPosition.of(latWgs, lonWgs))
        return "%.6f,%.6f".format(p.longitude.degrees, p.latitude.degrees)
    }

    /**
     * 三条候选：第一个是西北那座（高德按热度排前面），第二个才是杭州本地，
     * 第三个没坐标（高德偶尔把地址不全的 tip 的 location 写成 `[]`）——应被丢掉。
     */
    private fun body(farFirst: Boolean = true) = buildString {
        val far = """{"id":"B0FFAR","name":"金茂大厦","district":"陕西省西安市雁塔区","adcode":"610113","address":"科技路","location":"${gcj(34.2300, 108.9400)}"}"""
        val near = """{"id":"B0FFNEAR","name":"金茂大厦","district":"浙江省杭州市滨江区","adcode":"330108","address":"江南大道","location":"${gcj(30.2080, 120.2120)}"}"""
        val noLoc = """{"id":"B0FFNONE","name":"金茂大厦（无坐标）","district":[],"adcode":[],"address":[],"location":"[]"}"""
        val tips = if (farFirst) listOf(far, near, noLoc) else listOf(near, far, noLoc)
        append("""{"status":"1","count":"3","info":"OK","infocode":"10000","tips":[${tips.joinToString(",")}]}""")
    }

    private val hangzhou = GeodeticPosition.of(30.2741, 120.1551)

    @Test
    fun `请求带关键词和当前定位 定位是 GCJ-02 日志不漏 key`() {
        val url = AMapInputTips.requestUrl("KEYABC", "金茂大厦", originWgs = hangzhou)
        assertTrue(url.contains("keywords=%E9%87%91%E8%8C%82%E5%A4%A7%E5%8E%A6"))
        assertTrue("没带定位就没法按本市倾斜：$url", url.contains("&location="))
        assertTrue("location 应是 GCJ-02，别把 WGS 原文塞过去：$url",
            !url.contains("120.155100"))
        assertTrue(url.contains("key=KEYABC"))
        assertTrue(url.contains("offset=10"))
        assertFalse("日志行不该回显 key：${AMapInputTips.logLine("金茂大厦")}",
            AMapInputTips.logLine("金茂大厦").contains("KEYABC"))
    }

    @Test
    fun `城市名给了就带 city 参数`() {
        val url = AMapInputTips.requestUrl("KEYABC", "金茂大厦", city = "杭州", originWgs = hangzhou)
        assertTrue("city 要 urlencode：$url", url.contains("&city=%E6%9D%AD%E5%B7%9E"))
    }

    @Test
    fun `候选全收 坐标折回 WGS-84 无坐标的丢掉`() {
        val out = AMapInputTips.parse(body()) as AMapInputTips.Outcome.Ok
        assertEquals("无坐标那条不该进候选", 2, out.tips.size)
        assertEquals("金茂大厦", out.tips[0].name)
        assertEquals("浙江省杭州市滨江区", out.tips[1].district)
        // GCJ → WGS：纬度该被拉回一点，量级不能飞出去
        val nearLat = out.tips[1].position.latitude.degrees
        assertTrue("本地那条没折回 WGS-84：$nearLat", nearLat != 30.2080 && kotlin.math.abs(nearLat - 30.2080) < 0.05)
    }

    @Test
    fun `本市优先 把近的顶到第一 不管高德原序`() {
        // 高德把西安那条排第一（bug 现场就是这样），重排后杭州那条必须第一
        val parsed = AMapInputTips.parse(body(farFirst = true)) as AMapInputTips.Outcome.Ok
        val ranked = AMapInputTips.rankNearest(parsed.tips, hangzhou)
        assertEquals("还是把大西北那条当目的地了", "浙江省杭州市滨江区", ranked[0].district)
        assertEquals("西安那条应退到后面", "陕西省西安市雁塔区", ranked[1].district)
        val d0 = ranked[0].distanceM!!
        val d1 = ranked[1].distanceM!!
        assertTrue("近的反而标得更远：$d0 vs $d1", d0 < d1)
        assertTrue("本地距离量级不对：$d0", d0 < 30_000)
        assertTrue("西北那条应是千公里级：$d1", d1 > 1_000_000)
    }

    @Test
    fun `给的输入序本来就是本市优先 重排不该打乱`() {
        val parsed = AMapInputTips.parse(body(farFirst = false)) as AMapInputTips.Outcome.Ok
        val ranked = AMapInputTips.rankNearest(parsed.tips, hangzhou)
        assertEquals("浙江省杭州市滨江区", ranked[0].district)
    }

    @Test
    fun `没有定位时保持高德原序 距离留空不冒充零米`() {
        val parsed = AMapInputTips.parse(body(farFirst = true)) as AMapInputTips.Outcome.Ok
        val ranked = AMapInputTips.rankNearest(parsed.tips, null)
        assertEquals("没定位时不该自己重排", parsed.tips, ranked)
        assertNull("没定位就别标距离", ranked[0].distanceM)
    }

    @Test
    fun `空候选是找到了零条 和失败是两回事`() {
        val empty = """{"status":"1","count":"0","info":"OK","infocode":"10000","tips":[]}"""
        val out = AMapInputTips.parse(empty) as AMapInputTips.Outcome.Ok
        assertTrue(out.tips.isEmpty())

        val quota = """{"status":"0","info":"DAILY_REQUEST_OVER_QUOTA","infocode":"10003","tips":[]}"""
        val f = AMapInputTips.parse(quota) as AMapInputTips.Outcome.Failed
        assertEquals(AMapGeocode.Reason.DAILY_QUOTA, f.reason)
        assertTrue(f.message().contains("10003"))
    }

    @Test
    fun `候选展示不念出空数组字面量`() {
        val o = AMapInputTips.Outcome.Ok(listOf(
            AMapInputTips.Tip("金茂大厦", "[]", "世纪大道", "310115", hangzhou)
        ))
        val line = o.tips[0].display
        assertFalse("念出了方括号：$line", line.contains("[]"))
        assertTrue(line.contains("金茂大厦"))
    }
}
