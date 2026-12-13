package com.carpet.satdemo.app

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import java.io.File
import com.carpet.satdemo.app.ui.PrivacyTier
import com.carpet.satdemo.core.maint.Criteria
import com.carpet.satdemo.core.maint.MaintEngine
import com.carpet.satdemo.core.maint.Param
import com.carpet.satdemo.core.maint.Suggestion
import com.carpet.satdemo.core.maint.WorkItem
import com.carpet.satdemo.core.maint.WorkOrder
import com.carpet.satdemo.core.vehicle.Reading
import com.carpet.satdemo.core.vehicle.ReadingBoard
import com.carpet.satdemo.core.vehicle.ReadingKey
import com.carpet.satdemo.core.vehicle.TIRE_KEYS
import com.carpet.satdemo.core.vehicle.ValueSource
import java.time.LocalDate
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking

/**
 * 车况养护推荐在手机上的那一半：读数从哪来、判据填了什么、勾了哪几项。
 *
 * **规则引擎在 `:core`，这一层只负责喂它**。喂进去的假数据全部打 `Stub`，
 * 真数据（额度、车主填的）打各自的档 —— 界面上那个标是这么来的，不是画上去的。
 *
 * 配置落盘走 DataStore（APP-OPENSOURCE-BASICS.md §2，THIRD-PARTY.md 有记账）。
 * DataStore 本来是异步的，但这一层的调用方全是同步口（Compose 卡片、[board] 拼帧），
 * 所以对外仍保持同步 getter：**构造时一次性把值读进内存**，getter 读的是这份快照，
 * setter 写完立刻更新快照再用 [runBlocking] 等落盘 —— 一次写一个 int/bool，
 * 换来"getter 读到的永远是最新值"这条不变式。
 */
class MaintStore(private val dataStore: DataStore<Preferences>) {

    /** 构造时同步读一次 DataStore。文件很小（5 个键），主线程一次 <1ms，跟 Room 回灌同口径 */
    private val saved: MutableMap<Preferences.Key<*>, Any> = runCatching {
        runBlocking { dataStore.data.first() }.asMap()
    }.getOrDefault(emptyMap()).toMutableMap()

    private fun int(key: Preferences.Key<Int>, fallback: Int) = saved[key] as? Int ?: fallback
    private fun bool(key: Preferences.Key<Boolean>, fallback: Boolean) = saved[key] as? Boolean ?: fallback
    /** 手填项**没有默认值**：没填过就是 null，由 [board] 决定这一条退回桩值还是整条不出现 */
    private fun intOrNull(key: Preferences.Key<Int>) = saved[key] as? Int
    private fun long(key: Preferences.Key<Long>, fallback: Long) = saved[key] as? Long ?: fallback

    private fun <T> write(key: Preferences.Key<T>, value: T) {
        saved[key] = value as Any
        runCatching { runBlocking { dataStore.edit { it[key] = value } } }
    }

    private fun remove(key: Preferences.Key<*>) {
        saved.remove(key)
        runCatching { runBlocking { dataStore.edit { it.remove(key) } } }
    }

    /** 判据表。第一版全是示意值，那两个「未接手册」的标会一路跟着它们 */
    val criteria = Criteria(
        tireNominal = Param(2.5, ValueSource.Nominal),
        tireDrop = Param(0.2, ValueSource.Nominal),
        serviceEveryKm = Param(10_000.0, ValueSource.Manual),
        serviceEveryDays = Param(365.0, ValueSource.Manual),
        filterEveryDays = Param(365.0, ValueSource.Manual),
        idleDays = Param(7.0, ValueSource.Manual),
        quotaRemainRatio = Param(0.20, ValueSource.Chosen),
    )

    private val _selected = MutableStateFlow<Set<Int>>(emptySet())
    val selected: StateFlow<Set<Int>> = _selected

    /**
     * 手填项每变更一次翻一格。
     *
     * DataStore 那份快照是**同步 getter**（见类注释），Compose 订阅不到它，填完数字卡片那段文案
     * 会停在旧值上。[selected] 走的是同一条做法：内存里那份是真源，flow 只负责通知界面重算。
     */
    private val _manualTick = MutableStateFlow(0)
    val manualTick: StateFlow<Int> = _manualTick

    fun toggle(code: Int) {
        _selected.value = _selected.value.toMutableSet().let {
            if (!it.remove(code)) it.add(code)
            it
        }
    }

    fun clearSelected() {
        _selected.value = emptySet()
    }

    /** 车主填的那几项。没有车厂接口时，"能填的输入框"比"假装接了 API"诚实 */
    fun lastServiceKm(): Int = int(KEY_LAST_SERVICE_KM, 13_600)
    fun lastServiceDays(): Int = int(KEY_LAST_SERVICE_DAYS, 210)
    fun filterDays(): Int = int(KEY_FILTER_DAYS, 400)
    fun hasKit(): Boolean = bool(KEY_HAS_KIT, false)
    fun hasChild(): Boolean = bool(KEY_HAS_CHILD, false)

    fun setLastServiceKm(v: Int) = write(KEY_LAST_SERVICE_KM, v)
    fun setLastServiceDays(v: Int) = write(KEY_LAST_SERVICE_DAYS, v)
    fun setFilterDays(v: Int) = write(KEY_FILTER_DAYS, v)
    fun setHasKit(v: Boolean) = write(KEY_HAS_KIT, v)
    fun setHasChild(v: Boolean) = write(KEY_HAS_CHILD, v)

    /**
     * —— 车况卡的手填项（工单 `reczz28damGo0XkI`）——
     *
     * 前装车数据开放范围还没谈定（`docs/APP产品架构.md` §11 P2 那条），而评估稿
     * （`docs/DIGITAL-KEY-EVAL-2026-11-25.md` §1）已经称清合作方给的是**区间里程**、油量只在带油感线的
     * 特定型号上有、**胎压接口根本没有**。所以这三项的手填不是临时占位，是长期路径：
     * 没接口时车主照仪表盘抄一次，卡上那条就从「示意数字」变成「你填的」。
     *
     * **口径三条，测试钉着**：
     * ① 逐项覆盖，不是整张卡接管 —— 只填了里程，油量/胎压照旧打桩标；
     * ② 带上填写时刻，不许用 `System.currentTimeMillis()` 现场补一个"刚读到"的时间
     *    （`Reading.takenAtMs` 的注释就是这么要求的，界面上那句「填于 N 天前」是它的出处）；
     * ③ **剩余续航不开放手填** —— 只有车厂云那条路是真的，让车主填一个续航数等于我们
     *    自己编一个再让他信。所以这里没有 `setRange`，桩值就是桩值。
     */
    fun odometerKm(): Int? = intOrNull(KEY_ODO_KM)
    fun odometerAtMs(): Long = long(KEY_ODO_AT, 0L)
    fun fuelQuarter(): Int? = intOrNull(KEY_FUEL_Q)?.takeIf { it in 0..4 }
    fun fuelAtMs(): Long = long(KEY_FUEL_AT, 0L)

    /** 一只轮的标定值，单位 0.1 bar（填 25 = 2.5 bar）。**输入框里没有小数点，是因为这个框只收整数** */
    fun tireDeci(key: ReadingKey): Int? = if (key.isTire) intOrNull(tireKey(key)) else null
    fun tireAtMs(): Long = long(KEY_TIRE_AT, 0L)

    /** 四项里填了几项（里程 1 + 油量 1 + 胎压最多 4）。折叠标题后面那句「已填 n 项」 */
    fun manualFilledCount(): Int {
        var n = 0
        if (odometerKm() != null) n++
        if (fuelQuarter() != null) n++
        n += TIRE_KEYS.count { tireDeci(it) != null }
        return n
    }

    /**
     * 里程钳在工单编码装得下的范围里（`WorkOrder.MAX_ODO`）。
     * 不钳的话车主填 7 位数，界面照常显示，直到点「生成保养单」才当场抛 —— 那是把校验放在最晚的一刻。
     */
    fun setOdometerKm(v: Int) {
        write(KEY_ODO_KM, v.coerceIn(0, MAX_ODO_KM))
        write(KEY_ODO_AT, System.currentTimeMillis())
        _manualTick.value += 1
    }

    /** 油量按四格填（0=见底，4=满箱）。存格数不存小数：车主在加油站看到的是表针刻度 */
    fun setFuelQuarter(q: Int) {
        write(KEY_FUEL_Q, q.coerceIn(0, 4))
        write(KEY_FUEL_AT, System.currentTimeMillis())
        _manualTick.value += 1
    }

    fun setTireDeci(key: ReadingKey, deci: Int) {
        if (!key.isTire) return
        write(tireKey(key), deci.coerceIn(0, 99))
        write(KEY_TIRE_AT, System.currentTimeMillis())
        _manualTick.value += 1
    }

    /** 「都改回示意」：一次清空五项手填读数，回到全桩的样子（演示现场填错了要用它复位） */
    fun clearManualReadings() {
        listOf<Preferences.Key<*>>(
            KEY_ODO_KM, KEY_ODO_AT, KEY_FUEL_Q, KEY_FUEL_AT, KEY_TIRE_AT,
            KEY_TIRE_FL, KEY_TIRE_FR, KEY_TIRE_RL, KEY_TIRE_RR,
        ).forEach { remove(it) }
        _manualTick.value += 1
    }

    private fun tireKey(key: ReadingKey) = when (key) {
        ReadingKey.TireFl -> KEY_TIRE_FL
        ReadingKey.TireFr -> KEY_TIRE_FR
        ReadingKey.TireRl -> KEY_TIRE_RL
        ReadingKey.TireRr -> KEY_TIRE_RR
        else -> KEY_TIRE_FL
    }

    /**
     * 组一帧车况。
     *
     * 车辆总线没接，所以续航/油量/胎压/里程是 `Stub`；额度是终端型号报上来的，
     * 接了真卡才是 `Device`；车主填的那几项本来就是 `User`。
     * **缺读数的规则整条不出现**，所以这里不给任何默认值兜底。
     *
     * 手填项**逐条顶掉对应的桩**（[manualFilledCount] 那几条），没填的照旧打桩标 ——
     * 打的是哪个档由这条读数自己说，卡片那个「示意数据」标是这么算出来的。
     */
    fun board(quotaWaiting: Int?, quotaCapacity: Int?, quotaReal: Boolean): ReadingBoard {
        val now = System.currentTimeMillis()
        val src = if (quotaReal) ValueSource.Device else ValueSource.Stub
        val odo = odometerKm()
        val fuel = fuelQuarter()
        val r = mutableListOf(
            Reading(ReadingKey.RangeKm, 412.0, ValueSource.Stub, now),
            manualOr(fuel?.let { it / 4.0 }, ReadingKey.FuelFraction, 0.75, fuelAtMs(), now),
            manualOr(odo?.toDouble(), ReadingKey.OdometerKm, DEFAULT_ODOMETER_KM.toDouble(), odometerAtMs(), now),
            Reading(ReadingKey.IdleDays, 9.0, ValueSource.Observed, now),
            Reading(ReadingKey.LastServiceKm, lastServiceKm().toDouble(), ValueSource.User, now),
            Reading(ReadingKey.LastServiceDays, lastServiceDays().toDouble(), ValueSource.User, now),
            Reading(ReadingKey.FilterDays, filterDays().toDouble(), ValueSource.User, now),
            Reading(ReadingKey.HasFirstAidKit, if (hasKit()) 1.0 else 0.0, ValueSource.User, now),
            Reading(ReadingKey.HasChild, if (hasChild()) 1.0 else 0.0, ValueSource.User, now),
        )
        val stubTires = listOf(2.4, 2.4, 2.3, 2.5)
        TIRE_KEYS.forEachIndexed { i, key -> r += manualOr(tireDeci(key)?.let { it / 10.0 }, key, stubTires[i], tireAtMs(), now) }
        if (quotaCapacity != null && quotaCapacity > 0) {
            r += Reading(ReadingKey.QuotaCapacity, quotaCapacity.toDouble(), src, now)
            r += Reading(ReadingKey.QuotaWaiting, (quotaWaiting ?: 0).toDouble(), src, now)
        }
        return ReadingBoard(r)
    }

    /** 填过就用填的（带上填写时刻），没填才用桩值（带上这一帧的时间） */
    private fun manualOr(
        manual: Double?,
        key: ReadingKey,
        stub: Double,
        takenAt: Long,
        now: Long,
    ): Reading = if (manual == null) {
        Reading(key, stub, ValueSource.Stub, now)
    } else {
        Reading(key, manual, ValueSource.User, takenAt.takeIf { it > 0L } ?: now)
    }

    fun suggest(board: ReadingBoard): List<Suggestion> = MaintEngine.suggest(board, criteria)

    /** 勾了的那几项，按严重度排好 */
    fun picked(all: List<Suggestion>): List<Suggestion> = all.filter { _selected.value.contains(it.code) }

    /**
     * 本地留存档下工单不许上行 —— 出网的只有那 21 字节索引码，但那也是出网。
     * 生效档位取「底座默认」和「家长设置」里更严的那个，和界面其他地方同一条口径。
     */
    fun canSendOut(base: PrivacyTier, choice: PrivacyTier): Boolean =
        PrivacyTier.effective(base, choice) != PrivacyTier.Strict

    fun order(picked: List<Suggestion>): WorkOrder {
        val today = LocalDate.now()
        return WorkOrder(
            year = today.year,
            month = today.monthValue,
            day = today.dayOfMonth,
            // 车架号要 OBD 接上才读得到（09 02）。现在是编的，界面上得说明
            vin6 = DEFAULT_VIN6,
            // 车主填过里程就用填的那个值：工单上写 23,417 而卡上显示另一个数，维修厂按哪个都对不上
            odometerKm = odometerKm() ?: DEFAULT_ODOMETER_KM,
            items = picked.map { WorkItem(it.code, it.severity) },
        )
    }

    /** 工单里车架号那一段现在是不是真的 */
    val vinReal: Boolean get() = false

    /**
     * 额度那两条数是不是从真终端读的。
     *
     * 现在是 false —— 槽位和待发来自模拟模组，所以「加额度包」那条建议的读数打的是桩标。
     * GT1005 到货换成真模组后这一句翻过来，界面上那个标就自己没了（D12 要的是这件事）。
     */
    val quotaReal: Boolean get() = false

    companion object {
        const val DEFAULT_VIN6 = "882137"
        const val RECEIVER = "演示接收台"
        /** 没填过里程时卡片和工单用的那个示意值（和 [board] 里那条桩同源，两处不许各写一遍） */
        const val DEFAULT_ODOMETER_KM = 23_417
        /** 工单编码只有 4 字节给里程（`WorkOrder.MAX_ODO`），超出去构造当场抛 —— 所以在入口就钳住 */
        const val MAX_ODO_KM = 999_999
        private val KEY_LAST_SERVICE_KM = intPreferencesKey("maint_last_service_km")
        private val KEY_LAST_SERVICE_DAYS = intPreferencesKey("maint_last_service_days")
        private val KEY_FILTER_DAYS = intPreferencesKey("maint_filter_days")
        private val KEY_HAS_KIT = booleanPreferencesKey("maint_has_kit")
        private val KEY_HAS_CHILD = booleanPreferencesKey("maint_has_child")
        private val KEY_ODO_KM = intPreferencesKey("maint_odo_km")
        private val KEY_ODO_AT = longPreferencesKey("maint_odo_at")
        private val KEY_FUEL_Q = intPreferencesKey("maint_fuel_q")
        private val KEY_FUEL_AT = longPreferencesKey("maint_fuel_at")
        private val KEY_TIRE_FL = intPreferencesKey("maint_tire_fl_deci")
        private val KEY_TIRE_FR = intPreferencesKey("maint_tire_fr_deci")
        private val KEY_TIRE_RL = intPreferencesKey("maint_tire_rl_deci")
        private val KEY_TIRE_RR = intPreferencesKey("maint_tire_rr_deci")
        private val KEY_TIRE_AT = longPreferencesKey("maint_tire_at")

        /**
         * 键名跟旧 SharedPreferences 一模一样，但文件是新的（`maint_prefs.preferences_pb`），
         * 不存在"旧文件里一半新格式"的脏态。维护配置只有 5 个键，全是车主重填一次
         * 就能回来的东西（输入框里的默认值本来就是示意值），所以不做 prefs → DataStore
         * 的搬运迁移 —— 搬运代码本身的寿命比这 5 个值长，不值得。
         *
         * 同一个文件只许有一个 DataStore 实例（DataStore 的硬规矩，第二个实例一读
         * 就抛），所以按目录把实例记下来：重复调 [dataStoreFor] 拿到的是同一个。
         */
        private val instances = mutableMapOf<String, DataStore<Preferences>>()

        fun dataStoreFor(dir: File): DataStore<Preferences> {
            dir.mkdirs()
            return synchronized(instances) {
                instances.getOrPut(dir.canonicalPath) {
                    PreferenceDataStoreFactory.create(
                        corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
                        migrations = emptyList(),
                        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
                        produceFile = { File(dir, "maint_prefs.preferences_pb") },
                    )
                }
            }
        }
    }
}

/** 生产用的那个 DataStore 单例。applicationContext 保证 Activity 重建不换文件 */
val Context.maintDataStore: DataStore<Preferences> by preferencesDataStore(name = "maint_prefs")
