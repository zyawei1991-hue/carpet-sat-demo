package com.carpet.satdemo.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 件②：OTA 配对/升级文案与屏侧对齐 + 红线照旧。
 *
 * **12-20 二次更正（终版口径，屏侧按 1.75 屏源码 waveshare_s3_175c 实核）**：
 * 车屏无触摸确认，**唯一确认动作 = 短按 BOOT 物理键**（v0.1.0 英文卡 Press the boot
 * button、v0.1.2 中文卡按 boot 键）；「Confirm pairing/确认配对」只是菜单状态名，不出现
 * 在配对大卡上。今早「碰屏」口径系屏侧看岔分支的误报，已由屏侧更正。
 * 判据：等确认/超时/重新配对三句**必须教短按 BOOT 键**、点名旧屏英文卡文案
 * 「Press the boot button」（用户正卡在 v0.1.0 上过这一关），不许再教碰屏。
 * 红线判据：不得出现「对方收到 / 已送达 / 已读」—— 升级只是发出指令、等屏受理，
 * 不是对方已收到（3s 没回执就是没递到，不许冒充）。
 */
class OtaCopyTest {

    @Test
    fun `配对文案按 BOOT 键口径且点名旧屏英文卡`() {
        // 短按 BOOT 键：三句引导文案都教按键并写清键名（12-20 屏侧 1.75 屏源码终版口径）
        assertTrue(OtaCopy.NEED_BUTTON_PRESS.contains("短按圆屏开机键（BOOT）"))
        assertTrue(OtaCopy.HANDSHAKE_TIMEOUT.contains("短按圆屏开机键（BOOT）"))
        assertTrue(OtaCopy.PAIRING_REQUIRED.contains("短按开机键 BOOT") || OtaCopy.PAIRING_REQUIRED.contains("短按圆屏开机键（BOOT）"))
        listOf(OtaCopy.NEED_BUTTON_PRESS, OtaCopy.HANDSHAKE_TIMEOUT, OtaCopy.PAIRING_REQUIRED).forEach { line ->
            assertFalse("12-20 终版口径=短按 BOOT 键，不许再教碰屏（屏无触摸确认）：$line", line.contains("碰"))
            assertFalse("「Confirm pairing」只是菜单状态名，不在配对大卡上，不许当卡名指路：$line", line.contains("Confirm pairing"))
        }
        // 兼容 v0.1.0 英文卡：用户正卡在英文卡上过这一关，App 必须点名卡上的真实英文
        assertTrue(OtaCopy.NEED_BUTTON_PRESS.contains("Press the boot button"))
        assertTrue(OtaCopy.HANDSHAKE_TIMEOUT.contains("Press the boot button"))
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
