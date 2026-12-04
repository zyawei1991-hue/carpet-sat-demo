package com.carpet.satdemo.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.carpet.satdemo.app.AppRuntime
import kotlinx.coroutines.delay

/**
 * 全屏地图页（车辆页 · 地图卡里「打开全屏地图」进来的）。
 *
 * owner 12-03 那句「导航和地图还是太山寨了，不能换成像高德一样的可交互地图吗」要的是**能拖能缩**，
 * 而静态位图那条路（[MapCard]）天生给不了 —— 它是一张图，不是一个视图。所以这页引高德 3D 地图 SDK，
 * 静态图**不删**：它仍然是没烧 SDK key 时的降级视图，也是这页 NoKey 那一格的内容。
 *
 * 三条硬约束，都是这页容易做错、做错了又**不报错**的：
 *
 * 1. **两把 key 不是一档**。`local.properties` 的 `amap.key` 是 Web 服务档（静态图 / 算路 REST），
 *    SDK 要的是「Android 平台」档，鉴权看**包名 + 签名证书 SHA-1**这对绑定。把 Web 那把填进
 *    manifest，编译一样过、地图区一样白，运行期只在 logcat 里留一句 `INVALID_USER_SCODE`。
 *    所以这里分两个开关：[AppRuntime.amapConfigured]（Web 档，管算路和静态图）和
 *    [AppRuntime.amapSdkConfigured]（SDK 档，只管这页能不能真渲染）。
 * 2. **隐私合规在 MapView 之前**。`MapsInitializer.updatePrivacyShow/updatePrivacyAgree` 必须早于
 *    `MapView` 构造，否则地图不初始化且同样不报错。见 [MapLive]，而那一步之前界面上必须已经
 *    有 [AppRuntime.agreeMapSdk] 这个明确动作 —— 这条同意是 SDK 侧要求的，不是我们自己加的。
 * 3. **坐标系**。[AppRuntime.RoutePlan] 的折线是高德原生返回的 GCJ-02，**原样喂给 SDK**；
 *    车辆位置、起终点是 WGS-84，进 SDK 前必须走 `AMapGeo.wgsToGcj`。少转这一步，车标偏出 50~700 米，
 *    而地图上没有任何东西提示这件事。
 *
 * 高德类型一个都不出现在本文件里 —— 全部关在 [MapLive]。没有 SDK key、没有同意时，
 * 那个类根本不会被加载，Robolectric 里这页也只走纯函数和文案分支。
 */

/** 这一页能处于的三种真实状态。**互斥且穷尽**，顺序即优先级 */
enum class MapStageMode { NoKey, NeedConsent, Sdk }

fun mapStageMode(sdkConfigured: Boolean, consented: Boolean): MapStageMode = when {
    !sdkConfigured -> MapStageMode.NoKey
    !consented -> MapStageMode.NeedConsent
    else -> MapStageMode.Sdk
}

/** SDK 说"图加载完了"之前的三档读法。超时那一档必须自己承认，不能一直"初始化中" */
enum class MapReadout { Waiting, Loaded, Stalled }

const val MAP_LOAD_TIMEOUT_MS = 4000

fun mapReadout(loaded: Boolean, waitedMs: Int, timeoutMs: Int = MAP_LOAD_TIMEOUT_MS): MapReadout =
    if (loaded) MapReadout.Loaded else if (waitedMs >= timeoutMs) MapReadout.Stalled else MapReadout.Waiting

/**
 * 地图卡上那个入口的文案。**跟着 key 走**：原来一律写"能拖、能缩"，
 * 而这台发布机根本没烧 SDK key，点进去就是静态图 —— 卡片替 SDK 的鉴权状态编了个故事。
 */
fun mapStageEntryLabel(sdkConfigured: Boolean): String =
    if (sdkConfigured) "打开全屏地图（能拖、能缩）" else "打开全屏地图（静态底图）"

/**
 * 顶栏标题。**跟着 mode 走**：12-04 的 NATIVE 实拍里，没烧 SDK key 那一格和待同意那一格
 * 都顶着"地图 · 可拖动缩放"，等于页面上第一句话就在撒谎 —— 标题是这一屏最先被读到的字。
 */
fun mapStageTitle(mode: MapStageMode): String = when (mode) {
    MapStageMode.NoKey -> "地图 · 静态底图"
    MapStageMode.NeedConsent -> "地图 · 待确认"
    MapStageMode.Sdk -> "地图 · 可拖动缩放"
}

/**
 * 底下那一行说明。**Loaded 时返回 null**：图好好画着的时候不该有文字压在下面抢注意力。
 * 三档各自的下一步指向不同地方，这是本仓库一贯的「失败原因必须可分辨」在这页的形状。
 *
 * 降级两格也返回 null：那两段长文案由页面主体自己念（NoKey 在 [StaticMapBody] 的展开注记里、
 * NeedConsent 在 [ConsentBody] 的正文里），底部再重复一遍就是同屏两处一模一样的两段话 ——
 * 12-04 的 NATIVE 实拍里看得出来，这一条一眼就是没排过版。底部只留**还没被主体说过**的：SDK 的加载态。
 */
fun mapReadoutLine(mode: MapStageMode, readout: MapReadout): String? = when (mode) {
    MapStageMode.NoKey, MapStageMode.NeedConsent -> null
    MapStageMode.Sdk -> when (readout) {
        MapReadout.Loaded -> null
        MapReadout.Waiting -> "地图初始化中…"
        MapReadout.Stalled -> MAP_STALLED_LINE
    }
}

const val MAP_NO_KEY_LINE =
    "这台没配「Android 平台」的高德 key（amap.android.key），所以显示静态图：能看位置和路线，不能拖、不能缩。（和算路用的那把 Web key 不是同一把）"

const val MAP_CONSENT_LINE =
    "高德底图确认后才开始加载：它会把设备信息、位置和网络状态发给高德服务器。没确认前这一格不联网、不出图。"

const val MAP_STALLED_LINE =
    "4 秒了底图还没出来：多半是 key 档位或签名不匹配，界面上只会白成一片。可到「我的 · 工程模式」核对这台包的 key。"

/**
 * 这一轮往地图上叠了什么。**只列真叠上去的**，并把段数念出来：
 * 演示时最尴尬的是"看着有张地图"但其实一个点都没画，这一行就是为了让那种情况当场自曝。
 */
fun mapLayerNote(
    routeSteps: Int,
    hasCar: Boolean,
    hasStart: Boolean,
    hasDest: Boolean,
): String {
    val bits = buildList {
        if (routeSteps > 0) add("路线 $routeSteps 段")
        if (hasStart) add("起点")
        if (hasDest) add("终点")
        if (hasCar) add("车标")
    }
    return if (bits.isEmpty()) {
        "这一轮没有可叠加的东西：既没算出路线，也没拿到车位。"
    } else {
        "图上画了：" + bits.joinToString(" · ") + "（底图与路线走向由高德服务器返回）"
    }
}

/** 挂在根层的页中页，形状照工程模式那一格：不重建 Tab，也不动链路。 */
@Composable
fun MapStageOverlay(app: AppRuntime) {
    if (!app.mapStage.collectAsState().value) return
    // 这页自己画了返回入口，但系统 Back 也得接住：不然在演示台上按返回直接退到桌面
    BackHandler { app.closeMapStage() }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Ink.Deep)
            .windowInsetsPadding(WindowInsets.systemBars)
            .testTag("map-stage")
            .semantics { contentDescription = "全屏地图页" },
    ) { MapStage(app) }
}

@Composable
private fun MapStage(app: AppRuntime) {
    val agreed = app.mapSdkAgreed.collectAsState().value
    val mode = mapStageMode(app.amapSdkConfigured, agreed)
    val route = app.routePlan.collectAsState().value
    val dk = app.digitalKey.collectAsState().value
    val endpoints = app.navEndpoints.collectAsState().value

    // 夜间图面只存这一份，往下传给渲染层。上一版在渲染层和按钮层各存一份，点一次翻不回原样
    var night by remember { mutableStateOf(false) }
    var loaded by remember { mutableStateOf(false) }
    var waitedMs by remember { mutableStateOf(0) }
    LaunchedEffect(mode) {
        loaded = false
        waitedMs = 0
        while (mode === MapStageMode.Sdk && !loaded && waitedMs < MAP_LOAD_TIMEOUT_MS) {
            delay(250)
            waitedMs += 250
        }
    }
    val readout = mapReadout(loaded, waitedMs)
    val ready = route as? AppRuntime.RoutePlan.Ready

    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = Grid.x8, vertical = Grid.x4),
            horizontalArrangement = Arrangement.spacedBy(Grid.x8),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            GhostAction(text = "‹ 返回", onClick = { app.closeMapStage() })
            Text(mapStageTitle(mode), style = Type.Title, modifier = Modifier.weight(1f))
            if (mode === MapStageMode.Sdk) {
                Chip(label = if (night) "日间" else "夜间", selected = night, onClick = { night = !night })
            }
        }
        Box(modifier = Modifier.fillMaxWidth().weight(1f)) {
            when (mode) {
                MapStageMode.NoKey -> StaticMapBody(app)
                MapStageMode.NeedConsent -> ConsentBody(onAgree = {
                    app.agreeMapSdk()
                    app.say("已确认，开始加载地图")
                })
                MapStageMode.Sdk -> MapLive.Stage(
                    app = app,
                    night = night,
                    onLoaded = { loaded = true },
                    onFailed = { line -> app.say(line) },
                )
            }
        }
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = Grid.Page, vertical = Grid.Inner),
            verticalArrangement = Arrangement.spacedBy(Grid.x4),
        ) {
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
            mapReadoutLine(mode, readout)?.let {
                Text(it, style = Type.Caption, color = Ink.TextLow)
            }
        }
    }
}

/** 降级那一格：把静态位图铺满，图例沿用地图卡那套读法，并明说这不是可交互底图 */
@Composable
private fun StaticMapBody(app: AppRuntime) {
    val image = app.mapImage.collectAsState().value
    val note = app.mapNote.collectAsState().value
    val dk = app.digitalKey.collectAsState().value
    val hasRoute = app.routePlan.collectAsState().value is AppRuntime.RoutePlan.Ready
    val hasStart = app.navEndpoints.collectAsState().value?.start != null
    // 12-04 实拍连着称出两种错法：顶对齐 ⇒ 屏幕下面一整片黑的，像没加载完；
    // 给图 weight(1f) ⇒ 图在框里被 Fit 上下留边，空洞只是从下面挪到了中间。
    // 这一格真正要的是「整块内容居中、装不下时还能滚」：外层 Box 负责居中，内层 Column 负责滚。
    // 图按自身比例铺开（fillMaxWidth + Fit），所以它的高度是宽度算出来的，不是被框撑出来的。
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(
            modifier = Modifier.verticalScroll(rememberScrollState()).padding(horizontal = Grid.Page),
            verticalArrangement = Arrangement.spacedBy(Grid.x12),
        ) {
            val bmp = image
            if (bmp != null) {
                // 只写 fillMaxWidth 不够：滚动列里高度不受约束，Image 的高度会退回位图自身高度，
                // 于是 Fit 把图缩成原始像素大小（12-04 实拍里那一块明显比屏幕窄）。按真实比例把高度钉住
                Image(
                    bitmap = bmp.asImageBitmap(),
                    contentDescription = "车的位置与这一轮路线（静态图）",
                    modifier = Modifier.fillMaxWidth()
                        .aspectRatio(bmp.width.toFloat() / bmp.height.toFloat())
                        .clip(RoundedCornerShape(Round.Card)),
                    contentScale = ContentScale.Fit,
                )
            } else {
                Box(
                    modifier = Modifier.fillMaxWidth().heightIn(min = 180.dp)
                        .background(Ink.Sunk, RoundedCornerShape(Round.Card))
                        .padding(Grid.x24),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        note ?: "还没出图：没有车位也没有路线，画不出静态图。",
                        style = Type.Caption,
                        color = Ink.TextLow,
                    )
                }
            }
            MapLegend(
                hasVehicle = dk.parkLat != null && dk.parkLng != null,
                hasDest = hasRoute,
                hasStart = hasStart,
                hasRoute = hasRoute,
            )
            CollapsableNote(label = "为什么不能拖", text = MAP_NO_KEY_LINE, expandedByDefault = true)
        }
    }
}

/** 同意那一格：动作只有一个是"确认"，所以把它做成页面上唯一醒目的按钮 */
@Composable
private fun ConsentBody(onAgree: () -> Unit) {
    // 同 StaticMapBody：外层居中、内层可滚，别用 CenterVertically 排布（内容超高时上面那截会被顶出去）
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(
            modifier = Modifier.verticalScroll(rememberScrollState())
                .padding(horizontal = Grid.Page, vertical = Grid.x24),
            verticalArrangement = Arrangement.spacedBy(Grid.x16),
            horizontalAlignment = Alignment.Start,
        ) {
            Text("用高德底图之前", style = Type.Title.copy(fontWeight = FontWeight.SemiBold))
            Text(MAP_CONSENT_LINE, style = Type.Body, color = Ink.TextMid)
            PrimaryTextAction(text = "确认并加载地图", onClick = onAgree)
            Text(
                "不确认也能用：地图卡上的静态图不受这一条影响。",
                style = Type.Caption,
                color = Ink.TextLow,
            )
        }
    }
}

/** 本页唯一的强动作，做成和工程页同款的实心按钮，不用 GhostAction —— 那一眼看着不像能按 */
@Composable
private fun PrimaryTextAction(text: String, onClick: () -> Unit) {
    val src = remember { MutableInteractionSource() }
    val reduce = LocalReduceMotion.current
    Box(
        modifier = Modifier
            .pressScale(src, reduce)
            .fillMaxWidth()
            .background(Ink.Sat, RoundedCornerShape(Round.Chip))
            .clickable(interactionSource = src, indication = null, onClick = onClick)
            .pressRipple(src)
            .padding(vertical = Grid.x16),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, style = Type.Title.copy(color = Ink.Deep))
    }
}
