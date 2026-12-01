package com.carpet.satdemo.app

import com.carpet.satdemo.core.protocol.GeodeticPosition
import com.carpet.satdemo.core.protocol.NavManeuver
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * 高德那条折线 → [NavReading] 的投影层（`docs/AMAP-ROUTE-2026-11-30.md` §1、§4）。
 *
 * 这一层最容易错的不是算术，是**坐标系**：折线没折回 WGS-84 时，车明明在路上，
 * 投影却说偏航 500 米；反过来说，"偏航"这一格只要出现，就是偏移没做的证据 ——
 * 所以 [坐标系的证据] 那条测试盯着的是"同一辆车不该报偏航"，而不是某个里程数。
 */
class RouteNavFeedTest {

    private val originWgs = GeodeticPosition.of(30.274100, 120.155100)

    /** 一段向东 ~385 m、一段向北 ~100 m 的两步路线。**喂的是高德那种经度在前的 GCJ-02 原文** */
    private val route: PlannedRoute = AMapRoute.parse(
        """{"status":"1","infocode":"10000","route":{"paths":[{
            "distance":"485","duration":"120","strategy":"10","restriction":"0","toll_distance":"0",
            "steps":[
              {"instruction":"沿文一西路行驶385米,右转","orientation":"东","road":"文一西路",
               "distance":"385","action":"右转","assistant_action":"",
               "polyline":"${gcj(120.155100, 30.274100)};${gcj(120.159100, 30.274100)}"},
              {"instruction":"沿教工路行驶100米,到达目的地","orientation":"北","road":"教工路",
               "distance":"100","action":"无基本导航动作","assistant_action":"到达目的地",
               "polyline":"${gcj(120.159100, 30.274100)};${gcj(120.159100, 30.275000)}"}
            ]}]}}""",
    ).let { (it as AMapRoute.Outcome.Ok).route }

    private fun feed(): RouteNavFeed = RouteNavFeed(originWgs, "route-t", route)

    private fun gcj(lon: Double, lat: Double): String {
        val g = AMapGeo.wgsToGcj(GeodeticPosition.of(lat, lon))
        return "%.6f,%.6f".format(g.longitude.degrees, g.latitude.degrees)
    }

    /** 向东 0.0020° ≈ 192 m：还在第一段正中，该报"右转 + 剩一半" */
    @Test
    fun `定位贴到折线上报的是当前那一段的动作与剩余`() {
        val f = feed()
        f.onPosition(GeodeticPosition.of(30.274100, 120.157100))
        val r = f.tick(1.0)
        assertEquals(NavManeuver.turn_right, r.maneuver)
        assertTrue(r.segDistM in 150..235, "segDistM=${r.segDistM}，应在 385 米那一半左右")
        assertFalse(r.yawing, "同一辆车在路上却报偏航 = 折线没折回 WGS-84")
        assertFalse(r.lowConfidence)
        assertEquals("route-t", r.shapeId)
        assertTrue(r.routeRemainM in 250..340, "routeRemainM=${r.routeRemainM}")
    }

    /** 车跑到旁边那条街上（横向 1 km）：这一拍必须偏航，不能继续念旧路线的"前方右转" */
    @Test
    fun `离开折线超过阈值就报偏航`() {
        val f = feed()
        f.onPosition(GeodeticPosition.of(30.284100, 120.165100))
        assertTrue(f.tick(1.0).yawing)
    }

    /**
     * 没有定位的几拍：读数继续往前走（推算），但整行标着"置信度低"、屏上距离打杠。
     * 宁可打杠也不许拿上一个值续着显示 —— 那是 `sat.module_ok` 那一档的错形。
     */
    @Test
    fun `没有定位时改推算并明说`() {
        val f = feed()
        val r = f.tick(1.0)
        assertTrue(r.lowConfidence)
        assertTrue(r.inTunnel, "推算 = 位置不是量出来的，屏上那一格要标出来")
        val before = r.routeRemainM
        val after = f.tick(1.0).routeRemainM
        assertTrue(after < before, "推算那几拍里程得往前走：before=$before after=$after")
    }

    /** 走完最后 20 米就到站；最后一段高德给的是"无基本导航动作"，那一格由 destination 顶替 */
    @Test
    fun `到终点那一站报到达而不是直行`() {
        val f = feed()
        f.onPosition(GeodeticPosition.of(30.274990, 120.159100))
        val r = f.tick(1.0)
        assertTrue(f.arrived, "剩下 ${r.routeRemainM} 米该判到站")
        assertTrue(r.arrived)
        assertEquals(NavManeuver.destination, r.maneuver)
    }

    /** 坐标系的证据：折线在源里已经是 WGS-84，锚点即起点，全长与高德报的米数对得上 */
    @Test
    fun `几何留在 WGS-84 且长度与算路一致`() {
        val f = feed()
        val pts = f.shapePoints
        assertTrue(pts.isNotEmpty(), "高德一条 485 米的路线不该被丢掉")
        val straight = kotlin.math.hypot(pts.last().eastM.toDouble(), pts.last().northM.toDouble())
        // 折线是"先东后北"，末点到锚点的直线 = 385/100 那条直角三角形的斜边
        assertTrue(straight in 340.0..440.0, "直线距离=$straight，说明几何被 GCJ 偏移拧了或坐标系抄反")
        assertEquals(485, f.totalM)
        assertEquals(120L, f.totalSec)
    }
}
