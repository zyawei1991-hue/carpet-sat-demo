package com.carpet.satdemo.core.ai

import com.carpet.satdemo.core.protocol.CommandType
import com.carpet.satdemo.core.protocol.MsgType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** [ScreenCommands.volume] 的钉测：帧形状、范围拦收（12-10 音量链路 1.29.51） */
class ScreenCommandsTest {

    private fun pctOf(msg: com.carpet.satdemo.core.protocol.ScreenMessage): Int {
        val v = msg.command?.args?.get("pct") as? kotlinx.serialization.json.JsonPrimitive ?: error("缺 pct")
        return v.content.toInt()
    }

    @Test fun `正常档位出一帧 command`() {
        val m = ScreenCommands.volume(60, 1_000L)
        assertNotNull(m)
        assertEquals(MsgType.command, m!!.t)
        assertEquals(CommandType.audio_volume, m.command?.cmd)
        assertEquals(60, pctOf(m))
        assertEquals(0L, m.seq)
    }

    @Test fun `边界 0 和 100 都放行`() {
        assertEquals(0, pctOf(ScreenCommands.volume(0, 0L)!!))
        assertEquals(100, pctOf(ScreenCommands.volume(100, 0L)!!))
    }

    @Test fun `越界返回 null 不上链`() {
        assertNull(ScreenCommands.volume(-1, 0L))
        assertNull(ScreenCommands.volume(101, 0L))
    }

    @Test fun `编码后帧在组帧上限内`() {
        val m = ScreenCommands.volume(60, 1_234L)!!
        val bytes = m.encode().toByteArray(Charsets.UTF_8)
        assertTrue(bytes.size <= 3800, "编出来 ${bytes.size} 字节，超了 3800")
    }
}
