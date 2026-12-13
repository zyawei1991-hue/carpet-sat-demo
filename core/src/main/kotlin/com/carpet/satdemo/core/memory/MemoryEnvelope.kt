package com.carpet.satdemo.core.memory

import java.security.MessageDigest

/**
 * 记忆条目的**统一信封**（契约 `docs/MEMORY-DATA-CONTRACT.md` §2，12-13 owner 拍板以那份为结构基线）。
 *
 * 这里只放**形状**，不放落盘：`:core` 是纯 JVM 模块、不引 Room（同 [com.carpet.satdemo.core.ai.TurnStore]
 * 那条接缝纪律），Room 实现住在 app 的 `MemoryDatabase.kt`，彩排台与单测走内存档。
 *
 * 字段名与契约表逐字对齐（`id/layer/kind/content/structured/source/createdAtMs/lastUsedAtMs/
 * provenance/storage/egress/sensitivity/retention/redacted/visible/deletable/supersedes`），
 * 为的是**样例 JSON 和代码不必再对一次字典**：三段模拟样例（`memory-sample-2/3-*.json`）
 * 就是照这套名字写的，改名成本应该落在文档而不是将来的迁移上（owner 12-13 定案 2 同一思路）。
 */

/** 层归属（契约 §1）。L1 是现有台账、不进这张表；这里出现的只有 L2/L3 */
enum class MemoryLayer { L1_CONTEXT, L2_SUMMARY, L3_PROFILE }

/**
 * 层内子类型（契约 §2.1）。
 * L1 = [TURN]；L2 = [FACT_SUMMARY]；L3 = 后面六个，**先定死这 6 个，不扩字段**（owner 12-13 定案 1：
 * 扩字段等于扩"可上行面"）。加值可以，删值不行 —— 老记录按名字读，删了就解不出来（同 ReplySource 那条）。
 */
enum class MemoryKind {
    TURN,
    FACT_SUMMARY,
    FORM_OF_ADDRESS,
    FAMILY_ADDRESS,
    FREQUENT_PLACE,
    TASTE,
    VEHICLE_HABIT,
    REMINDER_PREF,
    ;

    /** 这一类归 L3 画像（批 B 才落表）。L2 摘要里只有 [FACT_SUMMARY] 一条 */
    val isProfileField: Boolean get() = this != TURN && this != FACT_SUMMARY
}

/**
 * 来源档位（契约 §2.2）。[real] = 是不是"真发生过的事"。
 * **`STUB` 永不落库、永不进模型正文** —— 这一闸在 [MemoryLedger] 的写入路径把死，
 * 不靠调用方自觉：演示编造的东西一旦进了记忆层，下一轮就会以"车主说过"的名义回到 prompt。
 */
enum class MemorySource(val real: Boolean) {
    /** 用户明确说出来的事实 */
    USER_EXPLICIT(true),

    /** 我们的抽取器从多轮推出来的（须带 provenance，可解释） */
    DERIVED(true),

    /** 演示编造 */
    STUB(false),
}

/** 落点（契约 §3）。本轮全部 [LOCAL]，[CLOUD] 是预留位、未启用 */
enum class MemoryStorage { LOCAL, CLOUD }

/**
 * 出网档位（契约 §4.2）。**档位定义未动，动的是默认值**（owner 12-13 定案 4）：
 * L2 即便带 [GATED_C]，也要隐私中心**逐条显式开启**才真的进 prompt，默认 0 条上行。
 */
enum class MemoryEgress {
    /** 永不离开手机 —— L3 固定这一档 */
    NEVER,

    /** 过出网闸判定后才可能出 —— L2 喂模型时走这一档，但默认不开 */
    GATED_C,

    /** 仅进本机模型上下文，不出网（本地小模型方案，批 A 不启用） */
    CONTEXT_ONLY,
}

/** 敏感度（契约 §5.1）。[SENSITIVE] 的三样（凭据 / 健康 / 精确轨迹）根本不许成为条目，见 [MemoryRedlines] */
enum class MemorySensitivity { PUBLIC, PERSONAL, SENSITIVE }

/** 保留策略（契约 §4.1） */
enum class MemoryRetention {
    /** 新摘要取代旧摘要，旧的淘汰；喂模型时最多带 1 条 */
    ROLLING,

    /** 留到用户删 / 家底页移除。**久未使用只沉底不自动删**（owner 12-13 定案 3） */
    UNTIL_DELETED,
}

/**
 * L2 摘要里的一条事实。序列化后放在 [MemoryEntry.structured] 的 `facts` 数组里 ——
 * 契约 §2.1 只写了 L3 各 kind 的 structured 约定，L2 的没定；这里补上定义（**补定义，不是扩字段**）：
 * `{"facts":[{"kind":"FREQUENT_PLACE","text":"怀柔农家院","turn":"t3"}]}`。
 * 为什么要这份清单而不是只留一段人读文本：**per-field 显式开启**要按类过滤，
 * 家底页（批 B）要逐条显示与删除，"AI 记住的东西可解释"要能追到 turnId。
 */
data class MemoryFact(
    val kind: MemoryKind,
    val text: String,
    /** 这条事实来自哪一轮（[com.carpet.satdemo.core.ai.Turn.turnId]） */
    val turnId: String,
    val sensitivity: MemorySensitivity = MemorySensitivity.PERSONAL,
)

/**
 * 一条记忆。三层共用这套字段（契约 §2），某层用不上的取 null / 默认值。
 *
 * 不许出现"看起来无害"的附加字段：每多一列就多一个将来可能被上行的面（owner 12-13 定案 1、
 * 以及 `domains` 那一条「批 A 不进信封」的同一理由）。要加列得先回答"它新开放了哪一面上行"。
 */
data class MemoryEntry(
    /** 稳定唯一 id，格式 `<layer>/<kind>/<sha8>`，sha8 由 content + provenance 算（同契约 §2 示例） */
    val id: String,
    val layer: MemoryLayer,
    val kind: MemoryKind,
    /** 正文，**已脱敏后**的文本（红线过滤的结果见 [MemoryRedlines]） */
    val content: String,
    /** 结构化附加（JSON 文本）；无则 null */
    val structured: String? = null,
    val source: MemorySource,
    /** 条目产生那一刻的 Unix 毫秒，不是写入时刻现补 */
    val createdAtMs: Long,
    /** 最近一次被喂进模型/被使用的时刻；从未 = 0。久未使用的"沉底"判据靠它 */
    val lastUsedAtMs: Long = 0L,
    /** 来源轮次 id 数组；L2/L3 必填 —— 答不出"这条从哪句来的"的条目不许存在 */
    val provenance: List<String> = emptyList(),
    val storage: MemoryStorage = MemoryStorage.LOCAL,
    val egress: MemoryEgress,
    val sensitivity: MemorySensitivity,
    val retention: MemoryRetention,
    /** 是否经过脱敏/掩码 */
    val redacted: Boolean,
    /** 家底页可见。**L3 六字段必须 true** */
    val visible: Boolean,
    /** 可单条删。**L3 六字段必须 true** */
    val deletable: Boolean,
    /**
     * 本条目取代的那一条的 id；首条为 null。
     * L2 每轮滚动都带（契约 §2 原义）；**批 B 起 L3 也用**：称呼改口、家底页改值 = 新行指旧行后把旧行删掉，
     * 库里同时只留一条现值，但"这条是从哪条改来的"留得下来。加的是**用法**，不是新列。
     */
    val supersedes: String? = null,
) {
    /** 是不是"演示编造"。写入路径按这一条拒收（契约 §2.2） */
    val stub: Boolean get() = source == MemorySource.STUB
}

/** 契约 §2 的 id 口径：sha8 取 content+provenance 的 SHA-256 前 8 位十六进制 */
fun memoryId(layer: MemoryLayer, kind: MemoryKind, content: String, provenance: List<String>): String =
    "$layer/$kind/" + sha8(content + "|" + provenance.joinToString(","))

private fun sha8(s: String): String =
    MessageDigest.getInstance("SHA-256").digest(s.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }
        .take(8)
