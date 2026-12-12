package com.carpet.satdemo.app.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.amap.api.maps.AMap
import com.amap.api.maps.CameraUpdateFactory
import com.amap.api.maps.MapView
import com.amap.api.maps.MapsInitializer
import com.amap.api.maps.model.BitmapDescriptor
import com.amap.api.maps.model.BitmapDescriptorFactory
import com.amap.api.maps.model.LatLng
import com.amap.api.maps.model.LatLngBounds
import com.amap.api.maps.model.MarkerOptions
import com.amap.api.maps.model.PolylineOptions
import com.carpet.satdemo.app.AMapGeo
import com.carpet.satdemo.app.AMapStatic
import com.carpet.satdemo.app.AppRuntime
import com.carpet.satdemo.app.PlannedRoute
import com.carpet.satdemo.core.protocol.GeodeticPosition

/**
 * 这一页唯一碰高德 SDK 类型的地方。**单独成文件是这层的存在理由**：
 * Robolectric 里 `MapView` 一构造就崩（native 渲染），所以测试一律传 `amapAndroidKey = ""`，
 * [MapStage] 永远停在 NoKey 那一格，这个类连加载都不该发生。写进同一个文件的话，
 * 顶层函数会编进同一个类，测试路径就有机会触发对它做校验。
 *
 * 两处顺序不能调换，都是**做错了也不报错**的：
 *  - `updatePrivacyShow` / `updatePrivacyAgree` 必须**早于 `MapView` 构造**。少这一步地图区纯白，
 *    异常也不抛一个。这里的 agree 传的是"用户在这页点过确认" —— [mapStageMode] 只有同意过才返回
 *    Sdk，所以是转达意愿，不是替他同意。
 *  - 折线用 [PlannedRoute.polyline] 的 GCJ-02 原样（高德自己返回的），而车位 / 起终点是 WGS-84，
 *    进 SDK 前必须过 [AMapGeo.wgsToGcj]。两类点混着取最容易搞反，所以下面**按来源分开写**，不统一成一个循环。
 */
object MapLive {

    @Composable
    fun Stage(app: AppRuntime, night: Boolean, onLoaded: () -> Unit, onFailed: (String) -> Unit) {
        val ctx = LocalContext.current
        val ready = app.routePlan.collectAsState().value as? AppRuntime.RoutePlan.Ready
        val dk = app.digitalKey.collectAsState().value
        val eps = app.navEndpoints.collectAsState().value
        // 手机自己的定位（LocationMonitor 每 2s 推一颗；静态图早就在画 M，SDK 图 12-05 起同权）
        val self = app.selfFix.collectAsState().value
        val route = ready?.route
        val park = dk.parkLat to dk.parkLng

        val built = remember {
            runCatching {
                MapsInitializer.updatePrivacyShow(ctx, true, true)
                MapsInitializer.updatePrivacyAgree(ctx, true)
                MapView(ctx).apply { onCreate(null) }
            }
        }
        LaunchedEffect(built) {
            built.exceptionOrNull()?.let {
                onFailed(
                    "高德底图起不来：这台包的 key 或签名不匹配，可在「我的 · 工程模式」核对。",
                )
            }
        }
        val view = built.getOrNull()
        if (view == null) {
            Box(modifier = Modifier.fillMaxSize().padding(Grid.x24), contentAlignment = Alignment.Center) {
                Text(
                    "底图没起来。地图卡上的静态图仍能看位置和路线。",
                    style = Type.Caption,
                    color = Ink.TextLow,
                )
            }
            return
        }

        val map = remember(view) { view.map }
        DisposableEffect(view) {
            view.onResume()
            onDispose {
                view.onPause()
                view.onDestroy()
            }
        }
        LaunchedEffect(map) { map.setOnMapLoadedListener { onLoaded() } }

        // 只有"换了另一条路线"才重新取景。挂在 1 Hz 的导航 tick 上重设相机，用户每拖一次就被弹回去
        var lastFit by remember { mutableIntStateOf(Int.MIN_VALUE) }

        // 首颗定位自动居中一次：拿到「我在哪」就该让用户看见，不用他再找按钮。
        // 只做一次——之后用户拖到哪就是哪，定位每 2s 刷新一次要是都跟着转，图就没法看了
        var selfCentered by remember { mutableStateOf(false) }
        LaunchedEffect(self?.pos) {
            val fix = self ?: return@LaunchedEffect
            if (!selfCentered) {
                selfCentered = true
                map.animateCamera(CameraUpdateFactory.newLatLngZoom(gcj(fix.pos), 15f))
            }
        }

        // 图层控制（v1 §一.2，MapStage 右下竖排）的相机指令在这里落地。
        // seq=0 是初值，不是用户按的；每按一次 seq 变，effect 重发（见 AppRuntime.mapCamCmd 注释）。
        // 渲染层本身（drawLayers/fitAll 的取点与配色）一个字没动 —— 这里只是把既有动作换了个触发源。
        val camCmd = app.mapCamCmd.collectAsState().value
        LaunchedEffect(camCmd) {
            val (seq, cmd) = camCmd
            if (seq == 0) return@LaunchedEffect
            when (cmd) {
                AppRuntime.MapCam.Recenter -> {
                    // 回中口径与 v1 默认取景同一条尺：车在哪就在哪，没车位取起终点，什么都没有就明说
                    val at = carPoint(park)
                    when {
                        at != null -> map.animateCamera(CameraUpdateFactory.newLatLngZoom(at, 16f))
                        overlayPoints(route, park, eps, self?.pos).isNotEmpty() ->
                            fitAll(map, overlayPoints(route, park, eps, self?.pos), ctx)
                        else -> app.say("还没有可回中的点：既没车位也没路线，先跑一轮自检或选个目的地")
                    }
                }
                AppRuntime.MapCam.ZoomIn -> map.animateCamera(CameraUpdateFactory.zoomBy(1f))
                AppRuntime.MapCam.ZoomOut -> map.animateCamera(CameraUpdateFactory.zoomBy(-1f))
            }
        }

        Box(modifier = Modifier.fillMaxSize()) {
            AndroidView(
                factory = { view },
                modifier = Modifier.fillMaxSize(),
                update = { v ->
                    val m = v.map
                    m.uiSettings.apply {
                        setZoomControlsEnabled(false)
                        setCompassEnabled(false)
                        setMyLocationButtonEnabled(false)
                        setScaleControlsEnabled(true)
                        setTiltGesturesEnabled(false)
                    }
                    m.mapType = if (night) AMap.MAP_TYPE_NIGHT else AMap.MAP_TYPE_NORMAL
                    drawLayers(ctx, m, route, park, eps, self?.pos)
                    val token = route?.let { System.identityHashCode(it) } ?: 0
                    if (token != lastFit) {
                        lastFit = token
                        fitAll(m, overlayPoints(route, park, eps, self?.pos), ctx)
                    }
                },
            )
            // 手势是这页存在的理由，但 SDK 不会告诉用户"这里能拖"，所以留一句安静的提示；
            // 定位状态挂在同一行：M 徽标为什么不在，站在这页的人不用猜（权限没开时这句就是答案）。
            // v1 起这句挪到**左下**：顶栏那一带现在归浮窗层（返回/标题/搜索条），左上会撞字
            Text(
                "底图可拖动 · 双指缩放" + when {
                    self?.hdop != null -> " · 定位中 ±${self.hdop!!.toInt()}m"
                    self != null -> " · 定位中"
                    else -> " · 定位：还没拿到（检查位置权限，或到露天处等几秒）"
                },
                style = Type.Mono,
                color = Ink.TextMid,
                modifier = Modifier.align(Alignment.BottomStart).padding(start = Grid.x8, bottom = 64.dp),
            )
            // v1 §一.2：原先这排「看全程 / 重新定位 / 车标居中」悬浮钮收进右下图层控制竖排
            // （回中=车优先、没车取起终点；缩放两档）。取景动作换了触发源，逻辑仍在上面两段里。
        }
    }

    /** 车标来自数字钥匙，是 **WGS-84** —— 转 GCJ-02 才能和高德底图对得上 */
    private fun carPoint(park: Pair<Double?, Double?>): LatLng? {
        val lat = park.first ?: return null
        val lng = park.second ?: return null
        return gcj(GeodeticPosition.of(lat, lng))
    }

    private fun overlayPoints(
        route: PlannedRoute?,
        park: Pair<Double?, Double?>,
        eps: AppRuntime.NavEndpoints?,
        self: GeodeticPosition? = null,
    ): List<LatLng> {
        val out = ArrayList<LatLng>()
        route?.polyline?.forEach { out += LatLng(it.latitude.degrees, it.longitude.degrees) }
        carPoint(park)?.let { out += it }
        eps?.start?.let { out += gcj(it) }
        eps?.dest?.let { out += gcj(it) }
        self?.let { out += gcj(it) }
        return out
    }

    private fun gcj(p: GeodeticPosition): LatLng {
        val g = AMapGeo.wgsToGcj(p)
        return LatLng(g.latitude.degrees, g.longitude.degrees)
    }

    /** 叠图层前先 `clear()`：SDK 的 add* 是**累加**的，不清就在同一张图上叠出重影路线 */
    private fun drawLayers(
        ctx: Context,
        map: AMap,
        route: PlannedRoute?,
        park: Pair<Double?, Double?>,
        eps: AppRuntime.NavEndpoints?,
        self: GeodeticPosition? = null,
    ) {
        map.clear()
        if (route != null && route.polyline.size >= 2) {
            val pts = ArrayList<LatLng>(route.polyline.size)
            route.polyline.forEach { pts += LatLng(it.latitude.degrees, it.longitude.degrees) }
            map.addPolyline(
                PolylineOptions()
                    .addAll(pts)
                    .width(dp(ctx, 5f))
                    .color(alpha(amapColor(AMapStatic.COLOR_ROUTE), 0xe6))
                    .zIndex(2f),
            )
        }
        // 徽标字母沿用静态图图例那套读法（C=车 / D=终点 / S=这一轮起点 / M=手机自己），跳页时不用重新认
        carPoint(park)?.let { map.addMarker(marker(ctx, it, "C", AMapStatic.COLOR_VEHICLE, 6f)) }
        eps?.dest?.let { map.addMarker(marker(ctx, gcj(it), "D", AMapStatic.COLOR_DEST, 5f)) }
        eps?.start?.let { map.addMarker(marker(ctx, gcj(it), "S", AMapStatic.COLOR_POINT, 4f)) }
        self?.let { map.addMarker(marker(ctx, gcj(it), "M", AMapStatic.COLOR_SELF, 7f)) }
    }

    private fun marker(ctx: Context, at: LatLng, letter: String, hex: String, z: Float) =
        MarkerOptions().position(at).icon(badge(ctx, letter, amapColor(hex))).anchor(0.5f, 0.5f).zIndex(z)

    /** 圆形字母徽标：SDK 没有"带字的 marker"这种入口，只能自己出位图 */
    private fun badge(ctx: Context, letter: String, fill: Int): BitmapDescriptor {
        val px = (dp(ctx, 17f) * 2f).toInt().coerceAtLeast(48)
        val bmp = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val radius = px / 2f - dp(ctx, 1f)
        canvas.drawCircle(px / 2f, px / 2f, radius, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = fill })
        canvas.drawCircle(
            px / 2f, px / 2f, radius,
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                style = Paint.Style.STROKE
                strokeWidth = dp(ctx, 1.5f)
            },
        )
        val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = px * 0.44f
            textAlign = Paint.Align.CENTER
            isFakeBoldText = true
        }
        val fm = text.fontMetrics
        canvas.drawText(letter, px / 2f, px / 2f - (fm.ascent + fm.descent) / 2f, text)
        return BitmapDescriptorFactory.fromBitmap(bmp)
    }

    private fun fitAll(map: AMap, points: List<LatLng>, ctx: Context) {
        when {
            points.isEmpty() -> Unit
            points.size == 1 -> map.animateCamera(CameraUpdateFactory.newLatLngZoom(points[0], 15f))
            else -> {
                val b = LatLngBounds.Builder()
                points.forEach { b.include(it) }
                map.animateCamera(CameraUpdateFactory.newLatLngBounds(b.build(), dp(ctx, 36f).toInt()))
            }
        }
    }

    /** 颜色从 [AMapStatic] 那六个常量取，静态图和 SDK 图面就只有一处定义 */
    private fun amapColor(hex: String): Int = Color.parseColor("#" + hex.removePrefix("0x"))

    private fun alpha(argb: Int, a: Int): Int = (a shl 24) or (argb and 0x00ffffff)

    private fun dp(ctx: Context, value: Float): Float = value * ctx.resources.displayMetrics.density
}
