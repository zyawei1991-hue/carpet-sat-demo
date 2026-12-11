package com.carpet.satdemo.core.vitals

/**
 * 体征台账：每类读数只留最新一条，**不像日志那样攒历史**。
 *
 * 和 [com.carpet.satdemo.core.devices.DeviceBus] 同一条纪律：台账只回答
 * "现在手上有什么体征、各是什么值、哪来的"，趋势/历史属于另一层。
 *
 * 线程约定：SDK 回调线程写、UI 线程读，所以内部用同步块，整份快照一起换。
 */
class VitalStore(
    /** 持久化后端。默认只在内存里；App 层注入 [JsonFileVitalPersistence] 即落本地盘 */
    private val persistence: VitalPersistence = NoopVitalPersistence,
) {

    private val latest = LinkedHashMap<VitalKind, VitalReading>()
    private val listeners = ArrayList<(List<VitalReading>) -> Unit>()

    @Volatile
    private var snapshot: List<VitalReading> = emptyList()

    init {
        // 启动时把上次落库的快照读回台账。坏文件/没文件由 persistence 自己吞成空列表。
        val restored = persistence.load()
        restored.forEach { latest[it.kind] = it }
        if (restored.isNotEmpty()) rebuildLocked()
    }

    fun current(): List<VitalReading> = snapshot

    fun byKind(kind: VitalKind): VitalReading? = snapshot.firstOrNull { it.kind == kind }

    fun subscribe(listener: (List<VitalReading>) -> Unit) {
        synchronized(latest) { listeners += listener }
        listener(snapshot)
    }

    fun unsubscribe(listener: (List<VitalReading>) -> Unit) {
        synchronized(latest) { listeners -= listener }
    }

    /** 登记/覆盖一条读数。kind 相同就是同一条，整条换掉（不做字段合并） */
    fun upsert(reading: VitalReading) {
        synchronized(latest) {
            latest[reading.kind] = reading
            publishLocked()
        }
    }

    /**
     * 批量落一批读数。SDK 一次回调往往同时给心率+血氧，半新半旧的快照会让界面画出
     * "这一秒心率是新的、血氧是上一秒的"——所以整批一起换。
     */
    fun upsertAll(readings: List<VitalReading>) {
        if (readings.isEmpty()) return
        synchronized(latest) {
            readings.forEach { latest[it.kind] = it }
            publishLocked()
        }
    }

    /** 只摘掉某一类（比如戒指断连时先清心率，别的保留） */
    fun remove(kind: VitalKind) {
        synchronized(latest) {
            if (latest.remove(kind) != null) publishLocked()
        }
    }

    fun clear() {
        synchronized(latest) {
            if (latest.isEmpty()) return
            latest.clear()
            publishLocked()
        }
    }

    /** 当前能进模型事实表的读数：只认真源，示意数字一律不进 */
    fun trustworthy(): List<VitalReading> = snapshot.filter { it.source.real }

    private fun publishLocked() {
        rebuildLocked()
        persistence.save(snapshot)
        val shot = snapshot
        listeners.forEach { it(shot) }
    }

    /** 顺序按枚举声明序固定：模型每次看到的字段顺序一致，便于比对 */
    private fun rebuildLocked() {
        snapshot = VitalKind.entries.mapNotNull { latest[it] }
    }
}
