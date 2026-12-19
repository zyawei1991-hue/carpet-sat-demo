package com.carpet.satdemo.core.ai

/**
 * B 方案第三批：流式 tool_calls 增量聚合（纯逻辑，无网络无 Android，可单测）。
 *
 * OpenAI 流式把一次工具调用切成多片 SSE：
 * - 首片带 `index` / `id` / `function.name`，`arguments` 逐片追加；
 * - 多个调用靠 `index` 交错出现；
 * - `finish_reason="tool_calls"` 或 `[DONE]` 才结束。
 *
 * 这一层只管"把碎片拼回完整的 [ToolCall]"，不判权限、不发声、不落盘 ——
 * 聚合完成后交回现有的 88aaf2e 分发循环（[AiGateway.dispatchTool] 四红线）去处理。
 */
data class ToolCallDelta(
    /** 属于第几个工具调用（SSE 用 index 交错多个调用；缺省当 0） */
    val index: Int = 0,
    /** 调用 id，通常只在首片出现，且不会被切开 —— 取首个非空值 */
    val id: String? = null,
    /** 函数名，可能跨片切开 —— 逐片拼接 */
    val name: String? = null,
    /** 参数 JSON 片段，跨片切开 —— 逐片拼接 */
    val arguments: String? = null,
)

/**
 * 跨 chunk 增量聚合器。[feed] 喂一片，[result] 按 index 稳定产出完整调用列表。
 * 同一 index 的 name/arguments 拼接；id 取首个非空（防止有的网关每片重复带完整 id 被拼重）。
 */
class ToolCallAccumulator {
    private data class Slot(
        var id: String = "",
        val name: StringBuilder = StringBuilder(),
        val arguments: StringBuilder = StringBuilder(),
    )

    private val slots = linkedMapOf<Int, Slot>()

    fun feed(delta: ToolCallDelta) {
        val slot = slots.getOrPut(delta.index) { Slot() }
        if (slot.id.isEmpty() && !delta.id.isNullOrEmpty()) slot.id = delta.id
        delta.name?.let { slot.name.append(it) }
        delta.arguments?.let { slot.arguments.append(it) }
    }

    val isEmpty: Boolean get() = slots.isEmpty()

    /** 按 index 升序产出；没有 id 时用 `call_<index>` 兜底；arguments 空给 "{}"。 */
    fun result(): List<ToolCall> = slots.entries
        .sortedBy { it.key }
        .map { (index, s) ->
            ToolCall(
                id = s.id.ifEmpty { "call_$index" },
                name = s.name.toString(),
                arguments = s.arguments.toString().ifBlank { "{}" },
            )
        }
}
