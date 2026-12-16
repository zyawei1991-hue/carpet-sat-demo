package com.carpet.satdemo.app

import android.content.Context
import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.carpet.satdemo.app.ui.ChatScheduleRouter

/**
 * 会话式·定时发送落盘（台账 reczz28dbAZs6PIy，owner 12-16 四项拍板 Q1-Q4）。
 *
 * Q1 拍板：App 本地 Room 新表 [ScheduledSendEntity]，[ChatDatabase] v1→v2 显式迁移——
 * 老库那张 turns 表一行不丢（迁移只 CREATE，不碰旧表）。core 一行不改：定时是"用户想何时发"
 * 的产品意图，归 App；到点后仍调现成的 [AppRuntime.sendPreset]，发送链路/引擎台账零改。
 *
 * 两套状态正交、各管一段：本表只管"未发这一段"（[ScheduleStatus]），到点调 sendPreset 之后
 * 产出的 PresetSend 才进 [com.carpet.satdemo.core.engine.DemoEngine.PresetStage] 三档。
 * 不发明"已排定"的 PresetStage 档——那会造成两处版本的事实。
 */

/** 定时项自己的状态。和 PresetStage 三档正交，按名字存库（不用 ordinal，同 TurnEntity 口径） */
enum class ScheduleStatus { Pending, Fired, Missed, Cancelled }

/** 给 UI 用的不可变快照 */
data class ScheduledSend(
    val id: String,
    val text: String,
    val dueAtMs: Long,
    val status: ScheduleStatus,
    val createdAtMs: Long,
    val firedAtMs: Long? = null,
) {
    /**
     * 清单文案。只说"已定时/未发/错过"，不替平台认领送达——到点前一条都没发出去。
     */
    fun statusLine(): String = when (status) {
        ScheduleStatus.Pending -> ChatScheduleRouter.scheduledLine(text, dueAtMs)
        ScheduleStatus.Fired -> "已到点，发出去了 · $text"
        ScheduleStatus.Missed -> ChatScheduleRouter.missedLine(dueAtMs)
        ScheduleStatus.Cancelled -> "已取消 · $text"
    }
}

@Entity(tableName = "scheduled_send")
data class ScheduledSendEntity(
    @PrimaryKey @ColumnInfo(name = "id") val id: String,
    @ColumnInfo(name = "text") val text: String,
    @ColumnInfo(name = "dueAtMs") val dueAtMs: Long,
    /** [ScheduleStatus] 的名字 */
    @ColumnInfo(name = "status") val status: String,
    @ColumnInfo(name = "createdAtMs") val createdAtMs: Long,
    @ColumnInfo(name = "firedAtMs") val firedAtMs: Long?,
) {
    fun toModel() = ScheduledSend(
        id, text, dueAtMs, ScheduleStatus.valueOf(status), createdAtMs, firedAtMs,
    )

    companion object {
        fun of(m: ScheduledSend) = ScheduledSendEntity(
            m.id, m.text, m.dueAtMs, m.status.name, m.createdAtMs, m.firedAtMs,
        )
    }
}

@Dao
interface ScheduleSendDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun put(item: ScheduledSendEntity)

    @Query("SELECT * FROM scheduled_send ORDER BY dueAtMs ASC")
    fun all(): List<ScheduledSendEntity>

    /** 到点未发的那些。判定在 [ScheduleTicker]，这里只按 dueAtMs 粗筛 */
    @Query("SELECT * FROM scheduled_send WHERE status = 'Pending' AND dueAtMs <= :nowMs ORDER BY dueAtMs ASC")
    fun due(nowMs: Long): List<ScheduledSendEntity>

    /**
     * 原子置 Fired：带 status='Pending' 条件，返回受影响行数。
     * **只有 =1 才真的调用 sendPreset** —— 1Hz 抖动/冷启动补判撞上同一条时，
     * 后者拿到 0，不会重复发。幂等落在这条条件 UPDATE 上，sendPreset 一行不改。
     */
    @Query("UPDATE scheduled_send SET status = 'Fired', firedAtMs = :nowMs WHERE id = :id AND status = 'Pending'")
    fun fire(id: String, nowMs: Long): Int

    /** 长逾期标 Missed（只动仍 Pending 的） */
    @Query("UPDATE scheduled_send SET status = 'Missed' WHERE id = :id AND status = 'Pending'")
    fun miss(id: String): Int

    /** Missed 项选"现在补发"：回 Pending、重排到当前时刻，走同一条到点门 */
    @Query("UPDATE scheduled_send SET status = 'Pending', dueAtMs = :nowMs WHERE id = :id AND status = 'Missed'")
    fun rescheduleMissed(id: String, nowMs: Long): Int

    /** 作废只由用户显式点；Pending 与 Missed 都可取消 */
    @Query("UPDATE scheduled_send SET status = 'Cancelled' WHERE id = :id AND status IN ('Pending', 'Missed')")
    fun cancel(id: String): Int

    @Query("DELETE FROM scheduled_send")
    fun clear()
}

/**
 * Q1 的迁移：只新建 scheduled_send，turns 表一个字不碰——老会话台账不丢。
 * 单测用 [MIGRATION_1_2] 直接对一条带 turns 数据的 v1 库执行，断言老行还在。
 */
val MIGRATION_1_2 = object : Migration(1, 2) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS scheduled_send (" +
                "id TEXT NOT NULL PRIMARY KEY, " +
                "text TEXT NOT NULL, " +
                "dueAtMs INTEGER NOT NULL, " +
                "status TEXT NOT NULL, " +
                "createdAtMs INTEGER NOT NULL, " +
                "firedAtMs INTEGER)",
        )
    }
}

/**
 * 到点判定。**纯函数、可注入假钟**：单测塞 nowMs 就能验"未到点不动 / 到点一次 /
 * 重复 tick 幂等 / 短逾期照发 / 长逾期标 Missed"，不需要真等时钟、不需要 Compose。
 *
 * Q3 拍板：宽限窗 5 分钟。over<0 未到点；0<=over<=5min 照发（over>0 注明延迟补发）；
 * over>5min 标 Missed、把决定权交回用户；无静默作废。
 */
object ScheduleTicker {
    const val GRACE_MS: Long = 5L * 60 * 1000

    sealed class Decision {
        object Wait : Decision()          // 还没到点
        object Settled : Decision()       // 状态已定（Fired/Missed/Cancelled），不动——幂等就靠它
        data class Fire(val delayed: Boolean, val overMs: Long) : Decision()
        object MarkMissed : Decision()
    }

    fun decide(
        status: ScheduleStatus,
        dueAtMs: Long,
        nowMs: Long,
        graceMs: Long = GRACE_MS,
    ): Decision {
        if (status != ScheduleStatus.Pending) return Decision.Settled
        val over = nowMs - dueAtMs
        if (over < 0) return Decision.Wait
        if (over <= graceMs) return Decision.Fire(delayed = over > 0, overMs = over)
        return Decision.MarkMissed
    }
}

/**
 * 定时项仓储。clockMs 与 idFactory 都可注入——假钟验到点、固定 id 验幂等；
 * 生产默认走系统钟 + UUID，装配不变。
 */
class ScheduleStore(
    private val dao: ScheduleSendDao,
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val idFactory: () -> String = { "sched-" + java.util.UUID.randomUUID().toString() },
) {
    constructor(context: Context, clockMs: () -> Long = System::currentTimeMillis) : this(
        ChatDatabase.get(context).scheduleDao(), clockMs,
    )

    /** 排一条 Pending。返回 id，供 UI 回显与后续取消 */
    fun schedule(text: String, dueAtMs: Long): String {
        val id = idFactory()
        dao.put(
            ScheduledSendEntity(id, text, dueAtMs, ScheduleStatus.Pending.name, clockMs(), null),
        )
        return id
    }

    fun all(): List<ScheduledSend> = dao.all().map { it.toModel() }

    fun pending(): List<ScheduledSend> = all().filter { it.status == ScheduleStatus.Pending }

    fun missed(): List<ScheduledSend> = all().filter { it.status == ScheduleStatus.Missed }

    fun nowMs(): Long = clockMs()

    /**
     * 扫一遍到点项，逐条按 [ScheduleTicker.decide] 处置，返回本次真正触发的项
     * （Pair<定时项, 是否延迟补发>）。上层拿它去调一次 sendPreset + 登记回执。
     * 冷启动补判与 1Hz 每一拍都走这里；重复调用只对仍 Pending 的生效，不会重发。
     */
    fun tick(): List<Pair<ScheduledSend, Boolean>> {
        val now = clockMs()
        val fired = mutableListOf<Pair<ScheduledSend, Boolean>>()
        for (row in dao.due(now)) {
            val m = row.toModel()
            when (ScheduleTicker.decide(m.status, m.dueAtMs, now)) {
                is ScheduleTicker.Decision.Fire -> {
                    if (dao.fire(m.id, now) == 1) {
                        fired += m to (now > m.dueAtMs)
                    }
                }
                ScheduleTicker.Decision.MarkMissed -> dao.miss(m.id)
                else -> Unit
            }
        }
        return fired
    }

    fun cancel(id: String): Boolean = dao.cancel(id) == 1

    /** Missed 项选"现在补发"：重排到当前时刻，下一拍 tick 走同一条到点门 */
    fun retryMissed(id: String): Boolean = dao.rescheduleMissed(id, clockMs()) == 1
}
