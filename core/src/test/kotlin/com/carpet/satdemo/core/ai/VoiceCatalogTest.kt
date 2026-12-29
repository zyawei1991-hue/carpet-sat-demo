package com.carpet.satdemo.core.ai

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * 单④ TTS 音色目录：≥6 档 Edge 中文音色、默认晓伊、未知 id 兜底、ProviderVoice 结构预留。
 * 台账 reczz28r0sr4Aus0。
 */
class VoiceCatalogTest {

    @Test
    fun `Edge 中文音色至少 6 档 且默认是晓伊`() {
        assertTrue(VoiceCatalog.edgeVoices.size >= 6)
        assertEquals(EdgeSpeech.XIAOYI, VoiceCatalog.DEFAULT_ID)
        assertEquals("zh-CN-XiaoyiNeural", VoiceCatalog.byId(null).voiceId)
        // 目录里每档都带 provider / voiceId / display 三件
        VoiceCatalog.all.forEach { v ->
            assertEquals(VoiceCatalog.PROVIDER_EDGE, v.provider)
            assertTrue(v.voiceId.startsWith("zh-CN-"), "音色 id 应为 Edge 中文音色名：${v.voiceId}")
            assertTrue(v.display.isNotBlank())
        }
        // 至少包含台账点名的云希/云扬/云健/晓涵/晓萌
        val ids = VoiceCatalog.edgeVoices.map { it.voiceId }.toSet()
        listOf(
            "zh-CN-YunxiNeural", "zh-CN-YunyangNeural", "zh-CN-YunjianNeural",
            "zh-CN-XiaohanNeural", "zh-CN-XiaomengNeural",
        ).forEach { assertTrue("目录缺音色：$it") { ids.contains(it) } }
    }

    @Test
    fun `未知或旧偏好兜底回默认晓伊`() {
        assertEquals(EdgeSpeech.XIAOYI, VoiceCatalog.normalizeId("zh-CN-NotExistNeural"))
        assertEquals(EdgeSpeech.XIAOYI, VoiceCatalog.normalizeId(null))
        assertEquals(EdgeSpeech.XIAOYI, VoiceCatalog.normalizeId(""))
        assertEquals("zh-CN-YunxiNeural", VoiceCatalog.normalizeId("zh-CN-YunxiNeural"))
        val v: ProviderVoice = VoiceCatalog.byId("zh-CN-YunxiNeural")
        assertNotNull(v)
        assertEquals("zh-CN-YunxiNeural", v.voiceId)
    }

    @Test
    fun `ProviderVoice 结构可为第二 provider 预留`() {
        // CosyVoice 等第二 provider 以后往同一结构里装：这里只验证数据结构不绑死 Edge
        val reserved = ProviderVoice("cosyvoice", "longxiaochun", "龙小淳")
        assertEquals("cosyvoice", reserved.provider)
        assertEquals("longxiaochun", reserved.voiceId)
        assertEquals("龙小淳", reserved.display)
    }
}
