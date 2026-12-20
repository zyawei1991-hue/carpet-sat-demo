package com.carpet.satdemo.core.screen

import com.carpet.satdemo.core.screen.ble.ScreenOtaBleReply

/**
 * 圆屏固件 OTA 的状态机。纯逻辑：事件带时刻进来、状态带时刻出去，不碰 IO、不碰真实时钟
 * （测试用假时刻打 Tick，超时都是 3s / 180s / 300s 三档常量）。
 *
 * 固件只有 4 个终态回执、没有百分比 —— 进度展示只给阶段名，不许编百分比。
 *
 * 关键纪律（1.29.68 手动录入那轮的同一口径）：
 * - 3s 没回执就是**没递到**（NOT_DELIVERED），不许拿"我发出去了"冒充"屏收着了"；
 * - ota_applied 之后约 750ms 屏会重启 → 掉线是**预期**，进 Rebooting 而不是报错；
 * - 重连后 hello.fw 解析得出来且 ≥ manifest latest 才算成功；比 latest 低是回滚、
 *   解析不了是 FW_UNREADABLE —— 三件不同的事，不许互相冒充；
 * - 升级中 hello.fw 一律忽略（屏升级中途重连，旧版本号不算数）。
 */
sealed class OtaPhase {
    /** 没查过 / 重置后 */
    data object Idle : OtaPhase()

    /** 正在拉 stable.json */
    data object Checking : OtaPhase()

    /** 查完：已是最新，收口 */
    data class UpToDate(val current: String, val checkedAtMs: Long) : OtaPhase()

    /** 查完：有新版，等用户点「升级」 */
    data class UpdateAvailable(
        val current: String,
        val latest: String,
        val url: String,
        val sha256: String?,
        val notes: String?,
    ) : OtaPhase()

    /** 已发 device.ota，等受理回执（3s 超时） */
    data class AwaitingReceipt(val latest: String, val sentAtMs: Long) : OtaPhase()

    /** ota_starting：屏自己下固件（180s 内没进重启 → DOWNLOAD_TIMEOUT） */
    data class Downloading(val latest: String, val sinceMs: Long) : OtaPhase()

    /** ota_applied / 掉线：屏重启中，300s 窗口等 ws 重连 */
    data class Rebooting(val latest: String, val appliedAtMs: Long, val deadlineMs: Long) : OtaPhase()

    /** ws 重连了（hello 回来），验证版本 */
    data class Verifying(val latest: String, val deadlineMs: Long) : OtaPhase()

    /** hello.fw ≥ latest，收口 */
    data class Success(val from: String, val to: String) : OtaPhase()

    /** hello.fw < latest —— 屏回滚了（和"失败"是两回事） */
    data class RolledBack(val current: String, val tried: String) : OtaPhase()

    /** ota_wifi_required：屏没网，先引导连 WiFi */
    data class NeedsWifi(val latest: String) : OtaPhase()

    /** 失败，可重试（回 Checking）。detail 原样留给 UI，不外发 */
    data class Failed(val reason: OtaFailReason, val detail: String? = null) : OtaPhase()
}

enum class OtaFailReason {
    MANIFEST_UNREACHABLE,   // stable.json 拉不到
    BAD_MANIFEST,           // 字段缺/版本解析不了
    SCREEN_OFFLINE,         // 屏没连上 —— 当前版本（hello.fw）无从得知，查了也比不了
    NOT_DELIVERED,          // 3s 没回执 —— 没递到就是没递到
    SCREEN_FAILED,          // ota_failed（detail 在 Failed.detail）
    DOWNLOAD_TIMEOUT,       // ota_starting 后 180s 没见重启
    VERIFY_WINDOW_EXPIRED,  // 300s 窗口过了没验证上
    FW_UNREADABLE,          // 重连 hello.fw 解析不了
    PAIRING_REQUIRED,       // error_pairing_confirm_required / error_encryption_required
    BUSY,                   // error_operation_in_progress
}

sealed class OtaEvent {
    /** 时钟驱动：超时判定全走这里 */
    data class Tick(val atMs: Long) : OtaEvent()
    data object CheckStarted : OtaEvent()
    data class ManifestOk(
        val current: String,
        val latest: String,
        val url: String,
        val sha256: String?,
        val notes: String?,
    ) : OtaEvent()
    data class ManifestError(val kind: OtaFailReason) : OtaEvent()
    data class UpgradeTapped(val atMs: Long) : OtaEvent()
    data class BleReply(val reply: ScreenOtaBleReply, val atMs: Long) : OtaEvent()
    /** ota_applied 之后的预期掉线（或任何掉线：Rebooting 期内不算新信息，其外可忽略） */
    data class LinkDropped(val atMs: Long) : OtaEvent()
    /** ws 重连且 hello 收完 */
    data class LinkUp(val atMs: Long) : OtaEvent()
    /** 重连 hello 里的 fw（仅 Rebooting/Verifying 期消费） */
    data class HelloFw(val fw: String, val atMs: Long) : OtaEvent()
    data class RetryTapped(val atMs: Long) : OtaEvent()
}

object OtaFlow {
    const val RECEIPT_TIMEOUT_MS = 3_000L
    const val DOWNLOAD_TIMEOUT_MS = 180_000L
    const val REBOOT_WINDOW_MS = 300_000L

    /** 是否有流程在天上（UI 据此禁用重复点击） */
    fun inFlight(p: OtaPhase): Boolean = when (p) {
        is OtaPhase.Checking, is OtaPhase.AwaitingReceipt, is OtaPhase.Downloading,
        is OtaPhase.Rebooting, is OtaPhase.Verifying -> true
        else -> false
    }

    fun reduce(p: OtaPhase, e: OtaEvent): OtaPhase {
        // —— 全局事件 ——
        if (e is OtaEvent.RetryTapped) {
            return when (p) {
                is OtaPhase.Failed, is OtaPhase.RolledBack, is OtaPhase.NeedsWifi -> OtaPhase.Checking
                else -> p
            }
        }
        if (e is OtaEvent.CheckStarted && p is OtaPhase.Idle) return OtaPhase.Checking

        return when (p) {
            is OtaPhase.Checking -> when (e) {
                is OtaEvent.ManifestOk -> {
                    val cur = ScreenFwVersion.parse(e.current)
                    val lat = ScreenFwVersion.parse(e.latest)
                    when {
                        cur == null || lat == null ->
                            OtaPhase.Failed(OtaFailReason.BAD_MANIFEST, "current=${e.current} latest=${e.latest}")
                        // 999.x 老基线：普通 semver 比会把占位版本 999 当"设备更新"而判 UpToDate，
                        // 拦下升级。这类基线一律放行到 UpdateAvailable，由下发 device.ota 带 force
                        // 绕过屏侧版本闸（正常版本链路 lat<=cur → UpToDate 的行为逐字不变）。
                        cur.isLegacyForceBaseline && !lat.isLegacyForceBaseline ->
                            OtaPhase.UpdateAvailable(e.current, e.latest, e.url, e.sha256, e.notes)
                        lat <= cur -> OtaPhase.UpToDate(e.current, atOf(e))
                        else -> OtaPhase.UpdateAvailable(e.current, e.latest, e.url, e.sha256, e.notes)
                    }
                }
                is OtaEvent.ManifestError -> OtaPhase.Failed(e.kind, null)
                else -> p
            }

            is OtaPhase.UpdateAvailable -> when (e) {
                is OtaEvent.UpgradeTapped -> OtaPhase.AwaitingReceipt(p.latest, e.atMs)
                is OtaEvent.CheckStarted -> OtaPhase.Checking // 用户重新查
                else -> p
            }

            is OtaPhase.AwaitingReceipt -> when (e) {
                is OtaEvent.BleReply -> when (val r = e.reply) {
                    ScreenOtaBleReply.Starting -> OtaPhase.Downloading(p.latest, e.atMs)
                    ScreenOtaBleReply.WifiRequired -> OtaPhase.NeedsWifi(p.latest)
                    ScreenOtaBleReply.Applied -> OtaPhase.Rebooting(p.latest, e.atMs, e.atMs + REBOOT_WINDOW_MS)
                    ScreenOtaBleReply.Skipped -> OtaPhase.UpToDate(p.latest, e.atMs)
                    is ScreenOtaBleReply.ScreenFailed -> OtaPhase.Failed(OtaFailReason.SCREEN_FAILED, r.detail)
                    is ScreenOtaBleReply.CommandError -> cmdError(r.kind)
                    // 12-20 改显性：20:50 联测实锤「error_operation_in_progress 被 Unparsed
                    // 静默吞掉 → 3s 超时误报 NOT_DELIVERED」——屏明明回了话，我们说没递到，
                    // 两头互相甩锅。现在收到看不懂的回执立刻显性失败并带 raw 片段，
                    // 现场从「猜」变「读一行」。
                    is ScreenOtaBleReply.Unparsed ->
                        OtaPhase.Failed(OtaFailReason.SCREEN_FAILED, "收到看不懂的回执：${r.raw.take(80)}")
                }
                is OtaEvent.Tick ->
                    if (e.atMs - p.sentAtMs >= RECEIPT_TIMEOUT_MS) OtaPhase.Failed(OtaFailReason.NOT_DELIVERED) else p
                else -> p
            }

            is OtaPhase.Downloading -> when (e) {
                is OtaEvent.BleReply -> when (val r = e.reply) {
                    ScreenOtaBleReply.Applied -> OtaPhase.Rebooting(p.latest, e.atMs, e.atMs + REBOOT_WINDOW_MS)
                    ScreenOtaBleReply.WifiRequired -> OtaPhase.NeedsWifi(p.latest)
                    ScreenOtaBleReply.Skipped -> OtaPhase.UpToDate(p.latest, e.atMs)
                    is ScreenOtaBleReply.ScreenFailed -> OtaPhase.Failed(OtaFailReason.SCREEN_FAILED, r.detail)
                    is ScreenOtaBleReply.CommandError -> cmdError(r.kind)
                    else -> p
                }
                // 下载中途掉线：屏下固件走自己的 WiFi，BLE/ws 掉线不等于失败；窗口照旧给 180s。
                is OtaEvent.Tick ->
                    if (e.atMs - p.sinceMs >= DOWNLOAD_TIMEOUT_MS) OtaPhase.Failed(OtaFailReason.DOWNLOAD_TIMEOUT) else p
                else -> p
            }

            is OtaPhase.Rebooting -> when (e) {
                is OtaEvent.LinkUp -> OtaPhase.Verifying(p.latest, p.deadlineMs)
                is OtaEvent.Tick ->
                    if (e.atMs > p.deadlineMs) OtaPhase.Failed(OtaFailReason.VERIFY_WINDOW_EXPIRED) else p
                is OtaEvent.BleReply -> if (e.reply is ScreenOtaBleReply.Unparsed) p else p // 重启中的回执一律不采信
                else -> p
            }

            is OtaPhase.Verifying -> when (e) {
                is OtaEvent.HelloFw -> {
                    val fw = ScreenFwVersion.parse(e.fw)
                    val lat = ScreenFwVersion.parse(p.latest)
                    when {
                        fw == null -> OtaPhase.Failed(OtaFailReason.FW_UNREADABLE, e.fw)
                        lat == null -> OtaPhase.Failed(OtaFailReason.BAD_MANIFEST, p.latest)
                        fw >= lat -> OtaPhase.Success(from = p.latest, to = fw.display())
                        else -> OtaPhase.RolledBack(current = e.fw, tried = p.latest)
                    }
                }
                is OtaEvent.Tick ->
                    if (e.atMs > p.deadlineMs) OtaPhase.Failed(OtaFailReason.VERIFY_WINDOW_EXPIRED) else p
                is OtaEvent.LinkDropped -> OtaPhase.Rebooting(p.latest, p.deadlineMs - REBOOT_WINDOW_MS, p.deadlineMs)
                else -> p
            }

            // 终态：只能靠 RetryTapped/CheckStarted 回 Checking
            is OtaPhase.Success, is OtaPhase.RolledBack, is OtaPhase.Failed,
            is OtaPhase.UpToDate, is OtaPhase.NeedsWifi, is OtaPhase.Idle -> p
        }
    }

    /** ack/error 回执 → 失败态映射（error_* 是受理失败，不是流程态） */
    private fun cmdError(kind: String): OtaPhase = when (kind) {
        "error_pairing_confirm_required", "error_encryption_required" ->
            OtaPhase.Failed(OtaFailReason.PAIRING_REQUIRED, kind)
        "error_operation_in_progress" -> OtaPhase.Failed(OtaFailReason.BUSY, kind)
        "error_missing_url" -> OtaPhase.Failed(OtaFailReason.BAD_MANIFEST, kind)
        else -> OtaPhase.Failed(OtaFailReason.SCREEN_FAILED, kind)
    }

    /** 从事件里抠出时刻；ManifestOk 没带时刻（拉网耗时不定），用 0 占位——展示用途，不进超时计算 */
    private fun atOf(e: OtaEvent): Long = when (e) {
        is OtaEvent.ManifestOk -> 0L
        else -> 0L
    }
}
