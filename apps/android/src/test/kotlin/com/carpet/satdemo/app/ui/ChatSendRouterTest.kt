package com.carpet.satdemo.app.ui

import com.carpet.satdemo.core.link.SosCopy
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * 会话式消息发送第一批·意图路由的单测（台账 reczz28dbAZs6PIy，A 口径）。
 *
 * 钉两件事：
 * ① "看照片/发条消息"被认出来并就地路由，剩下的话照旧问 AI —— 判据是 [ChatSendRouter] 纯函数；
 * ② A 口径「发给谁」的展示文案和登记回执，**任何一句都不许越过 §6.1 红线**：
 *    卫星收下不等于对方收到，这两句只说"发给谁、发了什么"，绝不替平台认领送达。
 */
class ChatSendRouterTest {

    @Test
    fun `看照片的几种说法都路由到照片且不产出预设正文`() {
        listOf("给它看张照片", "给它看照片", "发张照片给它", "推照片给它看").forEach { input ->
            val r = ChatSendRouter.classify(input)
            assertEquals(ChatSendIntent.Photo, r.intent, "「$input」应识别为照片意图")
            assertEquals("", r.payload)
        }
    }

    @Test
    fun `发条消息剥掉命令壳只留正文`() {
        assertEquals(ChatSendRoute(ChatSendIntent.Preset, "报平安"), ChatSendRouter.classify("给它发条消息：报平安"))
        assertEquals(ChatSendRoute(ChatSendIntent.Preset, "一路顺利"), ChatSendRouter.classify("发消息一路顺利"))
        assertEquals(ChatSendRoute(ChatSendIntent.Preset, "到家的路上"), ChatSendRouter.classify("转告：到家的路上"))
    }

    @Test
    fun `普通问句与空串照旧走AI`() {
        listOf("有信号吗", "卫星什么时候来", "车在哪", "", "   ", "今天天气怎么样").forEach { input ->
            assertEquals(ChatSendIntent.Ask, ChatSendRouter.classify(input).intent, "「$input」应走 AI 问答")
        }
    }

    @Test
    fun `发给谁与登记回执都不许出现越线措辞`() {
        val lines = listOf(
            ChatSendRouter.targetLabel("它"),
            ChatSendRouter.targetLabel("小墨"),
            ChatSendRouter.registerLine("它", "报平安"),
            ChatSendRouter.registerLine("小墨", "到家的路上"),
        )
        // 任务红线：对方收到 / 已送达 / 已读
        val taskBanned = listOf("对方收到", "已送达", "已读")
        // 与 §6.1 同一把尺（BANNED 里还有"发送成功/平台已受理"等）
        for (line in lines) {
            assertTrue(taskBanned.none { line.contains(it) }, "越线文案: $line")
            assertTrue(SosCopy.BANNED.none { line.contains(it) }, "撞 §6.1 红线: $line")
        }
        // 只说"发给谁"，括号里点明经卫星 —— 不承诺"到了没有"
        assertTrue(lines[0].contains("经卫星"))
        assertTrue(lines[2].contains("报平安"))
    }
}
