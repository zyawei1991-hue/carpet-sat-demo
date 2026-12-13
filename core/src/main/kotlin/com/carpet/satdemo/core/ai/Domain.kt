package com.carpet.satdemo.core.ai

/**
 * 车 · 家 · 生活 —— **域是 [`TurnScene`] 的一个纯函数投影，不是新事实**（`docs/TWIN-DOMAIN-IA-2026-12-13.md` §2/§8 批 0）。
 *
 * 为什么只投影、不另存一份：人格道那条 `TurnScene` 已经由 [SceneRecognizer.decide] 每轮算出来了
 * （词表 + 三道兜底闸 + 3 轮滞回），域再落一次盘就是同一件事存两处，早晚对不上。
 * 所以批 0 **不建表、不写盘、不加列**（记忆契约里 `domains` 也定了批 A 不进信封）。
 *
 * 映射口径照方案 §2 那张表逐行抄，**不新发明分类**：
 * 车 = `vehicle`；家 = `family` + `story` + `english`（陪孩子和家人说话的都算这一域）；
 * 生活 = `assistant` 与归不进任何页的 `null`（AUTO 兜底）。
 */
enum class Domain(
    /** 界面上的字，2 字以内（方案 §9-1 定案：就叫车/家/生活，与对话 chip 的 4 字口径不冲突） */
    val label: String,
    /** 这一域的分身"是谁"——给卡副标题和日志用，不参与路由 */
    val role: String,
) {
    CAR("车", "替我看着车"),
    HOME("家", "陪孩子和家人"),
    LIFE("生活", "替你接话、记着你说过的事"),
    ;

    companion object {

        /** 一句话（一轮）落在哪个域。null = 归不进任何页，按方案落进生活域兜底 */
        fun of(scene: TurnScene?): Domain = when (scene) {
            TurnScene.vehicle -> CAR
            TurnScene.family, TurnScene.story, TurnScene.english -> HOME
            TurnScene.assistant, null -> LIFE
        }

        /**
         * 这一轮是不是**孩子会在听**的域。三条回归红线之一「儿童域不上行」的判据入口：
         * 出网与摘要相关的开关在遇到 true 时一律取严（家域里有 kids 人格道和讲故事道）。
         */
        fun isKidsFacing(scene: TurnScene?): Boolean =
            of(scene) == HOME && scene != TurnScene.english
    }
}
