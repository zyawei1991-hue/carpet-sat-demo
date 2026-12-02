package com.carpet.satdemo.app.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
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
    val dk by app.digitalKey.collectAsState()
    val configured = s.app.amapConfigured

    // 输入变了就重画一张：算好路线那一刻、或自检拿到车辆定位那一刻。
    // key 只挑"会让图变"的字段，避免每一拍 1 Hz 导航 tick 都去要一张新图。
    val routeKey = (routePlan as? AppRuntime.RoutePlan.Ready)?.let { System.identityHashCode(it.route) } ?: 0
    LaunchedEffect(configured, routeKey, dk.parkLng, dk.parkLat) {
        if (configured) app.refreshMap()
    }

    InkCard(icon = MIcons.nav, tone = if (image != null) Tone.Sat else Tone.Neutral) {
        CardTitle(
            "地图 · 位置与路线",
            icon = MIcons.nav,
            trailing = "刷新",
            trailingAction = { app.refreshMap() },
        )
        val bmp = image
        if (bmp != null) {
            Image(
                bitmap = bmp.asImageBitmap(),
                contentDescription = "车的位置与这一轮路线",
                modifier = Modifier.fillMaxWidth().height(200.dp).padding(vertical = Grid.Inner),
                contentScale = ContentScale.Fit,
            )
            MapLegend(hasVehicle = dk.parkLng != null && dk.parkLat != null, hasDest = routePlan is AppRuntime.RoutePlan.Ready)
        } else {
            Text(
                note ?: "还没出图",
                style = Type.Caption,
                color = Ink.TextLow,
            )
        }
        note?.let { if (bmp != null) Text(it, style = Type.Caption, color = Ink.TextLow) }
        if (!configured) {
            Text("这台包没配算路服务的 key（local.properties 的 amap.key）：地图开不了。", style = Type.Caption, color = Ink.TextLow)
        }
    }
}

/** 图例：只列这一张图上真有的点，没有的不摆空行 */
@Composable
private fun MapLegend(hasVehicle: Boolean, hasDest: Boolean) {
    val items = buildList {
        if (hasVehicle) add("C 车（数字钥匙定位）")
        if (hasDest) add("D 终点")
        add("M 手机")
    }
    Column(verticalArrangement = Arrangement.spacedBy(Grid.x4)) {
        items.forEach { Text(it, style = Type.Mono, color = Ink.TextMid) }
    }
}
