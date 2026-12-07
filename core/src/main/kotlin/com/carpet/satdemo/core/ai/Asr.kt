package com.carpet.satdemo.core.ai

/**
 * 转写的四种可分辨结局（屏侧交接 §0.7/§0.9：四种因共用一句"没听清"，
 * owner 现场就分不清该配 key、该开网、还是该重说一遍）。
 * [Rejected] 只带 status 和 body 前 200 字 —— **绝不带 key、不带 Authorization 头**。
 *
 * 原本嵌在 [SiliconFlowAsr] 里；12-07 接 Qwen3-ASR（[QwenAsr]）时提为顶层——
 * 两个供应商共用同一条 transcribe(wav)->AsrResult 接缝，App 侧的 when 分支一字不改。
 */
sealed class AsrResult {
    data class Text(val text: String) : AsrResult()
    /** 没配 key（调用方通常前置 `configured` 拦住，这里兜底） */
    data object NoKey : AsrResult()
    /** 连不上 / 超时 / 抛异常 */
    data object Network : AsrResult()
    /** 服务不认（非 200），status 和 body 前 200 字给日志 */
    data class Rejected(val status: Int, val bodyHead: String) : AsrResult()
    /** 200 但转写文本空白 —— 只有这一种才该让用户重说一遍 */
    data object Empty : AsrResult()
}

/**
 * 语音转写的可切换接缝。实现是 [SiliconFlowAsr]（OpenAI 兼容 multipart）和
 * [QwenAsr]（DashScope chat/completions）。App 侧只认这个接口，
 * 换/切供应商不动调用链（12-07 owner 拍板默认 Qwen3，local.properties `asr.provider` 可切回）。
 */
interface AsrClient {
    /** 没配 key 时为 false；调用方按未配置降级 */
    val configured: Boolean

    /**
     * 转写一段 WAV。
     *
     * @param wav 完整的 WAV 字节（16k 单声道 PCM 录出来的，参数已写进 RIFF 头）
     * @param timeoutMs 总时限；短句模型都很快，给长一点是怕冷启动
     */
    fun transcribe(wav: ByteArray, timeoutMs: Long = 20_000L): AsrResult
}

/**
 * 残缺转写判别（12-06 问题 ⑤）：中英混说、话被截断时，ASR 常吐出
 * 「How would you」这种半句 —— 拿它当问题生成一个错误回答，比「没听清」更误事。
 * 判据刻意保守：**音频短**（<2s）+ **纯英文且不超过 3 个词**才判残缺。
 * 带汉字的转写（「导航回家」这类正常短指令）永远不判；成句的英文一般超过 2 秒，
 * 也不判 —— 漏放宁可留给模型接一句"你想说什么？"，误杀正常指令代价更高。
 * 与供应商无关，两个 client 共用（原在 [SiliconFlowAsr]，提为顶层）。
 */
fun asrIsFragment(text: String, audioMs: Long): Boolean {
    if (audioMs >= 2_000) return false
    val t = text.trim()
    if (t.isEmpty()) return false
    if (t.any { it.code in 0x4E00..0x9FFF }) return false
    val words = t.split(Regex("\\s+")).count { it.isNotEmpty() }
    return words <= 3 && !t.contains('?') && !t.contains('？') && !t.contains('!')
}
