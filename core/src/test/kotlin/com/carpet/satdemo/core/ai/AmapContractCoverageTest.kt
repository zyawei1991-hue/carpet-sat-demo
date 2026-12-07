package com.carpet.satdemo.core.ai

import com.carpet.satdemo.core.nav.NavGuide
import com.carpet.satdemo.core.nav.NavReading
import com.carpet.satdemo.core.protocol.NavFlags
import com.carpet.satdemo.core.protocol.NavManeuver
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * 0ca 高德四能力（交互地图/搜索/路线规划/导航态）在 core 侧的契约补强（新机1 · 2026-12-07）。
 *
 * 只钉 `core` 里能被纯 JVM 验的那几处，绝不碰 app/ui、不发一条网络：
 * - 导航态：偏航帧清空 shapeId 与重算帧换 shapeId 是**两次语义不同的抢拍**；
 * - 搜索：WGS84→GCJ02 的偏移**逐地不同**（一个常数偏移能把整条路线平移到隔壁街）；
 * - 搜索：12-06 新增的「保养→汽修」映射与最长词优先，别让空词打接口。
 *
 * 这些都是 0ca 四能力真正依赖、但现有单测没钉住的点：坏了不会编译错、不会契约错，
 * 只会在现场把车指到错的地方，所以值得单独钉一页。
 */
class AmapContractCoverageTest {

    private val base = NavReading(
        maneuver = NavManeuver.turn_right,
        segDistM = 200,
        routeRemainM = 4200,
        etaSec = 660,
        shapeId = "r-1",
    )

    // —— 导航态：偏航/重算两次抢拍的语义 ——

    @Test
    fun `偏航清空shapeId抢一拍 重算换新shapeId再抢一拍 两者不能合并`() {
        val g = NavGuide()
        assertTrue(g.onReading(base).urgent, "第一帧必须抢")
        assertFalse(g.onReading(base).urgent, "稳态不该抢")

        // 偏航那一拍：动作清空、shapeId 清空，但因为 shapeId 从 r-1→null 触发抢拍
        val yaw = g.onReading(base.copy(yawing = true))
        assertTrue(yaw.urgent, "偏航帧必须抢——屏要先撤掉旧路口和旧折线，等下一拍就是在旧路上多喊一秒")
        assertNull(yaw.state.shapeId)
        assertEquals(NavManeuver.none, yaw.state.maneuver)
        assertEquals(NavFlags.YAWING, yaw.state.flags and NavFlags.YAWING)

        // 稳态偏航不重复抢
        assertFalse(g.onReading(base.copy(yawing = true)).urgent)

        // 重算回来：新 shapeId + 新动作，又是一次抢拍（这是"换轮几何"，不是上面那次"撤线"）
        val replan = g.onReading(base.copy(shapeId = "r-2", maneuver = NavManeuver.slight_left))
        assertTrue(replan.urgent, "重算的新一轮几何必须抢拍——屏手里旧折线当场作废")
        assertEquals("r-2", replan.state.shapeId)
        assertEquals(NavManeuver.slight_left, replan.state.maneuver)
    }

    @Test
    fun `偏航帧的动作和路名必须一起空 不许报着旧路口说重新规划`() {
        val s = NavGuide.normalize(
            base.copy(yawing = true, road = "文一西路", nextManeuver = NavManeuver.on_ramp, nextSegDistM = 800)
        )
        assertNull(s.maneuver.let { if (it == NavManeuver.none) null else it }, "偏航时不许留旧动作")
        assertNull(s.nextMan)
        assertNull(s.road, "路名是变长字段，偏航时留在卡上等于指着作废的路口报路名")
        assertNull(s.shapeId)
    }

    // —— 搜索：坐标偏移逐地不同 ——

    @Test
    fun `GCJ偏移逐地不同 不是一个能省掉的常数`() {
        val hz = PoiNearby.wgsToGcj(30.2741, 120.1551)
        val bj = PoiNearby.wgsToGcj(39.9042, 116.4074)
        val hzM = PoiNearby.metersBetween(30.2741, 120.1551, hz.first, hz.second)
        val bjM = PoiNearby.metersBetween(39.9042, 116.4074, bj.first, bj.second)
        assertTrue(hzM in 50.0..700.0, "杭州偏移 $hzM 米不在量级内")
        assertTrue(bjM in 50.0..700.0, "北京偏移 $bjM 米不在量级内")
        assertNotEquals(hzM.toInt(), bjM.toInt(), "两地的偏移不能相等——相等说明用了常数，整条路线会被平移错")
    }

    @Test
    fun `境外点不加偏 原样返回`() {
        val (lat, lon) = PoiNearby.wgsToGcj(35.6895, 139.6917)
        assertEquals(35.6895, lat, 1e-9)
        assertEquals(139.6917, lon, 1e-9)
    }

    // —— 搜索：12-06 新增的保养映射 ——

    @Test
    fun `保养相关问句落到汽修 不是空词`() {
        assertEquals("汽修", PoiNearby.keywordOf("附近哪有保养网点"))
        assertEquals("汽修", PoiNearby.keywordOf("帮我找保养"))
        assertEquals("汽修", PoiNearby.keywordOf("附近修车"))
        assertEquals("充电站", PoiNearby.keywordOf("附近哪能充电"))
        assertEquals("公共厕所", PoiNearby.keywordOf("附近有厕所吗"))
    }

    @Test
    fun `词表查询大小写不敏感 类别词优先于口头语剥离`() {
        assertEquals("汽车4s店", PoiNearby.keywordOf("附近的4S店"))
        // "停车场"比"停车"长：最长匹配赢，两者都映射到停车场，但路径必须走类别词而不是剥"停车"
        assertEquals("停车场", PoiNearby.keywordOf("附近有停车场吗"))
    }
}
