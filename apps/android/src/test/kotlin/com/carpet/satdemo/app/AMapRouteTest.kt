package com.carpet.satdemo.app

import com.carpet.satdemo.core.protocol.GeodeticPosition
import com.carpet.satdemo.core.protocol.NavManeuver
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * 高德 Web 服务返回 → 我们结构的那层（`docs/AMAP-ROUTE-2026-11-30.md` §2、§3）。
 *
 * 语料是照官方文档那张动作表抄的，**不是凭印象编的**：文档列出的每一个词都要在这儿有归属，
 * 要么进映射表，要么进 `DELIBERATELY_UNMAPPED`。漏一个词不会编译错，只会在现场表现为
 * "那个路口屏上没换箭头" —— 那条 `全覆盖` 测试就是堵这个的。
 */
class AMapRouteTest {

    @Test
    fun `请求里必须带 extensions=all 和 strategy`() {
        val url = AMapRoute.requestUrl(
            key = "k",
            originWgs = GeodeticPosition.of(30.2741, 120.0857),
            destWgs = GeodeticPosition.of(30.2900, 120.1300),
        )
        assertTrue(url.startsWith(AMapRoute.HOST), url)
        assertTrue(url.contains("extensions=all"), "缺 extensions=all 时高德不返回 action 字段，屏上会永远喊直行")
        assertTrue(url.contains("strategy=${AMapRoute.DEFAULT_STRATEGY}"))
        assertTrue(url.contains("key=k"))
        // 坐标经度在前、小数不超过 6 位
        val origin = Regex("origin=([^&]+)").find(url)!!.groupValues[1]
        val (lonPart, latPart) = origin.split(',')
        assertTrue(lonPart.toDouble() > latPart.toDouble(), "origin 要经度在前，拿到的是 $origin")
        assertTrue(lonPart.substringAfter('.').length <= 6 && latPart.substringAfter('.').length <= 6)
    }

    /** key 不回显：日志那一行必须没有 query 尾巴 */
    @Test
    fun `日志行不许带出 key`() {
        val line = AMapRoute.logLine(
            GeodeticPosition.of(30.2741, 120.0857),
            GeodeticPosition.of(30.2900, 120.1300),
            strategy = 10,
        )
        assertFalse(line.contains("key="), line)
        assertTrue(line.contains("origin="))
    }

    /** 传进去的是 WGS-84，发出去的必须是 GCJ-02，否则整条路线偏几百米 */
    @Test
    fun `起终点在发问前转成高德坐标系`() {
        val wgs = GeodeticPosition.of(30.2741, 120.0857)
        val url = AMapRoute.requestUrl("k", wgs, GeodeticPosition.of(30.29, 120.13))
        val sent = Regex("origin=([^&]+)").find(url)!!.groupValues[1].split(',').map { it.toDouble() }
        val cosLat = kotlin.math.cos(Math.toRadians(wgs.latitude.degrees))
        val drift = kotlin.math.hypot(
            (sent[0] - wgs.longitude.degrees) * 111_320.0 * cosLat,
            (sent[1] - wgs.latitude.degrees) * 111_320.0,
        )
        assertTrue(drift > 100.0, "发出去的坐标和 WGS-84 只差 $drift 米，转换没生效")
    }

    @Test
    fun `polyline 按经度在前解析，抄反会整条线飞掉`() {
        val pts = AMapRoute.polylineToPath("120.085700,30.274100;120.086000,30.274200")
        assertEquals(2, pts.size)
        assertEquals(30.2741, pts[0].latitude.degrees, 1e-6)
        assertEquals(120.0857, pts[0].longitude.degrees, 1e-6)
        assertTrue(AMapRoute.polylineToPath(null).isEmpty())
        assertTrue(AMapRoute.polylineToPath("120.1;abc").isEmpty())
    }

    @Test
    fun `动作全集逐条有归属，新词不许落到没动作`() {
        // 文档里那 14 个主要动作
        DOCUMENTED_ACTION.forEach { a ->
            assertTrue(AMapRoute.hasVerdict(a, ""), "$a 没下判断")
        }
        DOCUMENTED_ASSISTANT.forEach { s ->
            assertTrue(AMapRoute.hasVerdict("", s), "$s 没下判断")
        }
        // 表外新词：宁可没有箭头，也不许画一个猜的。
        // 注意"直行 + 一个没见过的辅助词"仍然出直行 —— 主要动作那一列是已知的，不该被拖累成没箭头
        assertNull(AMapRoute.maneuverOf("未来某个新动作", ""))
        assertNull(AMapRoute.maneuverOf("", "未来某个新辅助动作"))
        assertFalse(AMapRoute.hasVerdict("未来某个新动作", ""), "表外新词必须显式表态，不许悄悄当成没动作")
        assertEquals(NavManeuver.straight, AMapRoute.maneuverOf("直行", "未来某个新辅助动作"))
    }

    @Test
    fun `对不上的词返回空而不是硬套一个箭头`() {
        AMapRoute.DELIBERATELY_UNMAPPED.forEach {
            assertNull(AMapRoute.maneuverOf(it, it), "$it 不该被映射成任何箭头")
        }
    }

    @Test
    fun `辅助动作更具体时以它为准`() {
        assertEquals(NavManeuver.on_ramp, AMapRoute.maneuverOf("直行", "进入匝道"))
        assertEquals(NavManeuver.toll_gate, AMapRoute.maneuverOf("直行", "到达收费站"))
        assertEquals(NavManeuver.destination, AMapRoute.maneuverOf("无基本导航动作", "到达目的地的"))
        assertEquals(NavManeuver.turn_left, AMapRoute.maneuverOf("左转", ""))
        assertEquals(NavManeuver.roundabout_exit, AMapRoute.maneuverOf("离开环岛", ""))
    }

    private fun body(stepsJson: String, distance: String = "3860") =
        """{"status":"1","info":"OK","infocode":"10000","count":"1","route":{
           "origin":"120.0857,30.2741","destination":"120.13,30.29","paths":[
           {"distance":"$distance","duration":"660","strategy":"10","restriction":"0",
            "toll_distance":"0","traffic_lights":"8","steps":[$stepsJson]}]}}"""

    private val stepOne = """{"instruction":"沿文一西路行驶500米右转","orientation":"东","road":"文一西路",
        "distance":"500","polyline":"120.085700,30.274100;120.090700,30.274100",
        "action":"右转","assistant_action":"","tolls":"0","toll_distance":"0","toll_road":""}"""

    @Test
    fun `正常一条路线`() {
        val out = AMapRoute.parse(body(stepOne))
        assertTrue(out is AMapRoute.Outcome.Ok, out.message())
        val r = (out as AMapRoute.Outcome.Ok).route
        assertEquals(1, r.steps.size)
        assertEquals(500, r.steps[0].lenM)
        assertEquals("文一西路", r.steps[0].road)
        assertEquals(NavManeuver.turn_right, r.steps[0].maneuver)
        assertEquals(3860, r.totalM)
        assertEquals(660L, r.etaSec)
        assertEquals(1, r.candidates)
        assertEquals(2, r.polyline.size)
        assertEquals(listOf(0), r.stepStartIndex)
    }

    /** 高德给路名时偶尔塞空串或字面 "[]"，都当没路名，不许在卡上印出方括号 */
    @Test
    fun `路名为空或字面中括号都算没有`() {
        val out = AMapRoute.parse(
            body(stepOne.replace("\"road\":\"文一西路\"", "\"road\":\"[]\"")),
        ) as AMapRoute.Outcome.Ok
        assertNull(out.route.steps[0].road)
    }

    @Test
    fun `多条路线时取第一条并把条数留在结构里`() {
        val two = """{"status":"1","infocode":"10000","route":{"paths":[
            {"distance":"1000","duration":"120","steps":[$stepOne]},
            {"distance":"1200","duration":"100","steps":[$stepOne]}]}}"""
        val r = (AMapRoute.parse(two) as AMapRoute.Outcome.Ok).route
        assertEquals(1000, r.totalM)
        assertEquals(2, r.candidates)
    }

    @Test
    fun `失败原因六张脸各说各话`() {
        val lines = listOf(
            AMapRoute.Reason.INVALID_KEY, AMapRoute.Reason.DAILY_QUOTA, AMapRoute.Reason.QPS_LIMIT,
            AMapRoute.Reason.NO_ROUTE, AMapRoute.Reason.STEPS_EMPTY, AMapRoute.Reason.NETWORK,
            AMapRoute.Reason.NO_KEY, AMapRoute.Reason.BAD_JSON,
        ).map { it.line() }
        assertEquals(lines.size, lines.toSet().size, "有两张脸念的是同一句话")

        fun fail(json: String) = (AMapRoute.parse(json) as AMapRoute.Outcome.Failed).reason
        assertEquals(
            AMapRoute.Reason.INVALID_KEY,
            fail("""{"status":"0","info":"INVALID_USER_KEY","infocode":"10001"}"""),
        )
        assertEquals(
            AMapRoute.Reason.DAILY_QUOTA,
            fail("""{"status":"0","info":"DAILY_QUERY_OVER_LIMIT","infocode":"10003"}"""),
        )
        assertEquals(
            AMapRoute.Reason.NO_ROUTE,
            fail("""{"status":"1","infocode":"10000","route":{"paths":[]}}"""),
        )
        assertEquals(
            AMapRoute.Reason.STEPS_EMPTY,
            fail(body("")),
        )
        assertEquals(AMapRoute.Reason.BAD_JSON, fail("<html>网关挂了</html>"))
    }

    /** key 无效这一档必须把"是不是建成了 Android 平台的 key"说出来，这是 owner 第一次最容易犯的错 */
    @Test
    fun `key 无效那句要指到下一步`() {
        assertTrue(AMapRoute.Reason.INVALID_KEY.line().contains("Android 平台"))
        assertTrue(AMapRoute.Reason.NO_KEY.line().contains("amap.key"))
        assertTrue(AMapRoute.Reason.STEPS_EMPTY.line().contains("extensions=all"))
    }

    @Test
    fun `环岛出口号从辅助动作里抽`() {
        val out = AMapRoute.parse(
            body(stepOne.replace("\"action\":\"右转\"", "\"action\":\"离开环岛\"")
                .replace("\"assistant_action\":\"\"", "\"assistant_action\":\"到达复杂路口，走右边第二出口\"")),
        ) as AMapRoute.Outcome.Ok
        assertEquals(NavManeuver.roundabout_exit, out.route.steps[0].maneuver)
        assertEquals(2, out.route.steps[0].exitNo)
        assertNotNull(out.route.steps[0].instruction)
    }

    /** 段型：匝道/环岛要用屏上区分得开的样式，其余走主路 */
    @Test
    fun `段型跟着动作走`() {
        val out = AMapRoute.parse(
            body(stepOne.replace("\"action\":\"右转\"", "\"action\":\"直行\"")
                .replace("\"assistant_action\":\"\"", "\"assistant_action\":\"进入匝道\"")),
        ) as AMapRoute.Outcome.Ok
        assertEquals(com.carpet.satdemo.core.nav.NavShapes.TYPE_RAMP, out.route.steps[0].segType)
    }

    companion object {
        /** 官方文档「驾车·主要动作列表」14 项原文 */
        val DOCUMENTED_ACTION = listOf(
            "无基本导航动作", "左转", "右转", "向左前方行驶", "向右前方行驶", "向左后方行驶",
            "向右后方行驶", "左转调头", "直行", "靠左", "靠右", "进入环岛", "离开环岛", "减速行驶",
        )

        /** 「驾车·辅助动作列表」原文（复杂路口那十档合并成两档代表，其余逐条） */
        val DOCUMENTED_ASSISTANT = listOf(
            "无辅助导航动作", "进入主路", "进入辅路", "进入高速", "进入匝道", "进入隧道",
            "进入中间岔道", "进入右岔路", "进入左岔路", "进入右转专用道", "进入左转专用道",
            "进入中间道路", "进入右侧道路", "进入左侧道路", "靠右行驶进入辅路", "靠左行驶进入辅路",
            "靠右行驶进入主路", "靠左行驶进入主路", "靠右行驶进入右转专用道", "进入轮渡", "驶离轮渡",
            "沿当前道路行驶", "沿辅路行驶", "沿主路行驶", "到达出口", "到达服务区", "到达收费站",
            "到达途经地", "到达目的地的", "绕环岛左转", "绕环岛右转", "绕环岛直行", "绕环岛调头",
            "小环岛不数出口", "到达复杂路口，走右边第一出口", "到达复杂路口，走左边第五出口",
            "进入调头专用路",
        )
    }
}
