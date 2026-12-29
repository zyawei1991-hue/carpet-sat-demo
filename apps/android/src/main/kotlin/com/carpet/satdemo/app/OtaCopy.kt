package com.carpet.satdemo.app

import com.carpet.satdemo.core.link.SosCopy

/**
 * 圆屏 OTA 配对/升级文案的 App 侧唯一口径。
 *
 * **12-20 二次更正（终版口径，屏侧按 1.75 屏源码 waveshare_s3_175c 实核）**：车屏没有
 * 触摸确认（无 touch_talk），**唯一确认输入 = 短按 BOOT 物理键（GPIO0，即开机键/talk 键）**：
 * 按键 → app_confirm_pairing_press → 发 pairing_confirmed。配对大卡真实文案：v0.1.0 英文
 * 「Pair with Muse app / Press button / Press the boot button」；v0.1.2 中文
 * 「和 Muse 应用配对 / 按开机键 / 按 boot 键」——「Confirm pairing / 确认配对」只是菜单状态名，
 * **从不出现在配对大卡上**。今早「碰屏确认」系看岔分支的误报，12-18「短按物理键」原始口径
 * 反而是对的。这里把所有用户可见的 OTA 配对/升级文案收拢到一处，
 * 让「与屏侧对齐」和「红线照旧」两件事都能被单测逐条钉住。
 *
 * 红线照旧（同 [SosCopy]）：升级只是"发出指令、等屏受理"，绝不出现「对方收到 / 已送达 / 已读」
 * 这类把本地动作说成对方已收到的措辞 —— 3s 没回执就是没递到（NOT_DELIVERED），不许冒充。
 */
object OtaCopy {
    /** 屏在等用户按键：配对卡上屏（旧屏英文 Press the boot button，新屏中文 按 boot 键）后短按 BOOT */
    const val NEED_BUTTON_PRESS = "圆屏弹出配对卡后（旧版英文 Press the boot button，新版中文按 boot 键），短按圆屏开机键（BOOT）确认"

    /** 握手超时兜底（12-20 终版口径：BOOT 键；注意 App 等窗已拉齐 120s，与屏一致） */
    const val HANDSHAKE_TIMEOUT =
        "配对超时：屏没有回应。请确认屏已亮并弹出配对卡（旧版英文 Press the boot button，新版中文按 boot 键），短按圆屏开机键（BOOT）后再点一次升级"

    /** 会话重置 —— 英文 counter 改中文「计数」，与屏侧中文卡同口径 */
    const val SESSION_RESET = "会话重置（计数不符或解密失败），重新配对"

    /** 受理失败 PAIRING_REQUIRED：点名屏侧卡（12-20 终版 BOOT 键口径） */
    const val PAIRING_REQUIRED = "要重新配对（圆屏弹出配对卡后短按开机键 BOOT）"

    /** 12-29 批二④：屏回 confirm_required 时点名「按 BOOT 键确认升级」 */
    const val CONFIRM_REQUIRED =
        "请在圆屏上按开机键（BOOT）确认升级（旧版英文卡 Press the boot button，新版中文卡按 boot 键）"

    /** 12-29 批二④：error_operation_in_progress 的显性文案，不再只写「圆屏正忙」 */
    const val OPERATION_IN_PROGRESS = "圆屏正忙（另一个操作还在进行），稍后再点重试"

    /** 已发升级指令、等受理 —— 只说"等受理"，不说"屏已收到" */
    const val AWAITING_RECEIPT = "已发升级指令，等圆屏受理…"

    /** App 侧全部 OTA 用户可见文案（供红线/对齐断言遍历） */
    val ALL = listOf(
        NEED_BUTTON_PRESS, HANDSHAKE_TIMEOUT, SESSION_RESET,
        PAIRING_REQUIRED, CONFIRM_REQUIRED, OPERATION_IN_PROGRESS, AWAITING_RECEIPT,
    )
}
