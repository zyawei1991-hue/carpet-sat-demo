package com.carpet.satdemo.core.vitals

import com.carpet.satdemo.core.devices.DeviceLink

/**
 * Port 适配层：把 [VitalSourcePort] 读到的东西搬进 [VitalStore]。
 *
 * 这是 SDK / BLE 两条路线共用的那一小块"缝"：真机到货后只需实现一个新的
 * VitalSourcePort（SDK 回调式或 BLE 轮询式），经这里落台账即可 —— 台账、事实表、
 * RCS 记法、UI 数据契约全都不用改，也不认识 TK8 这个字。
 *
 * 协议无关是硬约束：这里不碰 UUID、不碰帧格式、不认识任何厂商。
 */
object VitalBridge {

    /**
     * 同步一轮，返回本轮落库的条数（0 = 这一轮没读到）。
     *
     * 空列表是"没读到"，**不是 0、也不是断连**：
     * - 不清台账：清了界面会闪，且"断连"的语义属于 [DeviceLink]，不归这里管；
     * - 不当成 0 喂给模型：心率 0 bpm 是错误读数，不是"没有心率"。
     *
     * 整批一次 [VitalStore.upsertAll]，避免 SDK 一轮同时给心率+血氧时出现
     * "心率是新的、血氧是上一轮"的半新半旧快照。
     *
     * 来源与测量时刻由 [VitalReading] 自己带（真源闸在 [VitalSource]），
     * 这里不盖章、不补时间、不把 Stub 洗成 Device —— Stub 可以进台账给 UI 打角标，
     * 但永远进不了发给模型的正文（由 [VitalStore.trustworthy] / [VitalContextNotation] 把关）。
     */
    fun sync(store: VitalStore, source: VitalSourcePort): Int {
        val readings = source.read()
        if (readings.isEmpty()) return 0
        store.upsertAll(readings)
        return readings.size
    }
}
