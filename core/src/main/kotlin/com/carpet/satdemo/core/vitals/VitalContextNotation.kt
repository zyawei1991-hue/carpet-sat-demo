package com.carpet.satdemo.core.vitals

/**
 * RCS 记法（Real-time Context Standard）：把非词上下文挂在用户那句话头部，
 * 链上任何模型都能读到，不必为心率/血氧单开一条 frame t。
 *
 * 只借记法，不搬 `pipecat-tone` 那两个模型（见调研 PIPECAT-EVAL §7.5）。
 * 记法形状照它给的示例：`([emotion angry=0.81]) Where's my order?` → 这里写成
 * `([vital hr=72,spo2=98])`，接在问句前面一起送进模型。
 *
 * **硬闸**：只收 [VitalSource.real] 的读数。示意数字（Stub）就算塞进 store 也进不了
 * 发给模型的正文 —— 没有真源就不写这一段，而不是写一句"体征未知"占一行。
 */
object VitalContextNotation {

    /** 一条读数在记法里的字面。整数量不带 `.0`（模型照念 412.0 是台架味） */
    private fun valueText(r: VitalReading): String =
        if (r.value == r.value.toLong().toDouble()) r.value.toLong().toString()
        else "%.1f".format(r.value)

    /**
     * 把读数拼成 `([vital hr=72,spo2=98])`；没有真源时返回空串。
     *
     * [maxAgeMs] 是新鲜度上限：比这还老的读数不进正文（不能拿昨晚的静息心率
     * 说"你现在心率偏低"）。传 `null` 表示由调用方自己管新鲜度。
     */
    fun prefix(
        readings: List<VitalReading>,
        nowMs: Long? = null,
        maxAgeMs: Long? = null,
    ): String {
        val usable = readings.filter { it.source.real }
            .filter { r -> nowMs == null || maxAgeMs == null || nowMs - r.takenAtMs <= maxAgeMs }
            .distinctBy { it.kind } // 同一字段只留一条，store 已保证；这里防住手拼的 list
        if (usable.isEmpty()) return ""
        // 顺序按枚举声明序，和 store 的快照一致，便于比对
        val body = VitalKind.entries
            .mapNotNull { kind -> usable.firstOrNull { it.kind == kind } }
            .joinToString(",") { "${it.kind.rcs}=${valueText(it)}" }
        return "([vital $body])"
    }

    /**
     * 把记法接到问句前面；没有真源时原样返回问句（不多加一个空括号）。
     */
    fun prepend(question: String, readings: List<VitalReading>, nowMs: Long? = null, maxAgeMs: Long? = null): String {
        val p = prefix(readings, nowMs, maxAgeMs)
        return if (p.isEmpty()) question else "$p $question"
    }
}
