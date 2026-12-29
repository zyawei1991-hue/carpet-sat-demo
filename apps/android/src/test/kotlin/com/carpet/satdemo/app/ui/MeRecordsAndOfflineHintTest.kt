package com.carpet.satdemo.app.ui

import android.app.Application
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.carpet.satdemo.app.AppRuntime
import com.carpet.satdemo.core.ai.DialogBridge
import com.carpet.satdemo.core.ai.ReplySource
import com.carpet.satdemo.core.ai.Turn
import com.carpet.satdemo.core.ai.TurnFrom
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 12-24 现场反馈批二⑥⑦（台账 reczz28qzcsxQXg3）：
 *  - ⑥「我的」页对话全记录收纳折叠：家底页逐轮原文默认只沉最近 3 轮，收展不删数据；
 *  - ⑦ 圆屏「待连接」提示降频：每次打开 APP 只提示一次，切 Tab 不重复，冷启复位。
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MeRecordsAndOfflineHintTest {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val ctx: Application get() = ApplicationProvider.getApplicationContext()

    private fun bridge(app: AppRuntime): DialogBridge =
        AppRuntime::class.java.getDeclaredField("dialog").apply { isAccessible = true }.get(app) as DialogBridge

    private fun seedSixRounds(app: AppRuntime) {
        app.clearAllChatAndMemory()
        val b = bridge(app)
        (1..6).forEach { i ->
            val id = "fold$i"
            b.log.append(Turn(TurnFrom.Me, "折叠测试第 $i 句", ReplySource.LocalRule, turnId = id))
            b.log.append(Turn(TurnFrom.Ai, "答第 $i 句", ReplySource.LocalRule, turnId = id))
        }
        shadowOf(Looper.getMainLooper()).idle()
        compose.waitForIdle()
        assertEquals("应恰好六轮原文", 6, app.memoryFullTurnCount)
    }

    private fun shown(text: String): Boolean =
        compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()

    private fun texts(): String = compose.onAllNodesWithText("", substring = true).fetchSemanticsNodes()
        .joinToString("\n") { n -> n.config[androidx.compose.ui.semantics.SemanticsProperties.Text].joinToString("") }

    private fun mountPrivacy(app: AppRuntime) {
        compose.setContent {
            CarpetTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    PrivacyCard(CardScope(app, app.status.value))
                }
            }
        }
        compose.waitForIdle()
    }

    @Test
    @Config(qualifiers = "w411dp-h2600dp-xxhdpi")
    fun `逐轮原文默认收起只沉最近三轮 展开后全部可见且一条不删`() {
        val app = AppRuntime(ctx)
        try {
            seedSixRounds(app)
            mountPrivacy(app)
            val before = app.memoryFullTurnCount

            // 默认折叠：最早三句不上屏，最近三句在屏
            assertTrue("默认收起时第 1 句不该占屏", !shown("折叠测试第 1 句"))
            assertTrue("默认收起时第 2 句不该占屏", !shown("折叠测试第 2 句"))
            assertTrue("默认收起时第 3 句不该占屏", !shown("折叠测试第 3 句"))
            assertTrue("最近 3 轮应当可见", shown("折叠测试第 4 句") && shown("折叠测试第 5 句") && shown("折叠测试第 6 句"))
            compose.onNodeWithText("看更早的 3 轮（共 6 轮）").performClick()
            compose.waitForIdle()
            assertTrue("展开后第 1 句应当可见", shown("折叠测试第 1 句"))
            assertTrue("展开后第 2 句应当可见", shown("折叠测试第 2 句"))
            assertTrue("展开后第 3 句应当可见", shown("折叠测试第 3 句"))
            assertEquals("收展不应删数据", before, app.memoryFullTurnCount)

            compose.onNodeWithText("收起，只看最近 3 轮").performClick()
            compose.waitForIdle()
            assertTrue("收起后第 1 句应当重新藏起", !shown("折叠测试第 1 句"))
            assertEquals("收展不应删数据", before, app.memoryFullTurnCount)
        } finally {
            app.release()
        }
    }

    @Test
    @Config(qualifiers = "w411dp-h836dp-xhdpi")
    fun `圆屏待连接提示点知道了后切Tab不重复`() {
        val offlineLine = "它 不在场 · 对话照常，它的话会在连上后补上"
        val app = AppRuntime(ctx)
        try {
            app.setAiEndpoint("https://example.invalid/v1", "k", "m")
            compose.setContent { CarpetTheme { CarpetRoot(app) } }
            compose.waitForIdle()
            assertTrue("首次打开应当提示一次；屏上文字：\n${texts()}", shown(offlineLine))
            compose.onNodeWithText("知道了").performClick()
            compose.waitForIdle()
            assertTrue("点了知道了就不该再提示", !shown(offlineLine))

            // 切到车辆页再回首页：同一次打开内不重复
            app.setTab(AppRuntime.Tab.Vehicle)
            compose.waitForIdle()
            app.setTab(AppRuntime.Tab.Home)
            compose.waitForIdle()
            assertTrue("切 Tab 回来不该重复弹待连接提示", !shown(offlineLine))
        } finally {
            app.release()
        }
    }

    @Test
    @Config(qualifiers = "w411dp-h836dp-xhdpi")
    fun `重新打开APP待连接提示复位再给一次`() {
        val offlineLine = "它 不在场 · 对话照常，它的话会在连上后补上"
        val app = AppRuntime(ctx)
        app.setAiEndpoint("https://example.invalid/v1", "k", "m")
        app.consumeScreenOfflineHint()
        app.release()
        val app2 = AppRuntime(ctx)
        try {
            app2.setAiEndpoint("https://example.invalid/v1", "k", "m")
            compose.setContent { CarpetTheme { CarpetRoot(app2) } }
            compose.waitForIdle()
            assertTrue("重新打开 APP 应当再提示一次", shown(offlineLine))
        } finally {
            app2.release()
        }
    }
}
