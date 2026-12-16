package com.carpet.satdemo.app.ui

import java.util.Calendar

/**
 * 会话式·定时发送命令解析（台账 reczz28dbAZs6PIy，owner 12-16 四项拍板 Q1-Q4）。
 *
 * 首页「它」卡的另一类命令：不是"现在就发"，而是"到某点再发"。本文件只做**纯解析**——
 * 一句人话 → 结构化的[ScheduleDraft]（几点、哪天、发什么）。不碰 Android / Room / 网络，
 * 到点换算[dueAtMs]也只依赖注入的 nowMs，单测可直接量。
 *
 * 分工（和第一批 [ChatSendRouter] 对齐）：
 * - 本类认"带明确时刻的发送命令"（如"明天9点发：报平安"）；**没有时刻的普通发送**
 *   仍走 [ChatSendRouter]，避免把第一批那颗「发条报平安」Chip 误吃成定时。
 * - 到点触发 / 补发 / 错过判档在 app 层 ScheduleTicker（另一层），这里不碰。
 *
 * 文案全部过红线：只说"已定时 / 延迟补发 / 错过定时 / 未发"，绝不说"已送达 / 对方收到"——
 * 一条排定的消息在到点之前什么都没发出去，把它说成"发了"就是替平台认领。
 */
internal enum class ScheduleDay { Today, Tomorrow }

/** 一条解析出来的定时草稿。hour/minute 是用户说的本地钟点，day 是今天还是明天 */
internal data class ScheduleDraft(
    val hour: Int,
    val minute: Int,
    val day: ScheduleDay,
    /** 真正要发的正文（去掉命令壳和分隔符） */
    val text: String,
)

internal object ChatScheduleRouter {
    /** 先认发送动作。取句子里**最早**出现的那个词，避免"发条消息"被"发"抢先截短 */
    private val SEND_HINTS = listOf("发条消息", "发一条消息", "发消息", "发一条", "发一句", "推送消息", "转告", "发")

    /** 时刻：`9点` / `9点30分` / `9:30` / `21:05`。没有时刻就不是定时命令 */
    private val TIME_RE = Regex("""(\d{1,2})\s*(?::|点|时)\s*(\d{1,2})?\s*分?""")

    /**
     * 解析一句输入。返回 null = 不是定时命令（交给 [ChatSendRouter]）。
     * 必须同时满足：有合法时刻 + 时刻之后有发送动作 + 动作之后有非空正文。
     */
    fun parse(input: String): ScheduleDraft? {
        val text = input.trim()
        if (text.isEmpty()) return null

        val day = if (text.contains("明天") || text.contains("明日")) ScheduleDay.Tomorrow else ScheduleDay.Today

        val m = TIME_RE.find(text) ?: return null
        val hour = m.groupValues[1].toIntOrNull() ?: return null
        val minute = m.groupValues[2].ifEmpty { "0" }.toIntOrNull() ?: return null
        if (hour !in 0..23 || minute !in 0..59) return null

        // 正文必须在时刻之后，且由发送动作引出——防止"我9点吃的饭"这类被当成定时
        val after = text.substring(m.range.last + 1)
        var sendIdx = -1
        var sendLen = 0
        for (hint in SEND_HINTS) {
            val at = after.indexOf(hint)
            if (at >= 0 && (sendIdx < 0 || at < sendIdx)) {
                sendIdx = at
                sendLen = hint.length
            }
        }
        if (sendIdx < 0) return null

        val payload = after.substring(sendIdx + sendLen)
            .trim()
            .removePrefix("：").removePrefix(":").removePrefix("，").removePrefix(",")
            .trim()
        if (payload.isEmpty()) return null

        return ScheduleDraft(hour, minute, day, payload)
    }

    /**
     * 把[草稿]换算成绝对毫秒。以 nowMs 为"现在"（注入式，单测可塞假钟）。
     * 今天/没写天的命令取"最近的将来"：时刻已过就顺延到明天，不给一个立刻过期的定时。
     */
    fun dueAtMs(draft: ScheduleDraft, nowMs: Long): Long {
        val cal = Calendar.getInstance()
        cal.timeInMillis = nowMs
        cal.set(Calendar.HOUR_OF_DAY, draft.hour)
        cal.set(Calendar.MINUTE, draft.minute)
        cal.set(Calendar.SECOND, 0)
        cal.set(Calendar.MILLISECOND, 0)
        if (draft.day == ScheduleDay.Tomorrow) {
            cal.add(Calendar.DAY_OF_YEAR, 1)
        } else if (cal.timeInMillis <= nowMs) {
            cal.add(Calendar.DAY_OF_YEAR, 1)
        }
        return cal.timeInMillis
    }

    /** HH:mm，日历用默认时区；文案测试不断言具体时刻，只断言不含红线词 */
    fun clockOf(atMs: Long): String {
        val cal = Calendar.getInstance()
        cal.timeInMillis = atMs
        return "%02d:%02d".format(cal.get(Calendar.HOUR_OF_DAY), cal.get(Calendar.MINUTE))
    }

    /** 排定时那一句：明确说"已定时"，不说"已发送"——到点前一条都没发出去 */
    fun scheduledLine(text: String, dueAtMs: Long): String = "已定时 ${clockOf(dueAtMs)} 发（经卫星）· $text"

    /** 短逾期照发的注记：把真实原定时刻摆出来，不伪装准点 */
    fun lateNote(dueAtMs: Long): String = "延迟补发（原定 ${clockOf(dueAtMs)}）"

    /** 长逾期标 Missed 的那一句：明说未发，把决定权交回用户 */
    fun missedLine(dueAtMs: Long): String = "错过定时 ${clockOf(dueAtMs)}（未发）"

    /** Missed 项给用户的一对动作 */
    val missedActions: Pair<String, String> = "现在补发" to "取消"

    /**
     * Q2 拍板要求写进产品口径的一句：定时只在 App 活着时准点，被杀后按宽限窗补判，
     * 不承诺系统级闹钟。清单/入口处展示，别让用户以为是系统闹钟。
     */
    val productNote: String = "定时只在 App 活着时准点，被杀后按宽限窗补判——不承诺系统级闹钟"
}
