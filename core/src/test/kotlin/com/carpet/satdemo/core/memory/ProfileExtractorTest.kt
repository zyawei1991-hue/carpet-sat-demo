package com.carpet.satdemo.core.memory

import com.carpet.satdemo.core.ai.ReplySource
import com.carpet.satdemo.core.ai.Turn
import com.carpet.satdemo.core.ai.TurnFrom
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * **L3 画像抽取器**（批 B）：六个字段各认什么句式、什么坚决不认。
 *
 * 这一份单测钉的是"画像是车主亲口说的"这句话的字面意思 —— 三层里只有 L3 承诺
 * `source=USER_EXPLICIT`，一旦抽取器把 AI 的猜测或一次行程当成画像，
 * 家底页就会把"我们猜的"摆成"你说过的"，而用户是按后者去核对和删除的。
 */
class ProfileExtractorTest {

    /** 一问一答算一轮；[from] 让多个窗口接在同一条时间线上（轮次 id 不复用） */
    private fun rounds(texts: List<String>, from: Int = 1) =
        texts.mapIndexed { i, t ->
            listOf(
                Turn(TurnFrom.Me, t, ReplySource.LocalRule, turnId = "t${from + i}"),
                Turn(TurnFrom.Ai, "好的", ReplySource.Model, turnId = "t${from + i}"),
            )
        }.flatten()

    private fun kinds(turns: List<Turn>, grid: ProfileExtractor.CoarseGrid? = null) =
        ProfileExtractor.extract(turns, grid = grid).associate { it.kind to it }

    private fun text(turns: List<Turn>, kind: MemoryKind): String? = kinds(turns)[kind]?.text

    // ── 六个字段 ────────────────────────────────────────────────────────────────

    @Test
    fun `六个字段各有一条亲口声明能抽出来`() {
        val t = rounds(
            listOf(
                "以后叫我王老板",
                "我儿子叫小明",
                "我常去怀柔农家院吃饭",
                "我不吃香菜",
                "这车一般加95号",
                "每天7点半提醒我带钥匙",
            )
        )
        val got = kinds(t)
        assertEquals(MemoryKind.FORM_OF_ADDRESS, got[MemoryKind.FORM_OF_ADDRESS]?.kind)
        assertEquals("王老板", text(t, MemoryKind.FORM_OF_ADDRESS))
        assertEquals("儿子叫小明", text(t, MemoryKind.FAMILY_ADDRESS))
        assertEquals("怀柔农家院", text(t, MemoryKind.FREQUENT_PLACE))
        assertEquals("不吃香菜", text(t, MemoryKind.TASTE))
        assertEquals("加95", text(t, MemoryKind.VEHICLE_HABIT))
        assertEquals("每天 07:30 提醒：带钥匙", text(t, MemoryKind.REMINDER_PREF))
        assertEquals(6, got.size, "六个字段都该有一条：${got.keys}")
        got.values.forEach { assertTrue(it.turnId.isNotBlank(), "${it.kind} 没带来源轮次") }
    }

    @Test
    fun `家人称呼的两种说法落进同一条`() {
        assertEquals("女儿叫朵朵", kinds(rounds(listOf("我女儿叫朵朵")))[MemoryKind.FAMILY_ADDRESS]?.text)
        assertEquals("女儿叫朵朵", kinds(rounds(listOf("朵朵是我女儿")))[MemoryKind.FAMILY_ADDRESS]?.text)
        // 「他是我妈」这种回指不是称呼：名字太短，抽不出来
        assertTrue(kinds(rounds(listOf("他是我妈"))).none { it.key == MemoryKind.FAMILY_ADDRESS })
    }

    // ── 只认车主亲口说 ───────────────────────────────────────────────────────────

    @Test
    fun `AI 说过的话抽不成画像`() {
        val t = listOf(
            Turn(TurnFrom.Ai, "以后叫我王老板，我常去怀柔农家院", ReplySource.Model, turnId = "a1"),
            Turn(TurnFrom.Ai, "我不吃香菜", ReplySource.Model, turnId = "a2"),
        )
        assertEquals(emptyList(), ProfileExtractor.extract(t), "模型自己的话变成了车主说过的画像")
    }

    @Test
    fun `一次行程不是习惯，带频率词才算`() {
        assertNull(text(rounds(listOf("上周去了趟农家院")), MemoryKind.FREQUENT_PLACE))
        assertEquals("农家院", text(rounds(listOf("我常去农家院吃饭")), MemoryKind.FREQUENT_PLACE))
    }

    @Test
    fun `fromRound 之后的窗口才扫，扫过的轮不重复抽`() {
        val all = rounds(listOf("叫我王老板"), from = 1) + rounds(listOf("我不吃香菜"), from = 2)
        // 第 0 轮刚说完时台账里只有这一轮，抽出来就只有称呼
        val first = ProfileExtractor.extract(all.take(2), fromRound = 0)
        assertEquals(listOf(MemoryKind.FORM_OF_ADDRESS), first.map { it.kind })
        // 游标推到第 1 轮：第 0 轮那句"叫我王老板"不再重扫，只出这一轮新说的忌口
        val next = ProfileExtractor.extract(all, fromRound = 1)
        assertEquals(listOf(MemoryKind.TASTE), next.map { it.kind })
        assertEquals(emptyList(), ProfileExtractor.extract(all, fromRound = 2))
    }

    // ── 红线（契约 §5.1 / §5.2）────────────────────────────────────────────────

    @Test
    fun `门牌与经纬度进不了画像，自起名留在`() {
        val t = rounds(listOf("我常去红螺路18号那边吃饭", "我常去怀柔农家院"))
        val places = ProfileExtractor.extract(t).filter { it.kind == MemoryKind.FREQUENT_PLACE }
        assertEquals(listOf("怀柔农家院"), places.map { it.text }, "带门牌的那句成了常去地点：$places")
        assertTrue(places.none { it.text.contains("18号") })
        // 经纬度直接不成条目
        assertTrue(ProfileExtractor.extract(rounds(listOf("我常去 40.123456,116.654321 那家"))).none { it.kind == MemoryKind.FREQUENT_PLACE })
    }

    @Test
    fun `凭据与健康数值一个字都不落，别的一照抽`() {
        val secret = "sk-abcdefghijklmnop1234"
        val t = rounds(
            listOf(
                "我的 api_key 是 $secret",
                "我血压 130/85 有点高",
                "叫我王老板",
            )
        )
        val got = ProfileExtractor.extract(t)
        val blob = got.joinToString("|") { "${it.text}${it.structured ?: ""}" }
        assertFalse(blob.contains(secret) || blob.contains("sk-"), "凭据进了画像候选：$blob")
        assertFalse(blob.contains("130/85"), "健康数值进了画像候选：$blob")
        assertTrue(got.any { it.kind == MemoryKind.FORM_OF_ADDRESS }, "干净的那条要留在：$got")
    }

    @Test
    fun `车牌落库前掩码，原号一个字符都不留`() {
        val plate = "沪A12345"
        // 同一小句里说车牌 + 习惯：掩码要落进 structured 的 plateMasked（§2.1 那张表）
        val t = rounds(listOf("我车牌是$plate 这车一般加95号"))
        val habit = assertNotNull(kinds(t)[MemoryKind.VEHICLE_HABIT], "带车牌的一句没抽出用车习惯")
        val blob = habit.text + (habit.structured ?: "")
        assertFalse(blob.contains(plate), "明文车牌进了画像：$blob")
        assertTrue(blob.contains("沪A·****5"), "structured 里没留掩码车牌：$blob")
    }

    @Test
    fun `条目正文再过一次闸：粘密钥进编辑框也落不成条目`() {
        val secret = "sk-abcdefghijklmnop1234"
        val fact = ProfileExtractor.ProfileFact(MemoryKind.FORM_OF_ADDRESS, "叫$secret", "t9")
        assertNull(ProfileExtractor.entry(fact, 1L), "踩红线的正文照样生成了信封")
    }

    // ── 粗略网格（契约 §2.1 的 FREQUENT_PLACE 形状）──────────────────────────────

    @Test
    fun `常去地点只存一大格，精度写在条目里`() {
        val g = assertNotNull(ProfileExtractor.coarseGrid(40.42, 116.58))
        assertEquals(10, g.precisionKm)
        assertFalse(g.grid.contains("40.42"), "网格比 10 公里还细：${g.grid}")
        val s = assertNotNull(kinds(rounds(listOf("我常去怀柔农家院")), grid = g)[MemoryKind.FREQUENT_PLACE]?.structured)
        assertTrue(s.contains(g.grid) && s.contains("\"precisionKm\":10"), s)
        assertTrue(s.contains("怀柔农家院") || s.contains("农家院"), "label 没进 structured：$s")
    }

    @Test
    fun `没定位就不带网格，不许编一个点冒充 GPS`() {
        assertNull(ProfileExtractor.coarseGrid(0.0, 0.0))
        assertNull(ProfileExtractor.coarseGrid(120.0, 30.0), "纬度越界还生成网格")
        val f = assertNotNull(kinds(rounds(listOf("我常去怀柔农家院")))[MemoryKind.FREQUENT_PLACE])
        val s = assertNotNull(f.structured)
        assertFalse(s.contains("grid"), "没有定位却写出了网格：$s")
    }

    @Test
    fun `用车习惯的 structured 是 plateMasked 加 habit，提醒的是时分与事项`() {
        val v = assertNotNull(kinds(rounds(listOf("这车一般加95号")))[MemoryKind.VEHICLE_HABIT])
        val vs = assertNotNull(v.structured, "用车习惯没带 {plateMasked, habit}")
        assertTrue(vs.contains("plateMasked") && vs.contains("95"), vs)
        val r = assertNotNull(kinds(rounds(listOf("每天7点半提醒我带钥匙")))[MemoryKind.REMINDER_PREF])
        val rs = assertNotNull(r.structured, "提醒偏好没带 {hour, minute, topic}")
        assertTrue(rs.contains("\"hour\":7") && rs.contains("\"minute\":30") && rs.contains("带钥匙"), rs)
        // 称呼与忌口按 §2.1 就是 null，别自造形状
        assertNull(kinds(rounds(listOf("叫我王老板")))[MemoryKind.FORM_OF_ADDRESS]?.structured)
        assertNull(kinds(rounds(listOf("我不吃香菜")))[MemoryKind.TASTE]?.structured)
    }

    // ── 信封（契约 §2）─────────────────────────────────────────────────────────

    @Test
    fun `L3 信封六项固定：NEVER、UNTIL_DELETED、可见可删、来源必填`() {
        val f = assertNotNull(kinds(rounds(listOf("叫我王老板")))[MemoryKind.FORM_OF_ADDRESS])
        val e = assertNotNull(ProfileExtractor.entry(f, 1_797_122_040_000L))
        assertEquals(MemoryLayer.L3_PROFILE, e.layer)
        assertEquals(MemoryEgress.NEVER, e.egress, "画像可以出网 = 三条红线白写")
        assertEquals(MemoryRetention.UNTIL_DELETED, e.retention)
        assertEquals(MemorySource.USER_EXPLICIT, e.source)
        assertEquals(MemoryStorage.LOCAL, e.storage)
        assertEquals(MemorySensitivity.PERSONAL, e.sensitivity)
        assertTrue(e.visible && e.deletable && e.redacted, "看不见删不掉的记忆不做：$e")
        assertEquals(listOf("t1"), e.provenance)
        assertTrue(e.id.startsWith("L3_PROFILE/FORM_OF_ADDRESS/"), e.id)
        assertEquals(1_797_122_040_000L, e.createdAtMs)
        assertEquals(0L, e.lastUsedAtMs)

        // 来源缺失的候选生不成信封（答不出"哪句来的"就不该有这条）
        assertNull(ProfileExtractor.entry(f.copy(turnId = ""), 1L))
    }

    @Test
    fun `同 kind 同正文的 id 一致，改一个字就换一条`() {
        val a = assertNotNull(ProfileExtractor.entry(ProfileExtractor.ProfileFact(MemoryKind.TASTE, "不吃香菜", "t3"), 1L))
        val b = assertNotNull(ProfileExtractor.entry(ProfileExtractor.ProfileFact(MemoryKind.TASTE, "不吃香菜", "t3"), 9L))
        assertEquals(a.id, b.id, "同一句话算出两个 id，去重就靠不上")
        val c = assertNotNull(ProfileExtractor.entry(ProfileExtractor.ProfileFact(MemoryKind.TASTE, "不吃葱", "t3"), 1L))
        assertFalse(a.id == c.id)
    }

    @Test
    fun `改值后的 structured 跟着重算，网格与掩码车牌不丢`() {
        val g = assertNotNull(ProfileExtractor.coarseGrid(40.42, 116.58))
        val place = assertNotNull(kinds(rounds(listOf("我常去怀柔农家院")), grid = g)[MemoryKind.FREQUENT_PLACE])
        val after = assertNotNull(ProfileExtractor.restructure(MemoryKind.FREQUENT_PLACE, "农家小院", place.structured))
        assertTrue(after.contains(g.grid), "改名字把网格丢了：$after")
        assertTrue(after.contains("农家小院"), "改完的新名字没进 structured：$after")

        val v = assertNotNull(kinds(rounds(listOf("我车牌沪A12345，习惯停在万象城")))[MemoryKind.VEHICLE_HABIT])
        val changed = assertNotNull(ProfileExtractor.restructure(MemoryKind.VEHICLE_HABIT, "常停在万象里", v.structured))
        assertTrue(changed.contains("沪A·****5"), "改值把掩码车牌丢了：$changed")
        assertFalse(changed.contains("沪A12345"), "改值之后冒出明文车牌：$changed")
    }

    @Test
    fun `六个字段都在家底页的域投影里有一处归属`() {
        ProfileExtractor.L3_ORDER.forEach { k ->
            val d = com.carpet.satdemo.core.ai.Domain.ofProfileKind(k)
            assertTrue(d.label.isNotBlank() && d.role.isNotBlank(), "$k 的域归属是空的")
        }
        assertEquals(6, ProfileExtractor.L3_ORDER.size, ProfileExtractor.L3_ORDER.toString())
        assertEquals(
            setOf(MemoryKind.FORM_OF_ADDRESS, MemoryKind.FAMILY_ADDRESS, MemoryKind.FREQUENT_PLACE,
                MemoryKind.TASTE, MemoryKind.VEHICLE_HABIT, MemoryKind.REMINDER_PREF),
            ProfileExtractor.L3_KINDS, "画像字段被扩了（定案 1：不扩字段）"
        )
        // 用车习惯归车域、家人称呼归家域，其余归生活域（IA §2 那张表的口径）
        assertEquals(com.carpet.satdemo.core.ai.Domain.CAR, com.carpet.satdemo.core.ai.Domain.ofProfileKind(MemoryKind.VEHICLE_HABIT))
        assertEquals(com.carpet.satdemo.core.ai.Domain.HOME, com.carpet.satdemo.core.ai.Domain.ofProfileKind(MemoryKind.FAMILY_ADDRESS))
        assertEquals(com.carpet.satdemo.core.ai.Domain.LIFE, com.carpet.satdemo.core.ai.Domain.ofProfileKind(MemoryKind.TASTE))
    }

    @Test
    fun `人读的网格与掩码话术：没定位就说没存位置`() {
        val g = assertNotNull(ProfileExtractor.coarseGrid(40.42, 116.58))
        val with = assertNotNull(ProfileExtractor.entry(assertNotNull(kinds(rounds(listOf("我常去怀柔农家院")), grid = g)[MemoryKind.FREQUENT_PLACE]), 1L))
        val hint = ProfileExtractor.structuredHint(with.kind, with.structured)
        assertTrue(hint.contains(g.grid) && hint.contains("不是门牌"), hint)
        val bare = assertNotNull(ProfileExtractor.entry(assertNotNull(kinds(rounds(listOf("我常去怀柔农家院")))[MemoryKind.FREQUENT_PLACE]), 1L))
        assertEquals("只存名字，没存位置 · 存本机", ProfileExtractor.structuredHint(bare.kind, bare.structured))
    }
}
