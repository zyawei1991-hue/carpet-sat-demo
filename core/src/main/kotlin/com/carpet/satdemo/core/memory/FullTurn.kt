package com.carpet.satdemo.core.memory

import java.time.Instant
import java.time.ZoneId

/**
 * 说话人标签（owner 12-17 拍板 C3 / C4-B）。
 *
 * C3：手动开关为主、亲子道默认推断兜底、声纹不做 —— [adult]/[child] 由手动开关或场景推断得出，
 * [ai] 是回答那一侧，[unknown] 只给"判不出是谁"的屏起头轮次。
 * C4-B：**speaker 只是记忆标注，不参与上行走廊** —— 上行不按说话人区分，儿童轮/成人轮照常上行。
 */
enum class Speaker { adult, child, ai, unknown }

/**
 * 全量对话记忆的一行：**一条 = 一轮原文 + 标签**（owner 12-17 拍板 C1-A）。
 *
 * 一轮 = 一问一答（`turnId` 相同），一问一答原文放同一行，不拆两条 —— 这样"这一轮谁在说、
 * 归哪一页、哪天说的"只需读一行。落库前过 [MemoryRedlines]：凭据/健康/精确轨迹不入库，
 * 车牌掩码后入库（契约 §5.1/§5.2，owner C4）。
 *
 * :core 纯 JVM 不引 Room，形状住这里，落盘住 app 的 `MemoryDatabase.kt`（同 [MemoryEntry] 那条接缝）。
 */
data class FullTurn(
    /** 一轮问答共用的 id（复用 [com.carpet.satdemo.core.ai.Turn.turnId]） */
    val turnId: String,
    /** 问句原文（过文案闸、再过红线；敏感时替换为占位、绝不存原值） */
    val question: String,
    /** 答句原文；答还没到时 null */
    val answer: String?,
    /** 产生时刻（问句那一轮的落账时刻），不是写入时刻现补 */
    val createdAtMs: Long,
    /** 本地日期 yyyy-MM-dd，按天检索用 */
    val dayKey: String,
    /** [com.carpet.satdemo.core.ai.TurnScene] 的名字；null = 归不进页 */
    val scene: String?,
    /** 说话人标签（仅标注、不拦上行） */
    val speaker: Speaker,
    /** [com.carpet.satdemo.core.protocol.DialogOrigin] 的名字 */
    val origin: String,
    /** [MemorySource] 的名字；真实轮次恒 USER_EXPLICIT */
    val source: String,
    /** [MemorySensitivity] 的名字 */
    val sensitivity: String,
    /** 是否做过脱敏/掩码（车牌或红线占位） */
    val redacted: Boolean,
) {
    companion object {
        /** dayKey 按宿主时区从产生时刻换算，不编当前时刻 */
        fun dayKeyOf(createdAtMs: Long): String =
            Instant.ofEpochMilli(createdAtMs).atZone(ZoneId.systemDefault()).toLocalDate().toString()
    }
}
