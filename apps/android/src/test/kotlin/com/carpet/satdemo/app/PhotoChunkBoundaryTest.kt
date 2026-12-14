package com.carpet.satdemo.app

import com.carpet.satdemo.core.ai.PhotoChunks
import com.carpet.satdemo.core.protocol.CommandType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * P2 补测试（新机2 12-14）：发送前比例处理——1MB 分块切块【精确边界】。
 *
 * core 的 PhotoChunksTest 已覆盖"连续 seq/total、JSON_LIMIT、空/超限/空 albumId、整体 b64 roundtrip"。
 * 本类不重复那些，专补它没锁的边界点：
 *  - 恰好 1 块 / 1 块+1 字节 / 1 块-1 字节（BYTES_PER_CHUNK 两侧）
 *  - 恰好 1MB（512 块上限内）/ 1MB-1 字节 / 1MB+1 字节（MAX_TOTAL_BYTES 两侧）
 *  - 逐块 b64 roundtrip + 每块拼接还原（core 只做了整体拼，这里逐块校验每块负载长度）
 * 纯 JVM，不依赖 Robolectric/Context。不改任何业务行为，只调用现有 public API。
 */
class PhotoChunkBoundaryTest {

    private fun args(frame: com.carpet.satdemo.core.protocol.ScreenMessage) = frame.command!!.args!!
    private fun b64Of(frame: com.carpet.satdemo.core.protocol.ScreenMessage): ByteArray =
        java.util.Base64.getDecoder().decode(args(frame)["b64"]!!.toString().trim('"'))

    @Test
    fun `恰好一块_一块加一字节_一块减一字节的分块数`() {
        val one = PhotoChunks.BYTES_PER_CHUNK
        assertEquals(1, PhotoChunks.commands("p", ByteArray(one) { 1 }, 1L).size)
        assertEquals(2, PhotoChunks.commands("p", ByteArray(one + 1) { 1 }, 1L).size)
        assertEquals(1, PhotoChunks.commands("p", ByteArray(one - 1) { 1 }, 1L).size)
    }

    @Test
    fun `恰好一兆字节切成上限块数且逐块负载等于块大小`() {
        val max = PhotoChunks.MAX_TOTAL_BYTES
        val jpeg = ByteArray(max) { (it % 251).toByte() }
        val frames = PhotoChunks.commands("p-max", jpeg, 9L)
        assertEquals(max / PhotoChunks.BYTES_PER_CHUNK, frames.size) // 1MB / 2048 = 512 块
        frames.forEachIndexed { i, f ->
            assertEquals(CommandType.photo_chunk, f.command!!.cmd)
            assertEquals(i.toLong(), f.seq)
            assertEquals(PhotoChunks.BYTES_PER_CHUNK, b64Of(f).size) // 每块正好 2048
            assertEquals(max, args(f)["total"]!!.toString().toInt())
        }
    }

    @Test
    fun `一兆减一字节仍是上限块数且末块少一字节_一兆加一字节拒绝`() {
        val max = PhotoChunks.MAX_TOTAL_BYTES
        val justUnder = PhotoChunks.commands("p-under", ByteArray(max - 1) { 2 }, 1L)
        assertEquals(max / PhotoChunks.BYTES_PER_CHUNK, justUnder.size) // 512 块
        assertEquals(PhotoChunks.BYTES_PER_CHUNK - 1, b64Of(justUnder.last()).size) // 末块 2047

        // 超限一点点就整张拒绝（半张照片比没有更难解释）
        assertTrue(PhotoChunks.commands("p-over", ByteArray(max + 1) { 2 }, 1L).isEmpty())
    }

    @Test
    fun `逐块b64解码拼接后与源字节完全一致且每帧不过帧上限`() {
        val jpeg = ByteArray(PhotoChunks.BYTES_PER_CHUNK * 3 + 37) { (it * 13).toByte() }
        val frames = PhotoChunks.commands("p-round", jpeg, 5L)
        val joined = frames.flatMap { b64Of(it).toList() }
        assertEquals(jpeg.toList(), joined)
        frames.forEach { f ->
            assertTrue(
                "帧超 ${PhotoChunks.JSON_LIMIT}",
                f.encode().toByteArray(Charsets.UTF_8).size <= PhotoChunks.JSON_LIMIT
            )
        }
    }
}
