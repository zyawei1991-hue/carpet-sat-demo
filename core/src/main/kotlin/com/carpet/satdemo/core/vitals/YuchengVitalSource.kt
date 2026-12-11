package com.carpet.satdemo.core.vitals

import java.util.ArrayDeque

/**
 * 宇宸戒指 SDK 到 [VitalSourcePort] 的桥。
 *
 * 这是前两批"真机到货只需换一个 Port 实现"承诺的兑现，而且换的是**真实协议**实现
 * （不是 mock）：App 层在 YCBT 回调里把 HashMap 转成 [YuchengProtocol.RawRecord]
 * 调 [enqueue]，本类按真实协议解析后交给 [VitalBridge] 落台账。
 *
 * 线程约定：SDK 回调线程 enqueue，App 主线程的同步循环 read —— 内部用同步队列。
 * 队列攒的是**原始记录**，解析放在 read 这一刻：保证每次读到的是最新协议口径，
 * 也避免解析异常污染回调线程。
 */
class YuchengVitalSource : VitalSourcePort {

    override val label: String = "YCBT 戒指 SDK"

    private val pending = ArrayDeque<YuchengProtocol.RawRecord>()

    /** App 层 SDK 回调入口：把一条健康记录排队等解析 */
    fun enqueue(rec: YuchengProtocol.RawRecord) {
        synchronized(pending) { pending.addLast(rec) }
    }

    /** 批量入队（SDK 一次同步往往返回一整段历史） */
    fun enqueueAll(recs: List<YuchengProtocol.RawRecord>) {
        if (recs.isEmpty()) return
        synchronized(pending) { pending.addAll(recs) }
    }

    /** 取走当前所有排队记录并解析。空队列=没读到，不是 0 */
    override fun read(): List<VitalReading> {
        val batch = synchronized(pending) {
            if (pending.isEmpty()) return emptyList()
            pending.toList().also { pending.clear() }
        }
        return batch.flatMap { YuchengProtocol.parse(it) }
    }

    fun pendingCount(): Int = synchronized(pending) { pending.size }
}
