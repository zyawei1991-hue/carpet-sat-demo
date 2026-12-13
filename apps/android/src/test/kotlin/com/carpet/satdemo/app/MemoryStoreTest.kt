package com.carpet.satdemo.app

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.carpet.satdemo.core.ai.ReplySource
import com.carpet.satdemo.core.ai.Turn
import com.carpet.satdemo.core.ai.TurnFrom
import com.carpet.satdemo.core.memory.InMemoryMemoryStore
import com.carpet.satdemo.core.memory.MemoryEntry
import com.carpet.satdemo.core.memory.MemoryEgress
import com.carpet.satdemo.core.memory.MemoryKind
import com.carpet.satdemo.core.memory.MemoryLayer
import com.carpet.satdemo.core.memory.MemoryLedger
import com.carpet.satdemo.core.memory.MemoryRetention
import com.carpet.satdemo.core.memory.MemorySensitivity
import com.carpet.satdemo.core.memory.MemorySource
import com.carpet.satdemo.core.memory.MemoryStorage
import com.carpet.satdemo.core.memory.MemoryStore
import com.carpet.satdemo.core.memory.SummaryCompressor
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 记忆层的**落盘面**（批 A 的 L2 表）。`:core` 那边测的是形状，这里测的是真 Room：
 * 契约 §2 那 17 个字段来回一趟不许变形（枚举按名字存、provenance 按逗号拼），
 * 而 A-3「凭据永不进记忆层」要在**库里**也成立 —— 只在内存判一遍、落库时被谁绕过，现场看不出来。
 */
@RunWith(AndroidJUnit4::class)
class MemoryStoreTest {

    private lateinit var db: MemoryDatabase

    private val ctx: Application get() = ApplicationProvider.getApplicationContext()

    @Before
    fun setUp() {
        // 每个用例一个内存库：`MemoryDatabase.get()` 是进程单例，测试之间会串味
        db = Room.inMemoryDatabaseBuilder(ctx, MemoryDatabase::class.java).allowMainThreadQueries().build()
    }

    @After
    fun tearDown() = db.close()

    /**
     * JUnit 的 `assertNotNull` 返回 void，接不住"拿回来还要逐字段比"。
     * 这里要的是非空之后那个值 —— 落盘面测的就是字段本身，拿不到值后面全红。
     */
    private fun <T : Any> nn(e: T?, what: String = "读到 null"): T =
        e ?: throw AssertionError(what)

    private class DaoStore(val db: MemoryDatabase) : MemoryStore {
        private val dao = db.memoryDao()
        private val mem = InMemoryMemoryStore()

        override fun putSummary(entry: MemoryEntry) {
            if (entry.stub || entry.layer != MemoryLayer.L2_SUMMARY) return
            dao.deleteLayer(MemoryLayer.L2_SUMMARY.name)
            dao.put(MemoryEntity.of(entry))
        }

        override fun latestSummary(): MemoryEntry? =
            dao.latest(MemoryLayer.L2_SUMMARY.name)?.toEntry()

        override fun profileCount(): Int = 0
        override fun touch(id: String, nowMs: Long) = dao.touch(id, nowMs)
        override fun clearSummary() = dao.deleteLayer(MemoryLayer.L2_SUMMARY.name)
        override fun clearProfile() = mem.clearProfile()
    }

    private fun turns(texts: List<String>) = texts.mapIndexed { i, t ->
        listOf(
            Turn(TurnFrom.Me, t, ReplySource.LocalRule, turnId = "t${i + 1}"),
            Turn(TurnFrom.Ai, "好的", ReplySource.Model, turnId = "t${i + 1}"),
        )
    }.flatten()

    private fun summaryTexts() = listOf(
        "嗯嗯", "对呀", "行吧", "好的", "是啊", "知道了", "没问题",
        "叫我王老板", "我常去怀柔农家院吃饭", "我不吃香菜",
    )

    @Test
    fun `信封十七个字段落库再读回来一模一样`() {
        val store = DaoStore(db)
        val e = nn(SummaryCompressor.build(turns(summaryTexts()), null, 1_797_122_040_000L), "十轮没压出摘要")
        store.putSummary(e)
        val back = nn(store.latestSummary(), "写进去的摘要读不回来")
        assertEquals(e, back)   // data class 逐字段比：少读一列、错一列都会在这里红
        assertEquals(MemoryLayer.L2_SUMMARY, back.layer)
        assertEquals(MemoryEgress.GATED_C, back.egress)
        assertEquals(MemoryStorage.LOCAL, back.storage)
        assertEquals(MemoryRetention.ROLLING, back.retention)
        assertEquals(MemorySensitivity.PERSONAL, back.sensitivity)
        assertEquals(MemorySource.DERIVED, back.source)
        assertTrue(back.provenance.toString(), back.provenance.size > 1)
        assertTrue(back.toString(), back.visible && back.deletable && back.redacted)
    }

    @Test
    fun `滚动只留当前一条，旧的那行真的被删掉`() {
        val store = DaoStore(db)
        val first = nn(SummaryCompressor.build(turns(summaryTexts()), null, 1L))
        store.putSummary(first)
        val second = nn(SummaryCompressor.build(turns(summaryTexts()), first, 2L))
        store.putSummary(second)
        assertEquals(second.id, nn(store.latestSummary()).id)
        assertEquals(1, db.memoryDao().count(MemoryLayer.L2_SUMMARY.name))
    }

    @Test
    fun `A-3 端到端：库里的摘要行不含密钥与健康数值`() {
        val secret = "sk-abcdefghijklmnop1234"
        val store = DaoStore(db)
        val e = nn(
            SummaryCompressor.build(
                turns(
                    listOf(
                        "嗯嗯", "对呀", "行吧", "好的", "是啊", "知道了",
                        "我的 api_key 是 $secret",
                        "我血压 130/85 最近吃药",
                        "叫我王老板",
                        "我常去红螺路18号那边吃饭",
                    )
                ), null, 1L
            )
        )
        store.putSummary(e)
        val row = nn(db.memoryDao().latest(MemoryLayer.L2_SUMMARY.name))
        val blob = "${row.content}\n${row.structured}"
        assertTrue("凭据落进了库：$blob", !blob.contains(secret) && !blob.contains("sk-"))
        assertTrue("健康数值落进了库：$blob", !blob.contains("130/85"))
        assertTrue("门牌落进了库：$blob", !blob.contains("红螺路18号"))
        assertTrue("干净的那条要留在：$blob", blob.contains("王老板"))
    }

    @Test
    fun `STUB 条目落不进库（演示编造不许以车主说过的名义回来）`() {
        val store = DaoStore(db)
        val clean = nn(SummaryCompressor.build(turns(summaryTexts()), null, 1L))
        store.putSummary(clean)
        store.putSummary(clean.copy(id = "L2_SUMMARY/FACT_SUMMARY/deadbeef", source = MemorySource.STUB))
        assertEquals(clean.id, nn(store.latestSummary()).id)
        assertEquals(1, db.memoryDao().count(MemoryLayer.L2_SUMMARY.name))
    }

    @Test
    fun `touch 把使用时间写回库，家底页的沉底判据才有依据`() {
        val store = DaoStore(db)
        val e = nn(SummaryCompressor.build(turns(summaryTexts()), null, 1L))
        store.putSummary(e)
        assertEquals(0L, nn(store.latestSummary()).lastUsedAtMs)
        store.touch(e.id, 8_888L)
        assertEquals(8_888L, nn(store.latestSummary()).lastUsedAtMs)
    }

    @Test
    fun `清空级联收干净 L2（L3 批 A 无表，恒为零条）`() {
        val store = DaoStore(db)
        val ledger = MemoryLedger(store, nowMs = { 1L })
        nn(ledger.onTurns(turns(summaryTexts())))
        nn(store.latestSummary())
        ledger.clearAll()
        assertNull(store.latestSummary())
        assertEquals(0, db.memoryDao().count(MemoryLayer.L2_SUMMARY.name))
        // 批 A 画像表还没建：家底页要说"还没接"，靠的就是这个恒零
        assertEquals(0, store.profileCount())
    }

    @Test
    fun `装配读不回库时退回内存档，摘要照样能压`() {
        // Room 起不来（磁盘满、库损坏）不许让记忆层停摆：形状用真接口，落点换成内存档
        val store = InMemoryMemoryStore()
        val ledger = MemoryLedger(store, nowMs = { 5L })
        nn(ledger.onTurns(turns(summaryTexts())))
        nn(store.latestSummary())
    }
}
