package com.carpet.satdemo.core.vitals

import com.carpet.satdemo.core.devices.DeviceLink

/**
 * 体征卡的**数据契约**（UI 骨架）。
 *
 * 卡片只负责把这份投影画出来 —— 不在 Composable 里判来源、不在里面编数字。
 * 全项目只有这里决定"这一格显示真值、示意角标，还是 —"：
 * 三处界面（App / 圆屏 / 彩排台）各判一次，同一个数就会同时是真值和示意。
 *
 * 纯函数、不依赖 Android / Compose，所以能在 :core:test 里把显示纪律测死。
 * 协议无关：不认识 TK8、不认识 UUID、不认识任何帧格式。
 */
object VitalCardModel {

    /** 一格体征在屏上的样子。UI 直接照字段画，不许再加工 */
    data class Row(
        val kind: VitalKind,
        /** 已经带单位的值；没读到或过期时是 [NO_VALUE] */
        val value: String,
        /** 来源角标；真源为 null（不画角标），Stub/User 给角标文案 */
        val badge: String?,
        /** 这一格有没有真值可画：false 时 UI 画灰色的 —，不画数字 */
        val hasValue: Boolean,
    )

    const val NO_VALUE = "—"

    /**
     * 把台账快照 + 戒指链路投影成卡片行。
     *
     * [nowMs]/[maxAgeMs] 与 [VitalContextNotation] 同一条新鲜度口径：
     * 过期读数不当现值展示（不能拿昨晚的静息心率说"你现在"）。
     *
     * 显示纪律（和事实表同源，绝不另立一套）：
     * - 真源 + 新鲜 → 真值，无角标；
     * - Stub → 值照显但带"示意数字"角标，**不冒充真值**（hasValue 仍可为 true，但 badge 非空）；
     * - 没读到 / 过期 → [NO_VALUE]，hasValue=false —— 绝不补一个 72 上去。
     */
    fun rows(
        readings: List<VitalReading>,
        nowMs: Long? = null,
        maxAgeMs: Long? = null,
    ): List<Row> = VitalKind.entries.map { kind ->
        val r = readings.firstOrNull { it.kind == kind }
        val fresh = r != null && (nowMs == null || maxAgeMs == null || nowMs - r.takenAtMs <= maxAgeMs)
        when {
            r == null || !fresh -> Row(kind, NO_VALUE, null, false)
            else -> Row(
                kind = kind,
                value = "${text(r.value)} ${kind.unit}",
                badge = r.source.badge,
                hasValue = true,
            )
        }
    }

    /** 顶部那句"接没接"的状态。沿用设备台账四态，不在这里另造布尔 */
    fun statusText(link: DeviceLink): String = when (link) {
        is DeviceLink.Online -> "戒指已连接"
        is DeviceLink.Connecting -> "正在连接戒指"
        is DeviceLink.Degraded -> "戒指连接异常"
        is DeviceLink.Offline -> "戒指已断开"
        DeviceLink.Absent -> "未接戒指"
    }

    /** 整数量不带 .0（模型和屏上都不该出现 412.0 这种台架味） */
    private fun text(v: Double): String =
        if (v == v.toLong().toDouble()) v.toLong().toString() else "%.1f".format(v)
}
