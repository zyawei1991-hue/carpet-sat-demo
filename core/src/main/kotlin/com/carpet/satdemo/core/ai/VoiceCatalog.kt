package com.carpet.satdemo.core.ai

/**
 * TTS 音色目录（台账 reczz28r0sr4Aus0）。
 *
 * ① Edge 免费口实测可用的中文音色 ≥6 个，默认仍是晓伊（和桌面彩排台同一个声音）；
 * ② [ProviderVoice] 是**通用音色描述**（provider / voiceId / display），给第二个
 *    provider（CosyVoice，等 owner 开通百炼模型后再接网络）预留的数据结构 ——
 *    现在只装 Edge 的条目，以后 CosyVoice 的条目直接往同一个目录里加，不需要改调用方。
 *
 * 纯 Kotlin 放 core：目录顺序、默认值、按 id 兜底都能被 JVM 单测钉住，
 * App 侧只负责展示与把选中的 id 透传给 [EdgeSpeech] / 缓存键。
 */
data class ProviderVoice(
    /** 合成提供方：`edge`（免费口，当前主用）、以后 `cosyvoice` 等 */
    val provider: String,
    /** 提供方内部音色 id：Edge 是 zh-CN-XxxNeural，即 SSML 的 voice name */
    val voiceId: String,
    /** 给用户看的名字（中文行文，和「晓伊」同一套叫法） */
    val display: String,
)

object VoiceCatalog {
    const val PROVIDER_EDGE = "edge"

    val DEFAULT_ID: String = EdgeSpeech.XIAOYI

    /** Edge 中文音色清单：晓伊为默认；云希/云扬/云健/晓涵/晓萌为实测可用的其他五档 */
    val edgeVoices: List<ProviderVoice> = listOf(
        ProviderVoice(PROVIDER_EDGE, EdgeSpeech.XIAOYI, "晓伊（默认 · 年轻女声）"),
        ProviderVoice(PROVIDER_EDGE, "zh-CN-YunxiNeural", "云希（男声 · 沉稳）"),
        ProviderVoice(PROVIDER_EDGE, "zh-CN-YunyangNeural", "云扬（男声 · 播音）"),
        ProviderVoice(PROVIDER_EDGE, "zh-CN-YunjianNeural", "云健（男声 · 有力）"),
        ProviderVoice(PROVIDER_EDGE, "zh-CN-XiaohanNeural", "晓涵（女声 · 温柔）"),
        ProviderVoice(PROVIDER_EDGE, "zh-CN-XiaomengNeural", "晓萌（女声 · 活泼）"),
        ProviderVoice(PROVIDER_EDGE, "zh-CN-YunxiaNeural", "云夏（童声 · 少年）"),
    )

    val all: List<ProviderVoice> = edgeVoices

    /** 按 id 找目录条目；找不到（旧偏好/下线音色）兜底回默认晓伊，不把播报打断 */
    fun byId(voiceId: String?): ProviderVoice =
        all.firstOrNull { it.voiceId == voiceId } ?: edgeVoices.first()

    fun normalizeId(voiceId: String?): String = byId(voiceId).voiceId
}
