package com.carpet.satdemo.app.ui
import com.carpet.satdemo.app.FakeAiProvider

import android.app.Application
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.carpet.satdemo.app.AppRuntime
import java.time.Duration
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w384dp-h836dp-xhdpi")
class SosConfirmationTest {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @After
    fun clearSosPreference() {
        ApplicationProvider.getApplicationContext<Application>()
            .getSharedPreferences("demo", 0)
            .edit()
            .putBoolean("sos_activated", false)
            .commit()
    }

    @Test
    fun longPressShowsFullScreenConfirmationAndReleaseCancels() {
        val app = activatedApp()
        try {
            compose.setContent { CarpetTheme { CarpetRoot(app) } }
            compose.waitForIdle()

            compose.onNodeWithTag("sos-dial").performTouchInput { down(center) }
            compose.onNodeWithTag("sos-confirmation").assertIsDisplayed()
            compose.onNodeWithText("松手立即取消 · 尚未发送").assertIsDisplayed()

            compose.onNodeWithTag("sos-dial").performTouchInput { up() }
            compose.waitForIdle()

            compose.onNodeWithTag("sos-confirmation").assertDoesNotExist()
            assertNull(app.status.value.lastSos)
        } finally {
            app.release()
        }
    }

    @Test
    fun confirmationBlocksTabsAndBackCancels() {
        val app = activatedApp()
        try {
            compose.setContent { CarpetTheme { CarpetRoot(app) } }
            compose.waitForIdle()

            compose.onNodeWithTag("sos-dial").performTouchInput { down(center) }
            compose.onNodeWithTag("sos-confirmation").assertIsDisplayed()
            compose.onNodeWithText("车辆").performTouchInput {
                down(pointerId = 1, position = center)
                up(pointerId = 1)
            }
            assertEquals(AppRuntime.Tab.Home, app.tab.value)

            compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
            compose.waitForIdle()

            compose.onNodeWithTag("sos-confirmation").assertDoesNotExist()
            assertNull(app.status.value.lastSos)
        } finally {
            app.release()
        }
    }

    @Test
    fun holdingThroughThreeSecondsSendsExactlyOneSos() {
        val app = activatedApp()
        app.simModem.txLatencyMs = 0
        try {
            compose.setContent { CarpetTheme { CarpetRoot(app) } }
            compose.waitForIdle()

            compose.onNodeWithTag("sos-dial").performTouchInput { down(center) }
            compose.onNodeWithTag("sos-confirmation").assertIsDisplayed()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(4))
            compose.waitForIdle()

            compose.onNodeWithTag("sos-confirmation").assertDoesNotExist()
            assertTrue(
                "等不到 SOS 结果落地：arm=${app.arm.value} log=${app.status.value.log}",
                waitWhileBusy { app.status.value.lastSos != null },
            )
            assertEquals(1, app.simModem.sent.size)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
            compose.onNodeWithTag("sos-dial").performTouchInput { up() }
            assertEquals(1, app.simModem.sent.size)
        } finally {
            app.release()
        }
    }

    private fun activatedApp(): AppRuntime = AppRuntime(ApplicationProvider.getApplicationContext(), aiProviderOverride = FakeAiProvider()).also {
        it.setFlag(it.flags.value.copy(sosActivated = true))
    }

    /**
     * 等一个**后台**条件成立，上限 3 秒，到点返回 false 由调用方带着现场信息失败。
     *
     * 为什么需要它：`pressSos()` 的发送链在 `DemoRuntime` 的 `Dispatchers.Default` 上
     * （`DemoRuntime.kt:98`），而 `compose.waitForIdle()` 只保证 UI 线程空了 —— 单跑赶得上，
     * 全量跑机器一忙就读到 null。这类"绿一次红一次"的断言不能靠重跑赌，
     * 也不能改成 sleep 一个更大的数：只有等条件本身是有意义的判据。
     */
    private fun waitWhileBusy(timeoutMs: Long = 3_000, block: () -> Boolean): Boolean {
        val until = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < until) {
            shadowOf(Looper.getMainLooper()).idle()
            if (block()) return true
            Thread.sleep(10)
        }
        return false
    }
}
