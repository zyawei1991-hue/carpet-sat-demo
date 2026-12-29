package com.carpet.satdemo.core.screen.ble

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * `device.ota` 命令的组装、0xFE 分片与回执解析（屏侧 ble_server.c 对照，协议 v5）。
 * 纯逻辑，无 IO。加密信封那层在 [HatchLinkCrypto] / [PairingHandshake]，这里只管明文 JSON 的形。
 *
 * 【命令】{"action":"device.ota","url":"<HTTPS>","force":<bool 可选，缺省 false 不带字段>}，
 *   命令名是 `device.ota`（**不是** `ota`）。
 * 【分片】[0xFE, idx, total, payload]，屏侧重组上限 8KB —— 超的直接不发（REASSEMBLY_CAP）。
 * 【回执】ota_starting / ota_wifi_required / ota_applied(≈750ms 后重启) / ota_skipped / ota_failed(detail)
 *   = 流程回执；error_missing_url / error_pairing_confirm_required / error_encryption_required /
 *   error_operation_in_progress = **受理失败**，不是流程态。认不出的形给 Unparsed，不猜。
 */
object ScreenOtaBleProtocol {

    /** 屏侧重组上限；超了说明我们发的东西本来就超规格，直接拒 */
    const val REASSEMBLY_CAP = 8 * 1024

    /** [0xFE, idx, total, payload...] 的头长 */
    const val FRAME_HEADER = 3

    fun deviceOta(url: String, force: Boolean = false): String = buildJsonObject {
        put("action", JsonPrimitive("device.ota"))
        put("url", JsonPrimitive(url))
        if (force) put("force", JsonPrimitive(true))
    }.toString()

    /**
     * 分片：payload → 若干 [0xFE, idx, total, payload] 帧（idx/total 为 0 基）。
     * 单帧最大 maxFrame（含头）。payload 超 REASSEMBLY_CAP 或 total 超 255 抛 IllegalArgumentException ——
     * 调用方该在发之前拦，别把超规格的帧糊给屏。
     */
    fun chunkFrames(payload: ByteArray, maxFrame: Int = 244): List<ByteArray> {
        require(payload.size <= REASSEMBLY_CAP) { "payload ${payload.size}B > 屏重组上限 ${REASSEMBLY_CAP}B" }
        val perFrame = maxFrame - FRAME_HEADER
        require(perFrame > 0) { "maxFrame too small" }
        val total = (payload.size + perFrame - 1) / perFrame
        require(total <= 255) { "total $total > 255" }
        if (payload.isEmpty()) return listOf(byteArrayOf(0xFE.toByte(), 0, 1))
        return (0 until total).map { i ->
            val from = i * perFrame
            val to = minOf(payload.size, from + perFrame)
            byteArrayOf(0xFE.toByte(), i.toByte(), total.toByte()) + payload.copyOfRange(from, to)
        }
    }

    /**
     * 解析明文回执 JSON。取 type/action/status/result/error 里第一个非空的当回执 token，认不出给 Unparsed。
     *
     * 12-20 联调实锤（屏侧 link_pairing.c:1050-1051）：屏的状态回执统一是
     * `{"type":"status","status":"<名>"}` 双键形——旧抠法「type 优先」会先命中 token="status"
     * → 不在白名单 → Unparsed 静默 → 3s 超时误报「没递到」（20:50 error_operation_in_progress
     * 就是这么被吞的）。现在 **status 键优先于 type**，`{"type":"status","status":"error_x"}`
     * 直接命中 CommandError/BUSY。
     */
    fun parseReply(text: String): ScreenOtaBleReply {
        val obj = runCatching {
            kotlinx.serialization.json.Json.parseToJsonElement(text) as? JsonObject
        }.getOrNull() ?: return ScreenOtaBleReply.Unparsed(text)

        val token = listOf("status", "type", "action", "result", "error")
            .mapNotNull { k -> (obj[k] as? JsonPrimitive)?.content }
            .firstOrNull { it.isNotBlank() && it != "null" }
            ?: return ScreenOtaBleReply.Unparsed(text)

        return when (token) {
            "ota_starting" -> ScreenOtaBleReply.Starting
            "ota_wifi_required" -> ScreenOtaBleReply.WifiRequired
            "ota_applied" -> ScreenOtaBleReply.Applied
            "ota_skipped" -> ScreenOtaBleReply.Skipped
            "ota_failed" -> ScreenOtaBleReply.ScreenFailed(
                listOf("detail", "reason", "message")
                    .mapNotNull { k -> (obj[k] as? JsonPrimitive)?.content }
                    .firstOrNull { it.isNotBlank() && it != "null" }
            )
            // 12-29 批二④：裸明文链路（未配对会话）回 confirm_required 也要认出来，
            // 映射成 error_pairing_confirm_required → 界面提示「请在圆屏上按开机键（BOOT）确认升级」
            "confirm_required" -> ScreenOtaBleReply.CommandError("error_pairing_confirm_required")
            "error_missing_url", "error_pairing_confirm_required",
            "error_encryption_required", "error_operation_in_progress",
            -> ScreenOtaBleReply.CommandError(token)
            else -> ScreenOtaBleReply.Unparsed(text)
        }
    }
}

/** device.ota 的回执（解密后的明文，或未加密链路的明文） */
sealed class ScreenOtaBleReply {
    data object Starting : ScreenOtaBleReply()
    data object WifiRequired : ScreenOtaBleReply()
    /** ≈750ms 后屏重启 —— 掉线是预期，不是失败 */
    data object Applied : ScreenOtaBleReply()
    data object Skipped : ScreenOtaBleReply()
    data class ScreenFailed(val detail: String?) : ScreenOtaBleReply()
    /** error_* 受理失败；kind 原样（error_missing_url / error_pairing_confirm_required / …） */
    data class CommandError(val kind: String) : ScreenOtaBleReply()
    data class Unparsed(val raw: String) : ScreenOtaBleReply()
}
