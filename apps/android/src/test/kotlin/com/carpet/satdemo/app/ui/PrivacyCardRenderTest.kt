package com.carpet.satdemo.app.ui
import com.carpet.satdemo.app.FakeAiProvider

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.carpet.satdemo.app.AppRuntime
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 隐私中心卡上的家长端管控三件套（owner 2026-12-12 拍板 A/B/C）。
 * **两枚真开关 + 一行出网说明都要在卡上，且点了真的写进偏好**：
 * 拍板口径是"默认开"，首帧不显示开关（或显示成关）就等于拍板没落地。
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PrivacyCardRenderTest {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private fun mount(app: AppRuntime) {
        compose.setContent { CarpetTheme { PrivacyCard(CardScope(app, app.status.value)) } }
        compose.waitForIdle()
    }

    private val kidsRow = "儿童内容分级（标准档）"
    private val quietRow = "夜间静默 21:30–06:30"
    private val outboundNote = "出网说明：保养工单、寻车分享这些要出网的请求，跟随上面的家长隐私档，没有单独的开关"

    @Test
    @Config(qualifiers = "w411dp-h2600dp-xxhdpi")
    fun allThreeRowsPresentAndDefaultOn() {
        val app = AppRuntime(ApplicationProvider.getApplicationContext(), aiProviderOverride = FakeAiProvider())
        try {
            mount(app)
            compose.onNodeWithText("隐私中心").assertExists()
            // A 内容档：默认标准档开
            compose.onNodeWithText(kidsRow).assertExists()
            assertTrue("拍板口径：内容分级默认开", app.kidsFilter)
            // B 时段闸：默认开
            compose.onNodeWithText(quietRow).assertExists()
            assertTrue("拍板口径：夜间静默默认开", app.kidsQuiet)
            // C 出网闸不另设开关（拍板原文：跟随家长隐私档），卡上要有说明行
            compose.onNodeWithText(outboundNote).assertExists()
        } finally {
            app.release()
        }
    }

    @Test
    @Config(qualifiers = "w411dp-h2600dp-xxhdpi")
    fun tappingRowWritesPrefsAndFlipsCopy() {
        val app = AppRuntime(ApplicationProvider.getApplicationContext(), aiProviderOverride = FakeAiProvider())
        try {
            mount(app)
            // A 关掉
            compose.onNodeWithText(kidsRow).performClick()
            compose.waitForIdle()
            assertFalse("点了一下就该是关", app.kidsFilter)
            compose.onNodeWithText("已关：亲子对话不再过词表，家长自担内容").assertExists()

            // B 关掉
            compose.onNodeWithText(quietRow).performClick()
            compose.waitForIdle()
            assertFalse("点了一下就该是关", app.kidsQuiet)
            compose.onNodeWithText("已关：亲子对话夜间照常走模型").assertExists()

            // 都翻回来
            compose.onNodeWithText(kidsRow).performClick()
            compose.onNodeWithText(quietRow).performClick()
            compose.waitForIdle()
            assertTrue(app.kidsFilter && app.kidsQuiet)
        } finally {
            app.release()
        }
    }

    /** 偏好跨进程活着：换一个 AppRuntime（同 prefs 文件），上一档还留着 */
    @Test
    @Config(qualifiers = "w411dp-h2600dp-xxhdpi")
    fun prefsSurviveRuntimeRebuild() {
        val app = AppRuntime(ApplicationProvider.getApplicationContext(), aiProviderOverride = FakeAiProvider())
        try {
            app.setKidsFilter(false)
            app.setKidsQuiet(false)
        } finally {
            app.release()
        }
        val app2 = AppRuntime(ApplicationProvider.getApplicationContext(), aiProviderOverride = FakeAiProvider())
        try {
            assertFalse("上一次关掉的分级，重启后还是关的", app2.kidsFilter)
            assertFalse("上一次关掉的静默，重启后还是关的", app2.kidsQuiet)
            mount(app2)
            compose.onNodeWithText("已关：亲子对话不再过词表，家长自担内容").assertExists()
            compose.onNodeWithText("已关：亲子对话夜间照常走模型").assertExists()
        } finally {
            app2.release()
        }
    }

    /** 360dp 档：说明行是最长的一句，这一档不缺字就算过关（TierRow 教训的延续） */
    @Test
    @Config(qualifiers = "w360dp-h2600dp-xhdpi")
    fun outboundNoteSurvivesNarrowViewport() {
        val app = AppRuntime(ApplicationProvider.getApplicationContext(), aiProviderOverride = FakeAiProvider())
        try {
            mount(app)
            compose.onNodeWithText(outboundNote).assertExists()
            compose.onNodeWithText(quietRow).assertExists()
        } finally {
            app.release()
        }
    }
}
