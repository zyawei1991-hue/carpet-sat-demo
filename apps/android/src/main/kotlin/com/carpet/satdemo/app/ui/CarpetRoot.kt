package com.carpet.satdemo.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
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
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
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
import androidx.compose.ui.graphics.Color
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
            Box(modifier = Modifier.padding(insets)) {
                AnimatedContent(
                    targetState = tab,
                    transitionSpec = { Motion.tabChange(reduce) },
                    label = "tab",
                ) { t ->
                    when (t) {
                        AppRuntime.Tab.Home -> HomeShell(app, status)
                        AppRuntime.Tab.Vehicle -> VehicleTab(app, status)
                        AppRuntime.Tab.Family -> FamilyTab(app, status)
                        AppRuntime.Tab.Me -> MeTab(app, status, onEngineer = { app.setFlag(flags.copy(engineering = true)) })
                    }
                }
            }
        }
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
            .background(Ink.Card)
            .windowInsetsPadding(WindowInsets.navigationBars),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().height(80.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Tabs.forEachIndexed { i, t ->
                if (i == 2) {
                    Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.Center) { SosDial(app) }
                }
                val page = AppRuntime.Tab.entries[i]
                NavigationBarItem(
                    selected = page == tab,
                    onClick = { app.setTab(page) },
                    modifier = Modifier.weight(1f),
                    icon = { Icon(t.icon, contentDescription = t.label, modifier = Modifier.size(22.dp)) },
                    label = { Text(t.label, style = Type.Caption) },
                    colors = NavigationBarItemDefaults.colors(
                        selectedIconColor = Ink.TextHigh,
                        selectedTextColor = Ink.TextHigh,
                        unselectedIconColor = Ink.TextLow,
                        unselectedTextColor = Ink.TextLow,
                        indicatorColor = Ink.Track,
                    ),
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
