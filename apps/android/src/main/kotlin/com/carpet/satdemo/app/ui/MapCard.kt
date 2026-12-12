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
 * 地图入口卡（车辆页 · 出行标签，方案 v1 §三）。
 *
 * 1.29.55 之前出行标签是「地图 · 位置与路线」+「导航副屏」两张卡；v1 起两张收敛成这一张入口卡：
 * **上半是静态图预览（沿用原地图卡的出图与刷新逻辑），下半一根大按钮进全屏地图页**。
 * 路线怎么走、逐段指引、解锁/寻车/围栏这些动作全部长在 [TravelDrawer] 里，卡片不再复述 ——
 * 出图的诚实口径不变：没配 key、没定位、没路线，这一格写清为什么空着，不摆假地图糊弄验收。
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
        CardTitle("地图 · 出行")
        val bmp = image
        if (bmp != null) {
            Image(
                bitmap = bmp.asImageBitmap(),
                contentDescription = "车的位置与这一轮路线（进入地图看全图）",
                modifier = Modifier.fillMaxWidth().height(200.dp).padding(vertical = Grid.Inner)
                    // 方角位图贴在 20dp 圆角卡里，四角各顶出一块直角，看着像截图没排过版
                    .clip(RoundedCornerShape(Round.Card))
                    // 地图是灰绿色调的位图，压在卡底上边缘会洇；一根 Track 框把它从卡里"裁"出来
                    .border(1.dp, Ink.Track, RoundedCornerShape(Round.Card)),
                contentScale = ContentScale.Fit,
            )
            // 点预览图也进全屏页：图在这张卡上只是"预告"，可交互的那张在 MapStage
            GhostAction(
                text = "在地图中查看位置",
                modifier = Modifier.fillMaxWidth(),
                onClick = { app.openMapStage() },
            )
        } else {
            Text(
                note ?: "还没出图：没有车位也没有路线，画不出静态图。",
                style = Type.Caption,
                color = Ink.TextLow,
            )
        }
        // 大按钮（v1 §三"下半一根大按钮"）：文案只说这一台真能做的事 ——
        // 有没有 SDK key 是烧在包里的，按钮照着它改口，不替鉴权状态编故事。
        PrimaryTextAction(text = mapStageEntryLabel(app.amapSdkConfigured)) { app.openMapStage() }
        if (!configured) {
            Text("这台没配高德算路服务，地图开不了。", style = Type.Caption, color = Ink.TextLow)
        }
    }
}

// 图例（MapLegend）随 v1 撤卡：C/S/D/M 那行读法收进全屏地图页抽屉的「图例」小字行（TravelDrawer 尾段），
// 配色口径仍与 AMapStatic.COLOR_* 同源 —— 静态图 URL 与图例点色两处改了要对不上号，改时一起看。
