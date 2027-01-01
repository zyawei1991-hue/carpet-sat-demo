package com.carpet.satdemo.app

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.carpet.satdemo.core.ai.VoiceCatalog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 语音预流水与 1.29.101 VoiceCatalog / 缓存键兼容性（台账 reczz28kGMyWeL2o）。
 *
 * 预流水只提前备 MP3，不另起缓存、不改音色选择口径：
 * 合成仍走 NetVoice.fetchWithSource，键仍是 `text|rate|pitch|voiceId`。
 */
@RunWith(AndroidJUnit4::class)
class VoicePrefetchCompatTest {

    @Test
    fun `缓存键沿用音色选择口径_换音色不串缓存`() {
        val xiaoyi = NetVoice.cacheKey("小熊起得很早。", VoiceTone.Normal, VoiceCatalog.DEFAULT_ID)
        assertEquals(xiaoyi, NetVoice.cacheKey("小熊起得很早。", VoiceTone.Normal, VoiceCatalog.normalizeId(null)))
        assertEquals(xiaoyi, NetVoice.cacheKey("小熊起得很早。", VoiceTone.Normal, "zh-CN-XiaoyiNeural"))

        assertTrue(VoiceCatalog.edgeVoices.size >= 6)
        val otherVoice = VoiceCatalog.edgeVoices.first { it.voiceId != VoiceCatalog.DEFAULT_ID }.voiceId
        assertNotEquals(xiaoyi, NetVoice.cacheKey("小熊起得很早。", VoiceTone.Normal, otherVoice))
        assertNotEquals(xiaoyi, NetVoice.cacheKey("小熊起得很早。", VoiceTone.Sweet, VoiceCatalog.DEFAULT_ID))
        assertNotEquals(xiaoyi, NetVoice.cacheKey("另一句。", VoiceTone.Normal, VoiceCatalog.DEFAULT_ID))
    }

    @Test
    fun `讲故事长文本按句拆分后足够触发前瞻窗口`() {
        val voice = ScreenVoice(ApplicationProvider.getApplicationContext<Application>(), { null }, {})
        try {
            voice.setVoiceId("zh-CN-YunxiNeural")
            assertEquals("zh-CN-YunxiNeural", voice.voiceId.value)
            val parts = voice.splitSentences(
                "小熊今天起得很早，窗外还挂着露珠。它背上小书包，沿着林间小路慢慢走。" +
                    "路边的小花抬起了头，向它轻轻点头。小松鼠从树洞里探出脑袋，招了招手。" +
                    "他们说好一起去山顶看刚刚升起的太阳。风从松林里穿过去，带来一阵清甜的香味。",
            )
            assertTrue("故事级文本应拆出 ≥6 句，前瞻 2 句窗口才会真正滚起来", parts.size >= 6)
            assertEquals(2, voice.prefetchLookahead)
        } finally {
            voice.release()
        }
    }
}
