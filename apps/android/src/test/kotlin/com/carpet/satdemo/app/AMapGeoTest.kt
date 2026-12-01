package com.carpet.satdemo.app

import com.carpet.satdemo.core.protocol.GeodeticPosition
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.abs
import kotlin.math.hypot

/**
 * WGS-84 ↔ GCJ-02（`docs/AMAP-ROUTE-2026-11-30.md` §4）。
 *
 * 这一层错了不会报错，只会让屏上那条线整体偏出几百米 —— 所以三条测试里
 * **最重要的一条是"偏移不许为 0"**：算法没生效时看起来完全正常，那才是最坏的情况。
 */
class AMapGeoTest {

    /** 杭州西湖附近（文一西路 / 紫金港一带） */
    private val hangzhou = GeodeticPosition.of(30.2741, 120.0857)

    @Test
    fun `境内必须偏移，且落在已知的百米量级里`() {
        val gcj = AMapGeo.wgsToGcj(hangzhou)
        assertNotEquals(hangzhou.latitude.degrees, gcj.latitude.degrees, 0.0)
        val (e, n) = AMapGeo.offsetMeters(hangzhou)
        val d = hypot(e, n)
        assertTrue(d in 100.0..900.0, "杭州这一带 GCJ-02 偏移只有 $d 米（$e,$n），算法没生效还是公式抄错？")
    }

    @Test
    fun `境外不加偏`() {
        val paris = GeodeticPosition.of(48.8584, 2.2945)
        val same = AMapGeo.wgsToGcj(paris)
        assertEquals(paris.latitude.degrees, same.latitude.degrees, 0.0)
        assertEquals(paris.longitude.degrees, same.longitude.degrees, 0.0)
        assertTrue(AMapGeo.outOfChina(paris.latitude.degrees, paris.longitude.degrees))
    }

    @Test
    fun `反向近似要收得回来`() {
        val back = AMapGeo.gcjToWgs(AMapGeo.wgsToGcj(hangzhou))
        val (e, n) = AMapGeo.offsetMeters(hangzhou)
        val drift = hypot(
            (back.longitude.degrees - hangzhou.longitude.degrees) * 111_320.0 *
                kotlin.math.cos(Math.toRadians(hangzhou.latitude.degrees)),
            (back.latitude.degrees - hangzhou.latitude.degrees) * 111_320.0,
        )
        // 偏移场在米级尺度上几乎不变，减一次后残差应当在厘米级；超过 1 米说明投影会漂
        assertTrue(drift < 1.0, "往返残差 $drift 米，原始偏移 ($e,$n)")
    }

    @Test
    fun `城市之间偏移不同，不许写成固定常量`() {
        val hangzhouD = distance(AMapGeo.offsetMeters(hangzhou))
        val beijingD = distance(AMapGeo.offsetMeters(GeodeticPosition.of(39.9092, 116.3974)))
        assertTrue(abs(hangzhouD - beijingD) > 20.0, "两地偏移几乎相同（$hangzhouD / $beijingD），公式退化了")
    }

    private fun distance(v: Pair<Double, Double>) = hypot(v.first, v.second)
}
