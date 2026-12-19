package com.carpet.satdemo.app

import com.carpet.satdemo.core.link.SosCopy

/**
 * 圆屏 OTA 配对/升级文案的 App 侧唯一口径（与屏侧固件 v0.1.2 的配对中文卡对齐）。
 *
 * 屏侧 v0.1.2 已上配对中文卡 4 条，其中等用户按键时显示的是「确认配对」/「碰屏幕确认配对」。
 * App 侧引导用户时必须点名同一张卡 —— 只说"物理键"会让用户对不上屏上此刻显示的东西，
 * 这正是 12-18 现场"两边都没反应"的由来之一。这里把所有用户可见的 OTA 配对/升级文案收拢到一处，
 * 让「与屏侧对齐」和「红线照旧」两件事都能被单测逐条钉住。
 *
 * 红线照旧（同 [SosCopy]）：升级只是"发出指令、等屏受理"，绝不出现「对方收到 / 已送达 / 已读」
 * 这类把本地动作说成对方已收到的措辞 —— 3s 没回执就是没递到（NOT_DELIVERED），不许冒充。
 */
object OtaCopy {
    /** 屏在等用户短按物理键（此刻屏侧配对卡显示「确认配对」） */
    const val NEED_BUTTON_PRESS = "圆屏显示「确认配对」时，短按圆屏上的物理键完成确认"

    /** 握手超时兜底（保留「确认配对」+「物理键」，12-18 派单口径） */
    const val HANDSHAKE_TIMEOUT =
        "配对超时：屏没有回应。请确认屏已亮并显示「确认配对」，短按屏上物理键后再点一次升级"

    /** 会话重置 —— 英文 counter 改中文「计数」，与屏侧中文卡同口径 */
    const val SESSION_RESET = "会话重置（计数不符或解密失败），重新配对"

    /** 受理失败 PAIRING_REQUIRED：点名屏侧卡 */
    const val PAIRING_REQUIRED = "要重新配对（圆屏显示「确认配对」时短按圆屏上的物理键）"

    /** 已发升级指令、等受理 —— 只说"等受理"，不说"屏已收到" */
    const val AWAITING_RECEIPT = "已发升级指令，等圆屏受理…"

    /** App 侧全部 OTA 用户可见文案（供红线/对齐断言遍历） */
    val ALL = listOf(NEED_BUTTON_PRESS, HANDSHAKE_TIMEOUT, SESSION_RESET, PAIRING_REQUIRED, AWAITING_RECEIPT)
}
