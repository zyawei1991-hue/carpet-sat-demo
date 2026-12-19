package com.carpet.satdemo.core.screen

import com.carpet.satdemo.core.screen.ble.ScreenOtaBleReply
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * OTA 状态机的钉子。全部用假时刻打事件 —— 超时是 3s/180s/300s 三档常量，
 * 不许在实现里掺真实时钟（掺了就没法测）。
 */
class OtaFlowTest {

    private val t0 = 1_000_000L

    private fun available(): OtaPhase = OtaPhase.UpdateAvailable(
        current = "v1.4.2", latest = "v1.4.3", url = "https://x/fw.bin", sha256 = "ab", notes = null,
    )

    private fun OtaPhase.tick(atMs: Long) = OtaFlow.reduce(this, OtaEvent.Tick(atMs))

    // ---- 查版本 ----

    @Test
    fun manifestNewerGivesUpdateAvailable() {
        val p = OtaFlow.reduce(OtaPhase.Checking, OtaEvent.ManifestOk("v1.4.2", "v1.4.3", "https://x", "ab", "n"))
        assertIs<OtaPhase.UpdateAvailable>(p)
    }

    @Test
    fun manifestSameOrOlderIsUpToDate() {
        val same = OtaFlow.reduce(OtaPhase.Checking, OtaEvent.ManifestOk("v1.4.3", "v1.4.3", "https://x", null, null))
        assertIs<OtaPhase.UpToDate>(same)
        val older = OtaFlow.reduce(OtaPhase.Checking, OtaEvent.ManifestOk("v1.4.3", "v1.4.2", "https://x", null, null))
        assertIs<OtaPhase.UpToDate>(older)
    }

    @Test
    fun unparseableVersionsAreBadManifestNotUpToDate() {
        // 「解析不了」「比不上」「已最新」是三件不同的事，不许互相冒充
        val p = OtaFlow.reduce(OtaPhase.Checking, OtaEvent.ManifestOk("junk", "latest", "https://x", null, null))
        val f = assertIs<OtaPhase.Failed>(p)
        assertEquals(OtaFailReason.BAD_MANIFEST, f.reason)
    }

    @Test
    fun legacy999BaselineIsUpdateAvailableNotUpToDate() {
        // 999 老基线：普通 semver 比会把 999 当"设备更新"判 UpToDate 拦下升级；必须放行到
        // UpdateAvailable，由 App 下发 device.ota 带 force 绕过屏侧版本闸。
        val p = OtaFlow.reduce(
            OtaPhase.Checking,
            OtaEvent.ManifestOk("999.0.0", "v0.1.2", "https://x/fw.bin", null, null),
        )
        assertIs<OtaPhase.UpdateAvailable>(p)
        // 带 v 前缀/带提交的 999 变体同样放行
        val p2 = OtaFlow.reduce(
            OtaPhase.Checking,
            OtaEvent.ManifestOk("v999.0.0-3-gabc1234", "v0.1.2", "https://x/fw.bin", null, null),
        )
        assertIs<OtaPhase.UpdateAvailable>(p2)
    }

    @Test
    fun normalVersionChainUnchangedByForceRule() {
        // 正常版本链路行为逐字不变：当前 >= latest 仍 UpToDate，当前 < latest 仍 UpdateAvailable。
        // force 规则不得误伤 v0.1.0/v0.1.1 → v0.1.2 的直升。
        val upToDate = OtaFlow.reduce(
            OtaPhase.Checking,
            OtaEvent.ManifestOk("v0.1.2", "v0.1.2", "https://x", null, null),
        )
        assertIs<OtaPhase.UpToDate>(upToDate)
        val newer = OtaFlow.reduce(
            OtaPhase.Checking,
            OtaEvent.ManifestOk("v0.1.1", "v0.1.2", "https://x", null, null),
        )
        assertIs<OtaPhase.UpdateAvailable>(newer)
        val newerFromBase = OtaFlow.reduce(
            OtaPhase.Checking,
            OtaEvent.ManifestOk("v0.1.0", "v0.1.2", "https://x", null, null),
        )
        assertIs<OtaPhase.UpdateAvailable>(newerFromBase)
    }

    // ---- 受理回执：3s 纪律 ----

    @Test
    fun noReceiptIn3sIsNotDelivered() {
        var p: OtaPhase = OtaFlow.reduce(available(), OtaEvent.UpgradeTapped(t0))
        assertIs<OtaPhase.AwaitingReceipt>(p)
        p = p.tick(t0 + 2_999)
        assertIs<OtaPhase.AwaitingReceipt>(p) // 2.999s 还不算
        p = p.tick(t0 + 3_000)
        val f = assertIs<OtaPhase.Failed>(p)
        assertEquals(OtaFailReason.NOT_DELIVERED, f.reason) // 没递到就是没递到
    }

    @Test
    fun startingMovesToDownloading() {
        val p = OtaFlow.reduce(
            OtaFlow.reduce(available(), OtaEvent.UpgradeTapped(t0)),
            OtaEvent.BleReply(ScreenOtaBleReply.Starting, t0 + 500),
        )
        assertIs<OtaPhase.Downloading>(p)
    }

    @Test
    fun wifiRequiredGoesToNeedsWifi() {
        val p = OtaFlow.reduce(
            OtaFlow.reduce(available(), OtaEvent.UpgradeTapped(t0)),
            OtaEvent.BleReply(ScreenOtaBleReply.WifiRequired, t0 + 100),
        )
        assertIs<OtaPhase.NeedsWifi>(p)
    }

    // ---- 下载 → 重启 → 验证 ----

    @Test
    fun downloadTimeout180s() {
        val d = OtaFlow.reduce(available(), OtaEvent.UpgradeTapped(t0))
            .let { OtaFlow.reduce(it, OtaEvent.BleReply(ScreenOtaBleReply.Starting, t0)) } as OtaPhase.Downloading
        assertIs<OtaPhase.Downloading>(d.tick(t0 + 179_999))
        val f = assertIs<OtaPhase.Failed>(d.tick(t0 + 180_000))
        assertEquals(OtaFailReason.DOWNLOAD_TIMEOUT, f.reason)
    }

    @Test
    fun appliedEntersRebootingWith300sWindow() {
        val p = OtaFlow.reduce(
            OtaFlow.reduce(available(), OtaEvent.UpgradeTapped(t0)),
            OtaEvent.BleReply(ScreenOtaBleReply.Applied, t0 + 10_000),
        )
        val r = assertIs<OtaPhase.Rebooting>(p)
        assertEquals(t0 + 10_000 + OtaFlow.REBOOT_WINDOW_MS, r.deadlineMs)
    }

    @Test
    fun linkUpThenHelloFwAtOrAboveLatestIsSuccess() {
        var p: OtaPhase = OtaFlow.reduce(available(), OtaEvent.UpgradeTapped(t0))
        p = OtaFlow.reduce(p, OtaEvent.BleReply(ScreenOtaBleReply.Applied, t0))
        p = OtaFlow.reduce(p, OtaEvent.LinkUp(t0 + 20_000))
        assertIs<OtaPhase.Verifying>(p)
        p = OtaFlow.reduce(p, OtaEvent.HelloFw("v1.4.3", t0 + 21_000))
        assertIs<OtaPhase.Success>(p)
        // 顺带：tag 后有提交也算过门
        p = OtaFlow.reduce(available(), OtaEvent.UpgradeTapped(t0))
            .let { OtaFlow.reduce(it, OtaEvent.BleReply(ScreenOtaBleReply.Applied, t0)) }
            .let { OtaFlow.reduce(it, OtaEvent.LinkUp(t0 + 1)) }
            .let { OtaFlow.reduce(it, OtaEvent.HelloFw("v1.4.3-2-g0000abc", t0 + 2)) }
        assertIs<OtaPhase.Success>(p)
    }

    @Test
    fun helloBelowLatestIsRolledBackNotFailed() {
        var p: OtaPhase = OtaFlow.reduce(available(), OtaEvent.UpgradeTapped(t0))
        p = OtaFlow.reduce(p, OtaEvent.BleReply(ScreenOtaBleReply.Applied, t0))
        p = OtaFlow.reduce(p, OtaEvent.LinkUp(t0 + 1))
        p = OtaFlow.reduce(p, OtaEvent.HelloFw("v1.4.2", t0 + 2))
        val rb = assertIs<OtaPhase.RolledBack>(p) // 回滚和失败是两回事
        assertEquals("v1.4.2", rb.current)
        assertEquals("v1.4.3", rb.tried)
    }

    @Test
    fun helloUnreadableIsFwUnreadable() {
        var p: OtaPhase = OtaFlow.reduce(available(), OtaEvent.UpgradeTapped(t0))
        p = OtaFlow.reduce(p, OtaEvent.BleReply(ScreenOtaBleReply.Applied, t0))
        p = OtaFlow.reduce(p, OtaEvent.LinkUp(t0 + 1))
        p = OtaFlow.reduce(p, OtaEvent.HelloFw("build-8f3a", t0 + 2))
        val f = assertIs<OtaPhase.Failed>(p)
        assertEquals(OtaFailReason.FW_UNREADABLE, f.reason)
    }

    @Test
    fun verifyWindowExpires300s() {
        var p: OtaPhase = OtaFlow.reduce(available(), OtaEvent.UpgradeTapped(t0))
        p = OtaFlow.reduce(p, OtaEvent.BleReply(ScreenOtaBleReply.Applied, t0))
        assertIs<OtaPhase.Rebooting>(p.tick(t0 + 300_000)) // 到 deadline 当刻还在
        val f = assertIs<OtaPhase.Failed>(p.tick(t0 + 300_001))
        assertEquals(OtaFailReason.VERIFY_WINDOW_EXPIRED, f.reason)
    }

    @Test
    fun midUpgradeHelloIsIgnored() {
        // 升级中途重连 hello 的旧版本号不算数
        val p = OtaFlow.reduce(
            OtaFlow.reduce(available(), OtaEvent.UpgradeTapped(t0)),
            OtaEvent.HelloFw("v1.4.2", t0 + 10),
        )
        assertIs<OtaPhase.AwaitingReceipt>(p)
    }

    // ---- 失败/重试 ----

    @Test
    fun screenFailedKeepsDetail() {
        val p = OtaFlow.reduce(
            OtaFlow.reduce(available(), OtaEvent.UpgradeTapped(t0)),
            OtaEvent.BleReply(ScreenOtaBleReply.ScreenFailed("crc"), t0 + 1),
        )
        val f = assertIs<OtaPhase.Failed>(p)
        assertEquals(OtaFailReason.SCREEN_FAILED, f.reason)
        assertEquals("crc", f.detail)
    }

    @Test
    fun commandErrorsMapToDistinctReasons() {
        fun failOf(kind: String): OtaFailReason {
            val p = OtaFlow.reduce(
                OtaFlow.reduce(available(), OtaEvent.UpgradeTapped(t0)),
                OtaEvent.BleReply(ScreenOtaBleReply.CommandError(kind), t0 + 1),
            )
            return assertIs<OtaPhase.Failed>(p).reason
        }
        assertEquals(OtaFailReason.PAIRING_REQUIRED, failOf("error_pairing_confirm_required"))
        assertEquals(OtaFailReason.PAIRING_REQUIRED, failOf("error_encryption_required"))
        assertEquals(OtaFailReason.BUSY, failOf("error_operation_in_progress"))
        assertEquals(OtaFailReason.BAD_MANIFEST, failOf("error_missing_url"))
    }

    @Test
    fun retryFromFailedRolledBackNeedsWifiGoesChecking() {
        val f = OtaPhase.Failed(OtaFailReason.NOT_DELIVERED)
        assertIs<OtaPhase.Checking>(OtaFlow.reduce(f, OtaEvent.RetryTapped(t0)))
        assertIs<OtaPhase.Checking>(OtaFlow.reduce(OtaPhase.RolledBack("v1.4.2", "v1.4.3"), OtaEvent.RetryTapped(t0)))
        assertIs<OtaPhase.Checking>(OtaFlow.reduce(OtaPhase.NeedsWifi("v1.4.3"), OtaEvent.RetryTapped(t0)))
        // 终态 Success 不被 Retry 打翻
        val s = OtaFlow.reduce(OtaPhase.Success("v1.4.2", "v1.4.3"), OtaEvent.RetryTapped(t0))
        assertIs<OtaPhase.Success>(s)
    }

    @Test
    fun inFlightOnlyForLivePhases() {
        assertTrue(OtaFlow.inFlight(OtaPhase.Checking))
        assertTrue(OtaFlow.inFlight(OtaPhase.AwaitingReceipt("v1", t0)))
        assertFalse(OtaFlow.inFlight(available()))
        assertFalse(OtaFlow.inFlight(OtaPhase.Failed(OtaFailReason.BUSY)))
    }
}
