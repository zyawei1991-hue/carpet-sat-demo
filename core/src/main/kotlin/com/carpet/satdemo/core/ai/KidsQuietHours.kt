package com.carpet.satdemo.core.ai

import java.time.LocalTime

/**
 * 夜间静默（家长端管控 B 项，owner 2026-12-12 拍板：默认 21:30–06:30 静默）。
 *
 * 管的是「现在能不能聊」：亲子人格（family/story/english）在这扇窗里不再走模型，
 * 问句照常入账（家长在手机时间线看得到孩子夜里说了话），答句固定为 [QUIET_REPLY]。
 * 车载守护人格不受拦 —— 拍板原文就是「夜间无限聊」是孩子的事，
 * 车主半夜查车况/发 SOS 被一句「睡觉时间」顶回来是事故。
 *
 * 判定只收「今天第几分钟」一个数：真钟、彩排假钟、单测注入全都喂同一个口子，
 * 不在这里读系统时间 —— 可测口径就钉在边界分钟上。
 */
object KidsQuietHours {

    /** 21:30。静默从这一分钟起（含） */
    const val START_MIN: Int = 21 * 60 + 30

    /** 06:30。静默到这一分钟为止（不含）—— 06:30 起照常聊 */
    const val END_MIN: Int = 6 * 60 + 30

    /**
     * 静默期的固定答句。**人话 + 给一个下一步**：不解释"家长开启了时段闸"那种管理口径，
     * 孩子听到的是小墨在跟它道晚安。这句要过 [KidsContentGate] 的词表 —— 自己拦自己就是事故。
     */
    const val QUIET_REPLY: String = "现在是睡觉时间啦，小墨也困了，明天早上再一起玩。做个好梦。"

    /**
     * 这一分钟在不在静默窗里。窗跨午夜：`min >= 1290 || min < 390`。
     * 边界口径：21:30 整开始拦，06:30 整放行。
     */
    fun inQuiet(minOfDay: Int): Boolean = minOfDay >= START_MIN || minOfDay < END_MIN

    /** 真钟那一路。宿主不传假钟时走这条 */
    fun isQuietNow(nowMs: Long = System.currentTimeMillis()): Boolean {
        val t = LocalTime.of((nowMs / 3_600_000 % 24).toInt(), ((nowMs / 60_000) % 60).toInt())
        return inQuiet(t.hour * 60 + t.minute)
    }

    /**
     * 亲子人格这轮要不要被静默顶回来。三个条件都成立才拦：
     * ① 家长开着这个闸（[enabled]，App 设置可关）；
     * ② 这一刻真在窗里（[nowQuiet] 由调用方喂 —— 假钟测试就喂假值）；
     * ③ 这轮真是亲子人格（[persona]，null=屏没报页归不进页 → 算助手/守护，不拦）。
     * 返回 null = 不拦，照常走模型；返回字符串 = 答句就用它，不走模型。
     */
    fun replyOrNull(enabled: Boolean, nowQuiet: Boolean, persona: Persona?): String? {
        if (!enabled || !nowQuiet) return null
        return when (persona) {
            Persona.Family, Persona.StoryTeller, Persona.EnglishTutor -> QUIET_REPLY
            else -> null
        }
    }
}
