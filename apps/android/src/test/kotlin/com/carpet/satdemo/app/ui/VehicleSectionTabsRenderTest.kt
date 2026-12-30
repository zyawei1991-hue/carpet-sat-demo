package com.carpet.satdemo.app.ui

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 12-30 owner 拍板「按 A」：车载页切换条 A 档 SectionTabBar（台账 reczz28kGMyWeO2d / reczz28raJcpsXCD）。
 *
 * 三档视口（360 / 384 / 411dp）各跑一遍：三段等宽不缺字不折行、默认停「车况」、
 * 点「守护」切到 Guard+Satellite 分组、Role.Tab + selected 语义可读、
 * 切换条旁不加问号浮窗（HelpTip 唯一挂槽在 CardTitle.trailingIcon）。
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class VehicleSectionTabsRenderTest {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private fun live(): StatePayload = StatePayload(
        link = LinkState(primary = LinkPrimary.cell, cellOk = true, satOk = true),
        sat = SatState(
            phase = SatPhase.locked,
            satName = "GW-03",
            cnr = 12.4,
            nextPassInS = 561,
            moduleOk = true,
            queuePending = 3,
            queueCapacity = 50,
            tpiAgeS = 95,
            tpiStale = false,
            ephState = EphState.SUCCESS,
            nextPassDurS = 240,
            nextPassMaxEl = 18.0,
            aimAz = 45.0,
        ),
        gnss = GnssState(30.2541, 120.1456, altM = 12.0, hdop = 0.9, source = GnssSource.phone, fixAgeS = 2.0),
        fence = FenceState(active = true, inside = true, name = "西湖景区", distM = 320.0),
        sos = SosState(level = SosLevel.normal),
        phoneBattery = 87,
    )

    private fun mount() {
        val app = AppRuntime(ApplicationProvider.getApplicationContext())
        app.pairScreen("desk-01")
        val status = DemoRuntime.Status(
            running = true,
            phase = LinkPhase.CELL,
            snapshot = live(),
            clients = 1,
            localIp = "192.168.1.9",
        )
        compose.setContent { CarpetTheme { VehicleTab(app, status) } }
        compose.waitForIdle()
    }

    private val isTab = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)

    private fun tabNodes() = compose
        .onAllNodes(isTab)
        .fetchSemanticsNodes()
        .also { assertEquals("切换条必须恰好三段", 3, it.size) }

    private fun tabLabel(n: SemanticsNode) =
        n.config[SemanticsProperties.Text].joinToString("") { it.text }

    private fun checkThreeViewports(label: String) {
        mount()
        val tabs = tabNodes()
        // 三段文字完整、各占一行、总高不超 48dp
        val density = compose.activity.resources.displayMetrics.density
        val maxH = 48.dp.value * density
        tabs.forEach { n ->
            val text = tabLabel(n)
            assertTrue("三段标签不该空: $label", text.isNotBlank())
            assertFalse("标签不该折成多行或截断: $text", text.contains("…"))
            assertTrue("分段条高度不该超 48dp: $text", n.boundsInRoot.height <= maxH + 2f)
        }
        val widths = tabs.map { it.boundsInRoot.width }
        assertTrue("三段必须等宽: $widths", widths.maxOrNull()!! - widths.minOrNull()!! <= 2f)
        assertTrue("默认停在车况", tabs[0].config[SemanticsProperties.Selected] == true)
        assertEquals("第二段是出行", "出行", tabLabel(tabs[1]).substringBefore(" "))
        assertEquals("第三段是守护", "守护", tabLabel(tabs[2]).substringBefore(" "))

        // 切换条旁不加问号浮窗
        compose.onNodeWithContentDescription("什么是车况", substring = true).assertDoesNotExist()
        compose.onNodeWithContentDescription("什么是出行", substring = true).assertDoesNotExist()
        compose.onNodeWithContentDescription("什么是守护", substring = true).assertDoesNotExist()

        // 点「守护」：选中语义翻转，卡片流切到 Guard+Satellite 分组
        compose.onNode(isTab and hasText("守护", substring = true)).performClick()
        compose.waitForIdle()
        val after = tabNodes()
        assertEquals("点守护后只有第三段选中", listOf(false, false, true), after.map { it.config[SemanticsProperties.Selected] })
        compose.onNodeWithContentDescription("什么是电子围栏").assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w360dp-h2600dp-xhdpi")
    fun `360dp三段等宽不缺字默认车况点守护切换且选中语义可读`() = checkThreeViewports("360dp")

    @Test
    @Config(qualifiers = "w384dp-h2600dp-xhdpi")
    fun `384dp三段等宽不缺字默认车况点守护切换且选中语义可读`() = checkThreeViewports("384dp")

    @Test
    @Config(qualifiers = "w411dp-h2600dp-xhdpi")
    fun `411dp三段等宽不缺字默认车况点守护切换且选中语义可读`() = checkThreeViewports("411dp")
}
