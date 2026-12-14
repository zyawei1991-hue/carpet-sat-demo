package com.carpet.satdemo.core.vitals

import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths

/**
 * Phase A 补强 · 三段样例回归断言化。
 *
 * 直接读 docs/ 下已交付的三段样例（单一真相源），用**真实代码**重跑：
 *   sample-1(rawrecords) → YuchengProtocol.parse → sample-2(readings)
 *   sample-2 → VitalStore → sample-3(vitals.json)
 * 逐字段断言，防止"样例手写、代码另算"随时间漂移。样例文件找不到就 fail，
 * 绝不跳过——保证这三条断言一直在 CI 里盯着。
 */
class VitalSampleRegressionTest {

    private val json = Json { ignoreUnknownKeys = true }

    /** Gradle test 工作目录可能是 sat-demo/ 或 sat-demo/core/，逐个候选找样例 */
    private fun sample(name: String): Path {
        val candidates = listOf(
            Paths.get("docs", name),
            Paths.get("..", "docs", name),
            Paths.get("..", "..", "docs", name),
        )
        return candidates.firstOrNull { Files.exists(it) }
            ?: throw AssertionError("样例文件未找到: $name（已试 ${candidates.joinToString()}）")
    }

    /** JsonElement → Any?：数字按字面保 Long/Double，字符串原样，供 RawRecord.fields 用 */
    private fun toValue(e: JsonElement): Any? = when (e) {
        is JsonPrimitive -> when {
            e.isString -> e.content
            else -> {
                val s = e.content
                if (s.contains('.') || s.contains('e') || s.contains('E')) s.toDoubleOrNull() else s.toLongOrNull()
            }
        }
        else -> null
    }

    private fun loadRawRecords(name: String): List<YuchengProtocol.RawRecord> {
        val arr = json.parseToJsonElement(Files.readString(sample(name))) as JsonArray
        return arr.map { el ->
            val obj = el as JsonObject
            val type = (obj["type"] as JsonPrimitive).content.toInt()
            val fields = (obj["fields"] as JsonObject).entries.associate { (k, v) -> k to toValue(v) }
            YuchengProtocol.RawRecord(type, fields)
        }
    }

    @Test
    fun `rawrecords经真实协议解析等于sample2读数逐字段`() {
        val actual = loadRawRecords("vitals-sample-1-rawrecords.json")
            .flatMap { YuchengProtocol.parse(it) }
        val expected = json.decodeFromString<List<VitalReading>>(Files.readString(sample("vitals-sample-2-readings.json")))
        assertEquals(expected.size, actual.size, "读数条数")
        expected.zip(actual).forEach { (e, a) -> assertEquals(e, a, "逐字段比对 $e") }
    }

    @Test
    fun `readings灌进台账等于sample3落盘快照逐字段`() {
        val readings = json.decodeFromString<List<VitalReading>>(Files.readString(sample("vitals-sample-2-readings.json")))
        val store = VitalStore()
        store.upsertAll(readings)
        val expected = json.decodeFromString<List<VitalReading>>(Files.readString(sample("vitals-sample-3-vitals.json")))
        assertEquals(expected, store.current(), "台账快照顺序+字段")
        // 序列化文本也按同一份契约
        val encoded = json.encodeToString(ListSerializer(VitalReading.serializer()), store.current())
        assertEquals(expected, json.decodeFromString<List<VitalReading>>(encoded), "序列化往返")
    }

    @Test
    fun `sample3落盘文件能被JsonFilePersistence原样读回`() {
        val text = Files.readString(sample("vitals-sample-3-vitals.json"))
        val tmp = Files.createTempFile("tk8-sample3", ".json")
        try {
            Files.writeString(tmp, text)
            val reopened = VitalStore(JsonFileVitalPersistence(tmp.toString()))
            val expected = json.decodeFromString<List<VitalReading>>(text)
            assertEquals(expected, reopened.current(), "读回顺序+字段")
        } finally {
            Files.deleteIfExists(tmp)
        }
    }

    @Test
    fun `三段样例自洽性检查全部为真源且测量时刻一致`() {
        val readings = json.decodeFromString<List<VitalReading>>(Files.readString(sample("vitals-sample-2-readings.json")))
        assertTrue(readings.isNotEmpty())
        assertTrue(readings.all { it.source.real }, "样例全是 Device 真源")
        // 契约里这批样例固定测量时刻 2026-12-10 08:30+08
        assertTrue(readings.all { it.takenAtMs == 1_796_862_600_000L }, "测量时刻一致")
        // 血压两条共用时刻
        assertEquals(
            readings.first { it.kind == VitalKind.SystolicPressure }.takenAtMs,
            readings.first { it.kind == VitalKind.DiastolicPressure }.takenAtMs,
        )
    }
}
