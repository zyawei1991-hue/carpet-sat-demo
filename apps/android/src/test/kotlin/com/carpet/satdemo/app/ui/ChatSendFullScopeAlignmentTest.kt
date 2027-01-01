package com.carpet.satdemo.app.ui

import com.carpet.satdemo.core.link.SosCopy
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * 消息发送管理页「按原计划全做」在 1.29.101（1ab1860）上的对齐看护（台账 reczz28dbAZs6PIy）。
 *
 * 12-16 三批（会话式路由 / 交叉断言 / 定时发送）已分别在 1.29.74、1.29.75 合流，
 * 1.29.101 树内核过三项都在。本测试不重复实现、不改生产代码，只把「全做」的三条硬口径
 * 钉成回归闸门，防止后续合流误删或回退：
 * ① 发给谁 = A 口径纯展示（targetLabel/registerLine，零收件人字段、零送达承诺）；
 * ② 定时发送 = 解析 + 存储 + 触发 + 清单（ChatScheduleRouter / ScheduleStore / ScheduleTicker / HomeShell）；
 * ③ 入口 = 首页「它」卡 PetCard（输入框统一出口 + 定时清单就地展开，不另起页）。
 */
class ChatSendFullScopeAlignmentTest {

    private fun source(relative: String): String {
        val f = File("src/main/kotlin/com/carpet/satdemo/app/$relative")
        assertTrue(f.isFile, "找不到 1.29.101 源码：${f.absolutePath}")
        return f.readText(Charsets.UTF_8)
    }

    @Test
    fun `发给谁保持A口径纯展示且定时命令必须先于普通发送判定`() {
        // 「明天9点发：报平安」同时含发送动作，但 ChatSendRouter.classify 不认它是 Preset；
        // HomeViewModel.submit 必须先过 ChatScheduleRouter.parse，否则定时会被当成立即发送。
        val timed = "明天9点发：报平安"
        val draft = ChatScheduleRouter.parse(timed)
        assertNotNull(draft, "定时命令必须由 ChatScheduleRouter 解析")
        assertEquals("报平安", draft!!.text)
        assertEquals(ChatSendIntent.Ask, ChatSendRouter.classify(timed).intent)

        val vm = source("ui/viewmodel/HomeViewModel.kt")
        val scheduleAt = vm.indexOf("ChatScheduleRouter.parse(text)")
        val sendAt = vm.indexOf("ChatSendRouter.classify(text)")
        assertTrue(scheduleAt >= 0 && sendAt >= 0 && scheduleAt < sendAt, "VM 必须先判定时再判普通发送")

        val lines = listOf(
            ChatSendRouter.targetLabel("它"),
            ChatSendRouter.registerLine("它", "报平安"),
            ChatScheduleRouter.scheduledLine("报平安", 1_796_550_000_000L),
            ChatScheduleRouter.missedLine(1_796_550_000_000L),
        )
        val banned = listOf("对方收到", "已送达", "已读") + SosCopy.BANNED
        lines.forEach { line ->
            assertTrue(banned.none { line.contains(it) }, "A 口径越线： $line")
        }
        assertTrue(ChatSendRouter.targetLabel("它").contains("经卫星"))
    }

    @Test
    fun `定时发送四层与PetCard入口在1_29_101全量在位`() {
        val scheduleStore = source("ScheduleStore.kt")
        assertTrue(scheduleStore.contains("enum class ScheduleStatus"))
        assertTrue(scheduleStore.contains("fun statusLine"))

        // ScheduleTicker 在 1.29.101 中与 ScheduleStore 同文件（纯决策对象，不另起文件）
        assertTrue(scheduleStore.contains("object ScheduleTicker"))
        assertTrue(scheduleStore.contains("over>5min 标 Missed"))

        val home = source("ui/HomeShell.kt")
        assertTrue(home.contains("private fun PetCard("), "入口必须在 PetCard")
        assertTrue(home.contains("ChatScheduleRouter.productNote"), "定时清单须展示产品口径")
        assertTrue(home.contains("定时发一条"), "PetCard 须保留定时命令 Chip")
        assertTrue(home.contains("ScheduleRow("), "PetCard 须就地渲染定时清单")
        // 全量口径：不另起消息发送管理页，入口沿用 PetCard
        assertTrue(!home.contains("fun MessageSendPage("))

        val runtime = source("AppRuntime.kt")
        assertTrue(runtime.contains("fun schedulePreset("), "AppRuntime 须保留排定入口")
    }
}
