package com.carpet.satdemo.core.vitals

import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.StandardCopyOption

/**
 * 体征台账的持久化缝。
 *
 * PM 12-10 拍板：本阶段体征落 **APP 本地**（本机持久化，不依赖网络），演示够用；
 * 未来若转云端（服务器出后端接口），只需换一个 [VitalPersistence] 实现 ——
 * [VitalBridge] 的 Port→Store 抽象、事实表、RCS 记法、卡片契约统统不动。
 *
 * 这里刻意不碰 Android SharedPreferences：core 是纯 JVM 模块，可单测；
 * App 层把 [JsonFileVitalPersistence] 指到自己的 filesDir 即可。
 */
interface VitalPersistence {
    /** 启动时读回上一次落库的快照；没有或坏了就返回空（不让脏文件崩掉 App） */
    fun load(): List<VitalReading>

    /** 快照整份落盘。整份换，不做增量追加 */
    fun save(readings: List<VitalReading>)
}

/** 空实现：默认行为=只在内存里，不落盘。保持老测试与老调用点无需改动 */
object NoopVitalPersistence : VitalPersistence {
    override fun load(): List<VitalReading> = emptyList()
    override fun save(readings: List<VitalReading>) = Unit
}

/**
 * JSON 文件持久化：把整份快照写到一个文件。
 *
 * 写入走"临时文件 + 原子替换"，避免写到一半被杀进程留个半截 JSON ——
 * 下一次 load 读到坏文件就整份数据没了。
 */
class JsonFileVitalPersistence(path: String) : VitalPersistence {

    private val target: Path = Paths.get(path)
    private val json = Json { ignoreUnknownKeys = true }

    override fun load(): List<VitalReading> {
        if (!Files.exists(target)) return emptyList()
        return try {
            json.decodeFromString(ListSerializer(VitalReading.serializer()), Files.readString(target))
        } catch (t: Throwable) {
            // 坏文件当作没有。数据源头是真戒指 SDK，重连后自然重新落一份。
            emptyList()
        }
    }

    override fun save(readings: List<VitalReading>) {
        val tmp = target.resolveSibling(target.fileName.toString() + ".tmp")
        Files.createDirectories(target.parent ?: Paths.get("."))
        Files.writeString(tmp, json.encodeToString(ListSerializer(VitalReading.serializer()), readings))
        try {
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING)
        }
    }
}
