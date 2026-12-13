package com.carpet.satdemo.core.ai

import com.carpet.satdemo.core.memory.MemoryKind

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

        /**
         * **L3 画像条目的域归属**（批 B 家底页的分组口径，`docs/TWIN-MEMORY-IA-2026-12-13.md` §4/§9：
         * 画像按域展示与检索，但**一条事实只有一行、多域引用不复制**）。
         *
         * 依旧是读取侧投影，**没有 `domains` 列**（批 A 定的那条在批 B 仍然成立：加一列等于多开一个上行面）。
         * 分类照方案 §2 那张表，不新发明：车的归车，家里人的归家，其余（车主自己的称呼、口味、常去、提醒）归生活。
         * `TURN` / `FACT_SUMMARY` 不是画像字段，落进兜底的生活域 —— 这个函数只该对 L3 的六个 kind 调。
         */
        fun ofProfileKind(kind: MemoryKind): Domain = when (kind) {
            MemoryKind.VEHICLE_HABIT -> CAR
            MemoryKind.FAMILY_ADDRESS -> HOME
            else -> LIFE
        }
    }
}
