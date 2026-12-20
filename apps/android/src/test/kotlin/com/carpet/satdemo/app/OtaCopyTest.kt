package com.carpet.satdemo.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 件②：OTA 配对/升级文案与屏侧对齐 + 红线照旧。
 *
 * **12-20 更正口径**（屏侧源码+实时状态实锤，推翻 12-18 台账「短按物理键」旧记）：
 * 确认动作是**碰屏**（v0.1.0 英文卡 Confirm pairing / Tap to confirm pairing、
 * v0.1.2 中文卡「确认配对」/「碰屏幕确认配对」）。用户卡在 v0.1.0 上过这一关，
 * 文案必须兼容英文卡。判据：等确认/超时/重新配对三句**只许教碰屏、不许再教物理键**，
 * 且点名中文卡的同时带上英文卡名，不让用户对着英文卡找不到 App 说的东西。
 * 红线判据：不得出现「对方收到 / 已送达 / 已读」—— 升级只是发出指令、等屏受理，
 * 不是对方已收到（3s 没回执就是没递到，不许冒充）。
 */
class OtaCopyTest {

    @Test
    fun `配对文案按碰屏口径且兼容英文确认卡`() {
        // 碰屏：三句引导文案都教「碰」，不教「物理键/BOOT」（12-20 屏侧源码口径）
        assertTrue(OtaCopy.NEED_BUTTON_PRESS.contains("碰一碰圆屏（点按屏幕）"))
        assertTrue(OtaCopy.HANDSHAKE_TIMEOUT.contains("碰屏确认"))
        assertTrue(OtaCopy.PAIRING_REQUIRED.contains("碰屏确认"))
        listOf(OtaCopy.NEED_BUTTON_PRESS, OtaCopy.HANDSHAKE_TIMEOUT, OtaCopy.PAIRING_REQUIRED).forEach { line ->
            assertFalse("12-20 已推翻「短按物理键」口径，文案又教回去了：$line", line.contains("物理键"))
            assertFalse("BOOT 键是 12-18 误记，不许再出现：$line", line.contains("BOOT"))
        }
        // 兼容 v0.1.0 英文卡：用户正卡在英文 Confirm pairing 上过这一关，App 必须点名它
        assertTrue(OtaCopy.NEED_BUTTON_PRESS.contains("Confirm pairing"))
        assertTrue(OtaCopy.HANDSHAKE_TIMEOUT.contains("Confirm pairing"))
        // 中文卡也点名（v0.1.2 升上去以后就是它）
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
