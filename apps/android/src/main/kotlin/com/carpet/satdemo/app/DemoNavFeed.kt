package com.carpet.satdemo.app

import com.carpet.satdemo.core.nav.NavPoint
import com.carpet.satdemo.core.nav.NavReading
import com.carpet.satdemo.core.nav.NavShapes
import com.carpet.satdemo.core.protocol.GeodeticPosition
import com.carpet.satdemo.core.protocol.NavManeuver
import com.carpet.satdemo.core.protocol.ScreenMessage
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * 导航副屏的演示路线源（SDK 适配器的替身）。
 *
 * 真机那一层是高德 `onNaviInfoUpdate` 往 [NavReading] 里填数（`docs/APP-CHANGES-2026-11-25-nav-screen.md` §3.1，
 * 要 key，出包时不配）；这里用一条**写死的杭州西路网格**顶同一位置，让整条链路
 * ——`NavGuide` 归一化、抢拍、`nav_shape` 分帧、屏页渲染——在没有 key 的包上就能验收。
 *
 * **它是演示数据，但帧不是假的**：每一拍都走 [NavReading] → `NavGuide.onReading` 那条真路，
 * 屏上收到的 `state.nav` 和接了高德之后逐字段同形。界面上挂着「演示路线」，不许装作真导航（不假造）。
 */
class DemoNavFeed(
    override val anchor: GeodeticPosition,
    override val shapeId: String,
    private val speedMps: Double = SPEED_MPS,
) : NavFeed {
    /** 一段路：航向（罗盘度）、长度、进入这一段要做的动作、路名、段类型 */
    data class Leg(
        val headingDeg: Double,
        val lenM: Int,
        val manOnEnter: NavManeuver,
        val road: String,
        val type: Int,
    )

    private var distM = 0.0
    override var arrived = false
        private set

    override val totalM: Int get() = routeTotalM()

    override val totalSec: Long get() = (routeTotalM() / speedMps).roundToInt().toLong()

    override val sourceNote: String get() = "演示路线：" + routeNote()

    /** 沿路线走到哪了（米）。测试和进度显示都读这个，不再各算一遍 */
    val traveledM: Double get() = distM

    /**
     * 已走过 distM 的那一拍的 SDK 读数。**纯函数**：同一个里程永远同一读数，
     * 抢拍/归一化的历史都归 NavGuide，这一层只管"路上现在看到什么"。
     */
    fun reading(distM: Double = this.distM): NavReading {
        val d = distM.coerceIn(0.0, totalM.toDouble())
        var i = 0
        var legStart = 0
        for (leg in LEGS) {
            if (d < legStart + leg.lenM || i == LEGS.lastIndex) break
            legStart += leg.lenM
            i++
        }
        val leg = LEGS[i]
        val remainInLeg = (legStart + leg.lenM - d).coerceAtLeast(0.0)
        val last = i == LEGS.lastIndex
        val man = if (last) NavManeuver.destination else LEGS[i + 1].manOnEnter
        val road = if (last) leg.road else LEGS[i + 1].road
        val remainRoute = totalM - d
        return NavReading(
            maneuver = man,
            // SDK 口径：米、向上取整 —— 剩 30.4 米报 31 会拖慢"即刻"那一档，报 30 才是屏上的分档点
            segDistM = ceil(remainInLeg).roundToInt(),
            nextManeuver = if (last || i + 2 > LEGS.lastIndex) NavManeuver.none else LEGS[i + 2].manOnEnter,
            nextSegDistM = if (last || i + 2 > LEGS.lastIndex) 0
                else (remainInLeg + LEGS[i + 1].lenM).roundToInt(),
            routeRemainM = remainRoute.roundToInt(),
            etaSec = (remainRoute / speedMps).toLong(),
            speedKmh = (speedMps * 3.6).roundToInt(),
            headingDeg = leg.headingDeg,
            road = road,
            shapeId = shapeId,
            arrived = arrived,
        )
    }

    /** 每拍调用一次：车往前开 speed×dt，返回这一拍的读数；到终点后置 arrived */
    override fun tick(dtSec: Double): NavReading {
        if (arrived) return reading()
        distM += speedMps * dtSec
        if (distM >= totalM) {
            distM = totalM.toDouble()
            arrived = true
        }
        return reading()
    }

    /** 路线折线（经纬度）。锚点起步，逐段按航向推进，每 [SAMPLE_M] 米一个点、路口顶点必留 */
    val routePath: List<GeodeticPosition> by lazy {
        val out = ArrayList<GeodeticPosition>(LEGS.sumOf { it.lenM / SAMPLE_M } + LEGS.size + 1)
        out += anchor
        var east = 0.0
        var north = 0.0
        for (leg in LEGS) {
            val rad = Math.toRadians(leg.headingDeg)
            var walked = 0.0
            while (walked < leg.lenM) {
                val step = minOf(SAMPLE_M.toDouble(), leg.lenM - walked)
                east += step * sin(rad)
                north += step * cos(rad)
                walked += step
                out += offset(east, north)
            }
        }
        out
    }

    /** `nav_shape` 的载荷：锚点 ENU 投影。超 int16 或超点数上限会得空表，调用方照实报 */
    override val shapePoints: List<NavPoint> by lazy {
        NavShapes.project(anchor, routePath, LEGS.flatMap { leg -> List(pointsPerLeg(leg.lenM)) { leg.type } })
    }

    override fun shapeMessages(tsMs: Long): List<ScreenMessage> =
        NavShapes.commands(shapeId, anchor, shapePoints, tsMs)

    private fun pointsPerLeg(lenM: Int) = ceil(lenM / SAMPLE_M.toDouble()).roundToInt()

    /** 平面米制偏移 → 经纬度（和 NavShapes.project 同一个球近似，方向相反） */
    private fun offset(eastM: Double, northM: Double): GeodeticPosition {
        val cosLat = cos(Math.toRadians(anchor.latitude.degrees))
        return GeodeticPosition.of(
            anchor.latitude.degrees + northM / METERS_PER_DEG,
            anchor.longitude.degrees + eastM / (METERS_PER_DEG * cosLat),
        )
    }

    companion object {
        /** 采样步长。屏那圈 240px 装 500 米，10 米一个点已经细到画不出区别 */
        const val SAMPLE_M = 10
        private const val METERS_PER_DEG = 111_320.0

        /** 演示车速：40 km/h，市区均速。界面那一句"约几分几秒"和走表用的是同一个数 */
        const val SPEED_MPS = 11.1

        /** 全程长度。**界面上那一行读这个**，别在卡片里再手写一遍公里数 —— 改了 LEGS 而文案没跟着改，就是两侧各说各话 */
        fun routeTotalM(): Int = LEGS.sumOf { it.lenM }

        /**
         * 那句"这是演示的"的话术。**日志和卡片都读它**，公里数从 [routeTotalM] 现算 ——
         * 手写一个 3.8 而 LEGS 改了，就是两侧各说各话（`AppRuntime` 里原来那份 const 就是这么个隐患）。
         */
        fun routeNote(): String =
            "路线是编的演示折线（杭州文一西路一带 ${"%.1f".format(routeTotalM() / 1000.0)} km），" +
                "不是真路况；指引与几何帧的格式和接了高德之后完全一致"

        /**
         * 演示路线：一条 3.8 km 的西湖周边折线，六个路口覆盖直行/右转/左转/微左/匝道五档，
         * 最后一段挂 destination。路名是这一带真有的路 —— 但**路线是编的**，卡片上必须写「演示路线」。
         */
        val LEGS = listOf(
            Leg(0.0, 650, NavManeuver.straight, "紫金港北路", NavShapes.TYPE_MAIN),
            Leg(90.0, 500, NavManeuver.turn_right, "文一西路", NavShapes.TYPE_MAIN),
            Leg(90.0, 450, NavManeuver.straight, "文一西路", NavShapes.TYPE_MAIN),
            Leg(60.0, 520, NavManeuver.slight_right, "天目山路匝道", NavShapes.TYPE_RAMP),
            Leg(60.0, 700, NavManeuver.straight, "天目山路", NavShapes.TYPE_MAIN),
            Leg(0.0, 480, NavManeuver.turn_left, "教工路", NavShapes.TYPE_MAIN),
            Leg(325.0, 300, NavManeuver.slight_left, "教工路", NavShapes.TYPE_MAIN),
            Leg(325.0, 260, NavManeuver.destination, "终点 · 演示停车场", NavShapes.TYPE_MAIN),
        )
    }
}
