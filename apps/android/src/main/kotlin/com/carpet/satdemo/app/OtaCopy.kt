package com.carpet.satdemo.app

import com.carpet.satdemo.core.link.SosCopy

/**
 * 圆屏 OTA 配对/升级文案的 App 侧唯一口径。
 *
 * **12-20 更正**：屏侧确认动作为**碰屏**（v0.1.0 英文卡「Confirm pairing / Tap to confirm
 * pairing」，v0.1.2 中文卡「确认配对」/「碰屏幕确认配对」）；12-18 台账所记「Press the
 * boot button / 短按物理键」系当时误记，已被屏侧源码+实时状态推翻。App 侧引导必须按
 * 碰屏口径写，且要兼容用户正卡在 v0.1.0 英文卡上（升上 v0.1.2 的唯一通道就是这次配对，
 * 英文卡这一关躲不掉）。这里把所有用户可见的 OTA 配对/升级文案收拢到一处，
 * 让「与屏侧对齐」和「红线照旧」两件事都能被单测逐条钉住。
 *
 * 红线照旧（同 [SosCopy]）：升级只是"发出指令、等屏受理"，绝不出现「对方收到 / 已送达 / 已读」
 * 这类把本地动作说成对方已收到的措辞 —— 3s 没回执就是没递到（NOT_DELIVERED），不许冒充。
 */
object OtaCopy {
    /** 屏在等用户碰屏确认（新固件显示中文「确认配对」，旧固件英文「Confirm pairing」也算数） */
    const val NEED_BUTTON_PRESS = "圆屏出现配对确认提示时（中文「确认配对」或英文 Confirm pairing），碰一碰圆屏（点按屏幕）完成确认"

    /** 握手超时兜底（12-20 碰屏口径；兼容 v0.1.0 英文卡） */
    const val HANDSHAKE_TIMEOUT =
        "配对超时：屏没有回应。请确认屏已亮并出现配对确认提示（中文「确认配对」或英文 Confirm pairing），碰屏确认后再点一次升级"

    /** 会话重置 —— 英文 counter 改中文「计数」，与屏侧中文卡同口径 */
    const val SESSION_RESET = "会话重置（计数不符或解密失败），重新配对"

    /** 受理失败 PAIRING_REQUIRED：点名屏侧卡（12-20 碰屏口径） */
    const val PAIRING_REQUIRED = "要重新配对（圆屏出现「确认配对」提示时碰屏确认）"

    /** 已发升级指令、等受理 —— 只说"等受理"，不说"屏已收到" */
    const val AWAITING_RECEIPT = "已发升级指令，等圆屏受理…"

    /** App 侧全部 OTA 用户可见文案（供红线/对齐断言遍历） */
    val ALL = listOf(NEED_BUTTON_PRESS, HANDSHAKE_TIMEOUT, SESSION_RESET, PAIRING_REQUIRED, AWAITING_RECEIPT)
}
