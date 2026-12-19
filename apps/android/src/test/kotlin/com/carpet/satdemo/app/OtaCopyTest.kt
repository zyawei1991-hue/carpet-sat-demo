package com.carpet.satdemo.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 件②：OTA 配对/升级文案与屏侧 v0.1.2 对齐 + 红线照旧。
 *
 * 对齐判据：屏侧 v0.1.2 配对卡显示「确认配对」，App 侧等按键/超时/重新配对文案必须点名同一张卡，
 * 不让用户面对"屏上写确认配对、App 说物理键"的两套指路。
 * 红线判据：不得出现「对方收到 / 已送达 / 已读」—— 升级只是发出指令、等屏受理，
 * 不是对方已收到（3s 没回执就是没递到，不许冒充）。
 */
class OtaCopyTest {

    @Test
    fun `配对文案点名屏侧确认配对卡`() {
        assertTrue(OtaCopy.NEED_BUTTON_PRESS.contains("确认配对"))
        assertTrue(OtaCopy.HANDSHAKE_TIMEOUT.contains("确认配对"))
        assertTrue(OtaCopy.PAIRING_REQUIRED.contains("确认配对"))
        // 会话重置文案不再留英文 counter，改中文「计数」与屏侧中文卡同口径
        assertTrue(OtaCopy.SESSION_RESET.contains("计数"))
        assertFalse(OtaCopy.SESSION_RESET.contains("counter"))
    }

    @Test
    fun `OTA用户可见文案不含对方收到已送达已读`() {
        val banned = listOf("对方收到", "已送达", "已读")
        OtaCopy.ALL.forEach { line ->
            banned.forEach { bad ->
                assertFalse("OTA 文案踩红线「$bad」：$line", line.contains(bad))
            }
        }
    }

    @Test
    fun `OTA源码不许手写红线措辞`() {
        // 同 UiCopyRedLineTest 的扫源码口径：注释里引用（解释为什么不能说）不算违规
        val files = listOf(
            File("src/main/kotlin/com/carpet/satdemo/app/ui/ScreenOtaCard.kt"),
            File("src/main/kotlin/com/carpet/satdemo/app/ScreenOtaStore.kt"),
            File("src/main/kotlin/com/carpet/satdemo/app/OtaCopy.kt"),
        )
        val banned = listOf("对方收到", "已送达", "已读")
        val hits = files.flatMap { f ->
            f.readLines().mapIndexedNotNull { i, line ->
                val t = line.trimStart()
                val exempt = t.startsWith("*") || t.startsWith("//") || line.contains("红线样本")
                val bad = banned.firstOrNull { line.contains(it) }
                if (bad != null && !exempt) "${f.name}:${i + 1} 「$bad」 $line" else null
            }
        }
        assertTrue("OTA 配对/升级文案把本地动作说成对方已收到（红线）：\n" + hits.joinToString("\n"), hits.isEmpty())
    }
}
