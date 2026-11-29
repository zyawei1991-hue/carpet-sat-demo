package com.carpet.satdemo.core.nav

import com.carpet.satdemo.core.protocol.NavFlags
import com.carpet.satdemo.core.protocol.NavManeuver
import com.carpet.satdemo.core.protocol.NavState
import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * 导航 SDK 那一侧递过来的原始读数。刻意不含任何高德类型：
 * 高德 `AMapNavi` 的 `NaviInfo`、HiCar 的 `naviTurnMode`、演示时的假数据，都往这一个结构里填，
 * `core` 不引 SDK。这样三件事才做得成 —— 协议和边沿判定能在 JVM 单测里跑完、
 * SDK 没接的时候屏上就能有导航、换地图供应商不用重谈一次屏侧契约。
 */
data class NavReading(
    val maneuver: NavManeuver,
    /** 到当前机动点的距离，米。SDK 给的是米，别在这里换成公里 */
    val segDistM: Int,
    /** 下下个机动点（"再过 800 米右转"里那个右转）；没有就填 [NavManeuver.none] */
    val nextManeuver: NavManeuver = NavManeuver.none,
    /** 从当前机动点再往前到下一个机动点的距离，米 */
    val nextSegDistM: Int = 0,
    /** 沿剩余路线到终点的距离，米 */
    val routeRemainM: Int,
    /** 预计剩余秒数 */
    val etaSec: Long,
    val speedKmh: Int? = null,
    /** 车头朝向，度。null = 这一拍没有方向，屏要保持上一次的朝向，不许归零（归零等于车头朝北，是假信息） */
    val headingDeg: Double? = null,
    val road: String? = null,
    val exitNo: Int? = null,
    /** 当前路线几何的批次号，与 [NavShapes.commands] 用的是同一个 */
    val shapeId: String? = null,
    val yawing: Boolean = false,
    val arrived: Boolean = false,
    val lowConfidence: Boolean = false,
    val inTunnel: Boolean = false,
)

/**
 * 把 SDK 读数整成能上线的 `state.nav`，并回答"这一拍要不要抢在 1 Hz 之前推"。
 *
 * 有状态是故意的：该不该抢拍要看**上一帧**是什么，纯函数写不出来。归一化本身无状态，
 * 在 [normalize] 里，可以单独测。
 *
 * **只给一个入口**（[onReading]）而不是"先算再问再提交"三步：算和提交一旦分开，
 * 调用方就能把顺序写错 —— 先提交再问，比对的两边就是同一帧，抢拍永远不触发，
 * 而这个 bug 在现场表现为"路口提前 30 米才换字"，谁都不会怀疑到调用顺序上。
 */
class NavGuide {

    /** 归一化后的指引块，加一句"这帧能不能等下一拍" */
    data class Tick(val state: NavState, val urgent: Boolean)

    private var last: NavState? = null

    val current: NavState? get() = last

    /** 导航结束：清掉上一帧，下一轮的第一拍必然抢拍 */
    fun stop() {
        last = null
    }

    fun onReading(r: NavReading): Tick {
        val next = normalize(r)
        val urgent = urgentFor(last, next)
        last = next
        return Tick(next, urgent)
    }

    private fun urgentFor(prev: NavState?, next: NavState): Boolean {
        // 屏上还是空的，这一帧必须马上下去，等下一拍就是"说了导航却没画面"
        prev ?: return true
        if ((next.flags xor prev.flags) and NavFlags.STOPPED != 0) return true
        if (next.maneuver != prev.maneuver) return true
        if ((next.flags xor prev.flags) and (NavFlags.YAWING or NavFlags.ARRIVED) != 0) return true
        // 换了一轮路线，屏手里那份几何当场作废
        if (next.shapeId != prev.shapeId) return true
        // 进最后 30 米那一下：屏上那行大字要从"米"换成"即刻"，慢半拍就是在路口上慢
        return prev.segM > NEAR_M && next.segM <= NEAR_M
    }

    companion object {
        /** 触发抢拍的临近阈值，和屏侧"最后 30 米换大字"那一档是同一个数 */
        const val NEAR_M = 30

        /** 距离读数上限：超了不报精确米数。5 公里外的机动点报"4873 米"没有意义 */
        const val FAR_CAP_M = 9990

        /**
         * 纯归一化，不碰历史。
         *
         * 最要紧的一条是**偏航时动作码归零**：重算还没回来时 SDK 给的仍是旧路线上那个路口，
         * 继续报出去就是"前方 200 米左转"指着一个已经不作数的路口。宁可屏上空一格，
         * 也不要报一个错的 —— 和 §6.1 那条"能证实的才说"是同一个立场。
         * 同理，到达时不再给"下一段"，到点了那一格该空着而不是重复当前动作。
         */
        fun normalize(r: NavReading): NavState {
            var flags = 0
            if (r.yawing) flags = flags or NavFlags.YAWING
            if (r.arrived) flags = flags or NavFlags.ARRIVED
            if (r.lowConfidence) flags = flags or NavFlags.LOW_CONF
            if (r.inTunnel) flags = flags or NavFlags.IN_TUNNEL

            val blind = r.yawing || r.arrived
            val man = if (blind) NavManeuver.none else r.maneuver
            val nextMan = if (blind || r.nextManeuver == NavManeuver.none) null else r.nextManeuver
            val eta = if (r.arrived) 0 else ceil(r.etaSec.coerceAtLeast(0) / 60.0).roundToInt()
            val heading = r.headingDeg
                ?.let { (((it % 360.0) + 360.0) % 360.0).roundToInt() % 360 }

            return NavState(
                maneuver = man,
                segM = r.segDistM.coerceIn(0, FAR_CAP_M),
                routeM = r.routeRemainM.coerceAtLeast(0),
                etaMin = eta,
                flags = flags,
                nextMan = nextMan,
                nextM = if (nextMan == null) null else r.nextSegDistM.coerceIn(0, FAR_CAP_M),
                speedKmh = r.speedKmh?.coerceIn(0, 255),
                heading = heading,
                road = if (blind) null else r.road?.takeIf { it.isNotBlank() },
                exitNo = if (man == NavManeuver.roundabout_exit) r.exitNo?.coerceIn(1, 15) else null,
                shapeId = if (blind) null else r.shapeId,
            )
        }
    }
}
