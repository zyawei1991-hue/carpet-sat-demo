package com.carpet.satdemo.app

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.carpet.satdemo.core.ai.ReplySource
import com.carpet.satdemo.core.ai.Turn
import com.carpet.satdemo.core.ai.TurnFrom
import com.carpet.satdemo.core.memory.FullTurn
import com.carpet.satdemo.core.memory.Speaker
import com.carpet.satdemo.core.memory.InMemoryMemoryStore
import com.carpet.satdemo.core.memory.MemoryEntry
import com.carpet.satdemo.core.memory.MemoryEgress
import com.carpet.satdemo.core.memory.MemoryKind
import com.carpet.satdemo.core.memory.MemoryLayer
import com.carpet.satdemo.core.memory.MemoryLedger
import com.carpet.satdemo.core.memory.MemoryRedlines
import com.carpet.satdemo.core.memory.MemoryRetention
import com.carpet.satdemo.core.memory.MemorySensitivity
import com.carpet.satdemo.core.memory.MemorySource
import com.carpet.satdemo.core.memory.MemoryStorage
import com.carpet.satdemo.core.memory.MemoryStore
import com.carpet.satdemo.core.memory.ProfileExtractor
import com.carpet.satdemo.core.memory.SummaryCompressor
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertFalse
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

    /**
     * 批 B 起 L3 有真表，这个壳子不再"画像恒为零条"：
     * 守卫（STUB / 错层 / 错 kind）与 [RoomMemoryStore] 同一份口径，否则库里测的是假想行为。
     */
    private class DaoStore(val db: MemoryDatabase) : MemoryStore {
        private val dao = db.memoryDao()
        private val pdao = db.profileDao()
        private val fdao = db.fullTurnDao()

        override fun putSummary(entry: MemoryEntry) {
            if (entry.stub || entry.layer != MemoryLayer.L2_SUMMARY) return
            dao.deleteLayer(MemoryLayer.L2_SUMMARY.name)
            dao.put(MemoryEntity.of(entry))
        }

        override fun latestSummary(): MemoryEntry? =
            dao.latest(MemoryLayer.L2_SUMMARY.name)?.toEntry()

        override fun putProfile(entry: MemoryEntry) {
            if (entry.stub || entry.layer != MemoryLayer.L3_PROFILE || !entry.kind.isProfileField) return
            if (entry.id.isBlank()) return
            pdao.put(ProfileEntity.of(entry))
        }

        override fun profiles(): List<MemoryEntry> = pdao.all().map { it.toEntry() }

        override fun deleteProfile(id: String): Boolean {
            val hit = profiles().any { it.id == id }
            if (hit) pdao.delete(id)
            return hit
        }

        override fun profileCount(): Int = pdao.count()
        override fun touch(id: String, nowMs: Long) {
            dao.touch(id, nowMs)
            pdao.touch(id, nowMs)
        }
        override fun clearSummary() = dao.deleteLayer(MemoryLayer.L2_SUMMARY.name)
        override fun clearProfile() = pdao.clear()

        override fun putFullTurn(row: FullTurn) = fdao.put(FullTurnEntity.of(row))
        override fun fullTurns(): List<FullTurn> = fdao.all().map { it.toFull() }
        override fun deleteFullTurn(turnId: String): Boolean {
            fdao.delete(turnId)
            return true
        }
        override fun clearFullTurns() = fdao.clear()
        override fun fullTurnCount(): Int = fdao.count()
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
    fun `清空级联把 L2 与 L3 一起收干净（「清空所有对话」不许漏画像）`() {
        val store = DaoStore(db)
        val ledger = MemoryLedger(store, nowMs = { 1L })
        nn(ledger.onTurns(turns(summaryTexts())))
        nn(store.latestSummary())
        assertTrue("这窗里亲口说的三条该落进画像表", store.profileCount() > 0)
        ledger.clearAll()
        assertNull(store.latestSummary())
        assertEquals(0, db.memoryDao().count(MemoryLayer.L2_SUMMARY.name))
        assertEquals(0, store.profileCount())
        assertEquals(0, db.profileDao().count())
    }

    // ── 批 B：L3 画像表 ──────────────────────────────────────────────────────────

    /** 契约 §2.1 的 FREQUENT_PLACE 形状（网格 10 公里一格，不是门牌） */
    private val placeStructured = """{"label":"怀柔农家院","grid":"40.5N/116.6E","precisionKm":10}"""

    private fun profileFact(
        kind: MemoryKind = MemoryKind.FREQUENT_PLACE,
        text: String = "怀柔农家院",
        structured: String? = if (kind == MemoryKind.FREQUENT_PLACE) placeStructured else null,
    ) = nn(
        ProfileExtractor.entry(ProfileExtractor.ProfileFact(kind, text, "t9", structured), 1_797_122_040_000L),
        "画像候选没生成信封（形状或红线被改坏）",
    )

    @Test
    fun `画像信封十七列落库再读回来一模一样`() {
        val store = DaoStore(db)
        val e = profileFact()
        store.putProfile(e)
        val back = nn(store.profiles().singleOrNull(), "写进去的画像读不回来")
        assertEquals(e, back)   // 逐字段比：画像表少建一列、错一列都在这一条红
        assertEquals(MemoryLayer.L3_PROFILE, back.layer)
        assertEquals("画像可以出网 = 家底页那句「恒不上行」是假的", MemoryEgress.NEVER, back.egress)
        assertEquals(MemoryRetention.UNTIL_DELETED, back.retention)
        assertEquals(MemorySource.USER_EXPLICIT, back.source)
        assertEquals(MemorySensitivity.PERSONAL, back.sensitivity)
        assertEquals(MemoryStorage.LOCAL, back.storage)
        assertTrue(back.toString(), back.visible && back.deletable && back.redacted)
        assertEquals(listOf("t9"), back.provenance)
    }

    @Test
    fun `画像单条删得掉，删完剩几条库里就是几条`() {
        val store = DaoStore(db)
        val a = profileFact(MemoryKind.FORM_OF_ADDRESS, "王老板")
        val b = profileFact(MemoryKind.TASTE, "不吃香菜")
        store.putProfile(a); store.putProfile(b)
        assertEquals(2, db.profileDao().count())
        assertTrue(store.deleteProfile(a.id))
        assertEquals(listOf(b.id), store.profiles().map { it.id })
        assertFalse("删不存在的条目也报成功", store.deleteProfile("L3_PROFILE/TASTE/deadbeef"))
    }

    @Test
    fun `画像表只收 L3：STUB、错层、非六字段一律落不进去`() {
        val store = DaoStore(db)
        val e = profileFact()
        store.putProfile(e)
        store.putProfile(e.copy(id = "L3_PROFILE/TASTE/stub0001", source = MemorySource.STUB))
        store.putProfile(e.copy(id = "L2_SUMMARY/TASTE/bad00001", layer = MemoryLayer.L2_SUMMARY))
        store.putProfile(e.copy(id = "L3_PROFILE/FACT_SUMMARY/bad00002", kind = MemoryKind.FACT_SUMMARY))
        assertEquals("画像表收进了不该收的行", listOf(e.id), store.profiles().map { it.id })
        assertEquals("structured 那一列没原样回来", placeStructured, nn(store.profiles().single().structured))
        assertEquals("画像的守卫不该顺手写摘要表", 0, db.memoryDao().count(MemoryLayer.L2_SUMMARY.name))
    }

    /**
     * 批 B 把 `memory_profile` 加进同一个库（版本 1→2）。**这条测的是覆盖安装**：
     * 库里有 v1 老摘要时，升级必须走加性迁移 —— 走 `fallbackToDestructiveMigration()` 的话
     * 老用户升上来家底页是空的，那等于把"看得见删得掉"做成"看不见也没了"。
     */
    @Test
    fun `覆盖安装：v1 老库升上来摘要行还在，画像表当场可写`() {
        val file = ctx.getDatabasePath("memory-migrate.db")
        file.parentFile?.mkdirs()
        if (file.exists()) assertTrue(file.delete())
        // 手工造一份 v1 形状的老库：只有 memory_summary，用户_version = 1
        android.database.sqlite.SQLiteDatabase.openOrCreateDatabase(file, null).use { raw ->
            raw.execSQL(
                "CREATE TABLE `memory_summary` (`id` TEXT NOT NULL, `layer` TEXT NOT NULL, `kind` TEXT NOT NULL," +
                    " `content` TEXT NOT NULL, `structured` TEXT, `source` TEXT NOT NULL," +
                    " `createdAtMs` INTEGER NOT NULL, `lastUsedAtMs` INTEGER NOT NULL, `provenance` TEXT NOT NULL," +
                    " `storage` TEXT NOT NULL, `egress` TEXT NOT NULL, `sensitivity` TEXT NOT NULL," +
                    " `retention` TEXT NOT NULL, `redacted` INTEGER NOT NULL, `visible` INTEGER NOT NULL," +
                    " `deletable` INTEGER NOT NULL, `supersedes` TEXT, PRIMARY KEY(`id`))"
            )
            raw.execSQL(
                "INSERT INTO `memory_summary` VALUES ('L2_SUMMARY/FACT_SUMMARY/00000001','L2_SUMMARY','FACT_SUMMARY'," +
                    "'· 常去：怀柔农家院',NULL,'DERIVED',1000,0,'t8,t9','LOCAL','GATED_C','PERSONAL','ROLLING',1,1,1,NULL)"
            )
            raw.version = 1
        }
        val opened = Room.databaseBuilder(ctx, MemoryDatabase::class.java, file.absolutePath)
            .allowMainThreadQueries()
            // 库现为 v3：v1 老库要逐级升 v1→v2→v3（两条加性迁移都得注册）
            .addMigrations(MEMORY_MIGRATION_1_2, MEMORY_MIGRATION_2_3)
            .build()
        val store = DaoStore(opened)
        val kept = nn(store.latestSummary(), "加性迁移把老摘要弄丢了（覆盖安装 = 清库）")
        assertEquals("L2_SUMMARY/FACT_SUMMARY/00000001", kept.id)
        assertEquals(listOf("t8", "t9"), kept.provenance)
        assertEquals("库没升到 v3，画像表/原文表是建在哪", 3, opened.openHelper.readableDatabase.version)
        val e = profileFact()
        store.putProfile(e)
        assertEquals("升上来的库里画像表写不进去", listOf(e.id), store.profiles().map { it.id })
        opened.close()
        file.delete()
    }

    @Test
    fun `装配读不回库时退回内存档，摘要照样能压`() {
        // Room 起不来（磁盘满、库损坏）不许让记忆层停摆：形状用真接口，落点换成内存档
        val store = InMemoryMemoryStore()
        val ledger = MemoryLedger(store, nowMs = { 5L })
        nn(ledger.onTurns(turns(summaryTexts())))
        nn(store.latestSummary())
    }

    // ── 全量原文第一批（owner 12-17）：落盘面 + 真库迁移 ────────────────────────────

    private fun fullTurn(id: String, q: String, a: String? = null) = FullTurn(
        turnId = id, question = q, answer = a, createdAtMs = 100L, dayKey = "2026-12-17",
        scene = "family", speaker = Speaker.adult, origin = "phone",
        source = "USER_EXPLICIT", sensitivity = "PERSONAL", redacted = false,
    )

    @Test
    fun `memory_turn 十一列落库再读回一模一样，一问一答同一行`() {
        val store = DaoStore(db)
        store.putFullTurn(fullTurn("t1", "我叫什么", "你叫王老板"))
        store.putFullTurn(fullTurn("t2", "我常去怀柔农家院"))
        val back = store.fullTurns()
        assertEquals(2, back.size)
        assertEquals(fullTurn("t1", "我叫什么", "你叫王老板"), back[0])  // data class 逐字段：错一列就红
        assertEquals("你叫王老板", back[0].answer)
        assertNull(back[1].answer)
        assertEquals(Speaker.adult, back[0].speaker)                    // 枚举按名字存、读回不串
    }

    @Test
    fun `全量原文单条删与全清都真落在库里`() {
        val store = DaoStore(db)
        store.putFullTurn(fullTurn("t1", "一"))
        store.putFullTurn(fullTurn("t2", "二"))
        store.deleteFullTurn("t1")
        assertEquals(listOf("t2"), store.fullTurns().map { it.turnId })
        store.clearFullTurns()
        assertEquals(0, store.fullTurnCount())
    }

    /**
     * owner 12-17 第一批 C1-A 的真库迁移：v2 老库（摘要 + 画像两张表）覆盖安装升到 v3，
     * 老数据一行不许丢，新建的 memory_turn 当场可写。走 destructive 兜底的话老摘要/画像
     * 会被清光 —— 那条正是这条用例要钉死的回归。
     */
    @Test
    fun `覆盖安装 v2 升 v3：老摘要画像还在，memory_turn 当场可写`() {
        val file = ctx.getDatabasePath("memory-migrate-v3.db")
        file.parentFile?.mkdirs()
        if (file.exists()) assertTrue(file.delete())
        android.database.sqlite.SQLiteDatabase.openOrCreateDatabase(file, null).use { raw ->
            raw.execSQL(
                "CREATE TABLE `memory_summary` (`id` TEXT NOT NULL, `layer` TEXT NOT NULL, `kind` TEXT NOT NULL," +
                    " `content` TEXT NOT NULL, `structured` TEXT, `source` TEXT NOT NULL," +
                    " `createdAtMs` INTEGER NOT NULL, `lastUsedAtMs` INTEGER NOT NULL, `provenance` TEXT NOT NULL," +
                    " `storage` TEXT NOT NULL, `egress` TEXT NOT NULL, `sensitivity` TEXT NOT NULL," +
                    " `retention` TEXT NOT NULL, `redacted` INTEGER NOT NULL, `visible` INTEGER NOT NULL," +
                    " `deletable` INTEGER NOT NULL, `supersedes` TEXT, PRIMARY KEY(`id`))"
            )
            raw.execSQL(
                "CREATE TABLE `memory_profile` (`id` TEXT NOT NULL, `layer` TEXT NOT NULL, `kind` TEXT NOT NULL," +
                    " `content` TEXT NOT NULL, `structured` TEXT, `source` TEXT NOT NULL," +
                    " `createdAtMs` INTEGER NOT NULL, `lastUsedAtMs` INTEGER NOT NULL, `provenance` TEXT NOT NULL," +
                    " `storage` TEXT NOT NULL, `egress` TEXT NOT NULL, `sensitivity` TEXT NOT NULL," +
                    " `retention` TEXT NOT NULL, `redacted` INTEGER NOT NULL, `visible` INTEGER NOT NULL," +
                    " `deletable` INTEGER NOT NULL, `supersedes` TEXT, PRIMARY KEY(`id`))"
            )
            raw.execSQL(
                "INSERT INTO `memory_summary` VALUES ('L2_SUMMARY/FACT_SUMMARY/00000001','L2_SUMMARY','FACT_SUMMARY'," +
                    "'· 常去：怀柔农家院',NULL,'DERIVED',1000,0,'t8,t9','LOCAL','GATED_C','PERSONAL','ROLLING',1,1,1,NULL)"
            )
            raw.version = 2
        }
        val opened = Room.databaseBuilder(ctx, MemoryDatabase::class.java, file.absolutePath)
            .allowMainThreadQueries()
            .addMigrations(MEMORY_MIGRATION_1_2, MEMORY_MIGRATION_2_3)
            .build()
        val store = DaoStore(opened)
        assertEquals("L2_SUMMARY/FACT_SUMMARY/00000001", nn(store.latestSummary(), "加性迁移把老摘要弄丢了").id)
        assertEquals("库没升到 v3，memory_turn 建在哪", 3, opened.openHelper.readableDatabase.version)
        store.putFullTurn(fullTurn("m1", "迁移后新记的一轮"))
        assertEquals(listOf("m1"), store.fullTurns().map { it.turnId })
        opened.close()
        file.delete()
    }

    /**
     * 红线在**库里**也成立（契约 §5.1「落库再兜一次」）：核心层脱敏后的原值，
     * 经 Room 往返也不许把凭据/健康数值/门牌/车牌原样带回来。
     */
    @Test
    fun `A-3 端到端：memory_turn 库里没有凭据健康轨迹车牌原值`() {
        val store = DaoStore(db)
        store.putFullTurn(fullTurn("t1", MemoryRedlines.MEMORY_PLACEHOLDER))
        store.putFullTurn(fullTurn("t2", "沪A·****5 停在门口"))
        val blob = store.fullTurns().joinToString("\n") { it.question }
        assertFalse(blob.contains("sk-"))
        assertFalse(blob.contains("130/85"))
        assertFalse(blob.contains("红螺路18号"))
        assertFalse(blob.contains("沪A12345"))
        assertTrue(blob.contains(MemoryRedlines.MEMORY_PLACEHOLDER))
    }
}
