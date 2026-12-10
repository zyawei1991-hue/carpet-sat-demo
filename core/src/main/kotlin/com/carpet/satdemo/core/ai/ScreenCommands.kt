package com.carpet.satdemo.core.ai

import com.carpet.satdemo.core.protocol.CommandPayload
import com.carpet.satdemo.core.protocol.CommandType
import com.carpet.satdemo.core.protocol.MsgType
import com.carpet.satdemo.core.protocol.ScreenMessage
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

/**
 * 语音之外的**单帧**下行指令（和 [AudioChunks] 分开：那边是"一轮音频切 N 帧"，这边一条就是一条）。
 *
 * 目前只有 [volume]：把圆屏扬声器调到 `pct`。落点是固件已有的 `muse_settings_set_volume(pct)`
 * —— 那条路原本只有屏自己的设置页滑条在走，这条是 App 侧的远端入口。
 * 老固件收到不认识的 cmd 只丢帧不断连（协议枚举上的 KDoc 是同一条理由），
 * 所以 APP 侧先落、固件后跟是安全的；固件没 handler 之前调了就是没反应，不报错。
 */
object ScreenCommands {

    /** 协议允许的范围；越界在这头就拦住，不让坏值上链 */
    const val PCT_MIN = 0
    const val PCT_MAX = 100

    /**
     * `command{audio_volume, args:{pct}}` 一帧。pct 越界或非有限值返回 null ——
     * 调用方（设置页）用 UI 自身的三步档把范围锁死，null 只兜程序性意外。
     */
    fun volume(pct: Int, tsMs: Long): ScreenMessage? {
        if (pct < PCT_MIN || pct > PCT_MAX) return null
        return ScreenMessage(
            t = MsgType.command,
            seq = 0,
            ts = tsMs,
            command = CommandPayload(
                cmd = CommandType.audio_volume,
                args = buildJsonObject { put("pct", JsonPrimitive(pct)) },
            ),
        )
    }
}
