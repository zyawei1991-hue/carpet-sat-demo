package com.carpet.satdemo.core.screen.ble

import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.interfaces.ECPrivateKey
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.X509EncodedKeySpec
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * hatch-link BLE 配对/加密（协议 v5）的纯算法层 —— 屏侧 main/link_pairing.c / pairing_transcript.h
 * 的源码级对照（owner 12-14 转来，全部实核）。本文件不含 IO、不含状态机，只做算法。
 *
 * 【信封】App→屏 {"action":"pairing_encrypted","session_id":<b64url 16B>,"counter":"<十进制字符串>",
 *   "ciphertext":<b64url>,"tag":<b64url 16B>}；屏回执用 `type` 字段代替 `action`。**没有 iv/nonce 字段**。
 * 【算法】AES-256-GCM。nonce(12B) = direction(1B: 0=m2d App→屏 / 1=d2m 屏→App) ‖ 0x00×3 ‖ counter_be64(8B)。
 *   counter 双方向各自从 0 独立计数、严格单调，必须精确等于屏端期望值；不符/解密失败整会话重置重握手。
 * 【AAD】`hatch-link ble setup v1` + `|` + session_id + `|` + `m2d|d2m` + `|` + 十进制 counter。
 * 【编码】base64url **无 padding**（`+→-`、`/→_`、去 `=`）。
 * 【密钥派生】会话内临时 P-256 ECDH；salt=SHA256(mobile_nonce‖device_nonce‖transcript_hash)；
 *   HKDF-SHA256：extract(ecdh 共享点 X 32B, salt, info="hatch-link ble setup v1")，
 *   expand "mobile->device"=App→屏 key、expand "device->mobile"=屏→App key（各 32B）。
 * 【session_id】= SHA256("hatch-link session id v1"‖transcript_hash‖ecdh) 前 16B 的 b64url。
 * 【密钥纪律】纯会话内存、不落盘 —— 这里所有函数无副作用，落不落盘由调用方负责。
 */
object HatchLinkCrypto {

    const val INFO_SETUP = "hatch-link ble setup v1"
    const val INFO_M2D = "mobile->device"
    const val INFO_D2M = "device->mobile"
    const val SESSION_LABEL = "hatch-link session id v1"

    enum class Direction(val byte: Int, val label: String) {
        M2D(0, "m2d"),
        D2M(1, "d2m"),
    }

    /** 一对方向密钥（各 32B）。只活在内存里。 */
    data class SessionKeys(val m2d: ByteArray, val d2m: ByteArray) {
        fun keyFor(dir: Direction): ByteArray = when (dir) {
            Direction.M2D -> m2d
            Direction.D2M -> d2m
        }
    }

    /** 封好/拆开的信封载荷（不含 action/type 字段名差异，那层在 PairingHandshake） */
    data class SealedEnvelope(val sessionId: String, val counter: Long, val ciphertextB64: String, val tagB64: String)

    // ---- base64url 无 padding ----
    fun b64u(data: ByteArray): String =
        java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(data)

    /** 解不了（非法字符/长度）返回 null —— 别抛异常给上层当"解密失败" */
    fun unb64u(s: String): ByteArray? = try {
        java.util.Base64.getUrlDecoder().decode(s)
    } catch (_: IllegalArgumentException) {
        null
    }

    // ---- nonce / AAD（一个字都不许自造 IV）----
    fun nonce(dir: Direction, counter: Long): ByteArray {
        val n = ByteArray(12)
        n[0] = dir.byte.toByte()
        // n[1..3] = 0x00
        for (i in 0 until 8) n[4 + i] = ((counter ushr (56 - 8 * i)) and 0xFF).toByte()
        return n
    }

    fun aad(sessionId: String, dir: Direction, counter: Long): ByteArray =
        "$INFO_SETUP|$sessionId|${dir.label}|$counter".toByteArray(Charsets.UTF_8)

    // ---- HKDF-SHA256（RFC 5869；extract(salt, ikm) → expand(prk, info, 32)）----
    // 组合口径按屏侧对照：extract(ecdh X, salt, info="hatch-link ble setup v1") 先出 setup 根，
    // 再分别 expand "mobile->device" / "device->mobile"。两段 expand 的拼法就在 KEY_STAGE2 这一处，
    // 联调对不上时只动这里，别改 nonce/AAD/base64url（那三样是逐字规格）。
    private fun hmacSha256(key: ByteArray, msg: ByteArray): ByteArray =
        Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key, "HmacSHA256")) }.doFinal(msg)

    private fun hkdfExtract(salt: ByteArray, ikm: ByteArray): ByteArray = hmacSha256(salt, ikm)

    private fun hkdfExpand(prk: ByteArray, info: ByteArray, len: Int): ByteArray {
        require(len <= 32 * 255) { "hkdf len" }
        val out = ByteArray(len)
        var t = ByteArray(0)
        var off = 0
        var counter = 1
        while (off < len) {
            t = hmacSha256(prk, t + info + byteArrayOf(counter.toByte()))
            val n = minOf(32, len - off)
            t.copyInto(out, off, 0, n)
            off += n
            counter++
        }
        return out
    }

    /**
     * 密钥派生（三段：extract → setup 根 → 双向 expand）。
     * @param ecdhX ECDH 共享点 X 坐标，32B
     * @param salt  SHA256(mobile_nonce‖device_nonce‖transcript_hash)，32B
     */
    fun deriveKeys(ecdhX: ByteArray, salt: ByteArray): SessionKeys {
        require(ecdhX.size == 32) { "ecdhX must be 32B, got ${ecdhX.size}" }
        require(salt.size == 32) { "salt must be 32B, got ${salt.size}" }
        val prk = hkdfExtract(salt, ecdhX)
        val root = hkdfExpand(prk, INFO_SETUP.toByteArray(Charsets.UTF_8), 32)
        val m2d = hkdfExpand(root, INFO_M2D.toByteArray(Charsets.UTF_8), 32)
        val d2m = hkdfExpand(root, INFO_D2M.toByteArray(Charsets.UTF_8), 32)
        return SessionKeys(m2d, d2m)
    }

    /** salt = SHA256(mobile_nonce ‖ device_nonce ‖ transcript_hash) */
    fun salt(mobileNonce: ByteArray, deviceNonce: ByteArray, transcriptHash: ByteArray): ByteArray =
        MessageDigest.getInstance("SHA-256").digest(mobileNonce + deviceNonce + transcriptHash)

    /** session_id = SHA256("hatch-link session id v1" ‖ transcript_hash ‖ ecdh) 前 16B 的 b64url */
    fun sessionId(transcriptHash: ByteArray, ecdhX: ByteArray): String {
        val d = MessageDigest.getInstance("SHA-256")
            .digest(SESSION_LABEL.toByteArray(Charsets.UTF_8) + transcriptHash + ecdhX)
        return b64u(d.copyOfRange(0, 16))
    }

    // ---- AES-256-GCM seal / open ----

    /**
     * 封一条（m2d 或 d2m 都行，看 dir）。
     * @param counter 本方向下一个该用的计数（调用方保证严格单调）
     * @return 信封四字段；GCM 的 16B tag 单独放，ciphertext 不含 tag
     */
    fun seal(key: ByteArray, sessionId: String, dir: Direction, counter: Long, plaintext: ByteArray): SealedEnvelope {
        require(key.size == 32) { "key must be 32B" }
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(
            Cipher.ENCRYPT_MODE,
            SecretKeySpec(key, "AES"),
            GCMParameterSpec(128, nonce(dir, counter)),
        )
        c.updateAAD(aad(sessionId, dir, counter))
        val out = c.doFinal(plaintext) // len + 16(tag)
        return SealedEnvelope(
            sessionId = sessionId,
            counter = counter,
            ciphertextB64 = b64u(out.copyOfRange(0, out.size - 16)),
            tagB64 = b64u(out.copyOfRange(out.size - 16, out.size)),
        )
    }

    /**
     * 拆一条。counter 由信封外层给（十进制字符串），必须是本方向期待的下一个值——
     * 这里只做算法校验（GCM tag 验不过返回 null）；"counter 是不是等于期望值"的
     * 单调性判定在调用方（不符就整会话重置重握手，别在这层静默重排）。
     */
    fun open(key: ByteArray, sessionId: String, dir: Direction, counter: Long, cipherB64: String, tagB64: String): ByteArray? {
        val ct = unb64u(cipherB64) ?: return null
        val tag = unb64u(tagB64) ?: return null
        if (tag.size != 16) return null
        return try {
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(
                Cipher.DECRYPT_MODE,
                SecretKeySpec(key, "AES"),
                GCMParameterSpec(128, nonce(dir, counter)),
            )
            c.updateAAD(aad(sessionId, dir, counter))
            c.doFinal(ct + tag)
        } catch (_: Exception) {
            null // tag 对不上 / 数据坏了 —— 上层按"解密失败→重置会话"处理
        }
    }

    // ---- P-256 ECDH（会话内临时密钥对；只活在内存）----

    /** 生成 P-256 临时密钥对。私钥不出这个对象的生命周期。 */
    fun newKeyPair(): Pair<ECPublicKey, ECPrivateKey> {
        val g = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }
        val kp = g.generateKeyPair()
        return kp.public as ECPublicKey to kp.private as ECPrivateKey
    }

    /** 65B 0x04 未压缩公钥（hello 的 mobile_pub 就是它的 b64url） */
    fun uncompressedPub(pub: ECPublicKey): ByteArray {
        val w = pub.w
        val x = w.affineX.toByteArray().takeLast32()
        val y = w.affineY.toByteArray().takeLast32()
        return byteArrayOf(0x04) + x + y
    }

    /** b64url(65B 0x04) → ECPublicKey；形不对返回 null */
    fun pubFromUncompressed(b64: String): ECPublicKey? {
        val raw = unb64u(b64) ?: return null
        if (raw.size != 65 || raw[0] != 0x04.toByte()) return null
        return try {
            // X.509 SubjectPublicKeyInfo（id-ecPublicKey + prime256v1）包一层，JCA 才肯吃
            val x509 = byteArrayOf(
                0x30, 0x59, 0x30, 0x13, 0x06, 0x07, 0x2A, 0x86.toByte(), 0x48, 0xCE.toByte(), 0x3D, 0x02, 0x01,
                0x06, 0x08, 0x2A, 0x86.toByte(), 0x48, 0xCE.toByte(), 0x3D, 0x03, 0x01, 0x07,
                0x03, 0x42, 0x00,
            ) + raw
            KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(x509)) as ECPublicKey
        } catch (_: Exception) {
            null
        }
    }

    /** ECDH 共享点 X 坐标（32B） */
    fun sharedX(priv: ECPrivateKey, peer: ECPublicKey): ByteArray =
        KeyAgreement.getInstance("ECDH").run {
            init(priv)
            doPhase(peer, true)
            generateSecret().takeLast32()
        }

    fun sha256(vararg parts: ByteArray): ByteArray =
        MessageDigest.getInstance("SHA-256").digest(parts.fold(ByteArray(0)) { a, b -> a + b })

    fun randomBytes(n: Int): ByteArray = ByteArray(n).also { SecureRandom().nextBytes(it) }

    private fun ByteArray.takeLast32(): ByteArray =
        if (size >= 32) copyOfRange(size - 32, size) else ByteArray(32 - size) + this
}
