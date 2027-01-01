package com.carpet.satdemo.app.ui

import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.carpet.satdemo.app.AppRuntime
import com.carpet.satdemo.core.ephemeris.EphState
import com.carpet.satdemo.core.link.LinkPhase
import com.carpet.satdemo.core.protocol.FenceState
import com.carpet.satdemo.core.protocol.GnssSource
import com.carpet.satdemo.core.protocol.GnssState
import com.carpet.satdemo.core.protocol.LinkPrimary
import com.carpet.satdemo.core.protocol.LinkState
import com.carpet.satdemo.core.protocol.SatPhase
import com.carpet.satdemo.core.protocol.SatState
import com.carpet.satdemo.core.protocol.SosLevel
import com.carpet.satdemo.core.protocol.SosState
import com.carpet.satdemo.core.protocol.StatePayload
import com.carpet.satdemo.core.runtime.DemoRuntime
import com.carpet.satdemo.core.screen.ScreenLinkServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 设备连接页对标重构（owner 12-24「太乱了」，台账 reczz28qzcsxRffI）。
 *
 * 钉卡片层级与去重：
 * ① 「允许圆屏接入」全「我的」页恰好 1 处（唯一在「运行与服务」）；
 * ② ScreenOtaSection 恰好 1 处（独立 OTA 卡，DeviceManagerCard 内不双实装）；
 * ③ 「手表与手环」是「我的」页同级独立卡，不再嵌在「我的设备」里；
 * ④ 白名单 chip / 放回出厂圆屏 / 接入点完整地址默认不展开，走二级页；
 * ⑤ 360 / 384 / 411dp 三档主 CTA 不缺字、48dp 命中区。
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DeviceConnectLayoutTest {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private fun live(): StatePayload = StatePayload(
        link = LinkState(primary = LinkPrimary.cell, cellOk = true, satOk = true),
        sat = SatState(
            phase = SatPhase.locked, satName = "GW-03", cnr = 12.4, nextPassInS = 561,
            moduleOk = true, queuePending = 3, queueCapacity = 50, tpiAgeS = 95, tpiStale = false,
            ephState = EphState.SUCCESS, nextPassDurS = 240, nextPassMaxEl = 18.0, aimAz = 45.0,
        ),
        gnss = GnssState(30.2541, 120.1456, altM = 12.0, hdop = 0.9, source = GnssSource.phone, fixAgeS = 2.0),
        fence = FenceState(active = true, inside = true, name = "西湖景区", distM = 320.0),
        sos = SosState(level = SosLevel.normal),
        phoneBattery = 87,
    )

    private fun mount(): AppRuntime {
        val app = AppRuntime(ApplicationProvider.getApplicationContext())
        app.pairScreen("desk-01")
        val status = DemoRuntime.Status(
            running = true, phase = LinkPhase.CELL, snapshot = live(), clients = 1, localIp = "192.168.43.1",
        )
        compose.setContent { CarpetTheme { MeTab(app, status, onEngineer = {}) } }
        compose.waitForIdle()
        return app
    }

    private fun checkThreeViewports(label: String) {
        val app = mount()
        try {
            // 一开关一入口、一段 OTA 不双实装
            compose.onAllNodesWithText("允许圆屏接入", substring = true).assertCountEquals(1)
            compose.onAllNodesWithText("还没查过圆屏固件版本", substring = true).assertCountEquals(1)
            compose.onAllNodesWithText("圆屏固件升级", substring = true).assertCountEquals(1)

            // 台账 + 唯一主 CTA + 配对问号 + 同级手表卡 + 二级页入口
            compose.onNodeWithText("我的设备").assertExists()
            compose.onNodeWithText("配对新圆屏").assertExists()
            compose.onNodeWithContentDescription("什么是配对怎么做").assertExists()
            compose.onNodeWithText("手表与手环").assertExists()
            compose.onNodeWithText("高级 · 接入点与白名单").assertExists()

            // 高级项默认不展开（入口按钮文字里带「接入点」，所以用实际地址行做唯一判据）
            compose.onNodeWithText("放回出厂那台圆屏").assertDoesNotExist()
            compose.onNodeWithText("192.168.43.1:8443", substring = true).assertDoesNotExist()

            // 卡片层级按屏幕纵向位置：OTA → 我的设备 → 手表与手环 → 守护开关
            fun topOf(title: String) = compose.onNodeWithText(title).fetchSemanticsNode().boundsInRoot.top
            val yOta = topOf("圆屏固件升级")
            val yDevice = topOf("我的设备")
            val yWatch = topOf("手表与手环")
            val yGuard = topOf("守护开关")
            val deviceMatches = compose.onAllNodesWithText("我的设备", substring = true)
                .fetchSemanticsNodes().map { it.config[SemanticsProperties.Text].joinToString("|") + "@" + it.boundsInRoot.top }
            assertTrue("$label 卡序错误: $yOta/$yDevice/$yWatch/$yGuard 我的设备候选=$deviceMatches",
                yOta < yDevice && yDevice < yWatch && yWatch < yGuard)

            // 48dp 命中区（按 xhdpi density 换算）
            val minH = 48.dp.value * compose.activity.resources.displayMetrics.density - 2f
            assertTrue("$label 主 CTA 命中区不足 48dp",
                compose.onNodeWithText("配对新圆屏").fetchSemanticsNode().boundsInRoot.height >= minH)
            assertTrue("$label 高级入口命中区不足 48dp",
                compose.onNodeWithText("高级 · 接入点与白名单").fetchSemanticsNode().boundsInRoot.height >= minH)
            val cta = compose.onNodeWithText("配对新圆屏").fetchSemanticsNode()
                .config[SemanticsProperties.Text].joinToString("") { it.text }
            assertFalse("$label 主 CTA 缺字或折行: $cta", cta.contains("…"))
        } finally {
            app.release()
        }
    }

    @Test
    @Config(qualifiers = "w360dp-h2600dp-xhdpi")
    fun `360dp卡片层级与去重`() = checkThreeViewports("360dp")

    @Test
    @Config(qualifiers = "w384dp-h2600dp-xhdpi")
    fun `384dp卡片层级与去重`() = checkThreeViewports("384dp")

    @Test
    @Config(qualifiers = "w411dp-h2600dp-xhdpi")
    fun `411dp卡片层级与去重`() = checkThreeViewports("411dp")

    @Test
    @Config(qualifiers = "w384dp-h2600dp-xhdpi")
    fun `配对面板点主CTA才展开_编号加入与接入点长按复制就绪`() {
        val app = mount()
        try {
            compose.onNodeWithText("加入新圆屏").assertDoesNotExist()
            compose.onNodeWithText("配对新圆屏").performClick()
            compose.waitForIdle()
            compose.onNodeWithText("加入新圆屏").assertExists()
            compose.onNodeWithText("192.168.43.1:8443", substring = true).assertExists()
            compose.onNodeWithContentDescription("什么是配对怎么做").assertExists()
            compose.onNodeWithText("圆屏编号").performTextInput("desk-99")
            compose.onNodeWithText("加入").performClick()
            compose.waitForIdle()
            assertTrue(app.allowedScreens().contains("desk-99"))
        } finally {
            app.release()
        }
    }

    @Test
    @Config(qualifiers = "w384dp-h2600dp-xhdpi")
    fun `高级二级页从运行与服务进入_白名单与放回出厂圆屏可见`() {
        val app = mount()
        try {
            app.revokeScreen(ScreenLinkServer.DEFAULT_SCREEN_ID)
            compose.waitForIdle()
            compose.onNodeWithText("高级 · 接入点与白名单").performClick()
            compose.waitForIdle()
            compose.onNodeWithText("白名单").assertExists()
            compose.onNodeWithText("放回出厂那台圆屏").assertExists()
            compose.onNodeWithText("放回出厂那台圆屏").performClick()
            compose.waitForIdle()
            assertTrue(app.allowedScreens().contains(ScreenLinkServer.DEFAULT_SCREEN_ID))
        } finally {
            app.release()
        }
    }
}
