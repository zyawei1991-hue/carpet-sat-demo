package com.carpet.satdemo.app

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.carpet.satdemo.core.screen.OtaFailReason
import com.carpet.satdemo.core.screen.OtaPhase
import com.carpet.satdemo.core.screen.ble.HatchLinkCrypto
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * ScreenOtaStore 的编排测试：manifest 口径、3s 受理纪律、配对确认后自动补发 device.ota、
 * hello.fw 版本门收口。假屏照屏侧 v5 规格用同一套 core 原语算（协议正确性在 core 测试里钉，
 * 这里只钉"编排别把顺序搞错"）。
 */
@RunWith(AndroidJUnit4::class)
class ScreenOtaStoreTest {

    private val now = longArrayOf(10_000L)
    private val sent = mutableListOf<String>()

    private fun store(
        manifest: ScreenOtaStore.ManifestResult = ScreenOtaStore.ManifestResult.Ok(MANIFEST_JSON),
    ): ScreenOtaStore = ScreenOtaStore(fetchManifest = { manifest }, clock = { now[0] }).also {
        it.onSendBle = { frame -> sent += frame }
    }

    /** 迷你假屏：只够把握手走完（真实算法在 core 的 PairingHandshakeTest 里全量对拍） */
    private class FakeScreen {
        var m2dExpected = 0L
        var d2mCounter = 0L
        val transcript = ByteArray(32) { 7 }
        val deviceNonce = ByteArray(16) { 8 }
        private val kp = HatchLinkCrypto.newKeyPair()
        var keys: HatchLinkCrypto.SessionKeys? = null
        var sessionId: String? = null

        fun onHello(hello: String): String {
            val obj = JSONObject(hello)
            val mobilePub = HatchLinkCrypto.pubFromUncompressed(obj.getString("mobile_pub"))!!
            val mobileNonce = HatchLinkCrypto.unb64u(obj.getString("mobile_nonce"))!!
            val ecdhX = HatchLinkCrypto.sharedX(kp.second, mobilePub)
            keys = HatchLinkCrypto.deriveKeys(ecdhX, HatchLinkCrypto.salt(mobileNonce, deviceNonce, transcript))
            sessionId = HatchLinkCrypto.sessionId(transcript, ecdhX)
            return JSONObject()
                .put("type", "pairing_ready")
                .put("device_pub", HatchLinkCrypto.b64u(HatchLinkCrypto.uncompressedPub(kp.first)))
                .put("device_nonce", HatchLinkCrypto.b64u(deviceNonce))
                .put("transcript_hash", HatchLinkCrypto.b64u(transcript))
                .put("session_id", sessionId)
                // App 侧 12-20 起固定 pairing_auth="none"（community 屏只认 none），
                // none 模式屏不要求 device_proof；此字段保留只为兼容旧 fleet 口径注释，
                // 屏侧 handle_client_hello 对 none 不校验它 —— 带着也无妨
                .put("device_proof", "proof-blob")
                .toString()
        }

        fun sealToApp(inner: String): String {
            val env = HatchLinkCrypto.seal(keys!!.d2m, sessionId!!, HatchLinkCrypto.Direction.D2M, d2mCounter, inner.toByteArray())
            d2mCounter++
            return JSONObject()
                .put("type", "pairing_encrypted")
                .put("session_id", env.sessionId)
                .put("counter", env.counter.toString())
                .put("ciphertext", env.ciphertextB64)
                .put("tag", env.tagB64)
                .toString()
        }

        fun openFromApp(envJson: String): String? {
            val obj = JSONObject(envJson)
            val counter = obj.getString("counter").toLong()
            if (counter != m2dExpected) return null
            val plain = HatchLinkCrypto.open(
                keys!!.m2d, sessionId!!, HatchLinkCrypto.Direction.M2D, counter,
                obj.getString("ciphertext"), obj.getString("tag"),
            ) ?: return null
            m2dExpected++
            return plain.toString(Charsets.UTF_8)
        }
    }

    /** 走完配对并把 device.ota 发出去；fw 可传老基线验证 force 分支；返回假屏 */
    private fun ScreenOtaStore.pairAndFire(screen: FakeScreen, fw: String = "v1.4.2"): FakeScreen {
        onScreenHello(fw)
        check()
        upgradeTapped()
        onBleMessage(screen.onHello(sent.last()))                       // pairing_ready
        onBleMessage("""{"type":"confirm_required"}""")                  // 屏要求按键
        onBleMessage(screen.sealToApp("""{"type":"pairing_confirmed"}""")) // 用户按了
        return screen
    }

    /** 同上，但按顺序拆信封（先 finished counter=0，再 device.ota counter=1），返回明文 device.ota 命令 */
    private fun ScreenOtaStore.pairAndFireCmd(screen: FakeScreen, fw: String = "v1.4.2"): String {
        onScreenHello(fw)
        check()
        upgradeTapped()
        onBleMessage(screen.onHello(sent.last()))                       // pairing_ready
        screen.openFromApp(sent.last())                                  // 消费 finished（counter 0）
        onBleMessage("""{"type":"confirm_required"}""")                  // 屏要求按键
        onBleMessage(screen.sealToApp("""{"type":"pairing_confirmed"}""")) // 用户按了 → 发 device.ota（counter 1）
        return screen.openFromApp(sent.last())!!                         // 明文命令
    }

    // ---- manifest ----

    @Test
    fun manifestFiveFieldsParsed() {
        val m = ScreenOtaStore.parseManifest(MANIFEST_JSON)!!
        assertEquals("v1.4.3", m.latest)
        assertEquals("https://ota.example.com/carpet/fw.bin", m.url)
        assertEquals("ab", m.sha256)
        assertEquals(123L, m.size)
        assertEquals("n", m.notes)
    }

    @Test
    fun manifestRejectsBadShapes() {
        // 字段缺 / 版本号看不懂 / 非 HTTPS —— 都不当清单用（BAD_MANIFEST ≠ 已是最新）
        assertEquals(null, ScreenOtaStore.parseManifest("""{"latest":"v1.4.3"}"""))
        assertEquals(null, ScreenOtaStore.parseManifest("""{"latest":"latest","url":"https://x/y"}"""))
        assertEquals(null, ScreenOtaStore.parseManifest("""{"latest":"v1.4.3","url":"http://x/y"}"""))
        assertEquals(null, ScreenOtaStore.parseManifest("not json"))
    }

    // ---- 查版本 ----

    @Test
    fun checkWithoutScreenHelloIsScreenOffline() {
        val s = store()
        s.check()
        val f = assertIsFailed(s.phase.value)
        assertEquals(OtaFailReason.SCREEN_OFFLINE, f.reason) // 屏没连上：查了也比不了，如实报
    }

    @Test
    fun checkComparesHelloFwAgainstManifest() {
        val s = store()
        s.onScreenHello("v1.4.2")
        s.check()
        assertTrue(s.phase.value is OtaPhase.UpdateAvailable)
        val s2 = store()
        s2.onScreenHello("v1.4.3")
        s2.check()
        assertTrue(s2.phase.value is OtaPhase.UpToDate)
    }

    // ---- 升级链 ----

    @Test
    fun tapUpgradeStartsPairingAndFiresSealedOtaOnConfirm() {
        val s = store()
        val screen = FakeScreen()
        s.onScreenHello("v1.4.2")
        s.check()
        s.upgradeTapped()
        // 配对还没确认：不发命令、3s 受理计时也没起（状态还是 UpdateAvailable）
        assertTrue(s.phase.value is OtaPhase.UpdateAvailable)
        assertTrue(s.pairing.value is ScreenOtaStore.PairingUi.Handshaking)

        s.onBleMessage(screen.onHello(sent.last()))
        // finished 在**信封里**出去，线上看不到明文 —— 用假屏拆开验「精确单键」
        assertEquals(
            com.carpet.satdemo.core.screen.ble.PairingHandshake.FINISHED_JSON,
            screen.openFromApp(sent.last()),
        )
        s.onBleMessage("""{"type":"confirm_required"}""")
        assertTrue(s.pairing.value is ScreenOtaStore.PairingUi.NeedButtonPress)
        s.onBleMessage(screen.sealToApp("""{"type":"pairing_confirmed"}"""))
        assertTrue(s.pairing.value is ScreenOtaStore.PairingUi.Active)

        // 确认后自动补发 device.ota，且在加密信封里
        val cmd = screen.openFromApp(sent.last())!!
        assertEquals("""{"action":"device.ota","url":"https://ota.example.com/carpet/fw.bin"}""", cmd)
        assertTrue(s.phase.value is OtaPhase.AwaitingReceipt) // 3s 计时从这一刻起
    }

    @Test
    fun legacy999BaselineSendsForceFlag() {
        // 999 老基线：OtaFlow 放行到 UpdateAvailable，device.ota 带 force 绕过屏侧版本闸
        val s = store()
        val cmd = s.pairAndFireCmd(FakeScreen(), fw = "999.0.0")
        assertTrue("999 老基线必须带 force：$cmd", cmd.contains("\"force\":true"))
        assertTrue(cmd.startsWith("""{"action":"device.ota""""))
    }

    @Test
    fun normalVersionSendsNoForceFlag() {
        // v0.1.0/v0.1.1 → v0.1.2 正常 semver 直升：device.ota 不得带 force，链路逐字不变
        val s = store()
        val cmd = s.pairAndFireCmd(FakeScreen(), fw = "v0.1.1")
        assertEquals("""{"action":"device.ota","url":"https://ota.example.com/carpet/fw.bin"}""", cmd)
    }

    @Test
    fun handshakingTimesOutWithActionableCopy() {
        val s = store()
        s.onScreenHello("v1.4.2")
        s.check()
        s.upgradeTapped() // 进 Handshaking（已发 clientHello，此假屏不回 pairing_ready）
        assertTrue(s.pairing.value is ScreenOtaStore.PairingUi.Handshaking)
        now[0] += ScreenOtaStore.HANDSHAKE_TIMEOUT_MS - 1
        s.tick()
        assertTrue(s.pairing.value is ScreenOtaStore.PairingUi.Handshaking) // 未到点不误杀
        now[0] += 1
        s.tick()
        val failed = s.pairing.value
        assertTrue(failed is ScreenOtaStore.PairingUi.Failed)
        // 12-20 终版口径（屏侧 1.75 屏源码实核）：超时文案必须教短按 BOOT 键并点名旧屏英文卡
        assertTrue("文案要可操作：${(failed as ScreenOtaStore.PairingUi.Failed).reason}",
            failed.reason.contains("短按圆屏开机键（BOOT）") && failed.reason.contains("Press the boot button"))
    }

    @Test
    fun receiptTimeoutFiresFromSendMoment() {
        val s = store()
        val screen = FakeScreen()
        s.pairAndFire(screen)
        now[0] += 2_999
        s.tick()
        assertTrue(s.phase.value is OtaPhase.AwaitingReceipt)
        now[0] += 1
        s.tick()
        assertEquals(OtaFailReason.NOT_DELIVERED, assertIsFailed(s.phase.value).reason)
    }

    @Test
    fun fullChainToSuccessViaHelloFwGate() {
        val s = store()
        val screen = FakeScreen()
        s.pairAndFire(screen)
        s.onBleMessage(screen.sealToApp("""{"type":"ota_starting"}"""))
        assertTrue(s.phase.value is OtaPhase.Downloading)
        s.onBleMessage(screen.sealToApp("""{"type":"ota_applied"}"""))
        assertTrue(s.phase.value is OtaPhase.Rebooting)
        // 屏重启 → ws 重连 → hello.fw ≥ latest 收口（「连上了」不算数，要版本过门）
        s.onScreenHello("v1.4.3-1-g0000abc")
        assertTrue(s.phase.value is OtaPhase.Success)
    }

    @Test
    fun helloBelowLatestIsRolledBack() {
        val s = store()
        val screen = FakeScreen()
        s.pairAndFire(screen)
        s.onBleMessage(screen.sealToApp("""{"type":"ota_applied"}"""))
        s.onScreenHello("v1.4.2")
        assertTrue(s.phase.value is OtaPhase.RolledBack)
    }

    @Test
    fun pairingExpiredByTickResetsToIdle() {
        val s = store()
        val screen = FakeScreen()
        s.pairAndFire(screen)
        assertTrue(s.pairing.value is ScreenOtaStore.PairingUi.Active)
        now[0] += 120_000
        s.tick()
        assertTrue(s.pairing.value is ScreenOtaStore.PairingUi.Idle) // 120s 过了要重新按键
    }

    private fun assertIsFailed(p: OtaPhase): OtaPhase.Failed {
        assertTrue("want Failed, got $p", p is OtaPhase.Failed)
        return p as OtaPhase.Failed
    }

    companion object {
        const val MANIFEST_JSON =
            """{"latest":"v1.4.3","url":"https://ota.example.com/carpet/fw.bin","sha256":"ab","size":123,"notes":"n"}"""
    }
    // ---- 12-21 provision_v2（屏侧 v0.1.5/0.1.6 协议：确认后先配网再 device.ota，同一 120s 窗）----

    /** 有凭据：确认后 sent[0]=provision_v2 信封（counter 0）、sent[1]=device.ota 信封（counter 1）；两帧都到假屏 */
    @Test
    fun `有凭据时确认后先发 provision_v2 再发 device_ota`() {
        val s = store()
        s.provisionCredentials = {
            ScreenOtaStore.ProvisionCredentials("我的热点", "热点密码", "acc-token", "ref-token")
        }
        // fw 必须低于 manifest latest(v1.4.3) 才会放行升级链；高于 latest 会判"已是最新"不发 hello
        val screen = s.pairAndFire(FakeScreen(), fw = "v1.4.2")
        // 按序拆信封（假屏按 counter 收）：finished(0)、provision_v2(1)、device.ota(2)
        val frames = sent.drop(1) // [0] 是 clientHello，之后都是 App→屏 的加密信封
        assertEquals("App 应发 3 帧信封", 3, frames.size)
        requireNotNull(screen.openFromApp(frames[0])) { "finished 信封解不开" }
        val provInner = requireNotNull(screen.openFromApp(frames[1])) { "provision 信封解不开" }
        assertTrue("provision 信封没有 provision_v2：$provInner", provInner.contains("\"provision_v2\""))
        assertTrue("缺 token_type=device：$provInner", provInner.contains("\"token_type\":\"device\""))
        assertTrue("凭据没进信封", provInner.contains("我的热点") && provInner.contains("热点密码"))
        assertTrue("升级 URL 没内嵌进 provision_v2", provInner.contains("ota_url"))
        val otaInner = requireNotNull(screen.openFromApp(frames[2])) { "device.ota 信封解不开" }
        assertTrue("第二帧不是 device.ota：$otaInner", otaInner.contains("\"device.ota\""))
    }

    /** 无凭据（缺省）：不发 provision_v2，直接 device.ota（旧轨迹，屏 300s 健康验证回滚风险如实提示过） */
    @Test
    fun `无凭据时跳过 provision_v2 只发 device_ota`() {
        val s = store() // provisionCredentials 默认 null
        val screen = s.pairAndFire(FakeScreen(), fw = "v1.4.2")
        // 按序拆：只有 finished(counter 0) + device.ota(counter 1) 两帧，无 provision 帧
        val frames = sent.drop(1)
        assertEquals("无凭据应只发 2 帧信封", 2, frames.size)
        requireNotNull(screen.openFromApp(frames[0])) { "finished 信封解不开" }
        val otaInner = requireNotNull(screen.openFromApp(frames[1])) { "device.ota 信封解不开" }
        assertTrue("最后一帧不是 device.ota：$otaInner", otaInner.contains("\"device.ota\""))
        assertTrue("无凭据却发了 provision_v2", sent.none { it.contains("provision_v2") })
    }

}
