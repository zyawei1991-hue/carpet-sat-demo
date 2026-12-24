package com.carpet.satdemo.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.carpet.satdemo.app.AppRuntime
import kotlinx.coroutines.flow.collect

/**
 * App 装配层。Tab 数量固定四个（§5.1）：**加场景不加 Tab**，靠 Tab1 顶部的场景切换器换卡片集合。
 *
 * 工程模式是第四个 Tab 里的一个入口，不占第五个位置 —— 它给彩排和救场用，
 * 不该出现在产品导航里。
 *
 * 换页动画只有一档：轻微上推 + 淡入淡出。做重了会盖住内容本身的变化，
 * 用户在四个页面之间来回点的时候，动画应该让他觉得"是同一摞卡片换了个摆法"。
 */
@Composable
fun CarpetRoot(app: AppRuntime) {
    val reduce = LocalReduceMotion.current
    val status by app.status.collectAsState()
    val flags by app.flags.collectAsState()
    val arm by app.arm.collectAsState()

    if (flags.engineering) {
        // 工程模式是一层"页中页"。它自己画了返回入口，但**系统 Back 也必须接**：
        // 不接的话在彩排台上按返回键会直接把 App 退到桌面，而不是退回正常界面
        val leave = { app.setFlag(flags.copy(engineering = false)) }
        BackHandler(onBack = leave)
        Box(modifier = Modifier.fillMaxSize().sosInputGuard(app)) {
            EngineerScreen(app, onBack = leave)
            SosConfirmationOverlay(app, arm)
        }
        return
    }

    val tab by app.tab.collectAsState()
    val snackState = remember { SnackbarHostState() }
    // 一次性反馈走 Material 的 Snackbar。这类话原来只进 runtime.log，而那条日志只有工程页看得见 ——
    // 用户按下按钮之后界面上什么都没发生，再按一次就以为自己没按到
    LaunchedEffect(Unit) {
        app.snack.collect { line ->
            line?.let { snackState.showSnackbar(it); app.snackShown() }
        }
    }
    Box(modifier = Modifier.fillMaxSize().sosInputGuard(app)) {
        Scaffold(
            modifier = Modifier.fillMaxSize(),
            containerColor = Ink.Deep,
            bottomBar = { BottomBar(app, tab) },
            snackbarHost = {
                SnackbarHost(hostState = snackState) { data ->
                    Snackbar(
                        snackbarData = data,
                        modifier = Modifier.padding(horizontal = Grid.Page, vertical = Grid.x8),
                        shape = RoundedCornerShape(Round.Chip),
                        containerColor = Ink.Raise,
                        contentColor = Ink.TextHigh,
                    )
                }
            },
        ) { insets ->
            Column(modifier = Modifier.padding(insets)) {
                // 断联告警条（#14，12-12）：布防出事时钉在**每个 Tab 顶部** —— 它不是某张卡的事，
                // 是"人离开了、设备没跟上"这一刻的全局状态。通知被系统丢（权限没批）时，
                // 屏幕上这条是用户唯一看得见的提醒面。设备重连由 AppRuntime 自动撤
                LeaveBehindAlarmBar(app)
                AnimatedContent(
                    targetState = tab,
                    transitionSpec = { Motion.tabChange(reduce) },
                    label = "tab",
                ) { t ->
                    when (t) {
                        // 12-06 任务书 A：**首页 = 对话页**。启动直接落在这里；
                        // 原卡片首页（HomeShell）不再是落地页 —— 卡片流在「车辆」「家人」两个 Tab
                        // 照常可看，卫星兜底与「它」的镜像在对话页留了入口
                        AppRuntime.Tab.Home -> ChatShell(app, status)
                        AppRuntime.Tab.Vehicle -> VehicleTab(app, status)
                        AppRuntime.Tab.Family -> FamilyTab(app, status)
                        AppRuntime.Tab.Me -> MeTab(app, status, onEngineer = { app.setFlag(flags.copy(engineering = true)) })
                    }
                }
            }
        }
        // 地图页在 SOS 确认层**之下**：求救那一屏必须永远压住一切，这一顺序不能反
        MapStageOverlay(app)
        SosConfirmationOverlay(app, arm)
    }
}

@Composable
private fun SosConfirmationOverlay(app: AppRuntime, arm: AppRuntime.Arm) {
    if (!arm.active) return
    BackHandler { app.releaseSos() }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Ink.Deep)
            .background(Ink.Alert.copy(alpha = Ink.TINT))
            .windowInsetsPadding(WindowInsets.systemBars)
            .testTag("sos-confirmation")
            .semantics { contentDescription = "SOS 全屏确认，继续按住，松手取消" },
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(Grid.x24),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(Grid.x24),
        ) {
            Text("SOS 全屏确认", style = Type.Overline.copy(color = Color.White))
            Box(modifier = Modifier.size(196.dp), contentAlignment = Alignment.Center) {
                SosArmRing(arm.fraction, Modifier.size(196.dp))
                Box(
                    modifier = Modifier.size(164.dp).background(Ink.Alert, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            "${(arm.leftMs + 999) / 1000}",
                            style = Type.Display.copy(fontSize = 64.sp, lineHeight = 68.sp, color = Color.White),
                        )
                        Text("秒", style = Type.Hero.copy(color = Color.White))
                    }
                }
            }
            Text(
                "继续按住，满 3 秒自动发出求救",
                style = Type.Title.copy(color = Color.White),
                textAlign = TextAlign.Center,
            )
            Text(
                "松手立即取消 · 尚未发送",
                style = Type.Hero.copy(color = Color.White, fontWeight = FontWeight.Bold),
                textAlign = TextAlign.Center,
            )
            Text(
                "返回键也会取消；确认期间不会切换页面",
                style = Type.Caption.copy(color = Ink.TextHigh),
                textAlign = TextAlign.Center,
            )
        }
    }
}

// 拦截器必须从按下前就存在；确认层中途插入会改变 hit path，让原长按被当成取消。
private fun Modifier.sosInputGuard(app: AppRuntime): Modifier = pointerInput(app) {
    var heldPointerId: PointerId? = null
    awaitPointerEventScope {
        while (true) {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            val confirming = app.arm.value.active
            event.changes.forEach { change ->
                if (!confirming && heldPointerId == null && change.pressed && !change.previousPressed) {
                    heldPointerId = change.id
                }
                if (confirming && change.id != heldPointerId) change.consume()
            }
            if (heldPointerId != null && event.changes.any { it.id == heldPointerId && !it.pressed }) {
                heldPointerId = null
            }
        }
    }
}

/**
 * 底部那一格：四个导航位 + 正中间一颗 SOS 圆钮。
 *
 * 为什么在中间而不是悬浮胶囊或导航栏上面一格：这一颗是**常驻安全件**，
 * 悬浮件可以压文字、不可以压控件（在「我的」那一页它正好压住开关行），
 * 而导航栏正中既永远看得见、又永远不挡内容 —— 四个页面共用同一格位置。
 *
 * 中间那颗占一个和导航位等宽的位置，所以 360dp 窄屏上五格都装得下，
 * 不会像原来那样把最要紧的东西挤成竖排。
 */
@Composable
private fun BottomBar(app: AppRuntime, tab: AppRuntime.Tab) {
    // targetSdk 34 在 Android 14 上是强制 edge-to-edge 的：这一格不补 systemBars，手势条就压在 SOS 和标签上。
    // Material 的 Scaffold 只替内容侧算 insets，bottomBar 得自己接。
    // 背板套在最外、insets 加在背板之内：底色要一直铺到手势条那一条，不然底部露出一截别的颜色
    Box(
        modifier = Modifier
            .fillMaxWidth()
            // 栏浮在内容之上：一道向上断开的影 + 一根顶线，滚动内容从它底下钻过去时才读得出"栏是栏、内容是内容"
            .shadow(Depth.ElevBar, clip = false)
            // V2 曜黑（12-23 拍板 B 稿）：栏体换玻璃（[Depth.BarTop]→[Depth.Bar]），滚动内容从栏底下透出
            .background(Brush.verticalGradient(listOf(Depth.BarTop, Depth.Bar)))
            .windowInsetsPadding(WindowInsets.navigationBars),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Box(modifier = Modifier.fillMaxWidth().height(1.dp).background(Ink.Track))
            Row(
                modifier = Modifier.fillMaxWidth().height(80.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Tabs.forEachIndexed { i, t ->
                    if (i == 2) {
                        Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.Center) { SosDial(app) }
                    }
                    val page = AppRuntime.Tab.entries[i]
                    TabCell(
                        modifier = Modifier.weight(1f),
                        selected = page == tab,
                        icon = t.icon,
                        label = t.label,
                        onClick = { app.setTab(page) },
                    )
                }
            }
        }
    }
}

/**
 * 一格导航位。**12-05 从 Material 的 NavigationBarItem 换成自绘**，差的是那档"现成组件感"：
 *  M3 默认的选中指示是一枚固定 64×32 的小胶囊，四格长得一模一样、切换是瞬变。
 *  现在选中那一格：胶囊从 0 撑开、图标放大 1.12、字升到 SemiBold，三样都走同一支
 *  emphasized 时长 —— 眼睛跟得上"是哪一格被点亮"。未选中仍是淡灰，重点只有一颗。
 *  按压反馈（[pressScale] + [pressRipple]）与全站同一枚 interactionSource 纪律，
 *  这条由 FeedbackStatesRenderTest 的涟漪接管断言看着。
 */
@Composable
private fun TabCell(
    modifier: Modifier = Modifier,
    selected: Boolean,
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
) {
    val reduce = LocalReduceMotion.current
    val src = remember { MutableInteractionSource() }
    val spec = Motion.colorSpec(reduce)
    val tint by animateColorAsState(if (selected) Ink.Sat else Ink.TextLow, spec, label = "tabTint")
    val pill by animateColorAsState(
        if (selected) Ink.Sat.copy(alpha = Ink.TINT) else Color.Transparent, spec, label = "tabPill",
    )
    val pillW by animateDpAsState(if (selected) 64.dp else 0.dp, tween(Motion.Normal), label = "tabPillW")
    val iconScale by animateFloatAsState(if (selected) 1.12f else 1f, Motion.tweenSpec(reduce), label = "tabIcon")
    Column(
        modifier = modifier
            .pressScale(src, reduce)
            .clickable(interactionSource = src, indication = null, onClick = onClick)
            .pressRipple(src)
            .defaultMinSize(minHeight = 48.dp)
            .padding(vertical = Grid.x8),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Box(modifier = Modifier.size(width = pillW, height = 30.dp).background(pill, CircleShape))
            Icon(
                icon,
                contentDescription = label,
                tint = tint,
                modifier = Modifier.size(22.dp).graphicsLayer { scaleX = iconScale; scaleY = iconScale },
            )
        }
        Text(
            label,
            style = Type.Caption.copy(
                color = tint,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            ),
        )
    }
}

/**
 * 断联告警条（#14，12-12）。[AppRuntime.leaveBehindAlarm] 非空就钉在这里。
 *
 * 形状取自紧急词那条红横幅（ChatShell 内）—— 同是"出事了"的语义，不另造第三种红条。
 * 用 Column 而不是叠 Box：条出现时把内容往下推而不是盖住，告警不该遮住用户正在看的卡。
 */
@Composable
private fun LeaveBehindAlarmBar(app: AppRuntime) {
    val alarm by app.leaveBehindAlarm.collectAsState()
    androidx.compose.animation.AnimatedVisibility(
        visible = alarm != null,
        enter = Motion.expandIn(LocalReduceMotion.current),
        exit = Motion.expandOut(LocalReduceMotion.current),
    ) {
        val a = alarm ?: return@AnimatedVisibility
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = Grid.Page, vertical = Grid.x4)
                .background(Ink.Alert.copy(alpha = 0.18f), RoundedCornerShape(Round.Chip))
                .padding(horizontal = Grid.x12, vertical = Grid.x8)
                .testTag("leave-behind-alarm"),
            horizontalArrangement = Arrangement.spacedBy(Grid.x8),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                MIcons.warning,
                contentDescription = "断联告警",
                tint = Ink.Alert,
                modifier = Modifier.size(18.dp),
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    "断联提醒：${a.device} 没跟着你走",
                    style = Type.Body.copy(fontWeight = FontWeight.SemiBold, color = Ink.Alert),
                )
                // 事实和建议分两行：挤在一行 caption 里，长设备名真机上会折成三行，最后半句被裁
                Text(
                    "你已离开停车点 ${a.awayM} 米，它 ${a.heldMs / 1000} 秒前就断了。",
                    style = Type.Caption.copy(color = Ink.Alert),
                )
                Text(
                    "车里若留了孩子或宠物，请回去确认",
                    style = Type.Caption.copy(color = Ink.Alert, fontWeight = FontWeight.SemiBold),
                )
            }
        }
    }
}

private data class TabSpec(
    val label: String,
    val icon: ImageVector,
)

/** 导航图标全部用官方 Material 图标集（material-icons-extended，Apache-2.0），不再自绘 */
private val Tabs = listOf(
    TabSpec("首页", MIcons.navHome),
    TabSpec("车辆", MIcons.navVehicle),
    TabSpec("家人", MIcons.navFamily),
    TabSpec("我的", MIcons.navMe),
)
