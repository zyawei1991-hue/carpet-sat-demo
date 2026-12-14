package com.carpet.satdemo.core.vitals

/**
 * 宇宸 YCBT 戒指 SDK 的健康数据解析（TK8 白牌戒指的真实协议）。
 *
 * 来源（owner 历史工程，非编造）：
 * - 文档：`digivita-collaboration/miniprogram/API文档-戒指.md` §3.1 数据类型表 + 返回字段表；
 * - 现成实现：`digivita-collaboration/frontend/android/.../YuchengRingPlugin.java`
 *   的 `appendHealthRecords` / `normalizeTimestampSeconds` / `getFirstNumber`。
 *
 * 供应商 SDK 是 `com.yucheng.ycbtsdk`（YCBTClient），回调给的是 HashMap。
 * 这里只认 `Map<String, Any?>`，不 import 任何 SDK 类 —— core 保持纯 JVM、可单测，
 * aar 只活在 App 层。真机到货那天，App 层把 SDK 回调的 HashMap 转成
 * [YuchengRawRecord] 喂给 [YuchengVitalSource]，后面的链路一行不用改。
 *
 * 字段别名、秒/毫秒归一化、相对时间戳基准都照抄现成插件，实测口径一致。
 */
object YuchengProtocol {

    // §3.1 数据类型常量
    const val TYPE_STEP = 0            // 步数（步数/距离/卡路里）
    const val TYPE_SLEEP = 1           // 睡眠
    const val TYPE_HEART_RATE = 2      // 心率
    const val TYPE_BLOOD_PRESSURE = 3  // 血压（收缩/舒张，12-10 拍板已收：拆两个单值 Kind）
    const val TYPE_COMBINED = 4        // 组合数据（体温、血氧、呼吸率、血糖等）

    /** SDK 一条原始记录：type 是 §3.1 的常量，fields 是回调 HashMap */
    data class RawRecord(val type: Int, val fields: Map<String, Any?>)

    /**
     * 把一条 SDK 记录解析成 0..n 条体征读数。
     *
     * 源一律 [VitalSource.Device]（真源），测量时刻取记录自带的时间戳 ——
     * **不用 currentTimeMillis 现场补**：没有可靠测量时刻的读数宁可不要，
     * 也不拿"现在"冒充"测的时候"（那会让昨晚的静息心率被说成现在心率）。
     *
     * 血压（type 3）按 owner 12-10 拍板接：收缩压/舒张压拆成两个单值 [VitalKind]，
     * 一条记录出两条读数、共用同一测量时刻（见 [parseBloodPressure]）。
     */
    fun parse(rec: RawRecord): List<VitalReading> = when (rec.type) {
        TYPE_STEP -> metric(rec, VitalKind.Steps, "step", "sportStep", "stepValue", timeKeys = TIME_KEYS_STEP)
        TYPE_SLEEP -> parseSleep(rec)
        TYPE_HEART_RATE -> metric(rec, VitalKind.HeartRate, "heartRate", "heartValue", timeKeys = TIME_KEYS_HEART)
        TYPE_BLOOD_PRESSURE -> parseBloodPressure(rec)
        TYPE_COMBINED -> parseCombined(rec)
        else -> emptyList() // 5/6/7 等未收类型：不产出，不猜测
    }

    // 时间字段别名（Phase A 补强）：照抄 YuchengRingPlugin.appendHealthRecords 各 case 的
    // getResolvedTime 别名表，真机固件可能只给其一。步数 case0 多一个 sportStartTime，
    // 心率 case2 多一个 heartStartTime —— 12-14 对照老工程补齐，避免真机只给这两键时丢读数。
    private val TIME_KEYS_STEP = arrayOf("startTimeStamp", "startTime", "endTimeStamp", "endTime", "sportStartTime")
    private val TIME_KEYS_HEART = arrayOf("startTimeStamp", "startTime", "endTimeStamp", "endTime", "heartStartTime")

    /**
     * 血压：一条记录拆成收缩压+舒张压两条读数，**共用同一个测量时刻**。
     *
     * 字段别名照 `YuchengRingPlugin.appendHealthRecords` case 3：
     * 收缩 `systolicBloodPressure|bloodSBP|SBPValue`、舒张 `diastolicBloodPressure|bloodDBP|DBPValue`，
     * 时刻 `startTimeStamp|startTime|bloodStartTime`。两压各自 >0 才产出，缺一压就只出另一条，
     * 无可靠时刻则整条丢弃 —— 不把两压写成不同时刻，也不现场补 now。
     */
    private fun parseBloodPressure(rec: RawRecord): List<VitalReading> {
        val at = resolvedTime(rec, "startTimeStamp", "startTime", "bloodStartTime")
        if (at <= 0) return emptyList()
        val out = ArrayList<VitalReading>(2)
        metricOf(rec, VitalKind.SystolicPressure, at, "systolicBloodPressure", "bloodSBP", "SBPValue")
            ?.let { out += it }
        metricOf(rec, VitalKind.DiastolicPressure, at, "diastolicBloodPressure", "bloodDBP", "DBPValue")
            ?.let { out += it }
        return out
    }

    /** 组合数据：一次回调里同时给血氧 + 皮温，整批一起交出去 */
    private fun parseCombined(rec: RawRecord): List<VitalReading> {
        val time = resolvedTime(rec, "startTimeStamp", "startTime")
        val out = ArrayList<VitalReading>()
        metricOf(rec, VitalKind.BloodOxygen, time, "bloodOxygen", "OOValue")?.let { out += it }
        // SDK 的 temperature 是体表温度（摄氏度），归到皮温槽；也兼容拆成整数+小数两字段的固件
        temperatureOf(rec, time)?.let { out += it }
        return out
    }

    /** 睡眠时长：优先 end-start 秒差，退化到深睡+浅睡+REM 三段之和，都转分钟 */
    private fun parseSleep(rec: RawRecord): List<VitalReading> {
        val end = resolvedTime(rec, "endTimeStamp", "endTime")
        val start = resolvedTime(rec, "startTimeStamp", "startTime")
        val minutes = when {
            end > 0 && start > 0 && end > start -> Math.round((end - start) / 60.0).toInt()
            else -> {
                val deep = number(rec, "deepSleepTotal") ?: 0.0
                val light = number(rec, "lightSleepTotal") ?: 0.0
                val rem = number(rec, "rapidEyeMovementTotal") ?: 0.0
                ((deep + light + rem) / 60.0).toInt()
            }
        }
        if (minutes <= 0) return emptyList()
        val at = if (end > 0) end else start
        if (at <= 0) return emptyList()
        return listOf(VitalReading(VitalKind.SleepMinutes, minutes.toDouble(), VitalSource.Device, at * 1000L))
    }

    /** 单字段指标：取第一个 >0 的别名字段，配记录自带时间戳 */
    private fun metric(
        rec: RawRecord,
        kind: VitalKind,
        vararg keys: String,
        timeKeys: Array<String> = DEFAULT_TIME_KEYS,
    ): List<VitalReading> {
        val at = resolvedTime(rec, *timeKeys)
        return metricOf(rec, kind, at, *keys)?.let { listOf(it) } ?: emptyList()
    }

    private val DEFAULT_TIME_KEYS = arrayOf("startTimeStamp", "startTime", "endTimeStamp", "endTime")

    private fun metricOf(rec: RawRecord, kind: VitalKind, seconds: Long, vararg keys: String): VitalReading? {
        val value = keys.firstNotNullOfOrNull { number(rec, it) } ?: return null
        if (value <= 0 || seconds <= 0) return null
        return VitalReading(kind, value, VitalSource.Device, seconds * 1000L)
    }

    private fun temperatureOf(rec: RawRecord, seconds: Long): VitalReading? {
        if (seconds <= 0) return null
        val direct = number(rec, "temperature")
        val value = if (direct != null) direct else {
            val integer = number(rec, "tempIntValue")
            val fraction = number(rec, "tempFloatValue")
            if (integer != null && fraction != null) integer + fraction / 10.0 else null
        }
        if (value == null || value <= 0) return null
        return VitalReading(VitalKind.SkinTemperature, value, VitalSource.Device, seconds * 1000L)
    }

    /** 取第一个别名字段里 >0 的时间戳；没有可靠时刻就返回 0（调用方据此丢弃该读数） */
    private fun resolvedTime(rec: RawRecord, vararg keys: String): Long =
        keys.firstNotNullOfOrNull { t -> timeOf(rec, t).takeIf { it > 0 } } ?: 0L

    private fun timeOf(rec: RawRecord, key: String): Long =
        number(rec, key)?.let { normalizeTimestampSeconds(it.toLong()) } ?: 0L

    /** Number 或数字字符串都收（有的固件把值塞成 String）；NaN/Infinity 两种形态都挡掉 */
    private fun number(rec: RawRecord, key: String): Double? = when (val v = rec.fields[key]) {
        is Number -> v.toDouble().takeIf { !it.isNaN() && !it.isInfinite() }
        is String -> v.trim().toDoubleOrNull()?.takeIf { !it.isNaN() && !it.isInfinite() }
        else -> null
    }

    /** 照抄 YuchengRingPlugin.normalizeTimestampSeconds：秒/毫秒/相对时间归一到秒 */
    private fun normalizeTimestampSeconds(raw: Long): Long = when {
        raw <= 0L -> 0L
        raw > 100_000_000_000L -> raw / 1000L              // 毫秒时间戳
        raw < 946_684_800L -> raw + 946_684_800L           // 2000-01-01 起的相对秒
        else -> raw                                        // 已是 Unix 秒
    }
}
