package com.carpet.satdemo.app

import com.carpet.satdemo.core.nav.NavPoint
import com.carpet.satdemo.core.nav.NavReading
import com.carpet.satdemo.core.nav.NavShapes
import com.carpet.satdemo.core.protocol.GeodeticPosition
import com.carpet.satdemo.core.protocol.NavManeuver
import com.carpet.satdemo.core.protocol.ScreenMessage
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * 高德算出来的那条路线 → [NavReading]（`docs/AMAP-ROUTE-2026-11-30.md` §1、§4）。
 *
 * 它顶的是 [DemoNavFeed] 的位置：真机没有导航 SDK 的 `onNaviInfoUpdate`，
 * 只有"一条算好的折线 + 每拍的 GPS"。所以这一层的正事是**把车贴到折线上**：
 * 投影出里程，再从里程反出走到的那一段（step），读出该报的动作。
 *
 * **折线在拿到那一刻就整体折回 WGS-84**（[AMapGeo.gcjToWgs]），之后全程一个坐标系。
 * §4.2 原写的是"两处转"（发请求前、投影前各转一次），这里收成"一处转"：
 * 折线转成 WGS-84 之后，GPS 原始值直接投影即可，少一次每拍偏移、也少一处能写错的方向。
 * 代价是近似反向的 <1 m 残差进了几何本身 —— 相对 10 米的采样步长可以忽略，
 * 换来的是**协议、缓存、屏侧看到的坐标一律 WGS-84，GCJ-02 永不外溢**。
 */
class RouteNavFeed(
    override val anchor: GeodeticPosition,
    override val shapeId: String,
    private val route: PlannedRoute,
) : NavFeed {

    /** 折线（WGS-84）。空表时整轮只剩指引、没有底图，[shapePoints] 那一条会照实说 */
    private val path: List<GeodeticPosition> = route.polyline.map { AMapGeo.gcjToWgs(it) }

    private val eastD = DoubleArray(path.size)
    private val northD = DoubleArray(path.size)
    private val cumM = DoubleArray(path.size)

    /** 每个 step 的起点在折线上的里程 */
    private val stepStartM: List<Double>

    init {
        val cosLat = cos(Math.toRadians(anchor.latitude.degrees))
        for (i in path.indices) {
            eastD[i] = (path[i].longitude.degrees - anchor.longitude.degrees) * METERS_PER_DEG * cosLat
            northD[i] = (path[i].latitude.degrees - anchor.latitude.degrees) * METERS_PER_DEG
            if (i > 0) cumM[i] = cumM[i - 1] + hypot(eastD[i] - eastD[i - 1], northD[i] - northD[i - 1])
        }
        stepStartM = route.stepStartIndex.map { cumM[it.coerceIn(0, cumM.lastIndex)] }
    }

    private var distM = 0.0
    private var speedKmh = 0.0
    private var lastFixMs = 0L
    private var lastFixDistM = 0.0

    /** 这一拍的读数有没有定位撑着。没有就是推算 —— [NavReading.lowConfidence] 与 inTunnel 都读它 */
    private var freshFix = false

    /** 贴不住折线了（走错路、或折线本身算错），要报偏航 */
    private var yawing = false

    override var arrived = false
        private set

    override val totalM: Int get() = route.totalM

    override val totalSec: Long get() = route.etaSec

    override val sourceNote: String
        get() = "高德路线：${route.steps.firstOrNull()?.road ?: "起点"} → " +
            "${route.steps.lastOrNull()?.road?.takeUnless { it.isBlank() } ?: "终点"}，全程 $totalM 米"

    override val shapePoints: List<NavPoint>
        get() = if (path.size < 2) emptyList() else NavShapes.project(anchor, display.first, display.second)

    /**
     * 发给屏的那条线：整条折线抽稀到 [NavShapes.MAX_POINTS] 以内，**段顶点必留**。
     *
     * 投影用全量 [path]（要贴得准），发屏用这一份（屏装不下更多）：240 px 里 500 米压成一条线，
     * 几千个点画出来和一两百个没区别，却会把整轮的几何挤成几十帧。
     * 超 int16 范围（约 32 km 跨度）时 `NavShapes.project` 照设计返回空表 —— 那一轮只剩指引，
     * 卡上会写"一个点都没生成"，不是画半条。
     */
    private val display: Pair<List<GeodeticPosition>, List<Int>> by lazy {
        val types = route.segTypes
        if (path.size <= NavShapes.MAX_POINTS) path to types else {
            val stride = ceil(path.size / NavShapes.MAX_POINTS.toDouble()).roundToInt().coerceAtLeast(2)
            val keep = sortedSetOf<Int>()
            route.steps.forEachIndexed { i, s ->
                val start = route.stepStartIndex[i]
                keep += start
                keep += (start + s.path.size - 1).coerceAtMost(path.lastIndex)
            }
            for (j in 0 until path.size step stride) keep += j
            keep += path.lastIndex
            keep.toList().let { it.map { k -> path[k] } to it.map { k -> types[k] } }
        }
    }

    override fun shapeMessages(tsMs: Long): List<ScreenMessage> =
        NavShapes.commands(shapeId, anchor, shapePoints, tsMs)

    override fun onPosition(pos: GeodeticPosition?) {
        if (path.size < 2 || pos == null) {
            freshFix = false
            return
        }
        val cosLat = cos(Math.toRadians(anchor.latitude.degrees))
        val pe = (pos.longitude.degrees - anchor.longitude.degrees) * METERS_PER_DEG * cosLat
        val pn = (pos.latitude.degrees - anchor.latitude.degrees) * METERS_PER_DEG
        var bestSq = Double.MAX_VALUE
        var bestM = 0.0
        for (i in 0 until path.size - 1) {
            val bx = eastD[i + 1] - eastD[i]
            val by = northD[i + 1] - northD[i]
            val px = pe - eastD[i]
            val py = pn - northD[i]
            val seg2 = bx * bx + by * by
            val t = if (seg2 <= 0.0) 0.0 else ((px * bx + py * by) / seg2).coerceIn(0.0, 1.0)
            val dx = px - t * bx
            val dy = py - t * by
            val d2 = dx * dx + dy * dy
            if (d2 < bestSq) {
                bestSq = d2
                bestM = cumM[i] + t * sqrt(seg2)
            }
        }
        val now = System.currentTimeMillis()
        val dt = (now - lastFixMs) / 1000.0
        // 只认往前走的速度：投影点会小幅抖动，倒着算会把车速算成负数
        if (lastFixMs != 0L && dt > 0.2) speedKmh = ((bestM - lastFixDistM).coerceAtLeast(0.0) / dt) * 3.6
        lastFixMs = now
        lastFixDistM = bestM
        distM = bestM
        freshFix = true
        yawing = sqrt(bestSq) > YAW_M
        // 偏航中不许判到站：投影被夹在折线端点上，`totalM - distM` 会假得像"只剩几米"。
        // 车在线外 700 公里时报"到站"，比报"偏航"更糟 —— 屏和语音都跟着收工，人还在找车位
        if (!yawing && route.totalM - distM <= ARRIVE_M) arrived = true
    }

    /** 每拍：有定位就以上一次投影为准，没定位就按 [DEAD_SPEED_MPS] 推算着往前走 */
    override fun tick(dtSec: Double): NavReading {
        if (!arrived) {
            val fixAgeSec = if (lastFixMs == 0L) Double.POSITIVE_INFINITY else
                (System.currentTimeMillis() - lastFixMs) / 1000.0
            if (fixAgeSec > STALE_FIX_SEC) {
                distM = (distM + DEAD_SPEED_MPS * dtSec).coerceAtMost(route.totalM.toDouble())
                freshFix = false
                if (!yawing && route.totalM - distM <= ARRIVE_M) arrived = true
            }
        }
        return reading()
    }

    private fun reading(): NavReading {
        val d = distM.coerceIn(0.0, route.totalM.toDouble())
        val i = stepStartM.indexOfLast { it <= d }.coerceAtLeast(0)
        val step = route.steps[i]
        val stepEnd = if (i + 1 < stepStartM.size) stepStartM[i + 1] else route.totalM.toDouble()
        val remainInStep = (stepEnd - d).coerceAtLeast(0.0)
        val last = i == route.steps.lastIndex
        val next = if (last) null else route.steps[i + 1]
        val remainRoute = (route.totalM - d).coerceAtLeast(0.0)
        // ETA：有车速就按车速，没有就按算路给的那份比例缩 —— 两个来源各说各的分钟数就是"两只嘴"
        val etaSec = if (speedKmh > 1.0) (remainRoute / (speedKmh / 3.6)).roundToInt()
        else (route.etaSec * (remainRoute / route.totalM.coerceAtLeast(1)).toFloat()).roundToInt()
        return NavReading(
            // step 的 action 是"走完这一段要做的事"，所以报的是当前这段的动作；
            // 最后一段高德常给"无基本导航动作"，那一格由 destination 顶替，不能空着说直行
            maneuver = if (last) NavManeuver.destination else step.maneuver ?: NavManeuver.straight,
            segDistM = ceil(remainInStep).roundToInt(),
            nextManeuver = next?.maneuver ?: NavManeuver.none,
            nextSegDistM = if (next == null) 0 else ceil(remainInStep + next.lenM).roundToInt(),
            routeRemainM = remainRoute.roundToInt(),
            etaSec = etaSec.toLong(),
            speedKmh = speedKmh.roundToInt(),
            headingDeg = bearingDeg(d),
            road = next?.road?.takeIf { it.isNotBlank() } ?: step.road,
            exitNo = step.exitNo,
            shapeId = shapeId,
            yawing = yawing,
            arrived = arrived,
            lowConfidence = !freshFix,
            // 高德没有"隧道"这个段类型，但语义对得上的是"这会儿定位不撑着、位置是推出来的"
            inTunnel = !freshFix,
        )
    }

    /** 折线在这一点的切向（罗盘度）。用几何方向而不是手机朝向：手机可能在包里 */
    private fun bearingDeg(d: Double): Double {
        if (path.size < 2) return 0.0
        var i = 0
        while (i < path.size - 2 && cumM[i + 1] < d) i++
        val dx = eastD[i + 1] - eastD[i]
        val dy = northD[i + 1] - northD[i]
        if (dx == 0.0 && dy == 0.0) return 0.0
        val deg = Math.toDegrees(atan2(dx, dy))
        return ((deg % 360.0) + 360.0) % 360.0
    }

    companion object {
        private const val METERS_PER_DEG = 111_320.0

        /** 偏离折线超过这个距离就报偏航。60 米是"肯定不在那条街上"的量级，留足 GPS 抖动 */
        const val YAW_M = 60.0

        /** 剩这点就算到站。按 10 米采样，再小就是抖动 */
        const val ARRIVE_M = 20.0

        /** 定位超过这么多秒没更新就改推算。手机 1 Hz 出点，3 秒没来就是断了 */
        const val STALE_FIX_SEC = 3.0

        /** 推算用的速度：市区均速。它只影响"推算那几拍"的读数，且那几拍整行都标着置信度低 */
        const val DEAD_SPEED_MPS = 8.3
    }
}
