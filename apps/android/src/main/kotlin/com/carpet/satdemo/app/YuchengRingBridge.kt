package com.carpet.satdemo.app

import android.content.Context
import com.carpet.satdemo.core.vitals.VitalBridge
import com.carpet.satdemo.core.vitals.VitalStore
import com.carpet.satdemo.core.vitals.YuchengProtocol
import com.carpet.satdemo.core.vitals.YuchengVitalSource
import com.yucheng.ycbtsdk.Constants
import com.yucheng.ycbtsdk.YCBTClient
import com.yucheng.ycbtsdk.response.BleDataResponse

/**
 * 宇宸 YCBT 戒指 SDK → core 体征链路的**唯一接线处**（TK8）。
 *
 * core 保持纯 JVM、不认识任何 SDK 类（见 [YuchengProtocol]）；aar 只在 App 层出现，
 * 本类就是那条缝：SDK 回调给的是 `HashMap`，这里把它翻译成 [YuchengProtocol.RawRecord]
 * 喂给 [YuchengVitalSource.enqueueAll]，再由 [VitalBridge.sync] 整批落 [VitalStore]
 * （持久化后端由 AppRuntime 注入 [com.carpet.satdemo.core.vitals.JsonFileVitalPersistence]）。
 *
 * 字段名、DATATYPE 映射、回调结构全部照 owner 老工程 `YuchengRingPlugin.java`
 * （`syncHealthType`/`appendHealthRecords`/`getResolvedTime`），不是猜的。SDK 方法签名
 * 经 javap 核实：`BleDataResponse.onDataResponse(int,float,HashMap)`、
 * `YCBTClient.healthHistoryData(int,BleDataResponse)`、`initClient(Context,boolean,boolean)`。
 *
 * 线程约定：SDK 在它自己的线程回调，队列与 Store 都内部同步，所以这里不切主线程；
 * 但**初始化和拉取必须由外部显式调用**（见 [initSdk] / [syncHistory]）——构造本类不碰 SDK，
 * 这样 Robolectric/JVM 单测构造 AppRuntime 时不会加载 aar 里的 native BLE 库。真机 BLE
 * 握手（扫描/连接/订阅实时回调）仍待 owner 戒指实测闭合，本类只覆盖"同步历史数据"
 * 这条已知可做的路。
 */
class YuchengRingBridge(
    private val context: Context,
    /** core 侧队列。由 AppRuntime 持有，和 [store] 是同一条链路的两端 */
    private val source: YuchengVitalSource,
    /** 体征台账。持久化后端由 AppRuntime 注入，本类只负责往里 sync */
    private val store: VitalStore,
    /** 日志出口，接 AppRuntime 的日志，便于工程页看到每一步 */
    private val log: (String) -> Unit = {},
) {

    @Volatile
    private var initialized = false

    /** 初始化 SDK。只做 `initClient`，不扫描不连接——BLE 握手归真机实测那条路 */
    fun initSdk(reconnect: Boolean = true, verboseLog: Boolean = false) {
        if (initialized) return
        YCBTClient.initClient(context.applicationContext, reconnect, verboseLog)
        initialized = true
        log("YCBT SDK 已初始化（reconnect=$reconnect）")
    }

    /**
     * 按类型拉取历史健康数据，一次一个 DATATYPE；回调里把每条 HashMap 翻译成 RawRecord。
     *
     * 映射照 owner 插件 `sdkHealthType`：0→步数/1→睡眠/2→心率/3→血压/4→组合。
     * SDK 每类给的是 `HashMap{data: ArrayList<HashMap>}`，逐条入队；一批收齐后整批 sync，
     * 让 SDK 一轮同时给出的心率+血氧在台账里是同一份快照（VitalBridge 的约定）。
     */
    fun syncHistory(types: List<Int> = listOf(0, 1, 2, 3, 4)) {
        if (!initialized) initSdk()
        types.forEach { coreType ->
            val sdkType = sdkHealthType(coreType) ?: return@forEach
            YCBTClient.healthHistoryData(sdkType, object : BleDataResponse {
                override fun onDataResponse(code: Int, ratio: Float, hashMap: HashMap<*, *>?) {
                    if (code != 0 || hashMap == null) {
                        log("YCBT 拉取 type=$coreType 失败：code=$code")
                        return
                    }
                    val records = mutableListOf<YuchengProtocol.RawRecord>()
                    when (val data = hashMap["data"]) {
                        is List<*> -> data.forEach { item ->
                            if (item is Map<*, *>) records += toRawRecord(coreType, item)
                        }
                        is Map<*, *> -> records += toRawRecord(coreType, data)
                    }
                    if (records.isEmpty()) return
                    source.enqueueAll(records)
                    val landed = VitalBridge.sync(store, source)
                    log("YCBT type=$coreType 入队 ${records.size} 条，落台账 $landed 条")
                }
            })
        }
    }

    /** SDK 返回数量/失败时的兜底日志口，便于现场判断"没读到"还是"拉取失败" */
    fun connectState(): Int = YCBTClient.connectState()

    companion object {
        /** DATATYPE 常量值经 javap 核实，和 owner 插件 sdkHealthType 一致 */
        private fun sdkHealthType(coreType: Int): Int? = when (coreType) {
            YuchengProtocol.TYPE_STEP -> Constants.DATATYPE.Health_HistorySport
            YuchengProtocol.TYPE_SLEEP -> Constants.DATATYPE.Health_HistorySleep
            YuchengProtocol.TYPE_HEART_RATE -> Constants.DATATYPE.Health_HistoryHeart
            YuchengProtocol.TYPE_BLOOD_PRESSURE -> Constants.DATATYPE.Health_HistoryBlood
            YuchengProtocol.TYPE_COMBINED -> Constants.DATATYPE.Health_HistoryAll
            else -> null
        }

        /**
         * HashMap → RawRecord：只做结构搬运，`Map<String,Any?>` 交给 core 的 [YuchengProtocol.parse]
         * 按字段别名解析。SDK 的 key 是 String、值可能是 Number 或数字 String，core 两者都收。
         */
        private fun toRawRecord(coreType: Int, item: Map<*, *>): YuchengProtocol.RawRecord =
            YuchengProtocol.RawRecord(
                type = coreType,
                fields = item.entries
                    .filter { it.key is String }
                    .associate { it.key as String to it.value },
            )
    }
}
