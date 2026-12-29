package com.carpet.satdemo.app.ui

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.carpet.satdemo.app.AppRuntime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 12-24 现场反馈 #9（台账 reczz28dbAZs86Vj）：owner「目前还是没有」弹窗/推送。
 * 真判定要过四道闸，现场难复现；工程页自检按钮走真 [com.carpet.satdemo.core.guard.LeaveBehindWatch.Note.Fire]
 * 同一条回调，钉住「告警出口本身是通的」这条结论。
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LeaveBehindSelfTest {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    @Config(qualifiers = "w411dp-h2600dp-xxhdpi")
    fun `工程页自检按钮走真告警回调 红条告警态可推可清`() {
        val app = AppRuntime(ApplicationProvider.getApplicationContext())
        try {
            compose.setContent { CarpetTheme { EngineerScreen(app, onBack = {}) } }
            compose.waitForIdle()
            assertNull("默认不该有告警", app.leaveBehindAlarm.value)

            compose.onNodeWithText("推一条自检告警（通知栏 + App 内红条）").performClick()
            shadowOf(Looper.getMainLooper()).idle()
            compose.waitForIdle()
            val alarm = app.leaveBehindAlarm.value
            assertNotNull("自检应走真 Note.Fire 回调落下告警态", alarm)
            assertEquals(120L, alarm!!.awayM)
            compose.onNodeWithText("自检告警已推：通知栏现在应有一条「遗留告警」；点「返回产品界面」看顶部红条。").assertExists()

            compose.onNodeWithText("清掉自检告警").performClick()
            compose.waitForIdle()
            assertNull("清掉后告警态应为空", app.leaveBehindAlarm.value)
        } finally {
            app.release()
        }
    }
}
