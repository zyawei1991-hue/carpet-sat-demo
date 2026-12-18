package com.carpet.satdemo.core.ai

/**
 * 工具注册表（B 方案第二批，owner 2026-12-19 四项拍板）：
 * ① 白名单固定四个，set_album_pick 暂缓（现 API 要 android.net.Uri，模型给不了，另批造 API）；
 * ② send_preset 需 NetworkOut，默认授予档 ReadLocal 拒，演示时 owner 手动开档；
 * ③ 本批不做流式 tool_calls 分片，只做非流式那趟（工具调用多为短 JSON）；
 * ④ memory_recall 是**画像字段匹配**，不是语义检索（所以叫 recall 不叫 search）。
 *
 * 这一层只有数据形状和白名单常量，没有 Android、没有网络、没有落盘 —— 纯逻辑，可单测。
 */

/** 白名单里的一条工具规格。[needs] 是该工具要求的权限档，网关拿 granted 比。 */
data class ToolSpec(
    val id: String,
    val needs: PermissionTier,
    /** 给模型看的说明。写明"不许承诺送达"这类口径，从源头压住 SOS 红线 */
    val description: String,
    /** 给模型看的参数 schema（JSON 文本）。无参工具给 "{}" */
    val parameters: String = "{}",
)

/** 模型在本轮要求执行的一次工具调用。[arguments] 是 JSON 文本。 */
data class ToolCall(val id: String, val name: String, val arguments: String = "{}")

/**
 * 一次工具执行的结果。[denied=true] = 权限不够 / 不在白名单 / 不可逆档 —— 这些情况下
 * **执行器零调用**（出网工具没授权连取数都不做），text 是给模型说明为什么没做的话。
 */
data class ToolResult(val callId: String = "", val text: String = "", val denied: Boolean = false)

/** provider 一趟的返回：最终话术文本（可能 null）+ 要调的工具。 */
data class ToolCompletion(val text: String?, val toolCalls: List<ToolCall> = emptyList()) {
    val hasToolCalls: Boolean get() = toolCalls.isNotEmpty()
}

/** 工具回填那一轮要带给模型的：本轮 assistant 声明的调用 + 每条调用的结果。 */
data class ToolExchange(val calls: List<ToolCall>, val results: List<ToolResult>)

object ToolRegistry {
    /** 分发循环上限：防模型反复调工具不下结论（owner 拍板③那批的 2 轮口径） */
    const val MAX_ROUNDS = 2

    /** 白名单。顺序即发给模型的顺序，稳定可测。 */
    val WHITELIST: List<ToolSpec> = listOf(
        ToolSpec(
            id = "find_car",
            needs = PermissionTier.ReadLocal,
            description = "查车位：返回手机记的最后停车位置，或合作方数字钥匙自检拿到的定位。无参数。" +
                "车机闪灯鸣笛还没接，不许说替车主闪灯鸣笛。",
        ),
        ToolSpec(
            id = "report_vehicle_status",
            needs = PermissionTier.ReadLocal,
            description = "报车况：返回整车状态卡同一帧的续航/油量/里程读数，读数带「示意数据」来历，不许说成仪表实测。无参数。",
        ),
        ToolSpec(
            id = "memory_recall",
            needs = PermissionTier.ReadLocal,
            description = "回忆用户画像字段（按 query 做字段匹配，不是语义检索）：如称呼、偏好、常去地。" +
                "参数 query 字符串。",
            parameters = "{\"type\":\"object\",\"properties\":{\"query\":{\"type\":\"string\"}},\"required\":[\"query\"]}",
        ),
        ToolSpec(
            id = "send_preset",
            needs = PermissionTier.NetworkOut,
            description = "登记一条预设短语经卫星发出。只说「已登记、发给谁」，绝不承诺已送达或平台已受理。" +
                "参数 text 字符串。",
            parameters = "{\"type\":\"object\",\"properties\":{\"text\":{\"type\":\"string\"}},\"required\":[\"text\"]}",
        ),
    )

    fun byId(id: String): ToolSpec? = WHITELIST.firstOrNull { it.id == id }
}
