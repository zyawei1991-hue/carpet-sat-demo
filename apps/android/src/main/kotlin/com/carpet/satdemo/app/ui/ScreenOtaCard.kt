package com.carpet.satdemo.app.ui

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import com.carpet.satdemo.app.OtaCopy
import com.carpet.satdemo.app.ScreenOtaStore
import com.carpet.satdemo.core.screen.OtaFailReason
import com.carpet.satdemo.core.screen.OtaPhase

/**
 * 圆屏固件 OTA 的那一段（1.29.69 一期，挂在「我的设备」卡里）。
 *
 * 界面纪律两条：
 * - **只给阶段、不编百分比** —— 固件只有 4 个终态回执，没有进度数，谁编谁撒谎；
 * - 状态说的是**事实**不是愿望：「已发指令，等受理」「没递到」分开写，
 *   回滚和失败分开写（[OtaPhase.RolledBack] vs [OtaPhase.Failed]）。
 */
@Composable
fun ScreenOtaSection(
    store: ScreenOtaStore,
    onCheck: () -> Unit,
    onUpgrade: () -> Unit,
    onRetry: () -> Unit,
) {
    val phase by store.phase.collectAsState()
    val pairing by store.pairing.collectAsState()

    // 12-29 批二④：OTA 段已提为「我的」页首屏独立卡（MeTab），卡标题「圆屏固件升级」，
    // 这里只留一句说明，不再重复 HairLine + SectionHead。
    Text("查版本、升级都在这；升级时圆屏会重启一次", style = Type.Caption, color = Ink.TextLow)
    val (line, bad) = phaseLine(phase)
    Text(line, style = Type.Caption, color = if (bad) Ink.Sat else Ink.TextMid)
    pairingLine(pairing)?.let { Text(it, style = Type.Caption, color = Ink.TextHigh) }
    when (phase) {
        is OtaPhase.Idle -> GhostAction("检查新版本") { onCheck() }
        // 配对握手在进行/等按键时不放「升级」——手一抖就是两条指令；
        // 配对确认（Active）后放出来是安全的：那条走的是"已确认立刻发"的路
        is OtaPhase.UpdateAvailable -> when (pairing) {
            ScreenOtaStore.PairingUi.Idle, is ScreenOtaStore.PairingUi.Active -> GhostAction("升级") { onUpgrade() }
            else -> Unit
        }
        is OtaPhase.Failed, is OtaPhase.RolledBack, is OtaPhase.NeedsWifi ->
            GhostAction("重试") { onRetry() }
        else -> Unit // Checking / 进行中：不放按钮，免得手一抖发两条指令
    }
}

private fun phaseLine(p: OtaPhase): Pair<String, Boolean> = when (p) {
    is OtaPhase.Idle -> "还没查过圆屏固件版本" to false
    is OtaPhase.Checking -> "正在查版本…" to false
    is OtaPhase.UpToDate -> "已是最新：${p.current}" to false
    is OtaPhase.UpdateAvailable ->
        "有新版 ${p.latest}（当前 ${p.current}）；升级指令发给圆屏后，固件包由圆屏自己下载" to false
    is OtaPhase.AwaitingReceipt -> OtaCopy.AWAITING_RECEIPT to false
    is OtaPhase.Downloading -> "圆屏正在下载固件…" to false
    is OtaPhase.Rebooting -> "圆屏正在重启应用新固件…" to false
    is OtaPhase.Verifying -> "圆屏已回来，正在核对版本…" to false
    is OtaPhase.Success -> "升级完成：${p.from} → ${p.to}" to false
    is OtaPhase.RolledBack -> "圆屏回滚了：现在是 ${p.current}（${p.tried} 没留住），可以重试" to true
    is OtaPhase.NeedsWifi -> "圆屏没有网络：先给圆屏连上 Wi-Fi，再点重试" to true
    is OtaPhase.Failed -> {
        // 12-29 批二④：屏回 confirm_required 时给明确 BOOT 确认提示，不笼统说「要重新配对」；
        // error_operation_in_progress 给可执行的「稍后重试」。detail 仍如实附在后面留证。
        val detail = p.detail?.let { "（$it）" } ?: ""
        "没成：${reasonLine(p.reason, p.detail)}$detail" to true
    }
}

internal fun reasonLine(r: OtaFailReason, detail: String? = null): String = when (r) {
    OtaFailReason.MANIFEST_UNREACHABLE -> "查不到版本清单（网络不通或地址不对）"
    OtaFailReason.BAD_MANIFEST -> "版本清单不合法（字段缺或版本号看不懂）"
    OtaFailReason.SCREEN_OFFLINE -> "圆屏还没连上手机 —— 连上才查得到当前版本"
    OtaFailReason.NOT_DELIVERED -> "升级指令没递到圆屏（3 秒没有回执）"
    OtaFailReason.SCREEN_FAILED -> "圆屏报告升级失败"
    OtaFailReason.DOWNLOAD_TIMEOUT -> "圆屏下载超时（3 分钟没见重启）"
    OtaFailReason.VERIFY_WINDOW_EXPIRED -> "圆屏重启后 5 分钟内没验上版本"
    OtaFailReason.FW_UNREADABLE -> "圆屏报回来的固件版本号看不懂"
    OtaFailReason.PAIRING_REQUIRED ->
        if (detail?.contains("confirm", ignoreCase = true) == true) OtaCopy.CONFIRM_REQUIRED
        else OtaCopy.PAIRING_REQUIRED
    OtaFailReason.BUSY -> OtaCopy.OPERATION_IN_PROGRESS
}

private fun pairingLine(p: ScreenOtaStore.PairingUi): String? = when (p) {
    ScreenOtaStore.PairingUi.Idle -> null
    ScreenOtaStore.PairingUi.Handshaking -> "正在与圆屏配对…"
    ScreenOtaStore.PairingUi.NeedButtonPress -> OtaCopy.NEED_BUTTON_PRESS
    is ScreenOtaStore.PairingUi.Active -> "配对已确认（120 秒内有效）"
    is ScreenOtaStore.PairingUi.Failed -> "配对：${p.reason}"
}
