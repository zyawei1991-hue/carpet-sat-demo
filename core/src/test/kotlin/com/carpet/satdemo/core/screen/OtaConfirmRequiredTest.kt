package com.carpet.satdemo.core.screen

import com.carpet.satdemo.core.screen.ble.ScreenOtaBleProtocol
import com.carpet.satdemo.core.screen.ble.ScreenOtaBleReply
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * 批二④（台账 reczz28lHlsXPJqM）：屏回 confirm_required / error_operation_in_progress
 * 必须显性进状态机，不能落 Unparsed 被 3s 超时误报「没递到」。
 */
class OtaConfirmRequiredTest {

    @Test
    fun `裸明文 confirm_required 解析成配对确认错误`() {
        val r = ScreenOtaBleProtocol.parseReply("""{"type":"confirm_required"}""")
        assertEquals(ScreenOtaBleReply.CommandError("error_pairing_confirm_required"), r)
        // 带 status 键同口径（屏固件 status 优先）
        val r2 = ScreenOtaBleProtocol.parseReply("""{"status":"confirm_required","detail":null}""")
        assertEquals(ScreenOtaBleReply.CommandError("error_pairing_confirm_required"), r2)
    }

    @Test
    fun `error_operation_in_progress 解析成 BUSY 而不是 Unparsed`() {
        val r = ScreenOtaBleProtocol.parseReply("""{"status":"error_operation_in_progress"}""")
        assertEquals(ScreenOtaBleReply.CommandError("error_operation_in_progress"), r)
    }

    @Test
    fun `AwaitingReceipt 收到 confirm_required 转 PAIRING_REQUIRED 带原文`() {
        val phase = OtaFlow.reduce(
            OtaPhase.AwaitingReceipt("v1.4.3", 0L),
            OtaEvent.BleReply(ScreenOtaBleReply.CommandError("error_pairing_confirm_required"), 10L),
        )
        assertTrue(phase is OtaPhase.Failed)
        phase as OtaPhase.Failed
        assertEquals(OtaFailReason.PAIRING_REQUIRED, phase.reason)
        assertTrue(phase.detail.orEmpty().contains("confirm"))
    }

    @Test
    fun `AwaitingReceipt 收到 operation_in_progress 转 BUSY`() {
        val phase = OtaFlow.reduce(
            OtaPhase.AwaitingReceipt("v1.4.3", 0L),
            OtaEvent.BleReply(ScreenOtaBleReply.CommandError("error_operation_in_progress"), 10L),
        )
        phase as OtaPhase.Failed
        assertEquals(OtaFailReason.BUSY, phase.reason)
    }
}
