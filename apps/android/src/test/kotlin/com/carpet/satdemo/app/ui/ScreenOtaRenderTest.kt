package com.carpet.satdemo.app.ui

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.carpet.satdemo.app.ScreenOtaStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.GraphicsMode

/**
 * 圆屏固件 OTA 那一段的界面。钉三件事：
 * ① 状态说的是事实（「没递到」「没连上」分开写，回滚 ≠ 失败）；
 * ② **进度只有阶段、没有百分比** —— 固件没有进度数，出现 % 就是编的；
 * ③ 按钮按状态出（进行中不放按钮，免得手一抖发两条指令）。
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ScreenOtaRenderTest {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val now = longArrayOf(10_000L)

    private val manifest = ScreenOtaStore.ManifestResult.Ok(
        """{"latest":"v1.4.3","url":"https://ota.example.com/carpet/fw.bin","sha256":"ab","size":123,"notes":"n"}""",
    )

    private fun store(m: ScreenOtaStore.ManifestResult = manifest): ScreenOtaStore =
        ScreenOtaStore(fetchManifest = { m }, clock = { now[0] })

    private fun mount(store: ScreenOtaStore, clicks: MutableList<String>) {
        compose.setContent {
            CarpetTheme {
                ScreenOtaSection(
                    store = store,
                    onCheck = { clicks += "check" },
                    onUpgrade = { clicks += "upgrade" },
                    onRetry = { clicks += "retry" },
                )
            }
        }
        compose.waitForIdle()
    }

    @Test
    fun idleShowsCheckEntry() {
        val clicks = mutableListOf<String>()
        mount(store(), clicks)
        compose.onNodeWithText("还没查过圆屏固件版本").assertExists()
        compose.onNodeWithText("检查新版本").performClick()
        assertEquals(listOf("check"), clicks)
    }

    @Test
    fun updateAvailableShowsUpgradeAndNoPercentEver() {
        val clicks = mutableListOf<String>()
        val s = store()
        s.onScreenHello("v1.4.2")
        s.check()
        mount(s, clicks)
        compose.onNodeWithText("有新版 v1.4.3（当前 v1.4.2）；升级指令发给圆屏后，固件包由圆屏自己下载").assertExists()
        compose.onNodeWithText("升级").performClick()
        assertEquals(listOf("upgrade"), clicks)
        // 固件只有终态回执、没有百分比 —— 界面上出现 % 就是编的
        compose.onAllNodesWithText("%", substring = true).fetchSemanticsNodes().forEach {
            error("界面上出现了百分比：固件没有进度数")
        }
    }

    @Test
    fun failureSaysWhyAndOffersRetry() {
        val clicks = mutableListOf<String>()
        val s = store(ScreenOtaStore.ManifestResult.Err(com.carpet.satdemo.core.screen.OtaFailReason.MANIFEST_UNREACHABLE))
        s.onScreenHello("v1.4.2")
        s.check()
        mount(s, clicks)
        compose.onNodeWithText("没成：查不到版本清单（网络不通或地址不对）").assertExists()
        compose.onNodeWithText("重试").performClick()
        assertEquals(listOf("retry"), clicks)
    }

    @Test
    fun pairingTellsUserToPressThePhysicalButton() {
        val clicks = mutableListOf<String>()
        val s = store()
        s.onScreenHello("v1.4.2")
        s.check()
        s.upgradeTapped() // 配对没确认：先握手
        mount(s, clicks)
        compose.onNodeWithText("正在与圆屏配对…").assertExists()
        // 进行中不放按钮 —— 免得手一抖发两条指令
        assertEquals(0, compose.onAllNodesWithText("升级").fetchSemanticsNodes().size)
    }

    @Test
    fun needButtonPressCopyNamesScreenConfirmCard() {
        // 件②：App 侧等确认文案教短按 BOOT 键并点名旧屏英文卡真实文案（12-20 终版口径：
        // 「Confirm pairing/确认配对」只是菜单状态名，不在配对大卡上，不许当卡名指路）
        val clicks = mutableListOf<String>()
        val s = store()
        s.onScreenHello("v1.4.2")
        s.check()
        s.upgradeTapped()
        // 直接把配对态推到 NeedButtonPress（握手态由 confirm_required 驱动）
        s.onBleMessage("""{"type":"confirm_required"}""")
        mount(s, clicks)
        compose.onNodeWithText(com.carpet.satdemo.app.OtaCopy.NEED_BUTTON_PRESS).assertExists()
        assertTrue(com.carpet.satdemo.app.OtaCopy.NEED_BUTTON_PRESS.contains("短按圆屏开机键（BOOT）"))
        assertTrue(com.carpet.satdemo.app.OtaCopy.NEED_BUTTON_PRESS.contains("Press the boot button"))
    }

    @Test
    fun updateAvailableListsBothVersions() {
        val clicks = mutableListOf<String>()
        val s = store()
        s.onScreenHello("v1.4.2")
        s.check()
        mount(s, clicks)
        // 新旧版本号同框：谁看都知道"从多少升到多少"
        assertTrue(compose.onAllNodesWithText("有新版 v1.4.3（当前 v1.4.2）；升级指令发给圆屏后，固件包由圆屏自己下载").fetchSemanticsNodes().isNotEmpty())
    }
}
