package com.carpet.satdemo.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.sp
import com.carpet.satdemo.app.AppRuntime
import com.carpet.satdemo.app.DemoNavFeed
import com.carpet.satdemo.app.NavFeed
import com.carpet.satdemo.core.protocol.GeodeticPosition
import com.carpet.satdemo.core.protocol.NavFlags
import com.carpet.satdemo.core.protocol.NavManeuver
import com.carpet.satdemo.core.protocol.NavState
import com.carpet.satdemo.core.protocol.ScreenPage

/**
 * 导航副屏卡（车辆页 · 出行段）。
 *
 * 卡上只画协议里真有的字段（`state.nav`，〔nav-frame.md §2〕），一处不添：
 * 手机这屏是圆屏导航页的镜像，两边读同一份 [NavState] —— 不是"两只嘴念同一句"，
 * 是同一句话画在两个地方。演示数据的诚实义务在文案里：那句"这是演示的"由 [NavFeed.sourceNote] 说，
 * 卡上不写死公里数、不写"实时路况"那种词。
 */

/** 动作 → 中文。表按 [NavManeuver] 声明序写全，enum 新加值时这里的 when 会编译不过 —— 那是故意的 */
internal fun navManeuverLabel(m: NavManeuver): String = when (m) {
    NavManeuver.none -> ""
    NavManeuver.turn_left -> "左转"
    NavManeuver.turn_right -> "右转"
    NavManeuver.slight_left -> "向左前方"
    NavManeuver.slight_right -> "向右前方"
    NavManeuver.sharp_left -> "向左急转"
    NavManeuver.sharp_right -> "向右急转"
    NavManeuver.uturn -> "掉头"
    NavManeuver.straight -> "直行"
    NavManeuver.roundabout_enter -> "进环岛"
    NavManeuver.roundabout_exit -> "出环岛"
    NavManeuver.on_ramp -> "上匝道"
    NavManeuver.off_ramp -> "下匝道"
    NavManeuver.fork_left -> "岔口靠左"
    NavManeuver.fork_center -> "岔口走中间"
    NavManeuver.fork_right -> "岔口靠右"
    NavManeuver.merge_left -> "向左并线"
    NavManeuver.merge_right -> "向右并线"
    NavManeuver.toll_gate -> "收费站"
    NavManeuver.destination -> "到达终点"
}

/**
 * 距离 → 说法。§5.4 的三档口径，圆屏和手机用同一个函数算：
 * 置信度低时距离不可信，宁可打「--」，不许拿上一个值续着显示；
 * 30 米内喊"即刻"（这一档再报米数人来不及做动作）；
 * 300 米内按 10 米取整、以外按 100 米取整 —— 路口前的读数要稳，不是要准到个位。
 */
internal fun navSegLabel(segM: Int, lowConf: Boolean): String = when {
    lowConf -> "--"
    segM <= 30 -> "即刻"
    segM <= 300 -> "${(segM / 10 * 10)} 米"
    else -> "${(segM / 100 * 100)} 米"
}

/** flags → 状态行。只说屏上真由位图驱动的事。STOPPED 到这卡上时 nav 已被撤掉，轮不到这里说 */
internal fun navFlagsLine(flags: Int): String? {
    val parts = mutableListOf<String>()
    if (flags and NavFlags.YAWING != 0) parts.add("偏航重算中")
    if (flags and NavFlags.ARRIVED != 0) parts.add("已到终点")
    if (flags and NavFlags.LOW_CONF != 0) parts.add("定位置信度低")
    if (flags and NavFlags.IN_TUNNEL != 0) parts.add("隧道中")
    return parts.joinToString(" · ").ifEmpty { null }
}

/** 卡片主行：没有指引时说什么。每句都得是"下一步"，不是"这里空着" */
internal fun navIdleLine(running: Boolean, planning: Boolean): String = when {
    running -> "正在起步，第一帧指引马上到"
    planning -> "在算路线：高德回来那一刻就起导航"
    else -> "在下面填目的地走真实路线；「算路去车位」去记下的车位；「开始一段演示」用一条预设折线"
}

/**
 * 全程那一句（owner 11-30：「只有一个开始一段演示的按钮，并不能实际使用」）。
 * 光有一个"开始"，用户按下去不知道要等多久、在等什么、什么时候算完 ——
 * 把**距离、时长、节拍**写在按钮旁边，这一轮才读得出下一步。数字全部从 [NavFeed] 算，
 * 不在此手写第二份：写死的那一处改了、这一处没改，就是两侧各说各话。
 */
internal fun navRunNote(totalM: Int, totalSec: Long): String {
    val sec = totalSec.toInt()
    return "全程 $totalM 米 · 约 ${sec / 60} 分 ${sec % 60} 秒 · 每 1 秒一拍，到终点自动收"
}

/**
 * 屏那一半的实情。**不写成"没反应"**：指引走的是 state 那一拍，几何是另一批帧。
 *
 * `page` 是屏自己经 `page_report` 报上来的那一页（`4fcde21` 起导航页定在 L2、会报 `nav`）。
 * 传进来而不是写死"由屏侧决定"：那句在两侧能互证之后就成了假话。null 有两种、都是实话
 * （老 build 不报、重连后还没补报），所以只能说"没报过"，不许说"不在导航页"。
 */
internal fun navScreenLine(clients: Int, ver: Int, on: Boolean, page: ScreenPage? = null): String? {
    if (!on) return null
    return when {
        clients == 0 -> "圆屏没连：这轮先在手机上走，屏一连上就会收到"
        ver < 4 -> "这块屏固件较旧（v$ver）：能收逐拍指引，收不到路线底图（需 11-25 之后的固件）"
        page == ScreenPage.nav -> "路线已推给屏；屏自己报了「导航」这一页"
        page == null -> "路线已推给屏；这块屏没报过自己在第几页，屏上要那一页得它自己切"
        else -> "路线已推给屏；屏现在报的是「${screenPageLabel(page)}」，导航页归屏自己切"
    }
}

/**
 * 起终点两行（owner 12-03 14:32 评论「导航起终点根本不对」）。
 *
 * 这一格的存在理由是**可核**：不写来源，"起终点不对"就只能靠猜是起点错、终点错还是算路错；
 * 写上"手机定位 / 车的位置 / 兜底点（杭州）"之后，一眼就能指认错的是哪一个。
 * 坐标给到小数点后 4 位（约 11 米），够现场对一眼，又不至于把一行撑爆。
 */
internal fun navEndpointLines(e: AppRuntime.NavEndpoints?): List<Pair<String, String>> {
    e ?: return emptyList()
    val start = e.start
    return buildList {
        add("起点" to when {
            start == null -> "没有：这一轮没锚在任何位置上"
            e.startIsFallback -> "${fmt(start)} · ${e.startFrom}（不是你现在的地方）"
            else -> "${fmt(start)} · ${e.startFrom}"
        })
        val d = e.dest
        add("终点" to if (d == null) e.destFrom else "${fmt(d)} · ${e.destFrom}")
    }
}

private fun fmt(p: GeodeticPosition): String =
    "%.4f, %.4f".format(p.latitude.degrees, p.longitude.degrees)

/** 算路这件事在卡上怎么说。每种失败一句话说清下一步，不许合成一句"算路失败" */
internal fun navRoutePlanLine(plan: AppRuntime.RoutePlan): String? = when (plan) {
    AppRuntime.RoutePlan.Idle -> null
    AppRuntime.RoutePlan.Planning -> "正在向高德算路线…"
    is AppRuntime.RoutePlan.Ready -> null
    is AppRuntime.RoutePlan.Failed -> plan.line
}

@Composable
fun NavDemoCard(s: CardScope) {
    val feed by s.app.navFeed.collectAsState()
    val nav by s.app.navState.collectAsState()
    val shape by s.app.navShape.collectAsState()
    val plan by s.app.routePlan.collectAsState()
    val amapNav by s.app.amapNav.collectAsState()
    val spot by s.app.parkingSpot.collectAsState()
    val on = feed != null
    val clients = s.app.runtime.status.value.clients
    val screenPage = s.app.runtime.status.value.screenPage
    val ver = s.app.screenProtocol
    val tone = when {
        nav?.flags?.and(NavFlags.YAWING) != 0 -> Tone.Wait
        nav?.flags?.and(NavFlags.ARRIVED) != 0 -> Tone.Ok
        on -> Tone.Sat
        else -> Tone.Neutral
    }
    InkCard(icon = MIcons.nav, tone = tone, mock = on) {
        CardTitle(
            "导航副屏",
            trailing = if (on) "停止" else "开始一段演示",
            trailingAction = { if (on) s.app.stopNav() else s.app.startDemoNav() },
        )
        val st = nav
        if (st == null) {
            // arrived 那一拍 AppRuntime 当场 stopNav，nav 随即清空，这里的 null 分支就是收尾态
            Text(navIdleLine(on, plan is AppRuntime.RoutePlan.Planning), style = Type.Caption, color = Ink.TextLow)
        } else {
            NavGuideLines(st)
        }
        // 真路线与演示路线的分别由源自己说（NavFeed.sourceNote），卡上不写死公里数
        val f = feed
        Text(
            (f?.sourceNote ?: "演示路线：" + DemoNavFeed.routeNote()) + " · 协议 v$ver",
            style = Type.Caption,
            color = Ink.TextLow,
        )
        // 几何这一趟的账（12-06 问题 ②）：点数/帧数/写入台数/屏契约版本。
        // 「圆屏没有任何导航信息」现场排查的第一格 —— 0 台写入还是 N 台写入，下一步动作完全不同
        val shapeLine = s.app.navShapeLine.collectAsState().value
        if (on && shapeLine != null) {
            Text(
                "路线底图：$shapeLine",
                style = Type.Caption,
                color = if (shapeLine.contains("写入 0 台")) Ink.Alert else Ink.TextMid,
                modifier = Modifier.announceChange(),
            )
        }
        // 起终点摆在这儿（owner 12-03 那句「根本不对」的可核版本）。
        // 收进一格凹背板：这两行是"核账用"的，和正文隔开摆，才对得上它们那 4 位小数的分量
        val ends = navEndpointLines(s.app.navEndpoints.collectAsState().value)
        if (ends.isNotEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Ink.Sunk, RoundedCornerShape(Round.Chip))
                    .padding(Grid.x12),
                verticalArrangement = Arrangement.spacedBy(Grid.x4),
            ) {
                ends.forEach { (k, v) ->
                    Row(horizontalArrangement = Arrangement.spacedBy(Grid.x8)) {
                        Text(k, style = Type.Mono, color = Ink.TextLow)
                        Text(v, style = Type.Mono, color = Ink.TextMid)
                    }
                }
            }
        }
        // 目的地入口（owner 12-02：「怎么输入我的目的地呢？」）。此前这张卡只有两颗键，
        // 一颗跑写死的折线、一颗只能去熄火时记下的车位 —— 想去哪儿根本没法说。
        // 12-11（新机1 合流 9442f5b）：搜关键词只出候选列表（高德 inputtips、按本市优先），
        // 点一条才去 —— 不再把全国重名的第一条（「金茂大厦」→ 大西北）直接当目的地。
        var dest by remember { mutableStateOf("") }
        val candidates by s.app.destCandidates.collectAsState()
        val candNote by s.app.destCandidatesNote.collectAsState()
        InkField(
            value = dest,
            onValueChange = { dest = it },
            placeholder = "想去哪儿？路名 / 小区 / 门店",
            onSubmit = { if (dest.isNotBlank()) { s.app.searchDestinations(dest) } },
            trailing = {
                IconButton(onClick = { if (dest.isNotBlank()) { s.app.searchDestinations(dest) } }) {
                    Icon(MIcons.send, contentDescription = "搜地点", tint = Ink.Sat)
                }
            },
        )
        val noteText = candNote
        if (noteText != null) {
            Text(noteText, style = Type.Caption, color = Ink.TextLow)
        }
        if (candidates.isNotEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Ink.Sunk, RoundedCornerShape(Round.Chip))
                    .padding(Grid.x8),
                verticalArrangement = Arrangement.spacedBy(Grid.x4),
            ) {
                candidates.forEach { tip ->
                    val dist = tip.distanceM?.let {
                        if (it < 1000) "${it}m" else "%.1fkm".format(it / 1000.0)
                    }.orEmpty()
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { s.app.selectDestination(tip) }
                            .padding(Grid.x8),
                        horizontalArrangement = Arrangement.spacedBy(Grid.x8),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(tip.display, style = Type.Caption, color = Ink.TextMid,
                            modifier = Modifier.weight(1f))
                        if (dist.isNotEmpty()) Text(dist, style = Type.Mono, color = Ink.Sat)
                    }
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(Grid.x8)) {
            KeyAction(if (spot == null) "算路去车位（先记车位）" else "算路去车位") {
                s.app.navToSavedSpot()
            }
            // owner 12-03：「APP 上的导航太蠢了，能不能变成拉起高德导航 APP」——能，
            // 而且不必引 SDK：一条 ACTION_VIEW 就够。屏那一半仍是我们自己那条路线在驱动（见下）
            KeyAction(if (dest.isNotBlank()) "用高德导航去这儿" else "用高德导航") {
                s.app.openAmapNav(dest); dest = ""
            }
        }
        amapNav?.let { Text(it, style = Type.Caption, color = Ink.TextMid) }
        if (!s.app.amapConfigured) {
            Text("这台没配高德算路服务：真路线用不了，演示路线照跑。",
                style = Type.Caption, color = Ink.TextLow)
        }
        navRoutePlanLine(plan)?.let { Text(it, style = Type.Caption, color = Ink.TextLow) }
        if (f != null) {
            Text(navRunNote(f.totalM, f.totalSec), style = Type.Caption, color = Ink.TextMid)
            st?.let {
                val done = (f.totalM - it.routeM).coerceIn(0, f.totalM)
                ProgressBar(done.toFloat() / f.totalM.coerceAtLeast(1), Tone.Sat)
                Text("已走 $done 米 · 剩 ${it.routeM} 米", style = Type.Mono, color = Ink.TextMid)
            }
        }
        navScreenLine(clients, ver, on, screenPage)?.let { Text(it, style = Type.Caption, color = Ink.TextLow) }
        shape?.let { (pts, frames) ->
            // 这条是排查用的工程口径，不是车主下一步要干的事，摊在正文里就是第七行小字
            CollapsableNote("路线底图是怎么推给屏的", "$pts 个点，切了 $frames 帧推给屏。屏上那条折线来自算路的那一份路线，不是高德回给我们的。")
        }
    }
}

/** 指引三行：主动作 / 下一步 / 剩余。和圆屏导航页同一份 [NavState]、同一套取整 */
@Composable
private fun NavGuideLines(st: NavState) {
    val lowConf = st.flags and NavFlags.LOW_CONF != 0
    Column(verticalArrangement = Arrangement.spacedBy(Grid.Inner)) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(Grid.x12),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                navManeuverLabel(st.maneuver).ifEmpty { "沿路线行驶" },
                style = Type.Title.copy(fontSize = 22.sp),
            )
            Text(navSegLabel(st.segM, lowConf), style = Type.Numeric, color = Ink.Sat)
        }
        st.road?.let { Text("进入 $it", style = Type.Body, color = Ink.TextMid) }
        val next = st.nextMan?.takeIf { it != NavManeuver.none }
        if (next != null) {
            val nm = st.nextM
            Text(
                "之后 ${if (nm != null) "${(nm / 100 * 100).coerceAtLeast(100)} 米" else "一段路"}${navManeuverLabel(next)}",
                style = Type.Caption,
                color = Ink.TextLow,
            )
        }
        ValueRow("剩余", "%,d 米 · 约 %d 分钟".format(st.routeM, st.etaMin))
        navFlagsLine(st.flags)?.let {
            Row(horizontalArrangement = Arrangement.spacedBy(Grid.x8), verticalAlignment = Alignment.CenterVertically) {
                Badge(it, if (st.flags and NavFlags.ARRIVED != 0) Tone.Ok else Tone.Wait)
                st.exitNo?.let { e -> Badge("环岛 ${e} 号出口", Tone.Neutral) }
            }
        }
    }
}
