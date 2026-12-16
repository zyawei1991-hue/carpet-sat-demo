package com.carpet.satdemo.app.ui

import com.carpet.satdemo.core.link.SosCopy

/**
 * 会话式消息发送·意图路由（台账 reczz28dbAZs6PIy，owner 12-16 批复 A 口径）。
 *
 * 首页「它」卡的输入框原本只有一个出口：[ChatSendIntent.Ask] 走 AI 问答。这一层把
 * "给它看张照片 / 给它发条消息：报平安"这类**明确的发送命令**认出来，就地路由到已有的
 * [com.carpet.satdemo.app.AppRuntime.setAlbumPick] / [com.carpet.satdemo.app.AppRuntime.sendPreset]；
 * 发送链路、引擎台账、气泡状态一行不改 —— 它们已经把这条时间线画全了（1.29.71 合流）。
 *
 * 纯函数、不碰 Android / Compose / 网络，单测直接量它。识别词收在两处常量表里，
 * 误判只改表、不散落在界面代码里。
 */
internal enum class ChatSendIntent { Ask, Preset, Photo }

internal data class ChatSendRoute(
    val intent: ChatSendIntent,
    /** Preset 时是真正要发出去的那句话（去掉命令壳）；其余为空 */
    val payload: String = "",
)

internal object ChatSendRouter {
    /** 看照片的说法。比 Preset 先判：一句"给它看张照片"不能拆出"发"字当成预设文字 */
    private val PHOTO_HINTS = listOf("看照片", "看张照片", "看一张照片", "发照片", "发张照片", "推照片", "给它看")

    /** 发预设消息的说法。命中后取命令后面的话当正文 */
    private val PRESET_HINTS = listOf("发条消息", "发消息", "发一条消息", "发一句", "发一条", "推送消息", "转告", "报一句")

    fun classify(input: String): ChatSendRoute {
        val text = input.trim()
        if (text.isEmpty()) return ChatSendRoute(ChatSendIntent.Ask)
        if (PHOTO_HINTS.any { text.contains(it) }) return ChatSendRoute(ChatSendIntent.Photo)
        for (hint in PRESET_HINTS) {
            val at = text.indexOf(hint)
            if (at < 0) continue
            val payload = text.substring(at + hint.length)
                .trim()
                .removePrefix("：").removePrefix(":").removePrefix("，").removePrefix(",")
                .trim()
            if (payload.isNotEmpty()) return ChatSendRoute(ChatSendIntent.Preset, payload)
        }
        return ChatSendRoute(ChatSendIntent.Ask)
    }

    /**
     * A 口径「发给谁」= 纯展示层标注：复用现成的称呼（它/名字）和"经卫星"这个现成词，
     * 不给 Turn / PresetSend 加收件人字段，不碰协议/固件。星上 ACK 不等于对方收到，
     * 所以只说"发给谁"，绝不承诺"到了没有"。
     */
    fun targetLabel(called: String): String = "发给$called（经卫星）"

    /**
     * 发出去之后那一句登记回执。只说"登记了、发给谁、发的是什么"——
     * 和 [SosCopy.BANNED] 那把尺同一套：不许出现"已送达/发送成功"这类替平台认领的话。
     */
    fun registerLine(called: String, what: String): String =
        "已登记：${targetLabel(called)} · $what"
}
