package com.carpet.satdemo.core.vitals

import kotlinx.serialization.Serializable

/**
 * 一条体征读数是**哪来的**。
 *
 * 这一档照抄车况 [com.carpet.satdemo.core.vehicle.ValueSource] 的规矩：真源/示意分开，
 * 由数据自己说，不由 `demo_mode` 那种总开关说。体征比车况更敏感 —— 健康那条红线是
 * 「只做咨询、不碰医疗、数据留本地」，所以进模型事实表的口径比车况还严：只有
 * [Device] 真读到的才准进，示意数字永远不许被当成测出来的。
 */
enum class VitalSource(val real: Boolean, val badge: String?) {
    /** 戒指 SDK / BLE 真读到的。没接硬件之前这一档不会出现 */
    Device(true, null),

    /** 用户自己填的。它没被测过，但它是问出来的，和示意不是一回事 */
    User(true, "你填的"),

    /** 演示编的值。**真实戒指接入之前不许把它洗成 Device** */
    Stub(false, "示意数字 · 未接戒指"),
}

/**
 * 体征字段。第一批只定义戒指确实会出、且我们讲得清单位的五类。
 *
 * 单位钉在枚举上，不让每个读数自己带 —— 同一个心率先被写成 bpm、后被写成「次/分」，
 * 到事实表里就是两只嘴。`rcs` 是 RCS 记法里的短键（见 [VitalContextNotation]）。
 */
enum class VitalKind(val label: String, val unit: String, val rcs: String) {
    HeartRate("心率", "bpm", "hr"),
    BloodOxygen("血氧", "%", "spo2"),
    Steps("步数", "步", "steps"),
    SleepMinutes("睡眠", "分钟", "sleep"),
    SkinTemperature("皮温", "℃", "temp"),
    /**
     * 血压（YCBT type3/type4）：收缩压与舒张压按 owner 12-10 拍板拆成两个**单值** Kind，
     * 共用同一条记录里的测量时刻。不做复合值：`VitalReading.value` 是单值 Double，
     * 塞一对值会连带改序列化、事实表、RCS 记法和卡片契约；拆开则整条链路一行不动。
     */
    SystolicPressure("收缩压", "mmHg", "sbp"),
    DiastolicPressure("舒张压", "mmHg", "dbp"),
}

/**
 * 一条体征读数。
 *
 * [takenAtMs] 必须是**测量那一刻**的钟，不许用 `System.currentTimeMillis()` 现场补一个 ——
 * 体征比车况更吃新鲜度：昨晚的静息心率今早拿去说「你现在心率偏低」是误导。
 */
@Serializable
data class VitalReading(
    val kind: VitalKind,
    val value: Double,
    val source: VitalSource,
    val takenAtMs: Long,
)
