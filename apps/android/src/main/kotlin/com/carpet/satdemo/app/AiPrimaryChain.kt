package com.carpet.satdemo.app

import com.carpet.satdemo.core.ai.AiEndpoint

/**
 * AI 对话 B 方案第一批（owner 2026-12-17 拍板 pos 903）的**装配意图**，抽成一个纯函数对象：
 * 给同样的配置串，谁当主档、走几级降级，答案唯一 —— 单测不用构造整个 [AppRuntime] 就能称这条链。
 *
 * 口径（计划 v0.1 / 群 pos 902，新机1 11:03）：
 * - LLM = dashscope **qwen-flash**，OpenAI 兼容面 `/compatible-mode/v1`，原生 function calling + SSE；
 * - provider 抽象 = `direct`，复用 core 现成的 [com.carpet.satdemo.core.ai.OpenAiCompatProvider]
 *   （SSE 流式 → 按句切 → 逐句回调、`completeStream` + `SentenceSplitter` 全现成）；core 零改；
 * - 运行时降级链**两级**：`direct → 本机兜底`。扣子已移出 —— 代码留着不删，但不再接进这条链；
 * - 配置开关 = local.properties 新键 `ai.primary` / `ai.model`，经 buildConfigField 注入。
 *
 * **公开仓库退空串 → 落回现行为**：`ai.primary` 不是 `direct`（含缺省空串）时 [directEnabled] 为 false，
 * AppRuntime 原样走 1.29.76 的装配（扣子优先，否则 maomao OpenAI 兼容端点）。这条是"没烤 key 也编得过、
 * 也能演示"的闸：新链只在显式开了 `direct` 时才插队，插队方式也是**主档优先**而非删掉旧档。
 */
object AiPrimaryChain {
    /** 直连主档的配置值。只有 `ai.primary` 等于它（忽略大小写/首尾空白）才启用新链。 */
    const val DIRECT = "direct"

    /** dashscope OpenAI 兼容基址。注意 QwenAsr 走的是另一套非兼容 ASR 面，别混用。 */
    const val DIRECT_BASE_URL = "https://dashscope.aliyuncs.com/compatible-mode/v1"

    /** `ai.model` 没填时的默认档 —— owner ②「先 flash」。 */
    const val DEFAULT_MODEL = "qwen-flash"

    /**
     * 是否启用直连主档。配置串为空（公开仓库没 local.properties）返回 false → 落回现行为。
     * `direct` 之外的任何值也返回 false：给将来换主档留位置，但不猜（猜错就是默默换了一家网关）。
     */
    fun directEnabled(primary: String): Boolean = primary.trim().equals(DIRECT, ignoreCase = true)

    /**
     * 直连主档的端点。`model` 空/空白退 [DEFAULT_MODEL]；`apiKey` 由调用方（BuildConfig.DASHSCOPE_API_KEY）
     * 传入 —— key 只落 local.properties，不进本对象的任何状态。`disableThinking=true` 沿用
     * 1.29.76 的口径：纯文本问答不回收思维链，flash 档本就没有思考模式。
     */
    fun directEndpoint(model: String, apiKey: String): AiEndpoint = AiEndpoint(
        baseUrl = DIRECT_BASE_URL,
        apiKey = apiKey,
        model = model.trim().ifBlank { DEFAULT_MODEL },
        disableThinking = true,
    )

    /**
     * 装配决断，纯函数。**主档优先**：显式开了 direct 就用 direct（失败由 core 的 AiGateway 落本机兜底），
     * 否则返回 null 让调用方走原链（扣子 → maomao）。扣子不在这里出现：它已从降级链移出。
     *
     * 返回 null 表达"这一档不接管"，而不是塞一个假 provider —— 后者会让"落回现行为"变成一句空话。
     */
    fun primaryOrNull(primary: String, model: String, apiKey: String): AiEndpoint? =
        if (directEnabled(primary)) directEndpoint(model, apiKey) else null

    /**
     * 界面「当前接的是哪个模型」该不该把直连主档报成真源 —— **合取判据**：端点在 `且` provider 真 live。
     *
     * 背景（缺口1）：旧口径只看 `directEndpoint != null`。而 [primaryOrNull] 只认 `ai.primary`、
     * 不校验 apiKey，故半配置（`ai.primary=direct` 但没填 `dashscope.apiKey`）时端点仍在、
     * 但 [AiEndpoint.configured] 为 false → `directProvider.live=false` → activeProvider 实则落回
     * maomao/coze。旧口径就会让界面报 dashscope qwen-flash、网关却走旧链，是注释声称要避免的假真源。
     *
     * 判据与 [AppRuntime.directConfigured]（directProvider.live）同源，但必须**同时校验端点非空**：
     * 测试注入 live 的 provider 桩而端点为 null 时，只判 live 会误报、取端点还会 NPE。两端都真才算真接上。
     */
    fun reportDirect(endpoint: AiEndpoint?, providerLive: Boolean): Boolean =
        endpoint != null && providerLive
}
