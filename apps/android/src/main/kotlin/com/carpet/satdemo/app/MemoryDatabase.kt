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

@Database(entities = [MemoryEntity::class], version = 1, exportSchema = false)
abstract class MemoryDatabase : RoomDatabase() {
    abstract fun memoryDao(): MemoryDao

    companion object {
        @Volatile
        private var instance: MemoryDatabase? = null

        fun get(context: Context): MemoryDatabase = instance ?: synchronized(this) {
            instance ?: Room.databaseBuilder(context, MemoryDatabase::class.java, "memory.db")
                .allowMainThreadQueries()
                // 摘要可以从时间线重压出来，丢了不心疼；画像表批 B 建时再谈迁移
                .fallbackToDestructiveMigration()
                .build()
                .also { instance = it }
        }
    }
}

/**
 * [MemoryStore] 的 Room 实现。**每个方法都自己吞异常**（同 [RoomTurnStore] 的纪律）：
 * 落盘失败不许让记账那条线停摆，更不许把堆栈甩到 UI 上。
 * 批 A 只有 L2 有表，L3 侧是空实现 —— 但接口从第一天就是三层形状（契约 §4.3），
 * 批 B 建 `memory_profile` 时调用方一行都不用改。
 */
class RoomMemoryStore(context: Context) : MemoryStore {
    private val dao = MemoryDatabase.get(context).memoryDao()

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

    override fun profileCount(): Int = 0            // 批 B 之前恒为 0，家底页据此说"还没接"

    override fun touch(id: String, nowMs: Long) {
        runCatching { dao.touch(id, nowMs) }
    }

    override fun clearSummary() {
        runCatching { dao.deleteLayer(MemoryLayer.L2_SUMMARY.name) }
    }

    override fun clearProfile() {
        // 批 A 无表 = 空实现（级联的形状先摆在这里，批 B 填 DELETE）
    }
}

/**
 * 装配（形状照 [conversationLogWithDb]：宿主在运行时装配处调一次，先把库里那条读回来）。
 * Room 起不来就退回内存档 —— **不许因为落盘失败就不记账**，彩排台上照样能看到摘要，只是重启会丢；
 * 日志里说清用的哪一档，别让人以为落盘了。
 */
fun memoryLedgerWithDb(context: Context, log: (String) -> Unit = {}): Pair<MemoryLedger, MemoryStore> {
    val store: MemoryStore = runCatching { RoomMemoryStore(context) as MemoryStore }
        .getOrElse {
            log("记忆落盘打不开，退回内存档（重启即丢）：${it::class.java.simpleName}")
            InMemoryMemoryStore()
        }
    return MemoryLedger(store, log = { line -> log("记忆层｜$line") }) to store
}
