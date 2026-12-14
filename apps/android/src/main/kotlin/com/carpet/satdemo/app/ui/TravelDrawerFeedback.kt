package com.carpet.satdemo.app.ui

import com.carpet.satdemo.app.AppRuntime
import com.carpet.satdemo.core.protocol.NavFlags
import com.carpet.satdemo.core.protocol.NavState

/**
 * 批次 C 四项「判据项抽屉内可见化」的纯函数层（12-07 四能力块，口径＝抽屉内可见 + 可证伪）。
 *
 * 纪律（与 1.29.60 一致）：
 * - 只把 AppRuntime **已有**的状态流翻成抽屉里的一行字，不新写解析、不改协议、不动渲染层；
 * - 每一档失败指向不同的下一步，不许并成一句「失败了」；
 * - 偏航/到达时宁可空一格，也不报旧路口（road / 动作码先清）。
 * 全部纯 JVM，可单测；MapView /SDK 不进这一层。
 */

// —— ① 搜索三态分因（块 2：没查成 / 查成但半径内没有 / 有结果）——
enum class SearchPhase { Idle, Searching, NoResult, Found, Failed }

/**
 * 分类用的判据只认 AppRuntime 已经写好的两根流：候选数量 + 那一句 note。
 * `note` 以「没找到」开头＝查成了但没结果；其余非空 note＝分因失败行；正在算时 note 未落地。
 */
fun searchPhase(note: String?, count: Int, planning: Boolean): SearchPhase = when {
    count > 0 -> SearchPhase.Found
    note != null && note.startsWith("没找到") -> SearchPhase.NoResult
    note != null -> SearchPhase.Failed
    planning -> SearchPhase.Searching
    else -> SearchPhase.Idle
}

/** 抽屉里那一行搜索反馈。Idle 不显示（没搜过就不摆空行）。失败行原样用 AppRuntime 的分因文案，不另造。 */
fun searchFeedbackLine(phase: SearchPhase, note: String?, count: Int): String? = when (phase) {
    SearchPhase.Idle -> null
    SearchPhase.Searching -> "在查地点…"
    SearchPhase.NoResult -> note
    SearchPhase.Found -> if (note != null) "找到 $count 个地方，$note" else "找到 $count 个地方，点一条才去"
    SearchPhase.Failed -> note
}

// —— ② 算路六张脸（块 3：key 无效 / 日配额 / 流控 / 无路 / 结构错 / 网络不通）——
/** 算路那一格：失败行原样给（六分因已在 AMapRoute.Reason.line 里分开），规划中给一句，其余不给。 */
fun routeStatusLine(plan: AppRuntime.RoutePlan): String? = when (plan) {
    is AppRuntime.RoutePlan.Planning -> "在算路线…"
    is AppRuntime.RoutePlan.Failed -> plan.line
    else -> null
}

// —— ③ 偏航 / 到达清空（块 4：先空动作码与路名，不报旧路口）——
/**
 * 导航指引那一行。偏航/到达两档**只**说自己在重新规划/已到达，绝不带 road —— 这正是「先空一格」。
 * 0 米＝即刻转弯（不是「不知道」）。
 */
fun navGuidanceLine(nav: NavState?): String? {
    if (nav == null) return null
    val flags = nav.flags
    if (flags and NavFlags.ARRIVED != 0) return "已到达：这一格不再报旧路口"
    if (flags and NavFlags.YAWING != 0) return "偏航，重新规划中：动作与路名先空着，不报旧路口"
    val dist = if (nav.segM <= 0) "即刻" else "${nav.segM} 米"
    val road = nav.road?.takeIf { it.isNotBlank() }
    return if (road != null) "$dist · $road" else dist
}

// —— ④ 拉高德兜底（块 4：装高德 / 浏览器兜底 / 没人接，三档各一句 + 诚实边界）——
/** 交给高德那一格：状态来自 AppRuntime 已有的 amapNav（三档结果 + 失败分因），没按过就不显示。 */
fun amapLaunchLine(status: String?): String? = status?.takeIf { it.isNotBlank() }?.let { "交给高德：$it" }
