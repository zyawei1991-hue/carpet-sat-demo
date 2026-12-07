package com.carpet.satdemo.core.ai

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * Qwen3-ASR 回包解析：不引 JSON 库，手解就得用手测钉住（转写结果直接进对话，解错就问错问题）。
 * 样例取自官方 API 参考的非流式回包（help.aliyun.com qwen-asr-api-reference）。
 */
class QwenAsrTest {

    @Test
    fun `官方非流式回包样例`() {
        val json = """
            {
              "choices": [
                {
                  "finish_reason": "stop",
                  "index": 0,
                  "message": {
                    "annotations": [
                      { "emotion": "neutral", "language": "zh", "type": "audio_info" }
                    ],
                    "content": "欢迎来到阿里云。",
                    "role": "assistant"
                  }
                }
              ],
              "created": 1767683986,
              "id": "chatcmpl-487abe5f-d4f2-9363-a877-xxxxxxx",
              "model": "qwen3-asr-flash",
              "object": "chat.completion",
              "usage": { "total_tokens": 54 }
            }
        """.trimIndent()
        assertEquals("欢迎来到阿里云。", QwenAsr.extractTranscript(json))
    }

    @Test
    fun `content 带转义和空白`() {
        assertEquals(
            "说\"你好\"",
            QwenAsr.extractTranscript("""{"choices":[{"message":{"content":"说\"你好\""}}]}"""),
        )
        assertEquals(
            "下次过境\n是什么",
            QwenAsr.extractTranscript("""{"choices":[{"message": {"content": "下次过境\n是什么"} }]}"""),
        )
    }

    @Test
    fun `缺 content 或不是字符串时返回 null`() {
        assertNull(QwenAsr.extractTranscript("""{"choices":[{"message":{}}]}"""))
        assertNull(QwenAsr.extractTranscript("""{"error":{"code":"InvalidApiKey","message":"bad key"}}"""))
        assertNull(QwenAsr.extractTranscript("not json"))
    }

    @Test
    fun `content 为空串时调用方按 Empty 处理`() {
        assertEquals("", QwenAsr.extractTranscript("""{"choices":[{"message":{"content":""}}]}"""))
    }

    @Test
    fun `供应商路由判定与端点`() {
        // 默认空间（workspaceId 空）走主域；配了业务空间走专属域（官方迁移目标）
        QwenAsr.workspaceId = ""
        assertEquals("https://dashscope.aliyuncs.com/compatible-mode/v1/chat/completions", QwenAsr.endpoint)
        QwenAsr.workspaceId = " ws-abc123 "
        assertEquals("https://ws-abc123.cn-beijing.maas.aliyuncs.com/compatible-mode/v1/chat/completions", QwenAsr.endpoint)
        QwenAsr.workspaceId = ""
    }
}
