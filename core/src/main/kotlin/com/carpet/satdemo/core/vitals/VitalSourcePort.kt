package com.carpet.satdemo.core.vitals

/**
 * 体征来源的协议无关接口 —— SDK 适配器和 BLE 适配器将来各自实现这一层，
 * core 其余部分（台账、事实表记法、UI）不认识 TK8，也不认识任何 UUID。
 *
 * 为什么先立接口、后接真机：调研结论里唯一的硬阻塞是"白牌 TK8 型号碎片化，
 * 协议/SDK 随供应商而变"。把缝留在这里，等 owner 给到具体供应商文档那天，
 * 只需要新增一个实现，不动台账、不动事实表、不动单测的判据。
 *
 * **绝不许在没文档时编一个 UUID 表冒充实现** —— 那正是调研阶段的红线。
 */
interface VitalSourcePort {

    /** 给用户看的来源名，进台账 detail（"TK8 SDK"/"BLE 直连"这类，由实现方给） */
    val label: String

    /**
     * 取当前读数。**空列表 = 这一轮没读到，不是读数为 0** ——
     * 心率 0 bpm 是错误读数，不是"没有心率"。调用方据此让卡片显示"未接"，
     * 而不是把 0 当真值喂给模型。
     */
    fun read(): List<VitalReading>
}

/**
 * 没接硬件时的空实现：如实说"没有这个源"，一次读数都不给。
 *
 * 它存在的意义是让 App 侧无论硬件到没到都能用同一个接口跑 —— 到货前台账上
 * Wearable 那行是 Absent（不渲染），而不是画一排 72bpm 的假数。
 */
object AbsentVitalSource : VitalSourcePort {
    override val label: String = "未接戒指"
    override fun read(): List<VitalReading> = emptyList()
}
