package com.carpet.satdemo.core.screen.ble

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import java.security.interfaces.ECPrivateKey
import java.security.interfaces.ECPublicKey

/**
 * 配对握手（协议 v5，屏侧 main/link_pairing.c L266-287/L527-675 对照）+ `pairing_encrypted` 信封收发。
 * 纯逻辑状态机：消息进来、消息/事件出去，IO 与超时驱动都在调用方（App 侧 Store）。
 *
 * 握手时序：IDLE →(发 hello)→ WAIT_CLIENT_FINISHED(60s) →(收 pairing_ready、发 finished)→
 *   CONFIRM_REQUIRED(60s) →(用户短按屏上物理键、收 pairing_confirmed)→ READY(120s) → 可发 device.ota。
 *
 * 【铁律（屏侧注释里逐条来的）】
 * - `pairing_client_finished` 在信封内必须是**精确单键** JSON `{"action":"pairing_client_finished"}`，
 *   多带任何字段都不会触发确认；
 * - d2m counter 必须**精确**等于屏端下一个期望值（从 0 起各自独立递增），不符/解密失败
 *   → 整会话重置（[EnvelopeEvent.SessionReset]），重握手，不许静默重排；
 * - 密钥纯会话内存（这个类的字段），不落盘、不序列化；
 * - READY 只有 120s 有效期：device.ota 必须在确认后 120s 内发出，过期屏侧回
 *   error_pairing_confirm_required —— 那就重握手（用户再按一次键），不是升级失败。
 *
 * 【留了接缝】fleet 设备 pairing_ready 里的 `device_proof`（fleet_ecdsa_p256_v1 的 ECDSA 证明）
 * 验签需要 fleet 根公钥，屏侧对照没给 —— 默认校验器放行并标 [PairingEvent.ProofUnverified]，
 * 联调拿到根公钥后从 [deviceProofVerifier] 注入即可，其余实现不动。
 */
class PairingHandshake(
    private val pairingAuth: String = "fleet_ecdsa_p256_v1", // community 设备为 "none"（无 device_proof）
    private val deviceProofVerifier: (deviceProof: String) -> Boolean = { true },
    private val now: () -> Long = { System.currentTimeMillis() },
) {

    sealed class State {
        data object Idle : State()
        data class WaitReady(val sentAtMs: Long) : State()
        data class ConfirmRequired(val sentAtMs: Long) : State()
        data class Ready(val readyAtMs: Long) : State()
        data class Failed(val reason: String) : State()
    }

    var state: State = State.Idle
        private set

    private var mobilePub: ECPublicKey? = null
    private var mobilePriv: ECPrivateKey? = null
    private var mobileNonce: ByteArray? = null

    /** 屏侧给什么用什么（device_pub 之外的 transcript_hash / session_id 都当权威值） */
    private var session: Session? = null

    private class Session(
        val sessionId: String,
        val keys: HatchLinkCrypto.SessionKeys,
        var m2dCounter: Long = 0,
        var d2dExpected: Long = 0,
    )

    /** READY 是否还在 120s 有效期内（device.ota 受理的前提） */
    fun isConfirmed(): Boolean {
        val s = state as? State.Ready ?: return false
        return now() - s.readyAtMs < READY_TTL_MS
    }

    // ---- 上行（App → 屏）----

    /** 发明文 hello（这一步不加密） */
    fun clientHello(): String {
        val (pub, priv) = HatchLinkCrypto.newKeyPair()
        mobilePub = pub
        mobilePriv = priv
        val nonce = HatchLinkCrypto.randomBytes(16)
        mobileNonce = nonce
        state = State.WaitReady(now())
        return buildJsonObject {
            put("action", JsonPrimitive("pairing_client_hello"))
            put("version", JsonPrimitive(5))
            put("pairing_auth", JsonPrimitive(pairingAuth))
            put("pairing_policy", JsonPrimitive("confirm_press"))
            put("mobile_pub", JsonPrimitive(HatchLinkCrypto.b64u(HatchLinkCrypto.uncompressedPub(pub))))
            put("mobile_nonce", JsonPrimitive(HatchLinkCrypto.b64u(nonce)))
        }.toString()
    }

    /**
     * 信封里发 `{"action":"pairing_client_finished"}` —— 精确单键，别"顺手"加字段。
     * @return 封好的信封 JSON（没到可发 finished 的状态返回 null）
     */
    fun clientFinished(): String? {
        val s = session ?: return null
        return sealInner(s, FINISHED_JSON)
    }

    /**
     * 信封里发任意明文（device.ota 就走这里）。counter 自增在本方法里做完。
     * @return 信封 JSON；没配对好返回 null
     */
    fun sealCommand(innerJson: String): String? {
        val s = session ?: return null
        return sealInner(s, innerJson)
    }

    // ---- 下行（屏 → App）----

    sealed class EnvelopeEvent {
        /** 解出来的明文 JSON（inner） */
        data class Plain(val inner: String) : EnvelopeEvent()
        /** counter 不符 / 解密失败 —— 整会话作废，调用方应回到握手起点 */
        data object SessionReset : EnvelopeEvent()
    }

    /**
     * 收到一条屏消息（明文 JSON 或信封 JSON 都从这进）。
     * 返回给调用方的事件序列：Ready 要配对 [clientFinished] 用、Confirmed 之后才能发 device.ota。
     */
    fun onMessage(raw: String): List<PairingEvent> {
        val obj = runCatching { Json.parseToJsonElement(raw) as? JsonObject }.getOrNull()
            ?: return listOf(PairingEvent.Failed("unparseable-json"))

        val head = (obj["type"] as? JsonPrimitive)?.content
            ?: (obj["action"] as? JsonPrimitive)?.content
            ?: return listOf(PairingEvent.Failed("missing-head"))

        if (head == "pairing_encrypted") return listOf(handleEnvelope(obj))

        return when (head) {
            "pairing_ready" -> handleReady(obj)
            "confirm_required" -> {
                state = State.ConfirmRequired(now())
                listOf(PairingEvent.ConfirmRequired)
            }
            "error_pairing_confirm_required", "error_encryption_required",
            "error_missing_url", "error_operation_in_progress",
            -> listOf(PairingEvent.ScreenError(head))
            else -> listOf(PairingEvent.Unparsed(raw)) // 别的头（含 ota_* 裸回执）原样交上层
        }
    }

    /** 信封收发：counter 精确匹配 + GCM tag 验过才认；差一样整会话重置 */
    fun unwrapEnvelope(obj: JsonObject): EnvelopeEvent {
        val s = session ?: return EnvelopeEvent.SessionReset
        val sid = (obj["session_id"] as? JsonPrimitive)?.content ?: return EnvelopeEvent.SessionReset
        val counterStr = (obj["counter"] as? JsonPrimitive)?.content ?: return EnvelopeEvent.SessionReset
        val ct = (obj["ciphertext"] as? JsonPrimitive)?.content ?: return EnvelopeEvent.SessionReset
        val tag = (obj["tag"] as? JsonPrimitive)?.content ?: return EnvelopeEvent.SessionReset

        if (sid != s.sessionId) return EnvelopeEvent.SessionReset
        val counter = counterStr.toLongOrNull() ?: return EnvelopeEvent.SessionReset
        if (counter != s.d2dExpected) return EnvelopeEvent.SessionReset // 必须精确等于期望值

        val plain = HatchLinkCrypto.open(s.keys.d2m, s.sessionId, HatchLinkCrypto.Direction.D2M, counter, ct, tag)
            ?: return EnvelopeEvent.SessionReset
        s.d2dExpected++
        return EnvelopeEvent.Plain(plain.toString(Charsets.UTF_8))
    }

    /** 整会话作废（counter 乱了/解不开/超时）—— 重握手要用户再按一次键，调用方负责把 UI 拉回配对 */
    fun reset() {
        state = State.Idle
        wipeSession()
    }

    // ---- 内部 ----

    private fun handleEnvelope(obj: JsonObject): PairingEvent =
        when (val ev = unwrapEnvelope(obj)) {
            EnvelopeEvent.SessionReset -> {
                reset()
                PairingEvent.SessionReset
            }
            is EnvelopeEvent.Plain -> when {
                ev.inner == FINISHED_JSON -> PairingEvent.Unparsed(ev.inner) // 屏不会发这个回来
                ev.inner.contains("\"pairing_confirmed\"") -> {
                    state = State.Ready(now())
                    PairingEvent.Confirmed(
                        sdkToken = extractField(ev.inner, "sdk_token"),
                        atMs = now(),
                    )
                }
                else -> PairingEvent.DecryptedPlain(ev.inner) // ota_* 终态都在信封里回来，交上层解析
            }
        }

    private fun handleReady(obj: JsonObject): List<PairingEvent> {
        if (state !is State.WaitReady) return listOf(PairingEvent.Unparsed("pairing_ready-out-of-order"))
        val devicePubB64 = (obj["device_pub"] as? JsonPrimitive)?.content ?: return fail("ready-missing-device_pub")
        val deviceNonceB64 = (obj["device_nonce"] as? JsonPrimitive)?.content ?: return fail("ready-missing-device_nonce")
        val transcriptB64 = (obj["transcript_hash"] as? JsonPrimitive)?.content ?: return fail("ready-missing-transcript")
        val sessionId = (obj["session_id"] as? JsonPrimitive)?.content ?: return fail("ready-missing-session_id")
        val deviceProof = (obj["device_proof"] as? JsonPrimitive)?.content

        // fleet 有 device_proof、community 没有；proof 校验留接缝（根公钥没给）
        val proofEvents = mutableListOf<PairingEvent>()
        if (pairingAuth != "none") {
            if (deviceProof == null) return fail("fleet-ready-missing-device_proof")
            if (!deviceProofVerifier(deviceProof)) return fail("device_proof-verify-failed")
            proofEvents += PairingEvent.ProofUnverified // 默认校验器恒放行，联调换真校验后此事件自然消失
        }

        val priv = mobilePriv ?: return fail("no-mobile-key")
        val mn = mobileNonce ?: return fail("no-mobile-nonce")
        val peerPub = HatchLinkCrypto.pubFromUncompressed(devicePubB64) ?: return fail("bad-device_pub")
        val deviceNonce = HatchLinkCrypto.unb64u(deviceNonceB64) ?: return fail("bad-device_nonce")
        val transcript = HatchLinkCrypto.unb64u(transcriptB64) ?: return fail("bad-transcript")

        val ecdhX = HatchLinkCrypto.sharedX(priv, peerPub)
        val keys = HatchLinkCrypto.deriveKeys(ecdhX, HatchLinkCrypto.salt(mn, deviceNonce, transcript))
        // session_id 用屏给的权威值；本地推导值只做诊断（推导拼法若与屏侧有出入，以屏侧为准、别在这层自作主张）
        session = Session(sessionId = sessionId, keys = keys)
        return proofEvents + PairingEvent.ReadyToSendFinished(sessionId = sessionId, computedSessionId = HatchLinkCrypto.sessionId(transcript, ecdhX))
    }

    private fun sealInner(s: Session, inner: String): String {
        val env = HatchLinkCrypto.seal(s.keys.m2d, s.sessionId, HatchLinkCrypto.Direction.M2D, s.m2dCounter, inner.toByteArray(Charsets.UTF_8))
        s.m2dCounter++
        // App→屏用 action 字段（屏回执用 type）
        return buildJsonObject {
            put("action", JsonPrimitive("pairing_encrypted"))
            put("session_id", JsonPrimitive(env.sessionId))
            put("counter", JsonPrimitive(env.counter.toString()))
            put("ciphertext", JsonPrimitive(env.ciphertextB64))
            put("tag", JsonPrimitive(env.tagB64))
        }.toString()
    }

    private fun fail(reason: String): List<PairingEvent> {
        state = State.Failed(reason)
        wipeSession()
        return listOf(PairingEvent.Failed(reason))
    }

    /** 只清密钥材料（Failed 时用）；状态由调用点自己置 */
    private fun wipeSession() {
        session = null
        mobilePub = null
        mobilePriv = null
        mobileNonce = null
    }

    private fun extractField(json: String, key: String): String? {
        val obj = runCatching { Json.parseToJsonElement(json) as? JsonObject }.getOrNull() ?: return null
        return (obj[key] as? JsonPrimitive)?.content
    }

    companion object {
        const val READY_TTL_MS = 120_000L
        const val WAIT_READY_TIMEOUT_MS = 60_000L
        const val CONFIRM_TIMEOUT_MS = 60_000L

        /** 精确单键 JSON —— 字面量，谁都不许改成 buildJsonObject 顺手加字段 */
        const val FINISHED_JSON = """{"action":"pairing_client_finished"}"""
    }
}

sealed class PairingEvent {
    /** pairing_ready 收妥、密钥已派生；调用方该发 [PairingHandshake.clientFinished] */
    data class ReadyToSendFinished(val sessionId: String, val computedSessionId: String) : PairingEvent()
    /** 屏要求按物理键 */
    data object ConfirmRequired : PairingEvent()
    /** pairing_confirmed（信封内，fleet 带 sdk_token）—— 120s 内可发 device.ota */
    data class Confirmed(val sdkToken: String?, val atMs: Long) : PairingEvent()
    /** 信封里解出来的其他明文（ota_* 回执走这） */
    data class DecryptedPlain(val inner: String) : PairingEvent()
    /** 屏回的 error_* */
    data class ScreenError(val kind: String) : PairingEvent()
    /** counter 不符 / 解密失败 → 会话已重置 */
    data object SessionReset : PairingEvent()
    data class Failed(val reason: String) : PairingEvent()
    /** fleet device_proof 未经真校验（根公钥未到位）—— 进度里如实提示，不冒充"已验" */
    data object ProofUnverified : PairingEvent()
    data class Unparsed(val raw: String) : PairingEvent()
}
