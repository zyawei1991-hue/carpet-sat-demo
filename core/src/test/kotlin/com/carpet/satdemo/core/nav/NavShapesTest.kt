package com.carpet.satdemo.core.nav

import com.carpet.satdemo.core.protocol.CommandType
import com.carpet.satdemo.core.protocol.GeodeticPosition
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class NavShapesTest {

    private val anchor = GeodeticPosition.of(31.2304, 121.4737)

    private fun path(n: Int) = (0 until n).map {
        GeodeticPosition.of(31.2304 + it * 0.00005, 121.4737 + it * 0.00003)
    }

    @Test
    fun `projects to local metres east-north off the anchor`() {
        val pts = NavShapes.project(anchor, listOf(anchor, GeodeticPosition.of(31.2304, 121.4747)))
        assertEquals(2, pts.size)
        assertEquals(0, pts[0].eastM)
        assertEquals(0, pts[0].northM)
        // 上海纬度上 0.001° 经度约 95 米，cos(31.23°) 已经算进去了
        assertTrue(pts[1].eastM in 85..105, "经度 0.001° 应投影成约 95 米，实得 ${pts[1].eastM}")
        assertEquals(0, pts[1].northM)
    }

    @Test
    fun `seg types clamp to the table and default to main road`() {
        val p = listOf(anchor, GeodeticPosition.of(31.2314, 121.4737))
        val typed = NavShapes.project(anchor, p, listOf(NavShapes.TYPE_MAIN, 99))
        assertEquals(NavShapes.TYPE_MAIN, typed[0].segType)
        assertEquals(NavShapes.MAX_SEG_TYPE, typed[1].segType)
    }

    @Test
    fun `a point outside int16 drops the whole shape instead of clipping it`() {
        // 0.6° 纬度 ≈ 66.8 公里，越过 int16 的 32.7 公里，但 31.83 仍是合法纬度
        val far = GeodeticPosition.of(31.2304 + 0.6, 121.4737)
        assertTrue(NavShapes.project(anchor, listOf(anchor, far)).isEmpty())
    }

    @Test
    fun `crc is stable over the canonical byte order and changes with one point`() {
        val a = listOf(NavPoint(0, 0, 0), NavPoint(12, 300, 1), NavPoint(-512, 9000, 3))
        val b = a.toMutableList().also { it[1] = NavPoint(12, 301, 1) }
        assertEquals(NavShapes.crc16(a), NavShapes.crc16(a.toList()))
        assertTrue(NavShapes.crc16(a) != NavShapes.crc16(b))
        // 规范字节：东在前、小端，第 5 字节是段类型
        assertEquals(
            listOf<Byte>(0x0C, 0x00, 0x2C, 0x01, 0x01),
            NavShapes.packPoint(NavPoint(12, 300, 1)).toList()
        )
        assertEquals(-1 and 0xFF, NavShapes.packPoint(NavPoint(-1, 0, 0))[0].toInt() and 0xFF)
    }

    @Test
    fun `frames carry whole-shape crc and only frame zero carries the anchor`() {
        val pts = (0 until NavShapes.CHUNK_POINTS + 5).map { NavPoint(it, -it, it % 4) }
        val frames = NavShapes.commands("r-7", anchor, pts, 1234L)
        assertEquals(2, frames.size)
        frames.forEachIndexed { i, f ->
            assertEquals(CommandType.nav_shape, f.command!!.cmd)
            assertEquals("r-7", f.command!!.args!!["shape_id"]!!.toString().trim('"'))
            assertEquals(i, f.command!!.args!!["seq"]!!.toString().toInt())
            assertEquals(2, f.command!!.args!!["total_seq"]!!.toString().toInt())
            assertEquals(NavShapes.crc16(pts), f.command!!.args!!["crc"]!!.toString().toInt())
        }
        assertTrue(frames[0].command!!.args!!.containsKey("anchor"))
        assertTrue(!frames[1].command!!.args!!.containsKey("anchor"))
    }

    @Test
    fun `point count survives the round trip in order`() {
        val pts = (0 until 200).map { NavPoint(it * 3, it * -2, it % 4) }
        val back = NavShapes.commands("r-9", anchor, pts, 1L).flatMap { f ->
            (f.command!!.args!!["pts"] as kotlinx.serialization.json.JsonArray).map { row ->
                val c = row as kotlinx.serialization.json.JsonArray
                NavPoint(c[0].toString().toInt(), c[1].toString().toInt(), c[2].toString().toInt())
            }
        }
        assertEquals(pts, back)
    }

    @Test
    fun `every frame fits the firmware framing limit`() {
        val pts = (0 until NavShapes.MAX_POINTS).map { NavPoint(it * 7, it * -11, it % 4) }
        NavShapes.commands("r-big", anchor, pts, 1L).forEachIndexed { i, f ->
            val size = f.encode().toByteArray(Charsets.UTF_8).size
            assertTrue(size <= NavShapes.JSON_LIMIT, "第 $i 帧 $size 字节超了 ${NavShapes.JSON_LIMIT}")
        }
    }

    @Test
    fun `empty id empty shape and oversize shape all return nothing`() {
        val pts = listOf(NavPoint(0, 0, 0))
        assertTrue(NavShapes.commands("", anchor, pts, 1L).isEmpty())
        assertTrue(NavShapes.commands("r", anchor, emptyList(), 1L).isEmpty())
        assertTrue(NavShapes.commands("r", anchor, List(NavShapes.MAX_POINTS + 1) { NavPoint(0, 0, 0) }, 1L).isEmpty())
    }
}
