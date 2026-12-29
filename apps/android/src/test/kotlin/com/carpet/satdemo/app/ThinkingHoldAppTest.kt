package com.carpet.satdemo.app

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.carpet.satdemo.core.protocol.UiEmotion
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import android.os.Looper

/**
 * P0「思考中」表情最短驻留（台账 reczz28kGMyWhlSp，owner 现场「还是一闪而过」）的 App 侧钉子。
 *
 * 只延长圆屏表情，不放宽 dialog.thinking 的忙时静默取消闸 —— 否则 900ms 内的追问会被吞，
 * 会把 thinking 的回归测试（SceneAskRenderTest）打红。新一轮开始还必须取消上一轮的收尾定时器。
 */
@RunWith(AndroidJUnit4::class)
class ThinkingHoldAppTest {

    private suspend fun uiEmotion(app: AppRuntime): UiEmotion? {
        app.runtime.tickOnce()
        return app.runtime.status.value.snapshot?.ui?.emotion
    }

    @Test
    fun `快回答屏上思考中亮满驻留 但不吞掉驻留期内的下一句追问`() = runBlocking {
        val fake = FakeAiProvider()
        val app = AppRuntime(ApplicationProvider.getApplicationContext(), modelProvider = fake)
        app.setKidsQuiet(false)
        try {
            app.askAi("车况怎么样")
            val deadline = System.currentTimeMillis() + 5_000
            var seenHold = false
            while (System.currentTimeMillis() < deadline) {
                shadowOf(Looper.getMainLooper()).idle()
                // provider 已答 + 屏上仍处于思考中 = 命中「答句落地后的驻留窗」
                if (fake.calls.size >= 1 && uiEmotion(app) == UiEmotion.thinking) { seenHold = true; break }
                delay(10)
            }
            assertTrue("快回答下圆屏根本没画出思考中表情（一闪而过/两沿被合并）", seenHold)
            // 屏上还在思考，但对话忙闸必须已放开：不能因为表情驻留吞掉用户的下一句
            assertFalse("思考驻留不该延长忙时静默取消窗", app.aiThinking.value)

            // 驻留期内立刻追问：两轮都要走到 provider，且新轮取消上一轮 stale 收尾
            app.askAi("车在哪")
            val deadline2 = System.currentTimeMillis() + 5_000
            while (fake.calls.size < 2 && System.currentTimeMillis() < deadline2) {
                shadowOf(Looper.getMainLooper()).idle()
                delay(20)
            }
            assertEquals(listOf("车况怎么样", "车在哪"), fake.calls)

            // 两轮都收尾之后，思考表情必须回落到非 thinking（推进 Robolectric 主 looper 的虚拟时钟）
            shadowOf(Looper.getMainLooper()).idleFor(1_500, java.util.concurrent.TimeUnit.MILLISECONDS)
            assertFalse("收尾定时器没落回非思考脸", uiEmotion(app) == UiEmotion.thinking)
        } finally {
            app.release()
        }
    }
}
