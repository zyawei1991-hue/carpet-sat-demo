package com.carpet.satdemo.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.carpet.satdemo.app.AppRuntime
import kotlin.math.roundToInt

/**
 * 出行面板抽屉（交互方案 v1 §二：底部一张可拖拽收起的「出行面板」）。
 *
 * 三档形态（[DrawerShape]）：**把手**（单行，车状态摘要常驻可见）/ **半屏**（展开分两段）/
 * **全屏**（滑到顶，内容可滚）。往上滑展开、往下滑收起，拖拽距离换档由 [drawerShape] 判。
 *
 * 展开后分两段：
 *  - **行程段 A**：路线摘要（起终点、段数、里程、耗时）+「开始导航/停止」+ 目的地候选。
 *    导航动作全部走既有通道（[AppRuntime.startDemoNav]/[AppRuntime.stopNav]/[AppRuntime.navToSavedSpot]/
 *    [AppRuntime.openAmapNav]），不新写链路。
 *  - **车辆操作段 B**：解锁/锁门（数字钥匙动作原样搬来，写法切换与「不可逆动作」的口径不重复）；
 *    寻车并入（「标记当前手机定位」，车位画在图上=已有 parkLat/parkLng，不再单独一张寻车卡）；
 *    围栏状态一行收在段底（点开去圆屏设——卫星功能不接，只做入口与状态展示，口径同 FenceCard）。
 *
 * 提示层（方案 §一.3）：mapLayerNote/readout 收进抽屉底部「图例」小字行，诚实自曝的文案一句不少。
 * 降级（NoKey/NeedConsent）时抽屉照在：把为什么是静态图讲清，动作段只留与图无关的寻车/围栏。
 *
 * 与 1.29.55 的边界（方案 §四）：不动搜索/POI 解析/navEndpoints/MapLive 渲染层——
 * 这里只做布局编排 + 把既有动作挂进抽屉。
 */

/** 段头一行小字。抽屉里"哪一段是什么"的锚点，样式即 Overline 那档 */
@Composable
private fun DrawerSectionLabel(text: String) {
    Text(text, style = Type.Overline, modifier = Modifier.testTag("travel-drawer-section-$text"))
}

/** 抽屉里的动作按钮：底色 Track、字色跟语义，形状与卡面 Chip 同档 */
@Composable
private fun DrawerAction(
    label: String,
    tint: Color = Ink.TextHigh,
    icon: ImageVector? = null,
    onClick: () -> Unit,
) {
    val src = remember { MutableInteractionSource() }
    Row(
        modifier = Modifier
            .pressScale(src, LocalReduceMotion.current)
            .fillMaxWidth()
            .background(Ink.Track, RoundedCornerShape(Round.Chip))
            .clickable(interactionSource = src, indication = null, onClick = onClick)
            .pressRipple(src)
            .padding(horizontal = Grid.x12, vertical = Grid.x8),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Grid.x8),
    ) {
        icon?.let { Icon(it, contentDescription = null, tint = tint, modifier = Modifier.size(18.dp)) }
        Text(label, style = Type.Body.copy(color = tint))
    }
}

@Composable
internal fun TravelDrawer(
    app: AppRuntime,
    mode: MapStageMode,
    ready: AppRuntime.RoutePlan.Ready?,
    readoutLine: String?,
    modifier: Modifier = Modifier,
) {
    val dk = app.digitalKey.collectAsState().value
    val dkConfigured = app.digitalKeyConfiguredFlow.collectAsState().value
    val endpoints = app.navEndpoints.collectAsState().value
    val navOn = app.navFeed.collectAsState().value
    val fence = app.runtime.engine.snapshot().fence
    val screenH = LocalConfiguration.current.screenHeightDp
    val halfH = (screenH * 0.52f).dp
    val fullH = (screenH * 0.86f).dp
    // 拖拽进度 0f=把手 1f=全屏。滑一半松手就近落档，跟 drawerShape 一把尺
    var drag by remember { mutableFloatStateOf(0f) }
    val shape = drawerShape(drag)

    val expanded = shape != DrawerShape.Handle
    val drawerH = when (shape) {
        DrawerShape.Handle -> 52.dp
        DrawerShape.Half -> halfH
        DrawerShape.Full -> fullH
    }
    Column(
        modifier = modifier
            .fillMaxWidth()
            .height(drawerH)
            .background(
                androidx.compose.ui.graphics.Brush.verticalGradient(listOf(Depth.CardTop, Ink.Card)),
                RoundedCornerShape(topStart = Round.Card, topEnd = Round.Card),
            )
            .pointerInput(Unit) {
                detectVerticalDragGestures(
                    onVerticalDrag = { _, dy -> drag = (drag - dy / (halfH.value * 1.6f)).coerceIn(0f, 1f) },
                    onDragEnd = {
                        drag = when {
                            drag > 0.62f -> 1f
                            drag > 0.28f -> 0.5f
                            else -> 0f
                        }
                    },
                )
            }
            .padding(horizontal = Grid.Page)
            .testTag("travel-drawer"),
    ) {
        // —— 把手行（三档都在）：车状态一行摘要常驻可见。拖是主手势，**点按也能切档**：
        // 只给拖拽的话，单手够不到底部的人还有一张读不到内容的抽屉 —— 点这行本身就是"我要看"
        Box(
            modifier = Modifier.fillMaxWidth().height(52.dp)
                .clickable { drag = if (expanded) 0f else 0.5f }
                .testTag("travel-drawer-handle"),
            contentAlignment = Alignment.CenterStart,
        ) {
            Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Box(
                    modifier = Modifier.size(width = 44.dp, height = 4.dp)
                        .background(Ink.Track, RoundedCornerShape(2.dp))
                        .align(Alignment.CenterHorizontally),
                )
                Text(
                    drawerHandleLine(dk.parkAddress, dk.chargePercent, dk.oilVolumeMl),
                    style = Type.Body.copy(color = Ink.TextHigh),
                    maxLines = 1,
                )
            }
        }
        if (expanded) {
            Column(
                modifier = Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(Grid.x8),
            ) {
                if (mode === MapStageMode.NeedConsent) {
                    DrawerSectionLabel("底图还没确认")
                    Text(MAP_CONSENT_LINE, style = Type.Caption, color = Ink.TextLow)
                }
                if (mode === MapStageMode.NoKey) {
                    DrawerSectionLabel("为什么是静态图")
                    Text(MAP_NO_KEY_LINE, style = Type.Caption, color = Ink.TextLow)
                }
                // —— A. 行程段 ——
                DrawerSectionLabel("行程")
                Text(
                    tripSummaryLine(ready, endpoints?.start != null, endpoints?.dest != null),
                    style = Type.Caption,
                    color = Ink.TextMid,
                )
                // 开始/停止导航不按 mode 设闸：演示导航喂的是圆屏指引，与这块底图是不是 SDK 无关。
                // v1 §二 A 段在降级两格同样可达（验收 2 的口径是"抽屉内可达"，不是"SDK 内可达"）
                DrawerAction(
                    if (navOn != null) "停止导航" else "开始导航",
                    tint = Ink.Sat,
                    icon = MIcons.nav,
                ) {
                    if (navOn != null) app.stopNav() else app.startDemoNav()
                }
                if (mode === MapStageMode.Sdk) {
                    if (ready != null) {
                        DrawerAction("用高德导航去「${ready.destLabel}」", tint = Ink.Sat, icon = MIcons.navHome) {
                            app.openAmapNav(ready.destLabel)
                        }
                    }
                }
                // —— 批次 C：四项判据的抽屉内可见回执（纯函数；状态全部读 AppRuntime 既有流，不新写链路）——
                val routePlan = app.routePlan.collectAsState().value
                val candNote = app.destCandidatesNote.collectAsState().value
                val candCount = app.destCandidates.collectAsState().value.size
                val navState = app.navState.collectAsState().value
                val amapNav = app.amapNav.collectAsState().value
                searchFeedbackLine(
                    searchPhase(candNote, candCount, routePlan is AppRuntime.RoutePlan.Planning),
                    candNote, candCount,
                )?.let { Text(it, style = Type.Caption, color = Ink.TextMid, modifier = Modifier.testTag("drawer-search-feedback")) }
                routeStatusLine(routePlan)?.let {
                    Text(it, style = Type.Caption, color = Ink.TextMid, modifier = Modifier.testTag("drawer-route-status"))
                }
                navGuidanceLine(navState)?.let {
                    Text(it, style = Type.Caption, color = Ink.TextMid, modifier = Modifier.testTag("drawer-nav-guidance"))
                }
                amapLaunchLine(amapNav)?.let {
                    Text(it, style = Type.Caption, color = Ink.TextLow, modifier = Modifier.testTag("drawer-amap-launch"))
                }
                // —— B. 车辆操作段 ——
                DrawerSectionLabel("车辆操作")
                if (dkConfigured) {
                    Row(horizontalArrangement = Arrangement.spacedBy(Grid.x8)) {
                        Box(modifier = Modifier.weight(1f)) {
                            DrawerAction("解锁", tint = Ink.Alert, icon = MIcons.lockOpen) {
                                app.doorCommand(AppRuntime.DoorAction.Unlock)
                            }
                        }
                        Box(modifier = Modifier.weight(1f)) {
                            DrawerAction("锁门", tint = Ink.Alert, icon = MIcons.lockClosed) {
                                app.doorCommand(AppRuntime.DoorAction.Lock)
                            }
                        }
                    }
                    Text(
                        "要先在「我的」放开「不可逆动作」，再点第二次才发送。",
                        style = Type.Caption,
                        color = Ink.TextLow,
                    )
                } else {
                    Text("数字钥匙未接入：解锁/锁门去「车况」标签的数字钥匙卡。", style = Type.Caption, color = Ink.TextLow)
                }
                // 寻车并入（v1 §二）：标记当前手机定位；车位画在图上（已有 parkLat/parkLng）
                DrawerAction("标记当前手机定位", tint = Ink.Sat, icon = MIcons.parking) {
                    val spot = app.recordParkingSpot()
                    app.say(
                        if (spot) "车位记下了 ${app.parkingSpot.value?.describe()}"
                        else "这次没记上：手机定位无效（到开阔处等一下再点）",
                    )
                }
                val spot = app.parkingSpot.collectAsState().value
                if (spot != null) {
                    Text("车位：${spot.describe()}", style = Type.Caption, color = Ink.TextMid)
                }
                // 围栏状态一行（v1 §二段底）：口径同 FenceCard —— 卫星不接，只做入口与状态展示
                val breached = fence != null && fence.active && !fence.inside
                Text(
                    when {
                        fence == null || !fence.active -> "电子围栏没开：到圆屏「亲子陪伴」页设一块范围并打开"
                        breached -> "已越界" + (fence.distM?.let { " %.0f 米".format(-it) } ?: "")
                        else -> "在围栏内" + (fence.distM?.let { "，离边界 %.0f 米".format(it) } ?: "")
                    },
                    style = Type.Caption,
                    color = if (breached) Ink.Alert else Ink.TextMid,
                    modifier = Modifier.announceChange(),
                )
                // —— 图例（v1 §一.3：提示层收进抽屉底部）——
                Spacer(Modifier.height(Grid.x4))
                Text(
                    mapLayerNote(
                        routeSteps = ready?.route?.steps?.size ?: 0,
                        hasCar = dk.parkLat != null && dk.parkLng != null,
                        hasStart = endpoints?.start != null,
                        hasDest = endpoints?.dest != null || ready != null,
                    ),
                    style = Type.Mono,
                    color = Ink.TextMid,
                )
                readoutLine?.let { Text(it, style = Type.Caption, color = Ink.TextLow) }
                Text(
                    "图例：C 车 · S 起点 · D 终点 · M 手机（配色与地图卡同一套）",
                    style = Type.Mono,
                    color = Ink.TextLow,
                )
            }
        }
    }
}

/** 把手行那一句话：定位地址 + 电量/油量（取数字钥匙卡数据，v1 §二"常驻第一行"）。没有数就明说 */
internal fun drawerHandleLine(
    parkAddress: String?,
    chargePercent: Int?,
    oilVolumeMl: Int?,
): String {
    val where = parkAddress?.takeIf { it.isNotBlank() } ?: "车还没定位"
    val energy = when {
        chargePercent != null -> "电 ${chargePercent}%"
        oilVolumeMl != null -> "油 ${(oilVolumeMl / 1000.0).roundToInt()}L"
        else -> null
    }
    return if (energy == null) where else "$where · $energy"
}

/** 行程段摘要行：起终点、段数、里程、耗时。没有路线就明说还缺什么（不编数） */
internal fun tripSummaryLine(
    ready: AppRuntime.RoutePlan.Ready?,
    hasStart: Boolean,
    hasDest: Boolean,
): String {
    val r = ready?.route
    if (r == null) {
        val missing = buildList {
            if (!hasStart) add("起点")
            if (!hasDest) add("目的地")
        }
        return if (missing.isEmpty()) "还没算路线" else "还没算路线：缺 ${missing.joinToString("和")}（先定位/选目的地）"
    }
    val km = if (r.totalM >= 1000) "%.1f km".format(r.totalM / 1000.0) else "${r.totalM} 米"
    return "去「${ready.destLabel}」· ${r.steps.size} 段 · $km · 约 ${r.etaSec / 60} 分钟"
}
