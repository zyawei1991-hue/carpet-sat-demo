package com.carpet.satdemo.app.ui

import com.carpet.satdemo.app.AppRuntime
import com.carpet.satdemo.app.PlannedRoute
import com.carpet.satdemo.app.RouteStep
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 全屏地图页的**纯函数**那一层。`MapView` 在 Robolectric 里构造即崩（native 渲染），
 * 所以这里只钉三件真出过问题的事：三态的优先级、超时那一档会不会自己承认、叠加说明会不会虚报。
 */
class MapStageModeTest {

    @Test
    fun noKeyOutranksConsent() {
        // 没烧 SDK key 时先弹"同意高德隐私"是骗人 —— 同意了也起不来，所以 key 那一档排前面
        assertEquals(MapStageMode.NoKey, mapStageMode(sdkConfigured = false, consented = false))
        assertEquals(MapStageMode.NoKey, mapStageMode(sdkConfigured = false, consented = true))
    }

    @Test
    fun sdkOnlyAfterBothGates() {
        assertEquals(MapStageMode.NeedConsent, mapStageMode(sdkConfigured = true, consented = false))
        assertEquals(MapStageMode.Sdk, mapStageMode(sdkConfigured = true, consented = true))
    }

    @Test
    fun stalledReadoutNeedsTheFullWait() {
        assertEquals(MapReadout.Waiting, mapReadout(loaded = false, waitedMs = 0))
        assertEquals(MapReadout.Waiting, mapReadout(loaded = false, waitedMs = MAP_LOAD_TIMEOUT_MS - 1))
        // 到点就承认卡住，不能一直"初始化中"—— 现场等的是这一句给不给下一步
        assertEquals(MapReadout.Stalled, mapReadout(loaded = false, waitedMs = MAP_LOAD_TIMEOUT_MS))
        assertEquals(MapReadout.Stalled, mapReadout(loaded = false, waitedMs = 999_999))
    }

    @Test
    fun loadedBeatsTheClock() {
        // 8 秒才加载完也算成功，不该被超时那一档追认成故障
        assertEquals(MapReadout.Loaded, mapReadout(loaded = true, waitedMs = 8_000))
    }

    @Test
    fun workingMapShowsNoCaption() {
        assertNull(mapReadoutLine(MapStageMode.Sdk, MapReadout.Loaded))
        assertEquals("地图初始化中…", mapReadoutLine(MapStageMode.Sdk, MapReadout.Waiting))
    }

    @Test
    fun titleAndEntryOnlyPromiseWhatThatBuildCanDo() {
        // 12-04 实拍出来的假话：没烧 SDK key 的包，卡片写「能拖、能缩」、页面顶栏写「可拖动缩放」，
        // 点进去却是静态图。标题是一屏最先被读到的字，它错了后面全白说
        assertEquals("地图 · 静态底图", mapStageTitle(MapStageMode.NoKey))
        assertEquals("地图 · 待确认", mapStageTitle(MapStageMode.NeedConsent))
        assertEquals("地图 · 可拖动缩放", mapStageTitle(MapStageMode.Sdk))
        assertEquals("打开全屏地图（静态底图）", mapStageEntryLabel(sdkConfigured = false))
        assertEquals("打开全屏地图（能拖、能缩）", mapStageEntryLabel(sdkConfigured = true))
        // 只有真能拖那一档才许出现"可拖动"三个字
        assertFalse(listOf(mapStageTitle(MapStageMode.NoKey), mapStageTitle(MapStageMode.NeedConsent))
            .any { it.contains("可拖动") })
    }

    @Test
    fun degradedModesSayItOnceNotTwice() {
        // 降级那两格的解释由页面主体念（NoKey 在展开注记、NeedConsent 在正文）。
        // 底部再念一遍 = 同屏两段一样的长文案，12-04 的 NATIVE 实拍里看得见，所以钉住"只念一次"
        assertNull(mapReadoutLine(MapStageMode.NoKey, MapReadout.Loaded))
        assertNull(mapReadoutLine(MapStageMode.NeedConsent, MapReadout.Waiting))
        // 文案本身仍然要各自指向不同的下一步，见下面 threeFailureLines…
        assertTrue(MAP_NO_KEY_LINE.isNotEmpty() && MAP_CONSENT_LINE.isNotEmpty())
    }

    @Test
    fun threeFailureLinesPointToThreeDifferentNextSteps() {
        // 「失败原因必须可分辨」：现场念出来的那句如果指向同一个动作，等于没分开
        val lines = listOf(MAP_NO_KEY_LINE, MAP_CONSENT_LINE, MAP_STALLED_LINE)
        assertEquals(3, lines.distinct().size)
        assertTrue(MAP_NO_KEY_LINE.contains("amap.android.key"))
        // 超时那一档必须自己说出"界面只会白"，否则 owner 会以为还在加载
        assertTrue(MAP_STALLED_LINE.contains("界面上只会白成一片"))
    }

    @Test
    fun layerNoteOnlyListsWhatWasDrawn() {
        val none = mapLayerNote(routeSteps = 0, hasCar = false, hasStart = false, hasDest = false)
        assertTrue(none.contains("没有可叠加的东西"))
        assertFalse(none.contains("路线 0 段"))

        val full = mapLayerNote(routeSteps = 12, hasCar = true, hasStart = true, hasDest = true)
        assertTrue(full, full.contains("路线 12 段"))
        assertTrue(full, full.contains("车标"))
        // 底图来自服务器这件事要说出来：图上那片路网不是我们画的，验收时别算成本仓库的成果
        assertTrue(full, full.contains("由高德服务器返回"))
    }

    @Test
    fun layerNoteCountsStepsNotDistance() {
        // 段数是 steps.size，不是里程：把米数写成"段"会当场被路线总长戳穿
        assertEquals(
            true,
            mapLayerNote(routeSteps = 1, hasCar = false, hasStart = false, hasDest = false).contains("路线 1 段"),
        )
    }

    // —— v1 出行面板抽屉那把尺（方案 §二：把手/半屏/全屏三档 + 两段文案） ——

    @Test
    fun drawerShapeThreeGates() {
        assertEquals(DrawerShape.Handle, drawerShape(0f))
        assertEquals(DrawerShape.Handle, drawerShape(-0.2f))
        assertEquals(DrawerShape.Half, drawerShape(0.5f))
        assertEquals(DrawerShape.Full, drawerShape(1f))
        assertEquals(DrawerShape.Full, drawerShape(1.4f))
    }

    @Test
    fun handleLineShowsWhereTheCarIsAndWhatEnergyLeft() {
        // 把手行 = 定位地址 + 电量/油量（v1 §二"常驻第一行"，取数字钥匙卡数据）
        assertEquals("文一西路 100 号 · 电 82%", drawerHandleLine("文一西路 100 号", 82, null))
        assertEquals("文一西路 100 号 · 油 31L", drawerHandleLine("文一西路 100 号", null, 31_000))
        // 没定位不许编：写"车还没定位"
        assertEquals("车还没定位 · 电 55%", drawerHandleLine(null, 55, null))
        assertEquals("车还没定位", drawerHandleLine("  ", null, null))
    }

    @Test
    fun tripSummarySaysWhatIsMissingNotZeroes() {
        // 没算出路线时写清缺哪头，不摆"0 段 · 0 km"的假成功
        assertTrue(tripSummaryLine(null, hasStart = false, hasDest = false).contains("缺 起点和目的地"))
        assertTrue(tripSummaryLine(null, hasStart = true, hasDest = false).contains("缺 目的地"))
        assertTrue(tripSummaryLine(null, hasStart = false, hasDest = true).contains("缺 起点"))

        val step = RouteStep(
            maneuver = null, lenM = 400, road = "文一西路", instruction = "沿文一西路行驶",
            path = emptyList(), segType = 0,
        )
        val ready = AppRuntime.RoutePlan.Ready(
            route = PlannedRoute(steps = listOf(step, step), totalM = 2600, etaSec = 420, candidates = 2, restricted = false, tollMeters = 0),
            destLabel = "浙一医院",
        )
        val line = tripSummaryLine(ready, hasStart = true, hasDest = true)
        assertTrue(line, line.contains("浙一医院"))
        assertTrue(line, line.contains("2 段"))
        assertTrue(line, line.contains("2.6 km"))
        assertTrue(line, line.contains("约 7 分钟"))
    }
}
