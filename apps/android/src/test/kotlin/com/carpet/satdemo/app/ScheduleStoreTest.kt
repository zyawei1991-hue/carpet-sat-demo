package com.carpet.satdemo.app

import android.app.Application
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 定时落盘的**真 Room** 单测（台账 reczz28dbAZs6PIy，owner 12-16 Q1-Q3）。
 *
 * 钉三件事：
 * ① v1→v2 迁移：老 turns 台账一行不丢；scheduled_send 表建出来（Q1 显式迁移，不重建）；
 * ② 定时项 CRUD / 取消 / Missed 重排；
 * ③ [ScheduleStore.tick] 假钟驱动：未到点不触发、到点一次、重复 tick 幂等（状态已定不动）。
 */
@RunWith(AndroidJUnit4::class)
class ScheduleStoreTest {

    private lateinit var db: ChatDatabase
    private val ctx: Application get() = ApplicationProvider.getApplicationContext()

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ctx, ChatDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun tearDown() = db.close()

    @Test
    fun `v1到v2迁移保住老turns并建出scheduled_send`() {
        // 手工造一个 v1 库（只有 turns 表），塞一条老记录，再跑 MIGRATION_1_2
        val factory = FrameworkSQLiteOpenHelperFactory()
        val callback = object : SupportSQLiteOpenHelper.Callback(1) {
            override fun onCreate(database: SupportSQLiteDatabase) {
                database.execSQL(
                    "CREATE TABLE turns (turnId TEXT NOT NULL, `from` TEXT NOT NULL, text TEXT NOT NULL, " +
                        "source TEXT NOT NULL, skill TEXT, proactive INTEGER NOT NULL, `via` TEXT NOT NULL, " +
                        "scene TEXT, atMs INTEGER NOT NULL, PRIMARY KEY(turnId, `from`))",
                )
            }
            override fun onUpgrade(database: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
        }
        val helper = factory.create(
            SupportSQLiteOpenHelper.Configuration.builder(ctx).name("migration-probe.db").callback(callback).build(),
        )
        try {
            val v1 = helper.writableDatabase
            v1.execSQL(
                "INSERT INTO turns (turnId, `from`, text, source, skill, proactive, `via`, scene, atMs) " +
                    "VALUES ('satmsg-1-100','Me','报平安','LocalRule','sat.preset',0,'App',NULL,100)",
            )
            MIGRATION_1_2.migrate(v1)

            val turns = v1.query("SELECT COUNT(*) FROM turns")
            assertTrue(turns.moveToFirst())
            assertEquals(1, turns.getInt(0))
            turns.close()

            val hasTable = v1.query(
                "SELECT COUNT(*) FROM sqlite_master WHERE type='table' AND name='scheduled_send'",
            )
            assertTrue(hasTable.moveToFirst())
            assertEquals(1, hasTable.getInt(0))
            hasTable.close()
        } finally {
            helper.close()
        }
    }

    @Test
    fun `排定与取消整条链路`() {
        var now = 1_000L
        val store = ScheduleStore(db.scheduleDao(), clockMs = { now }, idFactory = { "s1" })
        val id = store.schedule("报平安", 5_000L)
        assertEquals("s1", id)
        assertEquals(1, store.pending().size)
        assertEquals(ScheduleStatus.Pending, store.all().first().status)

        assertTrue(store.cancel(id))
        assertEquals(0, store.pending().size)
        assertEquals(ScheduleStatus.Cancelled, store.all().first().status)
    }

    @Test
    fun `假钟验未到点不触发到点一次重复tick幂等`() {
        var now = 1_000L
        val store = ScheduleStore(db.scheduleDao(), clockMs = { now }, idFactory = { "s2" })
        store.schedule("报平安", 5_000L)

        now = 4_999L
        assertTrue("未到点不该触发", store.tick().isEmpty())
        assertEquals(ScheduleStatus.Pending, store.all().first().status)

        now = 5_000L
        assertEquals("到点触发一次", 1, store.tick().size)
        assertEquals(ScheduleStatus.Fired, store.all().first().status)

        now = 6_000L
        assertTrue("状态已 Fired，重复 tick 幂等不再发", store.tick().isEmpty())
        assertEquals(ScheduleStatus.Fired, store.all().first().status)
    }

    @Test
    fun `短逾期照发标延迟长逾期标Missed并可重排`() {
        var now = 1_000L
        val dao = db.scheduleDao()
        val late = ScheduleStore(dao, clockMs = { now }, idFactory = { "late" })
        late.schedule("短逾期", dueAtMs = 5_000L)
        // 到点后 3 分钟（<5min 宽限窗）照发，且标 delayed
        now = 5_000L + 3 * 60_000L
        val fired = late.tick()
        assertEquals(1, fired.size)
        assertTrue("短逾期应标延迟补发", fired.first().second)

        now = 2_000L
        val missed = ScheduleStore(dao, clockMs = { now }, idFactory = { "miss" })
        missed.schedule("长逾期", dueAtMs = 5_000L)
        now = 5_000L + ScheduleTicker.GRACE_MS + 1
        assertTrue("长逾期不自动发", missed.tick().isEmpty())
        assertEquals(ScheduleStatus.Missed, missed.all().first { it.id == "miss" }.status)

        // Missed 显式"现在补发"：重排到当前时刻后，下一拍走同一条到点门发出
        assertTrue(missed.retryMissed("miss"))
        assertEquals(ScheduleStatus.Pending, missed.all().first { it.id == "miss" }.status)
        assertEquals("重排到当前时刻后下一拍触发", 1, missed.tick().size)
    }
}
