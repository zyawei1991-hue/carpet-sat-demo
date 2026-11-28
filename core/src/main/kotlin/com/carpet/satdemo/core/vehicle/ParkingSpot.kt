package com.carpet.satdemo.core.vehicle

/**
 * 车位桩 —— 熄火成功那一刻把手机 GNSS 钉成一个可查的车位。
 *
 * 口径（评估文档 §1、待拍板 5 的拍法）：
 *  - **熄火即记**，但**只有定位有效才记**。宁可「这次没记上」也不存一个假车位 ——
 *    记错的桩比没有桩更坏，车主按它走回去发现车不在，整个寻车就废了。
 *  - 经纬度是 WGS84 原始值，和数字钥匙合作方回包同一坐标系，不做偏移猜测。
 *  - 时间戳来自注入的 clock，测试可控；显示层自己格式化。
 */
data class ParkingSpot(
    val latE7: Int,
    val lonE7: Int,
    val atMs: Long,
) {
    init {
        require(latE7 in -900_000_000..900_000_000) { "纬度越界：$latE7" }
        require(lonE7 in -1_800_000_000..1_800_000_000) { "经度越界：$lonE7" }
    }

    val latDegrees: Double get() = latE7 / 1e7
    val lonDegrees: Double get() = lonE7 / 1e7

    // 3 位小数 ≈111m，够指车位；存 7 位精度留余量，编码时不用浮点，落盘不抖
    fun describe(): String = "%.3f, %.3f".format(latDegrees, lonDegrees)

    companion object {
        /** GNSS 读数的有效性口径和寻车卡同源：0,0 与超界都算无效 */
        fun fromOrNull(lat: Double?, lon: Double?, atMs: Long): ParkingSpot? {
            if (lat == null || lon == null) return null
            if (lat == 0.0 && lon == 0.0) return null
            if (lat !in -90.0..90.0 || lon !in -180.0..180.0) return null
            return ParkingSpot(lat.toTrimmedE7(), lon.toTrimmedE7(), atMs)
        }

        fun encode(spot: ParkingSpot): String = "${spot.latE7}/${spot.lonE7}/${spot.atMs}"

        /** 解不出来就回 null（旧文件、手改坏的文件都走这里），调用方按「没有车位」渲染 */
        fun decode(text: String?): ParkingSpot? {
            val parts = text?.split('/') ?: return null
            if (parts.size != 3) return null
            val lat = parts[0].toIntOrNull() ?: return null
            val lon = parts[1].toIntOrNull() ?: return null
            val at = parts[2].toLongOrNull() ?: return null
            return runCatching { ParkingSpot(lat, lon, at) }.getOrNull()
        }
    }
}

/** 四舍五入进 E7：小数字段的 double 常是 x.xx9999… 表示，截断会差一格 */
private fun Double.toTrimmedE7(): Int =
    kotlin.math.round(this * 1e7).coerceIn(-9_000_000_000.0, 9_000_000_000.0).let {
        when {
            it > Int.MAX_VALUE -> Int.MAX_VALUE
            it < Int.MIN_VALUE -> Int.MIN_VALUE
            else -> it.toInt()
        }
    }

/** 有效性判定和记位分开：UI 可以拿「刚熄火但定位无效」组一句可分辨的话 */
object ParkingRecorder {
    fun spotOrNull(lat: Double?, lon: Double?, ageS: Int?, maxAgeS: Int = DEFAULT_MAX_AGE_S, nowMs: Long): ParkingSpot? {
        // 定位太旧等于"车大概不在那"，宁缺毋滥
        if (ageS != null && ageS > maxAgeS) return null
        return ParkingSpot.fromOrNull(lat, lon, nowMs)
    }

    const val DEFAULT_MAX_AGE_S = 120
}
