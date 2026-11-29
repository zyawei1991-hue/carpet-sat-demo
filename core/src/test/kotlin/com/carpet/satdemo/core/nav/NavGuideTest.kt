package com.carpet.satdemo.core.nav

import com.carpet.satdemo.core.protocol.NavFlags
import com.carpet.satdemo.core.protocol.NavManeuver
import com.carpet.satdemo.core.protocol.NavState
import com.carpet.satdemo.core.protocol.ScreenCodec
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class NavGuideTest {

    private val base = NavReading(
        maneuver = NavManeuver.turn_left,
        segDistM = 350,
        routeRemainM = 4200,
        etaSec = 660,
        speedKmh = 42,
        headingDeg = 91.6,
        road = "蕰川路",
        shapeId = "r-1",
    )

    @Test
    fun `eta rounds up so a short remainder never reads as arrived`() {
        assertEquals(11, NavGuide.normalize(base.copy(etaSec = 601)).etaMin)
        assertEquals(1, NavGuide.normalize(base.copy(etaSec = 30)).etaMin)
        assertEquals(0, NavGuide.normalize(base.copy(etaSec = 30, arrived = true)).etaMin)
    }

    @Test
    fun `zero metres to the maneuver survives encoding`() {
        // 这条是真判据：encodeDefaults=false 会把"等于默认值"的字段整个省掉，
        // 而 seg_m=0 是"马上转弯"，一旦被省掉屏就拿上一帧的 350 米续着画，正好在路口上画错
        val wire = ScreenCodec.json.encodeToString(
            NavState.serializer(), NavGuide.normalize(base.copy(segDistM = 0))
        )
        assertTrue("\"seg_m\":0" in wire, wire)
        assertTrue("\"flags\":0" in wire, wire)
        assertTrue("\"route_m\":4200" in wire, wire)
    }

    @Test
    fun `yawing blanks the maneuver instead of repeating a stale one`() {
        val s = NavGuide.normalize(
            base.copy(yawing = true, nextManeuver = NavManeuver.on_ramp, nextSegDistM = 800)
        )
        assertEquals(NavManeuver.none, s.maneuver)
        assertNull(s.nextMan)
        assertNull(s.road)
        assertNull(s.shapeId)
        assertEquals(NavFlags.YAWING, s.flags and NavFlags.YAWING)
        // 剩下两条"到哪儿了"的数照报：偏航不影响车确实还在路上这件事
        assertEquals(4200, s.routeM)
        assertEquals(11, s.etaMin)
    }

    @Test
    fun `arrived kills the next-leg slot and the shape but keeps the terminal flag`() {
        val s = NavGuide.normalize(
            base.copy(arrived = true, nextManeuver = NavManeuver.straight, nextSegDistM = 100)
        )
        assertNull(s.nextMan)
        assertNull(s.nextM)
        assertNull(s.shapeId)
        assertEquals(NavFlags.ARRIVED, s.flags and NavFlags.ARRIVED)
    }

    @Test
    fun `heading wraps both ways and exit number only rides a roundabout exit`() {
        assertEquals(0, NavGuide.normalize(base.copy(headingDeg = 360.0)).heading)
        assertEquals(359, NavGuide.normalize(base.copy(headingDeg = -1.0)).heading)
        assertNull(NavGuide.normalize(base.copy(headingDeg = null)).heading)
        val ring = base.copy(
            maneuver = NavManeuver.roundabout_exit,
            exitNo = 3,
            nextManeuver = NavManeuver.straight,
            nextSegDistM = 500,
        )
        assertEquals(3, NavGuide.normalize(ring).exitNo)
        assertNull(NavGuide.normalize(base.copy(exitNo = 3)).exitNo)
    }

    @Test
    fun `distance is capped and negative readings clamp to zero`() {
        assertEquals(NavGuide.FAR_CAP_M, NavGuide.normalize(base.copy(segDistM = 40000)).segM)
        assertEquals(0, NavGuide.normalize(base.copy(segDistM = -5)).segM)
        assertEquals(255, NavGuide.normalize(base.copy(speedKmh = 900)).speedKmh)
    }

    @Test
    fun `first frame is urgent then only edges are`() {
        val g = NavGuide()
        assertTrue(g.onReading(base).urgent, "屏上还是空的，第一帧不能等下一拍")
        assertFalse(g.onReading(base).urgent, "读数没变就不该抢 1 Hz 之外的拍子")

        assertTrue(g.onReading(base.copy(maneuver = NavManeuver.straight)).urgent)
        assertFalse(g.onReading(base.copy(maneuver = NavManeuver.straight)).urgent)

        assertTrue(g.onReading(base.copy(maneuver = NavManeuver.straight, segDistM = 25)).urgent)
        assertFalse(g.onReading(base.copy(maneuver = NavManeuver.straight, segDistM = 20)).urgent)

        assertTrue(g.onReading(base.copy(maneuver = NavManeuver.straight, yawing = true)).urgent)
        assertFalse(g.onReading(base.copy(maneuver = NavManeuver.straight, yawing = true)).urgent)

        assertTrue(g.onReading(base.copy(maneuver = NavManeuver.straight, shapeId = "r-2")).urgent)
        assertFalse(g.onReading(base.copy(maneuver = NavManeuver.straight, shapeId = "r-2")).urgent)
    }

    @Test
    fun `stop resets history so the next round cannot be swallowed`() {
        val g = NavGuide()
        g.onReading(base)
        assertFalse(g.onReading(base).urgent)
        g.stop()
        assertNull(g.current)
        assertTrue(g.onReading(base).urgent)
    }
}
