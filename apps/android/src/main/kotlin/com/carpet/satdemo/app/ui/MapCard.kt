package com.carpet.satdemo.app.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import com.carpet.satdemo.app.AppRuntime

/**
 * 地图卡（车辆页 · 出行段）。owner 12-02 连着两句：「在地图中查看位置」「没有在地图中显示路线」——
 * 这两件事缺的是同一个东西：一个能把点画在地图上的面。此前数字钥匙只把定位念成一行地址文本，
 * 导航只在圆屏和自己的镜像卡上画折线，手机这侧始终没有"一张地图"。
 *
 * 一张卡同时说清两件事：**车现在在哪**（数字钥匙定位）+**这条路怎么走**（这一轮算好的路线）。
 * 用高德静态图（`AMapStatic`）——位图，不是可拖拽的实时地图，所以这里不假装它是导航仪；
 * 卡上的图例把每个点是谁讲明白（C=车 / D=终点 / M=手机），配色由 [AMapStatic] 一处定。
 *
 * 诚实纪律照旧：没配 key、没定位、没路线，**这一格写清楚为什么空着**，不摆一张假地图糊弄验收。
 */

@Composable
fun MapCard(s: CardScope) {
    val app = s.app
    val image by app.mapImage.collectAsState()
    val note by app.mapNote.collectAsState()
    val routePlan by app.routePlan.collectAsState()
    val navOn by app.navFeed.collectAsState()
    val dk by app.digitalKey.collectAsState()
    val configured = s.app.amapConfigured

    // 输入变了就重画一张：算好路线那一刻、起了一轮导航那一刻、或自检拿到车辆定位那一刻。
    // key 只挑"会让图变"的字段，避免每一拍 1 Hz 导航 tick 都去要一张新图。
    val routeKey = (routePlan as? AppRuntime.RoutePlan.Ready)?.let { System.identityHashCode(it.route) } ?: 0
    LaunchedEffect(configured, routeKey, System.identityHashCode(navOn), dk.parkLng, dk.parkLat) {
        if (configured) app.refreshMap()
    }

    InkCard(icon = MIcons.nav, tone = if (image != null) Tone.Sat else Tone.Neutral) {
        CardTitle(
            "地图 · 位置与路线",
            trailing = "刷新",
            trailingAction = { app.refreshMap(force = true) },
        )
        val bmp = image
        if (bmp != null) {
            Image(
                bitmap = bmp.asImageBitmap(),
                contentDescription = "车的位置与这一轮路线",
                modifier = Modifier.fillMaxWidth().height(200.dp).padding(vertical = Grid.Inner)
                    // 方角位图贴在 20dp 圆角卡里，四角各顶出一块直角，看着像截图没排过版
                    .clip(RoundedCornerShape(Round.Card))
                    // 地图是灰绿色调的位图，压在卡底上边缘会洇；一根 Track 框把它从卡里"裁"出来
                    .border(1.dp, Ink.Track, RoundedCornerShape(Round.Card)),
                contentScale = ContentScale.Fit,
            )
            MapLegend(
                hasVehicle = dk.parkLng != null && dk.parkLat != null,
                hasDest = routePlan is AppRuntime.RoutePlan.Ready,
                hasStart = navOn != null,
                hasRoute = navOn != null || routePlan is AppRuntime.RoutePlan.Ready,
            )        } else {
            Text(
                note ?: "还没出图",
                style = Type.Caption,
                color = Ink.TextLow,
            )
        }
        note?.let { if (bmp != null) Text(it, style = Type.Caption, color = Ink.TextLow) }
        // 静态位图能看不能动，owner 12-03 要的是「像高德一样」。入口留在这一格，
        // 页面里再分「有 SDK key / 待同意 / 没 key」三档。文案只说这一台真能做的事：
        // 有没有 SDK key 是烧在包里的，卡片照着它改口，不替鉴权状态编故事。
        GhostAction(
            text = mapStageEntryLabel(app.amapSdkConfigured),
            modifier = Modifier.fillMaxWidth(),
            onClick = { app.openMapStage() },
        )
        if (!configured) {
            Text("这台没配高德算路服务，地图开不了。", style = Type.Caption, color = Ink.TextLow)
        }
    }
}

/** 图例：只列这一张图上真有的点，没有的不摆空行。全屏地图页的降级那一格共用它。
 *  每行前一颗点，色值**就是** [AMapStatic] 写进 URL 的那支 marker 色（两处改了要对不上号，改时一起改）：
 *  图例原来是一列等宽小字，读者得自己把"C"和图上那颗蓝点对起来 —— 颜色替他把这一步走掉。
 *  语义色纪律不受影响：这些色说的是**图上的墨**，不是系统状态。 */
@Composable
internal fun MapLegend(hasVehicle: Boolean, hasDest: Boolean, hasStart: Boolean, hasRoute: Boolean) {
    val items = buildList {
        if (hasVehicle) add("C 车（数字钥匙定位）" to MapInkVehicle)
        if (hasStart) add("S 这一轮的起点" to MapInkStart)
        if (hasDest) add("D 终点" to MapInkDest)
        add("M 手机" to MapInkSelf)
        // 高德静态图给不了折线（paths 实测一律 20003），这条线在图上是几颗小点——图例要说实话
        if (hasRoute) add("· 路上小点 = 路线走向（不是连续的线）" to MapInkVehicle)
    }
    Column(verticalArrangement = Arrangement.spacedBy(Grid.x4)) {
        items.forEach { (line, dot) ->
            Row(
                horizontalArrangement = Arrangement.spacedBy(Grid.x8),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(modifier = Modifier.size(8.dp).background(dot, CircleShape))
                Text(line, style = Type.Mono, color = Ink.TextMid)
            }
        }
    }
}

// 与 AMapStatic.COLOR_* 一一对应（那侧是 URL 字符串，这侧是画点用的 Color，值同两处注释互指）
private val MapInkVehicle = Color(0xFF3A7BD5)
private val MapInkDest = Color(0xFF2FA84F)
private val MapInkSelf = Color(0xFF8A8F98)
private val MapInkStart = Color(0xFFE0662C)
