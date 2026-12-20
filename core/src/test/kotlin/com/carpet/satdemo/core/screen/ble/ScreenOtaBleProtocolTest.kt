package com.carpet.satdemo.core.screen.ble

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs

class ScreenOtaBleProtocolTest {

    @Test
    fun commandJsonIsExact() {
        // 命令名是 device.ota（不是 ota）；force=false 不带字段
        assertEquals(
            """{"action":"device.ota","url":"https://ota.example.com/carpet/fw.bin"}""",
            ScreenOtaBleProtocol.deviceOta("https://ota.example.com/carpet/fw.bin"),
        )
        assertEquals(
            """{"action":"device.ota","url":"https://x/y","force":true}""",
            ScreenOtaBleProtocol.deviceOta("https://x/y", force = true),
        )
    }

    @Test
    fun chunkFramesReassemble() {
        val payload = ByteArray(500) { (it % 251).toByte() }
        val frames = ScreenOtaBleProtocol.chunkFrames(payload, maxFrame = 244)
        // 每帧头 3B、载荷 241B：500 → 3 帧
        assertEquals(3, frames.size)
        frames.forEachIndexed { i, f ->
            assertEquals(0xFE, f[0].toInt() and 0xFF)
            assertEquals(i, f[1].toInt())
            assertEquals(3, f[2].toInt())
        }
        val rebuilt = frames.fold(ByteArray(0)) { acc, f -> acc + f.copyOfRange(3, f.size) }
        assertContentEquals(payload, rebuilt)
    }

    @Test
    fun emptyPayloadIsSingleFrame() {
        val frames = ScreenOtaBleProtocol.chunkFrames(ByteArray(0))
        assertEquals(1, frames.size)
        assertContentEquals(byteArrayOf(0xFE.toByte(), 0, 1), frames[0])
    }

    @Test
    fun oversizePayloadRejectedBeforeSend() {
        // 屏重组上限 8KB —— 超了不许糊给屏
        assertFailsWith<IllegalArgumentException> {
            ScreenOtaBleProtocol.chunkFrames(ByteArray(ScreenOtaBleProtocol.REASSEMBLY_CAP + 1))
        }
    }

    @Test
    fun tooManyFramesRejected() {
        // 每帧 3B 头 + 1B 载荷：8KB/1B = 8192 帧 > 255
        assertFailsWith<IllegalArgumentException> {
            ScreenOtaBleProtocol.chunkFrames(ByteArray(300), maxFrame = 4)
        }
    }

    @Test
    fun parsesFlowReplies() {
        assertIs<ScreenOtaBleReply.Starting>(ScreenOtaBleProtocol.parseReply("""{"type":"ota_starting"}"""))
        assertIs<ScreenOtaBleReply.WifiRequired>(ScreenOtaBleProtocol.parseReply("""{"type":"ota_wifi_required"}"""))
        assertIs<ScreenOtaBleReply.Applied>(ScreenOtaBleProtocol.parseReply("""{"type":"ota_applied"}"""))
        assertIs<ScreenOtaBleReply.Skipped>(ScreenOtaBleProtocol.parseReply("""{"type":"ota_skipped"}"""))
        val f = assertIs<ScreenOtaBleReply.ScreenFailed>(
            ScreenOtaBleProtocol.parseReply("""{"type":"ota_failed","detail":"crc mismatch"}"""),
        )
        assertEquals("crc mismatch", f.detail)
    }

    /**
     * 12-20 联调实锤钉子：屏的状态回执统一是 {"type":"status","status":"<名>"}
     * （link_pairing.c:1050-1051）。旧抠法 type 优先 → token="status" → Unparsed 静默
     * → 20:50 的 error_operation_in_progress 被吞、误报「没递到」。三形状各钉一条。
     */
    @Test
    fun `屏状态双键形按 status 值路由`() {
        // ① status 键优先于 type：error_operation_in_progress 命中 CommandError/BUSY
        val busy = assertIs<ScreenOtaBleReply.CommandError>(
            ScreenOtaBleProtocol.parseReply("""{"type":"status","status":"error_operation_in_progress"}"""),
        )
        assertEquals("error_operation_in_progress", busy.kind)
        // ② 同形的状态值也认：ota_starting 走 Starting（status 值优先，type="status" 不再误吞）
        assertIs<ScreenOtaBleReply.Starting>(
            ScreenOtaBleProtocol.parseReply("""{"type":"status","status":"ota_starting"}"""),
        )
        // ③ 单键 status 形（无 type）照旧认
        assertIs<ScreenOtaBleReply.CommandError>(
            ScreenOtaBleProtocol.parseReply("""{"status":"error_operation_in_progress"}"""),
        )
    }

    @Test
    fun parsesCommandErrors() {
        listOf(
            "error_missing_url", "error_pairing_confirm_required",
            "error_encryption_required", "error_operation_in_progress",
        ).forEach { kind ->
            val r = assertIs<ScreenOtaBleReply.CommandError>(ScreenOtaBleProtocol.parseReply("""{"type":"$kind"}"""))
            assertEquals(kind, r.kind) // error_* 是受理失败，kind 原样带走
        }
    }

    @Test
    fun unparsedIsUnparsedNotGuess() {
        assertIs<ScreenOtaBleReply.Unparsed>(ScreenOtaBleProtocol.parseReply("not json at all"))
        assertIs<ScreenOtaBleReply.Unparsed>(ScreenOtaBleProtocol.parseReply("""{"type":"ota_magic"}"""))
        assertIs<ScreenOtaBleReply.Unparsed>(ScreenOtaBleProtocol.parseReply("""{"foo":1}"""))
        // action 字段的回执也认（容错：屏侧两处实现头字段名不同）
        assertIs<ScreenOtaBleReply.Applied>(ScreenOtaBleProtocol.parseReply("""{"action":"ota_applied"}"""))
    }
}
