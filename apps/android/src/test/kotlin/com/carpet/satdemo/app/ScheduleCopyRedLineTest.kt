package com.carpet.satdemo.app

import com.carpet.satdemo.core.link.SosCopy
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * 定时发送文案的红线看护（台账 reczz28dbAZs6PIy）。
 *
 * [UiCopyRedLineTest] 扫 ui 目录，但定时项的 statusLine 在 app 包的 [ScheduledSend] 上——
 * 这条补上那一块：排定/触发/错过/取消四态文案 + 产品口径，逐句量 §6.1 与任务红线。
 * 一条排定的消息在到点前什么都没发出去，把它说成"已送达/对方收到"就是替平台认领。
 */
class ScheduleCopyRedLineTest {

    private val taskBanned = listOf("对方收到", "已送达", "已读")

    @Test
    fun `定时项四态文案全过红线`() {
        val now = 1_796_550_000_000L
        val lines = listOf(
            ScheduledSend("a", "报平安", now, ScheduleStatus.Pending, now).statusLine(),
            ScheduledSend("b", "报平安", now, ScheduleStatus.Fired, now, now + 1).statusLine(),
            ScheduledSend("c", "报平安", now, ScheduleStatus.Missed, now).statusLine(),
            ScheduledSend("d", "报平安", now, ScheduleStatus.Cancelled, now).statusLine(),
        )
        for (line in lines) {
            assertTrue(taskBanned.none { line.contains(it) }, "越线文案: $line")
            assertTrue(SosCopy.BANNED.none { line.contains(it) }, "撞 §6.1 红线: $line")
        }
    }

    @Test
    fun `定时源码里不许手写被禁措辞`() {
        val sources = listOf(
            "src/main/kotlin/com/carpet/satdemo/app/ScheduleStore.kt",
            "src/main/kotlin/com/carpet/satdemo/app/ui/ChatScheduleRouter.kt",
        ).map { java.io.File(it) }
        sources.forEach { f ->
            assertTrue(f.isFile, "找不到源码：${f.absolutePath}")
            val hits = f.readLines().mapIndexedNotNull { i, line ->
                val t = line.trimStart()
                val exempt = t.startsWith("*") || t.startsWith("//") || line.contains("红线样本")
                val bad = SosCopy.BANNED.firstOrNull { line.contains(it) }
                if (bad != null && !exempt) "${f.name}:${i + 1} 「$bad」 $line" else null
            }
            assertTrue(hits.isEmpty(), "定时源码把卫星 ACK 说成了送达（§6.1 红线一）：\n" + hits.joinToString("\n"))
        }
    }
}
