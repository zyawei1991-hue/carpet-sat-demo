package com.carpet.satdemo.app

import com.carpet.satdemo.core.protocol.GeodeticPosition
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * WGS-84 ↔ GCJ-02 那 50~700 米的偏移。设计依据见 `docs/AMAP-ROUTE-2026-11-30.md` §4。
 *
 * **为什么这一层必须存在**：高德 Web 服务返回的是 GCJ-02，而本仓库的位置一律是 WGS-84 原始值
 * （`core/vehicle/ParkingSpot.kt` 明写、`LocationMonitor` 拿的是 GPS 原始读数）。
 * 两个系差几百米且逐地不同，直接混用会得到"车在路上、屏上那条线在旁边街上"——
 * 而它不会报任何错，只在现场表现为距离读数乱跳。一条偏 500 米的导航比没有导航更有害。
 *
 * **只在两处用**：发问前把起终点转成 GCJ-02；投影前把定位转成 GCJ-02。
 * 折线本身不转换、不回写、不进协议——存出去的一律还是 WGS-84。
 */
object AMapGeo {
    /** 克拉索夫斯基椭球：长半轴与第一偏心率平方。国测局那套偏移公式用的就是这两个常数 */
    private const val SEMI_AXIS = 6_378_245.0
    private const val EE = 0.006_693_421_622_965_943_23

    /** 境外不加偏。这个框是算法自带的一部分，不是我们画的边界 */
    fun outOfChina(latDeg: Double, lonDeg: Double): Boolean =
        lonDeg < 72.004 || lonDeg > 137.8347 || latDeg < 0.8293 || latDeg > 55.8271

    fun wgsToGcj(p: GeodeticPosition): GeodeticPosition {
        val lat = p.latitude.degrees
        val lon = p.longitude.degrees
        if (outOfChina(lat, lon)) return p
        val dLat = offsetLat(lon - 105.0, lat - 35.0)
        val dLon = offsetLon(lon - 105.0, lat - 35.0)
        val radLat = lat / 180.0 * Math.PI
        var magic = sin(radLat)
        magic = 1 - EE * magic * magic
        val sqrtMagic = sqrt(magic)
        return GeodeticPosition.of(
            lat + (dLat * 180.0) / ((SEMI_AXIS * (1 - EE)) / (magic * sqrtMagic) * Math.PI),
            lon + (dLon * 180.0) / (SEMI_AXIS / sqrtMagic * cos(radLat) * Math.PI),
        )
    }

    /**
     * 反向：没有解析解，用"取正向偏移量再减掉"的近似。
     * 偏移场在米级尺度上几乎不变，减一次后残差 <1 m，够投影沿线里程用。
     */
    fun gcjToWgs(p: GeodeticPosition): GeodeticPosition {
        if (outOfChina(p.latitude.degrees, p.longitude.degrees)) return p
        val shifted = wgsToGcj(p)
        return GeodeticPosition.of(
            p.latitude.degrees - (shifted.latitude.degrees - p.latitude.degrees),
            p.longitude.degrees - (shifted.longitude.degrees - p.longitude.degrees),
        )
    }

    /** 两系之间的偏移向量（米，东/北）。给测试和"这一带偏多少"那句人话用 */
    fun offsetMeters(p: GeodeticPosition): Pair<Double, Double> {
        if (outOfChina(p.latitude.degrees, p.longitude.degrees)) return 0.0 to 0.0
        val g = wgsToGcj(p)
        val cosLat = cos(Math.toRadians(p.latitude.degrees))
        return (g.longitude.degrees - p.longitude.degrees) * METERS_PER_DEG * cosLat to
            (g.latitude.degrees - p.latitude.degrees) * METERS_PER_DEG
    }

    /**
     * 锚点 ENU 米 → WGS-84：`RouteNavFeed` 那套投影的反函数，同一个 `METERS_PER_DEG`、同一个 cos 纬度。
     *
     * 地图卡要用它把 [NavFeed.shapePoints] 画回地图上 —— 折线在 feed 里存的就是锚点 ENU，
     * 换一处公式等于让手机这张图和屏上那条线各算各的。
     */
    fun enuToWgs(anchor: GeodeticPosition, eastM: Double, northM: Double): GeodeticPosition {
        val cosLat = cos(Math.toRadians(anchor.latitude.degrees))
        return GeodeticPosition.of(
            anchor.latitude.degrees + northM / METERS_PER_DEG,
            anchor.longitude.degrees + if (cosLat == 0.0) 0.0 else eastM / (METERS_PER_DEG * cosLat),
        )
    }

    private const val METERS_PER_DEG = 111_320.0

    private fun offsetLat(x: Double, y: Double): Double {
        var ret = -100.0 + 2 * x + 3 * y + 0.2 * y * y + 0.1 * x * y + 0.2 * sqrt(abs(x))
        ret += (20 * sin(6 * x * Math.PI) + 20 * sin(2 * x * Math.PI)) * 2.0 / 3.0
        ret += (20 * sin(y * Math.PI) + 40 * sin(y / 3.0 * Math.PI)) * 2.0 / 3.0
        ret += (160 * sin(y / 12.0 * Math.PI) + 320 * sin(y * Math.PI / 30.0)) * 2.0 / 3.0
        return ret
    }

    private fun offsetLon(x: Double, y: Double): Double {
        var ret = 300.0 + x + 2 * y + 0.1 * x * x + 0.1 * x * y + 0.1 * sqrt(abs(x))
        ret += (20 * sin(6 * x * Math.PI) + 20 * sin(2 * x * Math.PI)) * 2.0 / 3.0
        ret += (20 * sin(x * Math.PI) + 40 * sin(x / 3.0 * Math.PI)) * 2.0 / 3.0
        ret += (150 * sin(x / 12.0 * Math.PI) + 300 * sin(x / 30.0 * Math.PI)) * 2.0 / 3.0
        return ret
    }
}
