package com.carpet.satdemo.app.ui
import com.carpet.satdemo.app.FakeAiProvider

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.assertCountEquals
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.carpet.satdemo.app.AppRuntime
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 12-12 文案增量审计（COPY-AUDIT 第十三节）修的两处的钉子。
 * 都是「叫法与页面名一致 / 告警面读得清」这种一改就回退的口径，钉住防复发。
 *
 * 12-06 任务书 A 之后**首页=对话页**（CarpetRoot 的 Tab.Home 挂的是 ChatShell），
 * 旧卡片首页 HomeShell 在生产代码里已无调用点 —— 它那两条离线指路（1.29.59 改口）
 * 属死代码留档，活的离线口径在 ChatShell StripLine 与 DockCard，本就与「我的设备」一致。
 * 所以这一支钉的是**活页面**：
 *  - 「我的」Tab（DeviceManagerCard 的卡名+配对入口）：改名后的页面名要在场上，
 *    旧词「设备中心」不许在任何一支活文案里回来（1.29.53 #8 改名的防复发钉）。
 *  - 断联告警条（CarpetRoot，钉在每个 Tab 顶部）：事实/建议两行各自独立存在。
 *
 * qualifier 沿用 ShellSweepRenderTest 的 w384dp-h836dp-xhdpi（同一套渲染条件，
 * 别自创档位）；boot 走 allowScreen + tickOnce，让 snapshot 长出数、UI 从 Loading 进 Ready。
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CopyIncrementAuditTest {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private fun boot(): AppRuntime {
        val app = AppRuntime(ApplicationProvider.getApplicationContext(), aiProviderOverride = FakeAiProvider())
        app.allowScreen("desk-01")
        // 走一拍，把 DemoRuntime 的首帧状态算出来（各 Tab Ready 的输入源）
        runBlocking { app.runtime.tickOnce() }
        return app
    }

    private fun mount(app: AppRuntime) {
        compose.setContent { CarpetTheme { CarpetRoot(app) } }
        compose.waitForIdle()
    }

    /**
     * 1.29.53 #8 把「设备与底座」改名「我的设备」之后，旧词「设备中心」全 App 不许再现。
     * 钉在「我的」Tab 上：页面名（我的设备卡）和配对入口都在场上，任何一支文案回潮
     * 都会在这里现形。
     */
    @Test
    @Config(qualifiers = "w384dp-h836dp-xhdpi")
    fun devicePageUsesRenamedTitle() {
        val app = boot()
        try {
            app.setTab(AppRuntime.Tab.Me)
            mount(app)
            // 诊断锚点：卡名和配对入口都在 = MeTab 的树出来了；不在是 Loading 没走完
            compose.onNodeWithText("我的设备").assertExists()
            compose.onNodeWithText("配对新圆屏").assertExists()
            compose.onAllNodesWithText("设备中心", substring = true)
                .assertCountEquals(0)
        } finally {
            app.release()
        }
    }

    /**
     * 断联告警条：事实和建议两行分开。建议行「车里若留了孩子或宠物，请回去确认」
     * 必须独立成行（加粗强调），不能跟米数/秒数挤一行被折行裁尾。
     */
    @Test
    @Config(qualifiers = "w384dp-h836dp-xhdpi")
    fun leaveBehindAlarmSplitsFactAndAdvice() {
        val app = boot()
        try {
            app.simulateLeaveBehindAlarmForTest("GW-01", awayM = 88, heldMs = 45_000)
            mount(app)
            compose.onNodeWithTag("leave-behind-alarm").assertExists()
            compose.onNodeWithText("断联提醒：GW-01 没跟着你走").assertExists()
            compose.onNodeWithText("你已离开停车点 88 米，它 45 秒前就断了。").assertExists()
            compose.onNodeWithText("车里若留了孩子或宠物，请回去确认").assertExists()
        } finally {
            app.release()
        }
    }
}
