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
import androidx.compose.foundation.layout.size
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
import androidx.compose.runtime.saveable.rememberSaveable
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
 * 全屏地图页（车辆页 · 出行标签的「地图入口卡」进来）。
 *
 * **交互方案 v1（12-12 owner 拍板「OK，先按你说的做」）**：出行不再是一叠卡片，而是一张全屏
 * 可交互地图（对标高德），车在哪、路线怎么走、寻车/围栏等操作全部长在这张图上。三层骨架：
 *
 *  1. **底图层**：[MapLive]（高德 3D SDK 可拖可缩；无 key/未授权降级静态图，逻辑原样保留）铺满全屏。
 *  2. **浮窗层**：左上返回+标题（GhostAction 沿用）；顶部目的地搜索条（**视觉壳子**——
 *     搜索/POI 解析归新机1，输入行为与现状一致：敲回车走 [AppRuntime.searchDestinations]，
 *     候选点一条走 [AppRuntime.selectDestination]，不新写解析逻辑）；右下图层控制竖排
 *     （日/夜、回中、缩放 +/-）；底部一张可拖拽收起的「出行面板」抽屉（[TravelDrawer]）。
 *  3. **提示层**：mapLayerNote/readout 那套诚实自曝文案收进抽屉底部「图例」小字行，不再占固定版面。
 *
 * 历史约束原样有效（都是做错了**不报错**的）：
 *
 * 1. **两把 key 不是一档**：`amap.key` 是 Web 服务档（静态图/算路 REST），SDK 要「Android 平台」档
 *    （包名+签名 SHA-1 绑定）。分 [AppRuntime.amapConfigured] 与 [AppRuntime.amapSdkConfigured] 两个开关。
 * 2. **隐私合规在 MapView 之前**：`MapsInitializer.updatePrivacyShow/updatePrivacyAgree` 必须早于
 *    MapView 构造，且之前必须有 [AppRuntime.agreeMapSdk] 这个明确动作。见 [MapLive]。
 * 3. **坐标系**：路线折线是 GCJ-02 原样喂 SDK；车位/起终点/手机定位是 WGS-84，必须过 `AMapGeo.wgsToGcj`。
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
 * 地图入口卡上那颗大按钮的文案（v1 §三，原地图卡入口收敛进入口卡）。**跟着 key 走**：
 * 这台发布机没烧 SDK key 时按钮不许承诺"能拖、能缩" —— 点进去是静态图，卡片就在替鉴权状态编故事。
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
 * 抽屉底部「图例」行。**Loaded 时返回 null**：图好好画着的时候不该有文字压着抢注意力。
 * 三档各自的下一步指向不同地方，这是「失败原因必须可分辨」在这页的形状。
 * 降级两格也返回 null：那两段长文案由抽屉展开区自己念，底部再重复一遍就是同屏两处一模一样的两段话。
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

/** 产品界面只报「图上画了什么」；实现口径（底图来自高德服务器）留 logcat / 工程回执 */
fun mapLayerNoteUi(
    routeSteps: Int,
    hasCar: Boolean,
    hasStart: Boolean,
    hasDest: Boolean,
): String = mapLayerNote(routeSteps, hasCar, hasStart, hasDest).substringBefore("（").trim()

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

/** 抽屉的三个真实形态。**互斥**：把手（单行）/ 半屏（展开）/ 全屏（滑到顶） */
enum class DrawerShape { Handle, Half, Full }

/** 抽屉形态的纯函数判定，单测钉这把尺子 */
fun drawerShape(dragFraction: Float): DrawerShape = when {
    dragFraction <= 0f -> DrawerShape.Handle
    dragFraction >= 1f -> DrawerShape.Full
    else -> DrawerShape.Half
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

    Box(modifier = Modifier.fillMaxSize()) {
        // —— 底图层：铺满全屏 ——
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
        // —— 浮窗层：左上返回+标题、顶部搜索壳子、右下图层控制 ——
        Column(modifier = Modifier.fillMaxWidth().padding(horizontal = Grid.x8, vertical = Grid.x4)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(Grid.x8),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                GhostAction(text = "‹ 返回", onClick = { app.closeMapStage() })
                Text(mapStageTitle(mode), style = Type.Title, modifier = Modifier.weight(1f))
            }
            // 目的地搜索条（v1 §一.2）：视觉占位，输入行为与 NavDemoCard 那格一致 ——
            // 敲回车走 searchDestinations，候选摊出来点一条才 selectDestination。解析归高德 inputtips，不新写
            if (mode === MapStageMode.Sdk) {
                var dest by rememberSaveable { mutableStateOf("") }
                val candidates = app.destCandidates.collectAsState().value
                DestSearchBar(
                    dest = dest,
                    onDest = { dest = it },
                    onSearch = { if (dest.isNotBlank()) app.searchDestinations(dest) },
                )
                if (candidates.isNotEmpty()) {
                    Column(
                        modifier = Modifier.fillMaxWidth()
                            .background(Ink.Card, RoundedCornerShape(Round.Card))
                            .padding(horizontal = Grid.x8, vertical = Grid.x4),
                    ) {
                        candidates.take(4).forEach { tip ->
                            val dist = tip.distanceM?.let {
                                if (it < 1000) "${it}m" else "%.1fkm".format(it / 1000.0)
                            }.orEmpty()
                            Row(
                                modifier = Modifier.fillMaxWidth()
                                    .clickable { app.selectDestination(tip) }
                                    .padding(Grid.x8),
                                horizontalArrangement = Arrangement.spacedBy(Grid.x8),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(tip.display, style = Type.Caption, color = Ink.TextMid, modifier = Modifier.weight(1f))
                                if (dist.isNotEmpty()) Text(dist, style = Type.Mono, color = Ink.Sat)
                            }
                        }
                    }
                }
            }
        }
        // 右下：图层控制竖排（日/夜、回中、缩放）。Sdk 模式才有真图面可切
        if (mode === MapStageMode.Sdk) {
            Column(
                modifier = Modifier.align(Alignment.BottomEnd).padding(end = Grid.x8, bottom = 168.dp),
                verticalArrangement = Arrangement.spacedBy(Grid.x4),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                LayerControlButton(if (night) "日" else "夜") { night = !night }
                LayerControlButton("回中") { app.requestMapRecenter() }
                LayerControlButton("+") { app.zoomMap(by = 1) }
                LayerControlButton("−") { app.zoomMap(by = -1) }
            }
        }
        // —— 浮窗层 · 底部出行面板抽屉（NoKey/NeedConsent 也在：降级路径抽屉照用，文案写清原因） ——
        TravelDrawer(
            app = app,
            mode = mode,
            ready = ready,
            readoutLine = mapReadoutLine(mode, readout),
            modifier = Modifier.align(Alignment.BottomCenter),
        )
    }
}

/** 右下角那组小按钮：圆形、半透明卡底，一目了然但不抢图 */
@Composable
private fun LayerControlButton(label: String, onClick: () -> Unit) {
    val src = remember { MutableInteractionSource() }
    Box(
        modifier = Modifier
            .pressScale(src, LocalReduceMotion.current)
            .size(44.dp)
            .background(Ink.Card.copy(alpha = 0.88f), RoundedCornerShape(22.dp))
            .clickable(interactionSource = src, indication = null, onClick = onClick)
            .pressRipple(src),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, style = Type.Body.copy(color = Ink.TextHigh))
    }
}

/** 顶部目的地搜索条（v1 的"视觉壳子"）。壳子的意思是不新写解析：逻辑与 NavDemoCard 那格同源 */
@Composable
private fun DestSearchBar(dest: String, onDest: (String) -> Unit, onSearch: () -> Unit) {
    InkField(
        value = dest,
        onValueChange = onDest,
        placeholder = "搜地点：路名 / 小区 / 门店",
        onSubmit = onSearch,
        trailing = {
            androidx.compose.material3.IconButton(onClick = onSearch) {
                androidx.compose.material3.Icon(MIcons.send, contentDescription = "搜地点", tint = Ink.Sat)
            }
        },
    )
}

/**
 * 降级那一格：把静态位图铺满整屏（抽屉压在它上面），图例收进抽屉的「图例」行，并明说这不是可交互底图。
 */
@Composable
private fun StaticMapBody(app: AppRuntime) {
    val image = app.mapImage.collectAsState().value
    val note = app.mapNote.collectAsState().value
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        val bmp = image
        if (bmp != null) {
            // 只写 fillMaxWidth 不够：非滚动容器里高度不受约束时 Fit 会留边；按真实比例把高度钉住
            Image(
                bitmap = bmp.asImageBitmap(),
                contentDescription = "车的位置与这一轮路线（静态图）",
                modifier = Modifier.fillMaxWidth()
                    .aspectRatio(bmp.width.toFloat() / bmp.height.toFloat())
                    .clip(RoundedCornerShape(Round.Card)),
                contentScale = ContentScale.Fit,
            )
        } else {
            Text(
                note ?: "还没出图：没有车位也没有路线，画不出静态图。",
                style = Type.Caption,
                color = Ink.TextLow,
            )
        }
    }
}

/** 同意那一格：动作只有一个是"确认"，所以把它做成页面上唯一醒目的按钮（铺满整屏，抽屉压在上面） */
@Composable
private fun ConsentBody(onAgree: () -> Unit) {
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
                "不确认也能用：地图入口卡上的静态图不受这一条影响。",
                style = Type.Caption,
                color = Ink.TextLow,
            )
        }
    }
}

/** 本页唯一的强动作，做成和工程页同款的实心按钮，不用 GhostAction —— 那一眼看着不像能按。
 *  internal：v1 的地图入口卡那颗大按钮与它同款，共用一处形状（[MapCard]） */
@Composable
internal fun PrimaryTextAction(text: String, onClick: () -> Unit) {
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
