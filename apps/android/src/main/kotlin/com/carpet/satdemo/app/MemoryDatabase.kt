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
import com.carpet.satdemo.core.memory.InMemoryMemoryStore
import com.carpet.satdemo.core.memory.ProfileCursor
import com.carpet.satdemo.core.memory.ProfileExtractor
import com.carpet.satdemo.core.memory.InMemoryProfileCursor
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * 记忆层落盘（`docs/MEMORY-DATA-CONTRACT.md` §2/§3，批 A 只做 L2）。
 *
 * **为什么单独一个 `memory.db`，不并进 `chat.db`**：台账库带着 `fallbackToDestructiveMigration()`，
 * 覆盖安装时结构一变就把 7 天的对话整库重建。摘要与画像是要给用户"看得见、删得掉"的东西
 * （契约 §5.3），跟那张可丢的表绑在一起等于允许它被悄悄清掉。两张库各自演化，互不牵连。
 *
 * 列名与契约 §2 的字段逐字对齐（同 `MemoryEnvelope.kt` 的理由：样例 JSON、文档、代码不必再对一次字典）。
 * 枚举一律按名字存，不用 ordinal（同 [TurnEntity] 那条）。
 */
@Entity(tableName = "memory_summary")
data class MemoryEntity(
    @PrimaryKey @ColumnInfo(name = "id") val id: String,
    @ColumnInfo(name = "layer") val layer: String,
    @ColumnInfo(name = "kind") val kind: String,
    @ColumnInfo(name = "content") val content: String,
    @ColumnInfo(name = "structured") val structured: String?,
    @ColumnInfo(name = "source") val source: String,
    @ColumnInfo(name = "createdAtMs") val createdAtMs: Long,
    @ColumnInfo(name = "lastUsedAtMs") val lastUsedAtMs: Long,
    /** provenance 用逗号拼一列：批 A 只读不查（家底页显示"来自哪几轮"），不为它建关联表 */
    @ColumnInfo(name = "provenance") val provenance: String,
    @ColumnInfo(name = "storage") val storage: String,
    @ColumnInfo(name = "egress") val egress: String,
    @ColumnInfo(name = "sensitivity") val sensitivity: String,
    @ColumnInfo(name = "retention") val retention: String,
    @ColumnInfo(name = "redacted") val redacted: Boolean,
    @ColumnInfo(name = "visible") val visible: Boolean,
    @ColumnInfo(name = "deletable") val deletable: Boolean,
    @ColumnInfo(name = "supersedes") val supersedes: String?,
) {
    fun toEntry(): MemoryEntry = MemoryEntry(
        id = id,
        layer = MemoryLayer.valueOf(layer),
        kind = MemoryKind.valueOf(kind),
        content = content,
        structured = structured,
        source = MemorySource.valueOf(source),
        createdAtMs = createdAtMs,
        lastUsedAtMs = lastUsedAtMs,
        provenance = if (provenance.isBlank()) emptyList() else provenance.split(","),
        storage = MemoryStorage.valueOf(storage),
        egress = MemoryEgress.valueOf(egress),
        sensitivity = MemorySensitivity.valueOf(sensitivity),
        retention = MemoryRetention.valueOf(retention),
        redacted = redacted,
        visible = visible,
        deletable = deletable,
        supersedes = supersedes,
    )

    companion object {
        fun of(e: MemoryEntry) = MemoryEntity(
            id = e.id,
            layer = e.layer.name,
            kind = e.kind.name,
            content = e.content,
            structured = e.structured,
            source = e.source.name,
            createdAtMs = e.createdAtMs,
            lastUsedAtMs = e.lastUsedAtMs,
            provenance = e.provenance.joinToString(","),
            storage = e.storage.name,
            egress = e.egress.name,
            sensitivity = e.sensitivity.name,
            retention = e.retention.name,
            redacted = e.redacted,
            visible = e.visible,
            deletable = e.deletable,
            supersedes = e.supersedes,
        )
    }
}

@Dao
interface MemoryDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun put(row: MemoryEntity)

    /** 只留当前那一条（契约 §1 L2 保留列「最多 1 条」） */
    @Query("SELECT * FROM memory_summary WHERE layer = :layer ORDER BY createdAtMs DESC LIMIT 1")
    fun latest(layer: String): MemoryEntity?

    @Query("DELETE FROM memory_summary WHERE layer = :layer")
    fun deleteLayer(layer: String)

    @Query("UPDATE memory_summary SET lastUsedAtMs = :nowMs WHERE id = :id")
    fun touch(id: String, nowMs: Long)

    @Query("SELECT COUNT(*) FROM memory_summary WHERE layer = :layer")
    fun count(layer: String): Int
}

/**
 * L3 画像行（批 B；契约 §1 表名 `memory_profile`、§2 统一信封 17 列，列名与 [MemoryEntity] 逐字相同）。
 *
 * **为什么不复用 [MemoryEntity] 一张表按 layer 分**：契约 §1 的落点写的是两张表（`memory_summary` /
 * `memory_profile`），而 Room 一个实体类只认一张表。列的映射逻辑仍只写一份（都走 [MemoryEntry] 这一头），
 * 于是"两张表"是文档口径，不是两套字段。
 *
 * 仍在**同一个 `memory.db`** 里（IA §5 定案：备份/清理/迁移只有一处要管，
 * 另开库就会出现"清了聊天，画像还在"那种事）。
 */
@Entity(tableName = "memory_profile")
data class ProfileEntity(
    @PrimaryKey @ColumnInfo(name = "id") val id: String,
    @ColumnInfo(name = "layer") val layer: String,
    @ColumnInfo(name = "kind") val kind: String,
    @ColumnInfo(name = "content") val content: String,
    @ColumnInfo(name = "structured") val structured: String?,
    @ColumnInfo(name = "source") val source: String,
    @ColumnInfo(name = "createdAtMs") val createdAtMs: Long,
    @ColumnInfo(name = "lastUsedAtMs") val lastUsedAtMs: Long,
    @ColumnInfo(name = "provenance") val provenance: String,
    @ColumnInfo(name = "storage") val storage: String,
    @ColumnInfo(name = "egress") val egress: String,
    @ColumnInfo(name = "sensitivity") val sensitivity: String,
    @ColumnInfo(name = "retention") val retention: String,
    @ColumnInfo(name = "redacted") val redacted: Boolean,
    @ColumnInfo(name = "visible") val visible: Boolean,
    @ColumnInfo(name = "deletable") val deletable: Boolean,
    @ColumnInfo(name = "supersedes") val supersedes: String?,
) {
    /** 借 [MemoryEntity] 的那一份 17 列映射，两张表对信封的理解不许各写一遍 */
    fun toEntry(): MemoryEntry = MemoryEntity(
        id, layer, kind, content, structured, source, createdAtMs, lastUsedAtMs, provenance,
        storage, egress, sensitivity, retention, redacted, visible, deletable, supersedes,
    ).toEntry()

    companion object {
        fun of(e: MemoryEntry): ProfileEntity {
            val m = MemoryEntity.of(e)
            return ProfileEntity(
                m.id, m.layer, m.kind, m.content, m.structured, m.source, m.createdAtMs, m.lastUsedAtMs,
                m.provenance, m.storage, m.egress, m.sensitivity, m.retention, m.redacted, m.visible,
                m.deletable, m.supersedes,
            )
        }
    }
}

@Dao
interface ProfileDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun put(row: ProfileEntity)

    /** 家底页逐条列，故给全量。按写入先后排（界面上再按域分组） */
    @Query("SELECT * FROM memory_profile ORDER BY createdAtMs ASC, id ASC")
    fun all(): List<ProfileEntity>

    @Query("SELECT COUNT(*) FROM memory_profile")
    fun count(): Int

    @Query("DELETE FROM memory_profile WHERE id = :id")
    fun delete(id: String)

    @Query("DELETE FROM memory_profile")
    fun clear()

    @Query("UPDATE memory_profile SET lastUsedAtMs = :nowMs WHERE id = :id")
    fun touch(id: String, nowMs: Long)
}

/**
 * 1 → 2：**只加表，不动老表**（`memory_summary` 一个字节都不碰）。
 *
 * 为什么不靠 `fallbackToDestructiveMigration()` 兜过去：那个兜底是"结构对不上就重建库"，
 * 而画像正是用户在家底页逐条删过、改过的东西 —— 一次覆盖安装把画像清光，
 * 等于把"看得见删得掉"变成"看不见也没了"。加性迁移写死在这里，老用户升上来画像还在。
 * （列定义与 [ProfileEntity] 一一对应；Room 不校验我手写的 SQL，建错表在下面的迁移单测里会红。）
 */
internal val MEMORY_MIGRATION_1_2 = object : Migration(1, 2) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `memory_profile` (" +
                "`id` TEXT NOT NULL, `layer` TEXT NOT NULL, `kind` TEXT NOT NULL, `content` TEXT NOT NULL," +
                "`structured` TEXT, `source` TEXT NOT NULL, `createdAtMs` INTEGER NOT NULL," +
                "`lastUsedAtMs` INTEGER NOT NULL, `provenance` TEXT NOT NULL, `storage` TEXT NOT NULL," +
                "`egress` TEXT NOT NULL, `sensitivity` TEXT NOT NULL, `retention` TEXT NOT NULL," +
                "`redacted` INTEGER NOT NULL, `visible` INTEGER NOT NULL, `deletable` INTEGER NOT NULL," +
                "`supersedes` TEXT, PRIMARY KEY(`id`))"
        )
    }
}

@Database(entities = [MemoryEntity::class, ProfileEntity::class], version = 2, exportSchema = false)
abstract class MemoryDatabase : RoomDatabase() {
    abstract fun memoryDao(): MemoryDao
    abstract fun profileDao(): ProfileDao

    companion object {
        @Volatile
        private var instance: MemoryDatabase? = null

        fun get(context: Context): MemoryDatabase = instance ?: synchronized(this) {
            instance ?: Room.databaseBuilder(context, MemoryDatabase::class.java, "memory.db")
                .allowMainThreadQueries()
                // 老库（v1，只有摘要表）升上来走上面的加性迁移；摘要本身可以从时间线重压，丢了不心疼
                .addMigrations(MEMORY_MIGRATION_1_2)
                // 真正的兜底：连迁移表都对不上时不崩给用户看。**v1→v2 走不到这里**，
                // 真走到这里说明库被外部改坏了，画像留不住是次要的
                .fallbackToDestructiveMigration()
                .build()
                .also { instance = it }
        }
    }
}

/**
 * [MemoryStore] 的 Room 实现。**每个方法都自己吞异常**（同 [RoomTurnStore] 的纪律）：
 * 落盘失败不许让记账那条线停摆，更不许把堆栈甩到 UI 上。
 * 批 A 只有 L2 有表；批 B 起 L3 有 `memory_profile`，两侧在同一份 [MemoryEntry] 信封上对齐。
 */
class RoomMemoryStore(context: Context) : MemoryStore {
    private val dao = MemoryDatabase.get(context).memoryDao()
    private val pdao = MemoryDatabase.get(context).profileDao()

    override fun putSummary(entry: MemoryEntry) {
        if (entry.stub) return                       // 契约 §2.2：STUB 永不落库（落库这层再兜一次）
        if (entry.layer != MemoryLayer.L2_SUMMARY) return
        runCatching {
            dao.deleteLayer(MemoryLayer.L2_SUMMARY.name)   // ROLLING：新的进来，被取代的那条不留
            dao.put(MemoryEntity.of(entry))
        }
    }

    override fun latestSummary(): MemoryEntry? =
        runCatching { dao.latest(MemoryLayer.L2_SUMMARY.name)?.toEntry() }.getOrNull()

    override fun putProfile(entry: MemoryEntry) {
        if (entry.stub) return                                          // 同一道闸，画像侧也兜一次
        if (entry.layer != MemoryLayer.L3_PROFILE || !entry.kind.isProfileField) return
        if (entry.id.isBlank()) return
        runCatching { pdao.put(ProfileEntity.of(entry)) }               // REPLACE：同 id 不裂成两行
    }

    override fun profiles(): List<MemoryEntry> =
        runCatching { pdao.all().map { it.toEntry() } }.getOrDefault(emptyList())

    override fun deleteProfile(id: String): Boolean =
        runCatching { pdao.delete(id); true }.getOrDefault(false)

    override fun profileCount(): Int = runCatching { pdao.count() }.getOrDefault(0)

    override fun touch(id: String, nowMs: Long) {
        runCatching {
            dao.touch(id, nowMs)
            pdao.touch(id, nowMs)          // L3 的沉底判据（定案 3：只停上行 + 标注，不自动删）
        }
    }

    override fun clearSummary() {
        runCatching { dao.deleteLayer(MemoryLayer.L2_SUMMARY.name) }
    }

    override fun clearProfile() {
        runCatching { pdao.clear() }
    }
}

/**
 * 装配（形状照 [conversationLogWithDb]：宿主在运行时装配处调一次，先把库里那条读回来）。
 * Room 起不来就退回内存档 —— **不许因为落盘失败就不记账**，彩排台上照样能看到摘要，只是重启会丢；
 * 日志里说清用的哪一档，别让人以为落盘了。
 *
 * 批 B 多带两个宿主口径：[profileCursor]（扫到过第几轮，存 prefs —— 见
 * [com.carpet.satdemo.core.memory.ProfileCursor] 那条"删掉的画像不许复活"）与
 * [profileGrid]（说那句话时的约 10 公里网格，取不到定位就 null）。
 */
fun memoryLedgerWithDb(
    context: Context,
    log: (String) -> Unit = {},
    profileCursor: ProfileCursor = InMemoryProfileCursor(),
    profileGrid: () -> ProfileExtractor.CoarseGrid? = { null },
): Pair<MemoryLedger, MemoryStore> {
    val store: MemoryStore = runCatching { RoomMemoryStore(context) as MemoryStore }
        .getOrElse {
            log("记忆落盘打不开，退回内存档（重启即丢）：${it::class.java.simpleName}")
            InMemoryMemoryStore()
        }
    return MemoryLedger(
        store,
        log = { line -> log("记忆层｜$line") },
        profileCursor = profileCursor,
        profileGrid = profileGrid,
    ) to store
}
