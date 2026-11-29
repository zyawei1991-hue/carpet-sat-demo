package com.carpet.satdemo.app

import com.carpet.satdemo.core.protocol.GeodeticPosition
import com.carpet.satdemo.core.protocol.NavManeuver
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * 演示路线源的契约：**它必须像一个真 SDK 适配器**。
 * 读数的形状、取整口径、到点动作序列、几何帧的字节上限 —— 高德接进来后这些约束一条不改，
 * 屏侧现在按这些验收，将来就不用重测。
 */
class DemoNavFeedTest {

    private val anchor = GeodeticPosition.of(30.2741, 120.1551)

    @Test
    fun `读数沿路线推进且总里程守恒`() {
        val feed = DemoNavFeed(anchor, "demo-test")
        assertEquals(3860, feed.totalM)
        val first = feed.tick(1.0)
        assertEquals(11.1, feed.traveledM, 1e-6)
        assertEquals(3849, first.routeRemainM)
        assertFalse(feed.arrived)
    }

    @Test
    fun `同一里程的读数是同一份（纯函数）`() {
        val feed = DemoNavFeed(anchor, "demo-test")
        assertEquals(feed.reading(1234.0), feed.reading(1234.0))
    }

    @Test
    fun `路口序列覆盖演示计划里的五档动作，终点挂 destination`() {
        val feed = DemoNavFeed(anchor, "demo-test")
        // 每 5 米采一拍，收集出现过的"当前该做的动作"
        val seen = mutableListOf<NavManeuver>()
        var d = 0.0
        while (d < feed.totalM) {
            val r = feed.reading(d)
            if (seen.lastOrNull() != r.maneuver) seen.add(r.maneuver)
            d += 5.0
        }
        // 末段必须是终点；中段至少出现右转、匝道向前的微右、左转、微左（顺序照 LEGS）
        assertEquals(NavManeuver.destination, seen.last())
        val core = seen.filter { it != NavManeuver.destination }
        assertEquals(
            listOf(NavManeuver.turn_right, NavManeuver.straight, NavManeuver.slight_right, NavManeuver.straight, NavManeuver.turn_left, NavManeuver.slight_left),
            core,
        )
    }

    @Test
    fun `走到全程后 arrived 置位且读数不再前进`() {
        val feed = DemoNavFeed(anchor, "demo-test")
        repeat(feed.totalM / 11 + 2) { feed.tick(1.0) }
        assertTrue(feed.arrived)
        val r = feed.tick(1.0)
        assertTrue(r.arrived)
        assertEquals(0, r.routeRemainM)
        assertEquals(feed.totalM.toDouble(), feed.traveledM, 0.001)
    }

    @Test
    fun `几何在 int16 与帧上限内：点数不超 512、单帧编码后不超 3800 字节`() {
        val feed = DemoNavFeed(anchor, "demo-test")
        val pts = feed.shapePoints
        // 3860m / 10m = 386 个采样点 + 锚点自身；上限 512 之内，project 才肯出点
        assertEquals(387, pts.size)
        pts.forEach { p ->
            assertTrue(kotlin.math.abs(p.eastM) <= 32767 && kotlin.math.abs(p.northM) <= 32767, "投影撑不出 int16：$p")
            assertTrue(p.segType in 0..3, "段类型 ${p.segType} 越界")
        }
        val frames = feed.shapeMessages(1_764_000_000_000L)
        assertEquals(7, frames.size) // 387 个点 ÷ 64/帧 = 7 帧
        frames.forEachIndexed { i, m ->
            val len = m.encode().length
            assertTrue(len <= 3800, "第 $i 帧编码后 $len 字节，顶到屏侧丢线阈值")
        }
    }
}
