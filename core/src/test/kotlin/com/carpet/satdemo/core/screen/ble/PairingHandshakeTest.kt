package com.carpet.satdemo.core.screen.ble

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * 配对握手全链对拍：测试里起一个「假屏」（用同一套 HatchLinkCrypto 原语按屏侧 v5 规格算），
 * 把 hello→ready→finished→confirm_required→pairing_confirmed 走通，并钉死几条铁律：
 * finished 精确单键、counter 精确匹配、不符/篡改→整会话重置、READY 只有 120s。
 */
class PairingHandshakeTest {

    /** 假屏：按屏侧规格持有自己的 ECDH 密钥与双向 counter */
    private class FakeScreen(auth: String = "none") {
        var m2dExpected = 0L
        var d2mCounter = 0L
        val transcript = ByteArray(32) { 7 }
        val deviceNonce = ByteArray(16) { 8 }
        private val kp = HatchLinkCrypto.newKeyPair()
        val devicePub = kp.first
        val devicePriv = kp.second
        var keys: HatchLinkCrypto.SessionKeys? = null
        var sessionId: String? = null
        val auth = auth

        /** 收 App 明文 hello → 回 pairing_ready */
        fun onHello(hello: String): String {
            val obj = Json.parseToJsonElement(hello) as JsonObject
            val mobilePub = HatchLinkCrypto.pubFromUncompressed((obj["mobile_pub"] as JsonPrimitive).content)!!
            val mobileNonce = HatchLinkCrypto.unb64u((obj["mobile_nonce"] as JsonPrimitive).content)!!
            val ecdhX = HatchLinkCrypto.sharedX(devicePriv, mobilePub)
            keys = HatchLinkCrypto.deriveKeys(ecdhX, HatchLinkCrypto.salt(mobileNonce, deviceNonce, transcript))
            sessionId = HatchLinkCrypto.sessionId(transcript, ecdhX)
            return buildJsonObject {
                put("type", JsonPrimitive("pairing_ready"))
                put("device_pub", JsonPrimitive(HatchLinkCrypto.b64u(HatchLinkCrypto.uncompressedPub(devicePub))))
                put("device_nonce", JsonPrimitive(HatchLinkCrypto.b64u(deviceNonce)))
                put("transcript_hash", JsonPrimitive(HatchLinkCrypto.b64u(transcript)))
                put("session_id", JsonPrimitive(sessionId))
                if (auth != "none") put("device_proof", JsonPrimitive("proof-blob"))
            }.toString()
        }

        /** d2m 方向封一条（counter 从 0 起） */
        fun sealToApp(inner: String, counter: Long = d2mCounter, bump: Boolean = true): String {
            val env = HatchLinkCrypto.seal(keys!!.d2m, sessionId!!, HatchLinkCrypto.Direction.D2M, counter, inner.toByteArray())
            if (bump) d2mCounter = counter + 1
            return buildJsonObject {
                put("type", JsonPrimitive("pairing_encrypted"))
                put("session_id", JsonPrimitive(env.sessionId))
                put("counter", JsonPrimitive(env.counter.toString()))
                put("ciphertext", JsonPrimitive(env.ciphertextB64))
                put("tag", JsonPrimitive(env.tagB64))
            }.toString()
        }

        /** 拆 App 信封（m2d），验 counter 精确匹配 */
        fun openFromApp(envJson: String): String? {
            val obj = Json.parseToJsonElement(envJson) as JsonObject
            val counter = (obj["counter"] as JsonPrimitive).content.toLong()
            if (counter != m2dExpected) return null
            val plain = HatchLinkCrypto.open(
                keys!!.m2d, sessionId!!, HatchLinkCrypto.Direction.M2D, counter,
                (obj["ciphertext"] as JsonPrimitive).content, (obj["tag"] as JsonPrimitive).content,
            ) ?: return null
            m2dExpected++
            return plain.toString(Charsets.UTF_8)
        }
    }

    private val confirmedJson = """{"type":"pairing_confirmed","sdk_token":"tok-1"}"""

    private fun PairingHandshake.pumpReady(screen: FakeScreen): String {
        val hello = clientHello()
        val ready = screen.onHello(hello)
        val evs = onMessage(ready)
        val readyEv = evs.filterIsInstance<PairingEvent.ReadyToSendFinished>().single()
        assertEquals(screen.sessionId, readyEv.computedSessionId) // 本地推导与假屏一致
        return readyEv.sessionId
    }

    /**
     * 12-20 屏侧源码实核钉子（link_pairing.c:57 NONCE_BYTES=16，handle_client_hello :746-749）：
     * hello 的 mobile_pub 必须是 65B 且首字节 0x04、mobile_nonce 必须 16B、
     * pairing_auth/policy 按屏侧合法值（community=none / confirm_press）。
     * 15:41 联调 error_pairing_invalid_hello 的复盘：auth 发错时屏拒，这些形状字段
     * 是握手成立的前提，逐条钉死——任一处改坏，本测试先红。
     */
    @Test
    fun `hello 形状按屏侧规格 mobile_pub65B头04 nonce16B auth_none policy_confirm_press`() {
        // community 口径（12-20 屏侧实核）：ScreenOtaStore 实调传 pairingAuth="none"——
        // 此钉子按同口径构造，钉的是「生产路径发出的 hello 形状」；类默认 fleet 值已被调用侧覆盖
        val hs = PairingHandshake(pairingAuth = "none", now = { 1_000L })
        val hello = hs.clientHello()
        val obj = Json.parseToJsonElement(hello) as JsonObject
        assertEquals("pairing_client_hello", (obj["action"] as JsonPrimitive).content)
        assertEquals("5", (obj["version"] as JsonPrimitive).content)
        assertEquals("none", (obj["pairing_auth"] as JsonPrimitive).content)
        assertEquals("confirm_press", (obj["pairing_policy"] as JsonPrimitive).content)
        val pub = HatchLinkCrypto.unb64u((obj["mobile_pub"] as JsonPrimitive).content)!!
        assertEquals(65, pub.size, "mobile_pub 必须 65B（0x04 未压缩点）")
        assertEquals(0x04.toByte(), pub[0], "mobile_pub 首字节必须 0x04")
        val nonce = HatchLinkCrypto.unb64u((obj["mobile_nonce"] as JsonPrimitive).content)!!
        assertEquals(16, nonce.size, "mobile_nonce 必须 16B（NONCE_BYTES=16）")
    }

    @Test
    fun communityHappyPath() {
        val now = longArrayOf(1_000L)
        val hs = PairingHandshake(pairingAuth = "none", now = { now[0] })
        val screen = FakeScreen()

        hs.pumpReady(screen)

        // finished：信封内必须是精确单键
        val finishedEnv = hs.clientFinished()!!
        assertEquals(PairingHandshake.FINISHED_JSON, screen.openFromApp(finishedEnv))
        assertEquals("""{"action":"pairing_client_finished"}""", PairingHandshake.FINISHED_JSON)

        // confirm_required（明文）
        assertIs<PairingEvent.ConfirmRequired>(hs.onMessage("""{"type":"confirm_required"}""").single())
        assertFalse(hs.isConfirmed())

        // 按键 → pairing_confirmed（信封内）
        val ev = hs.onMessage(screen.sealToApp(confirmedJson)).single()
        val c = assertIs<PairingEvent.Confirmed>(ev)
        assertEquals("tok-1", c.sdkToken)
        assertTrue(hs.isConfirmed())

        // device.ota 从这封出去（信封内明文）
        val cmd = hs.sealCommand(ScreenOtaBleProtocol.deviceOta("https://x/fw.bin"))!!
        assertEquals("""{"action":"device.ota","url":"https://x/fw.bin"}""", screen.openFromApp(cmd))
    }

    @Test
    fun readyWindowExpires120s() {
        val now = longArrayOf(0L)
        val hs = PairingHandshake(pairingAuth = "none", now = { now[0] })
        val screen = FakeScreen()
        hs.pumpReady(screen)
        hs.clientFinished()
        hs.onMessage(screen.sealToApp(confirmedJson))
        assertTrue(hs.isConfirmed())
        now[0] = PairingHandshake.READY_TTL_MS - 1
        assertTrue(hs.isConfirmed())
        now[0] = PairingHandshake.READY_TTL_MS
        assertFalse(hs.isConfirmed()) // 120s 过了：屏侧回 error_pairing_confirm_required，重握手
    }

    @Test
    fun counterMismatchResetsWholeSession() {
        val hs = PairingHandshake(pairingAuth = "none")
        val screen = FakeScreen()
        hs.pumpReady(screen)
        hs.clientFinished()
        hs.onMessage(screen.sealToApp(confirmedJson))
        assertTrue(hs.isConfirmed())

        // 假屏跳号（发 counter=5，App 期望 1）→ 整会话重置
        val ev = hs.onMessage(screen.sealToApp("""{"type":"ping"}""", counter = 5)).single()
        assertIs<PairingEvent.SessionReset>(ev)
        assertFalse(hs.isConfirmed())
        assertIs<PairingHandshake.State.Idle>(hs.state)
    }

    @Test
    fun tamperedTagResetsWholeSession() {
        val hs = PairingHandshake(pairingAuth = "none")
        val screen = FakeScreen()
        hs.pumpReady(screen)
        hs.clientFinished()

        val env = Json.parseToJsonElement(screen.sealToApp(confirmedJson)) as JsonObject
        val tampered = buildJsonObject {
            for ((k, v) in env) if (k != "tag") put(k, v)
            put("tag", JsonPrimitive(HatchLinkCrypto.b64u(ByteArray(16) { 0x55 })))
        }.toString()
        val ev = hs.onMessage(tampered).single()
        assertIs<PairingEvent.SessionReset>(ev)
    }

    @Test
    fun finishedIsExactSingleKeyInsideEnvelope() {
        val hs = PairingHandshake(pairingAuth = "none")
        val screen = FakeScreen()
        hs.pumpReady(screen)
        val env = hs.clientFinished()!!
        val inner = screen.openFromApp(env)!!
        val obj = Json.parseToJsonElement(inner) as JsonObject
        assertEquals(1, obj.size) // 多带任何字段都不会触发确认
        assertEquals("pairing_client_finished", (obj["action"] as JsonPrimitive).content)
    }

    @Test
    fun fleetWithoutProofFails() {
        val hs = PairingHandshake(pairingAuth = "fleet_ecdsa_p256_v1")
        val screen = FakeScreen(auth = "fleet") // fleet 假屏……但不带 proof 字段来
        val hello = hs.clientHello()
        val ready = Json.parseToJsonElement(screen.onHello(hello)) as JsonObject
        val noProof = buildJsonObject { for ((k, v) in ready) if (k != "device_proof") put(k, v) }.toString()
        val ev = hs.onMessage(noProof).single()
        assertIs<PairingEvent.Failed>(ev)
    }

    @Test
    fun fleetWithProofGoesThroughDefaultVerifier() {
        val hs = PairingHandshake(pairingAuth = "fleet_ecdsa_p256_v1")
        val screen = FakeScreen(auth = "fleet")
        val evs = hs.onMessage(screen.onHello(hs.clientHello()))
        // 默认校验器放行但如实标 ProofUnverified（根公钥没给，不冒充"已验"）
        assertTrue(evs.filterIsInstance<PairingEvent.ProofUnverified>().isNotEmpty())
        assertTrue(evs.filterIsInstance<PairingEvent.ReadyToSendFinished>().isNotEmpty())
    }

    @Test
    fun outOfOrderReadyIsUnparsedNotCrash() {
        val hs = PairingHandshake(pairingAuth = "none")
        val screen = FakeScreen()
        // 没发 hello 就收 ready：不猜、不崩
        val ev = hs.onMessage(screen.onHello(hs.clientHello()).also { hs.reset() }).single()
        assertIs<PairingEvent.Unparsed>(ev)
    }
}
