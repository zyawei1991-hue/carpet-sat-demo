package com.carpet.satdemo.core.screen.ble

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * 加密层的逐字规格钉子（屏侧 v5 对照）：nonce 构造、AAD 拼法、base64url 无 pad、
 * counter 语义、HKDF/salt/session_id 组合、ECDH 对称性。一个字都不许"顺手优化"。
 */
class HatchLinkCryptoTest {

    // ---- base64url 无 padding ----

    @Test
    fun b64uIsUrlSafeUnpadded() {
        val s = HatchLinkCrypto.b64u(ByteArray(32) { 0xFF.toByte() })
        assertEquals(43, s.length) // 32B → 43 字符，无 '='
        assertTrue(!s.contains('=') && !s.contains('+') && !s.contains('/'))
        assertContentEquals(ByteArray(32) { 0xFF.toByte() }, HatchLinkCrypto.unb64u(s))
        assertNull(HatchLinkCrypto.unb64u("!!!not-base64!!!"))
    }

    // ---- nonce / AAD ----

    @Test
    fun nonceIsDirectionZeroPadCounterBe64() {
        // nonce(12B) = direction(1B) ‖ 0x00×3 ‖ counter_be64(8B)
        assertContentEquals(
            byteArrayOf(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0),
            HatchLinkCrypto.nonce(HatchLinkCrypto.Direction.M2D, 0),
        )
        assertContentEquals(
            byteArrayOf(1, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1, 2),
            HatchLinkCrypto.nonce(HatchLinkCrypto.Direction.D2M, 258),
        )
        // 方向不同 nonce 必须不同
        assertNotEquals(
            HatchLinkCrypto.nonce(HatchLinkCrypto.Direction.M2D, 7).toList(),
            HatchLinkCrypto.nonce(HatchLinkCrypto.Direction.D2M, 7).toList(),
        )
    }

    @Test
    fun aadIsLiteralPipeJoined() {
        assertEquals(
            "hatch-link ble setup v1|sid123|m2d|42",
            HatchLinkCrypto.aad("sid123", HatchLinkCrypto.Direction.M2D, 42).toString(Charsets.UTF_8),
        )
        assertEquals(
            "hatch-link ble setup v1|sid123|d2m|42",
            HatchLinkCrypto.aad("sid123", HatchLinkCrypto.Direction.D2M, 42).toString(Charsets.UTF_8),
        )
    }

    // ---- seal / open ----

    @Test
    fun sealOpenRoundTripAndCounterSemantics() {
        val key = ByteArray(32) { it.toByte() }
        val env = HatchLinkCrypto.seal(key, "sid", HatchLinkCrypto.Direction.M2D, 5, "hello 屏".toByteArray())
        assertEquals(5, env.counter)
        assertEquals("5", env.counter.toString()) // 信封里 counter 是十进制字符串
        assertEquals(16, HatchLinkCrypto.unb64u(env.tagB64)!!.size) // tag 单独 16B

        val back = HatchLinkCrypto.open(key, "sid", HatchLinkCrypto.Direction.M2D, 5, env.ciphertextB64, env.tagB64)
        assertContentEquals("hello 屏".toByteArray(), back)

        // counter 不是同一个值（nonce 就不同）→ 解不开
        assertNull(HatchLinkCrypto.open(key, "sid", HatchLinkCrypto.Direction.M2D, 6, env.ciphertextB64, env.tagB64))
        // 方向错 → 解不开
        assertNull(HatchLinkCrypto.open(key, "sid", HatchLinkCrypto.Direction.D2M, 5, env.ciphertextB64, env.tagB64))
        // key 错 → 解不开
        assertNull(HatchLinkCrypto.open(ByteArray(32), "sid", HatchLinkCrypto.Direction.M2D, 5, env.ciphertextB64, env.tagB64))
        // tag 篡改 → 解不开
        assertNull(
            HatchLinkCrypto.open(key, "sid", HatchLinkCrypto.Direction.M2D, 5, env.ciphertextB64,
                HatchLinkCrypto.b64u(ByteArray(16) { 0x55 })),
        )
    }

    // ---- 密钥派生 ----

    @Test
    fun deriveKeysDeterministicAndDirectional() {
        val x = ByteArray(32) { (it + 1).toByte() }
        val salt = ByteArray(32) { (it + 2).toByte() }
        val k1 = HatchLinkCrypto.deriveKeys(x, salt)
        val k2 = HatchLinkCrypto.deriveKeys(x, salt)
        assertContentEquals(k1.m2d, k2.m2d) // 同输入同输出
        assertEquals(32, k1.m2d.size)
        assertEquals(32, k1.d2m.size)
        assertNotEquals(k1.m2d.toList(), k1.d2m.toList()) // 双向密钥必须不同
        val k3 = HatchLinkCrypto.deriveKeys(x, ByteArray(32) { 9 }) // salt 变 → 全变
        assertNotEquals(k1.m2d.toList(), k3.m2d.toList())
    }

    @Test
    fun saltAndSessionIdComposition() {
        val mn = ByteArray(16) { 1 }
        val dn = ByteArray(16) { 2 }
        val th = ByteArray(32) { 3 }
        val x = ByteArray(32) { 4 }
        // salt = SHA256(mobile_nonce ‖ device_nonce ‖ transcript_hash) —— 用独立拼法对拍
        assertContentEquals(
            HatchLinkCrypto.sha256(mn + dn + th),
            HatchLinkCrypto.salt(mn, dn, th),
        )
        // session_id = SHA256("hatch-link session id v1" ‖ transcript_hash ‖ ecdh) 前 16B 的 b64url
        val expect = HatchLinkCrypto.b64u(
            HatchLinkCrypto.sha256("hatch-link session id v1".toByteArray() + th + x).copyOfRange(0, 16),
        )
        assertEquals(expect, HatchLinkCrypto.sessionId(th, x))
        assertEquals(22, expect.length) // 16B → 22 字符 b64url 无 pad
    }

    // ---- ECDH ----

    @Test
    fun ecdhSharedXIsSymmetric() {
        val (pubA, privA) = HatchLinkCrypto.newKeyPair()
        val (pubB, privB) = HatchLinkCrypto.newKeyPair()
        val x1 = HatchLinkCrypto.sharedX(privA, pubB)
        val x2 = HatchLinkCrypto.sharedX(privB, pubA)
        assertEquals(32, x1.size)
        assertContentEquals(x1, x2) // 双方算出的共享点 X 必须一致
    }

    @Test
    fun pubUncompressedRoundTrip() {
        val (pub, _) = HatchLinkCrypto.newKeyPair()
        val raw = HatchLinkCrypto.uncompressedPub(pub)
        assertEquals(65, raw.size) // 0x04 ‖ X ‖ Y
        assertEquals(0x04, raw[0].toInt())
        val back = HatchLinkCrypto.pubFromUncompressed(HatchLinkCrypto.b64u(raw))!!
        assertEquals(pub.w.affineX, back.w.affineX)
        assertEquals(pub.w.affineY, back.w.affineY)
        assertNull(HatchLinkCrypto.pubFromUncompressed("AAAA")) // 形不对返回 null，不猜
    }
}
