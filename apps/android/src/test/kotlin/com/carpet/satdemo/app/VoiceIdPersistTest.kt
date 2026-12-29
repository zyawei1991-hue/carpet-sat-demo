package com.carpet.satdemo.app

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.carpet.satdemo.core.ai.VoiceCatalog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 单④ TTS 音色选择（台账 reczz28r0sr4Aus0）：默认晓伊、切音色生效、选择落 prefs 跨进程
 * 活着、未知 id 兜底回默认。
 */
@RunWith(AndroidJUnit4::class)
class VoiceIdPersistTest {

    private lateinit var ctx: Application

    @Before
    fun setUp() {
        ctx = ApplicationProvider.getApplicationContext()
        ctx.getSharedPreferences("demo", 0).edit().clear().commit()
    }

    @Test
    fun `默认晓伊 切音色即时生效 重建后仍记得`() {
        val app = AppRuntime(ctx)
        try {
            assertEquals("zh-CN-XiaoyiNeural", app.voiceId.value)
            assertTrue("音色目录至少 6 档", app.voiceCatalog.size >= 6)

            app.setVoiceId("zh-CN-YunxiNeural")
            assertEquals("zh-CN-YunxiNeural", app.voiceId.value)
            assertEquals("zh-CN-YunxiNeural", app.persistedVoiceId())
        } finally {
            app.release()
        }

        // 冷启重建：从 prefs 读回所选音色
        val app2 = AppRuntime(ctx)
        try {
            assertEquals("zh-CN-YunxiNeural", app2.voiceId.value)
        } finally {
            app2.release()
        }
    }

    @Test
    fun `不在目录里的旧偏好兜底回默认晓伊`() {
        val app = AppRuntime(ctx)
        try {
            app.setVoiceId("zh-CN-OfflineNeural")
            assertEquals(VoiceCatalog.DEFAULT_ID, app.voiceId.value)
        } finally {
            app.release()
        }
    }

    private fun AppRuntime.persistedVoiceId(): String? =
        ctx.getSharedPreferences("demo", 0).getString("voice_id", null)
}
