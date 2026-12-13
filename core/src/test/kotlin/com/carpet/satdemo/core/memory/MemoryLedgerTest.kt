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
 * 摘要**状态机**：触发、落库、逐条开启、作废（不跨窗）、清空级联（A-1 的记忆这一刀）。
 * 这里用内存档 [InMemoryMemoryStore]，与 app 侧 Room 实现同一套接口（形状照 TurnStore 那条接缝）。
 */
class MemoryLedgerTest {

    private fun rounds(texts: List<String>, from: Int = 1) =
        texts.mapIndexed { i, t ->
            listOf(
                Turn(TurnFrom.Me, t, ReplySource.LocalRule, turnId = "t${from + i}"),
                Turn(TurnFrom.Ai, "好的", ReplySource.Model, turnId = "t${from + i}"),
            )
        }.flatten()

    private val filler = listOf("嗯嗯", "对呀", "行吧", "好的", "是啊", "知道了", "没问题")

    @Test
    fun `满十轮压一次，落库并且 StateFlow 跟着换`() {
        val store = InMemoryMemoryStore()
        val notes = mutableListOf<String>()
        val ledger = MemoryLedger(store, log = { notes.add(it) }, nowMs = { 1_000L })
        assertNull(ledger.current())

        val first = ledger.onTurns(rounds(filler + listOf("叫我王老板", "我不吃香菜", "我常去怀柔农家院吃饭")))
        assertNotNull(first)
        assertEquals(first, ledger.current())
        assertEquals(first, store.latestSummary())
        assertEquals(first, ledger.summary.value)
        assertTrue(notes.any { it.contains("压出摘要") }, notes.toString())

        // 同一窗口再触发一次（时间线还会变）：没满下一个十轮就什么都不做
        assertNull(ledger.onTurns(rounds(filler + listOf("叫我王老板", "我不吃香菜", "我常去怀柔农家院吃饭"))))
    }

    @Test
    fun `第二个十轮换新摘要，库里始终只留一条`() {
        val store = InMemoryMemoryStore()
        val ledger = MemoryLedger(store, nowMs = { 2_000L })
        // 宿主传的是**整条时间线**（App 侧订阅 ConversationLog.turns），不是"这一窗"
        val window1 = rounds(filler + listOf("叫我王老板", "我不吃香菜", "我常去怀柔农家院吃饭"))
        val first = assertNotNull(ledger.onTurns(window1))
        val window2 = window1 + rounds(
            listOf("我一般加95号", "周末喜欢停在万象城", "行", "好", "嗯", "对", "是", "啊", "OK", "没问题"), from = 11
        )
        val second = assertNotNull(ledger.onTurns(window2))
        assertEquals(first.id, second.supersedes)
        assertEquals(second, store.latestSummary())
        // 契约 §4.1「最多留 1 条」：新的进来，被取代的那条不许还躺在库里
        assertEquals(1, store.summaryRowCount)
        assertTrue(store.summaryRowCount <= 1)
    }

    @Test
    fun `抽不到要点时轮数照样前进，日志里能和没满十轮分开`() {
        val store = InMemoryMemoryStore()
        val notes = mutableListOf<String>()
        val ledger = MemoryLedger(store, log = { notes.add(it) })
        assertNull(ledger.onTurns(rounds(List(10) { "嗯嗯" })))
        assertNull(store.latestSummary())
        assertTrue(notes.any { it.contains("没提取到可用要点") }, notes.toString())
        // 下一轮不许因为"这次没抽到"就立刻重试空抽
        assertTrue(notes.none { it.contains("满 11") }, notes.toString())
    }

    @Test
    fun `默认档不带附录，开启后才带并且盖使用时间`() {
        val store = InMemoryMemoryStore()
        var now = 1_000L
        val ledger = MemoryLedger(store, nowMs = { now })
        val e = assertNotNull(ledger.onTurns(rounds(filler + listOf("叫我王老板", "我不吃香菜", "我常去怀柔农家院吃饭"))))
        assertEquals(0L, e.lastUsedAtMs)
        assertEquals("", ledger.appendixFor(emptySet()))
        now = 5_000L
        assertTrue(ledger.appendixFor(setOf(MemoryKind.TASTE)).contains("香菜"))
        assertEquals(5_000L, assertNotNull(store.latestSummary()).lastUsedAtMs)
        // 没带出去就不算"被用过"
        assertEquals("", ledger.appendixFor(emptySet()))
        assertEquals(5_000L, store.latestSummary()?.lastUsedAtMs)
    }

    @Test
    fun `儿童域在听时一个字都不上行，开关全开也不行`() {
        val store = InMemoryMemoryStore()
        var now = 1_000L
        val ledger = MemoryLedger(store, nowMs = { now })
        val all = MemoryKind.entries.toSet()
        assertNotNull(ledger.onTurns(rounds(filler + listOf("叫我王老板", "我不吃香菜", "我常去怀柔农家院吃饭"))))
        // 红线①（域批 0 §8-4「儿童域不上行」）：传进来的布尔由 `Domain.isKidsFacing(滞回道)` 算，
        // 判据只有一处，这里钉的是"它为 true 时开关全开也带不出去、并且不算被用过"
        now = 2_000L
        assertEquals("", ledger.appendixFor(all, kidsFacing = true))
        // 拦的是上行，不是台账：摘要还在，家底页还列得出，也还删得掉
        assertNotNull(ledger.current())
        assertEquals(0L, assertNotNull(store.latestSummary()).lastUsedAtMs)
        now = 3_000L
        assertTrue(ledger.appendixFor(all, kidsFacing = false).contains("香菜"))
        assertEquals(3_000L, assertNotNull(store.latestSummary()).lastUsedAtMs)
    }

    @Test
    fun `新开话题作废摘要，上一个话题的要点不许跨窗`() {
        val store = InMemoryMemoryStore()
        val ledger = MemoryLedger(store, log = {}, nowMs = { 1L })
        assertNotNull(ledger.onTurns(rounds(filler + listOf("叫我王老板", "我不吃香菜", "我常去怀柔农家院吃饭"))))
        val withTaste = ledger.appendixFor(MemoryKind.entries.toSet())
        assertTrue(withTaste.isNotEmpty())
        ledger.invalidate("新开话题", atRounds = 10)
        assertNull(ledger.current())
        assertNull(store.latestSummary())
        assertEquals("", ledger.appendixFor(MemoryKind.entries.toSet()))
        // 基线是"此刻这 10 轮"：全量时间线继续喂（宿主每次都传整条），旧轮数不许再触发一次压缩
        assertNull(ledger.onTurns(rounds(listOf("嗯嗯"), from = 11)))
    }

    @Test
    fun `新开话题后满十个新轮才再压，旧那批要点不复活`() {
        val store = InMemoryMemoryStore()
        val ledger = MemoryLedger(store, log = {}, nowMs = { 1L })
        val window1 = rounds(filler + listOf("叫我王老板", "我不吃香菜", "我常去怀柔农家院吃饭"))
        assertNotNull(ledger.onTurns(window1))
        ledger.invalidate("新开话题", atRounds = SummaryCompressor.roundsOf(window1))
        // 现场就是这么翻车的：台账留着，时间线立刻又变一次。归零的写法在这里原地复活上一条摘要
        assertNull(ledger.onTurns(window1))
        val window2 = window1 + rounds(
            listOf("我一般加95号", "周末喜欢停在万象城", "行", "好", "嗯", "对", "是", "啊", "OK", "没问题"), from = 11
        )
        val next = assertNotNull(ledger.onTurns(window2))
        assertTrue(next.supersedes == null, "新摘要要接着往下数，不是把旧那份还回来：$next")
        assertTrue(ledger.appendixFor(MemoryKind.entries.toSet()).isNotEmpty())
    }

    @Test
    fun `清空级联一次收干净 L2 与 L3（A-1 的记忆这一刀）`() {
        val seed = listOf(
            MemoryEntry(
                id = "L2_SUMMARY/FACT_SUMMARY/aaaa0000", layer = MemoryLayer.L2_SUMMARY, kind = MemoryKind.FACT_SUMMARY,
                content = "· 忌口/口味：香菜", source = MemorySource.DERIVED, createdAtMs = 1L,
                egress = MemoryEgress.GATED_C, sensitivity = MemorySensitivity.PERSONAL,
                retention = MemoryRetention.ROLLING, redacted = true, visible = true, deletable = true,
            ),
            MemoryEntry(
                id = "L3_PROFILE/TASTE/bbbb0001", layer = MemoryLayer.L3_PROFILE, kind = MemoryKind.TASTE,
                content = "不吃香菜", source = MemorySource.USER_EXPLICIT, createdAtMs = 1L,
                egress = MemoryEgress.NEVER, sensitivity = MemorySensitivity.PERSONAL,
                retention = MemoryRetention.UNTIL_DELETED, redacted = false, visible = true, deletable = true,
            ),
        )
        val store = InMemoryMemoryStore(seed)
        val ledger = MemoryLedger(store, nowMs = { 2L })
        assertEquals(1, store.profileCount())
        assertNotNull(ledger.current())
        ledger.clearAll()
        assertNull(store.latestSummary())
        assertEquals(0, store.profileCount())
        assertNull(ledger.current())
    }

    @Test
    fun `STUB 条目两处都进不去：账本拒收，落库层再兜一次`() {
        val stub = MemoryEntry(
            id = "L2_SUMMARY/FACT_SUMMARY/cccc0002", layer = MemoryLayer.L2_SUMMARY, kind = MemoryKind.FACT_SUMMARY,
            content = "· 常去：演示编造的地点", source = MemorySource.STUB, createdAtMs = 1L,
            egress = MemoryEgress.GATED_C, sensitivity = MemorySensitivity.PERSONAL,
            retention = MemoryRetention.ROLLING, redacted = false, visible = true, deletable = true,
        )
        assertTrue(stub.stub)
        assertFalse(stub.source.real)
        val store = InMemoryMemoryStore()
        store.putSummary(stub)
        assertNull(store.latestSummary(), "演示编造的东西一旦落库，下一轮就以「车主说过」的名义回到 prompt")
        // 即便有人绕过账本直接拿它当当前摘要，附录也不带
        assertEquals("", SummaryCompressor.appendix(stub, MemoryKind.entries.toSet(), 1L))
    }

    @Test
    fun `信封 id 由内容与来源算，同输入同 id`() {
        val a = memoryId(MemoryLayer.L2_SUMMARY, MemoryKind.FACT_SUMMARY, "· 常去：怀柔农家院", listOf("t3"))
        val b = memoryId(MemoryLayer.L2_SUMMARY, MemoryKind.FACT_SUMMARY, "· 常去：怀柔农家院", listOf("t3"))
        val c = memoryId(MemoryLayer.L2_SUMMARY, MemoryKind.FACT_SUMMARY, "· 常去：怀柔农家院", listOf("t4"))
        assertEquals(a, b)
        assertTrue(a.startsWith("L2_SUMMARY/FACT_SUMMARY/"))
        assertEquals(32, a.length)   // 前缀 + sha8（契约 §2 的 id 口径）
        assertTrue(a != c)
    }

    // ── 批 B：L3 画像的落地、比对、删除、清 L2L3 ──────────────────────────────────

    /** 说一句话就一轮。画像不等满 10 轮（那是摘要的节奏），但游标要跟着轮数走 */
    private fun oneRound(text: String, id: String) = listOf(
        Turn(TurnFrom.Me, text, ReplySource.LocalRule, turnId = id),
        Turn(TurnFrom.Ai, "好的", ReplySource.Model, turnId = id),
    )

    @Test
    fun `画像在说出来的那一轮就落地，不等满十轮`() {
        val store = InMemoryMemoryStore()
        val notes = mutableListOf<String>()
        val ledger = MemoryLedger(store, log = { notes.add(it) }, nowMs = { 1_000L })
        val t = oneRound("叫我王老板", "r1")
        assertNull(ledger.onTurns(t), "没满十轮却压出了摘要")
        val rows = store.profiles()
        assertEquals(1, rows.size, "亲口说的称呼没落成画像：$rows")
        assertEquals("王老板", rows[0].content)
        assertEquals(MemoryEgress.NEVER, rows[0].egress)
        assertEquals(1, ledger.profileCount)
        assertEquals(rows, ledger.profiles.value, "家底页订阅的那沓与库不一致")
        assertTrue(notes.any { it.contains("画像层落地") }, notes.toString())
    }

    @Test
    fun `同一句说过两遍还是一条，多域引用不复制`() {
        val store = InMemoryMemoryStore()
        val ledger = MemoryLedger(store, nowMs = { 1_000L })
        // 时间线是「整条窗口重喂」：App 每次传的是当前全部轮次，不是增量
        val said = oneRound("我常去怀柔农家院吃饭", "r1")
        ledger.onTurns(said)
        val one = store.profiles().single().id
        ledger.onTurns(said)                                            // 同一轮重放（时间线还会变）
        assertEquals(1, store.profiles().size, "同一条画像裂成了两行")
        assertEquals(one, store.profiles().single().id)
        // 换个说法 = 新增一条（一条一项），而不是覆盖掉上一处常去
        ledger.onTurns(said + oneRound("我常去万象城洗车", "r2"))
        assertEquals(2, store.profiles().size, "换个说法没新增一条：${store.profiles().map { it.content }}")
        assertEquals(
            listOf("怀柔农家院", "万象城"),
            store.profiles().filter { it.kind == MemoryKind.FREQUENT_PLACE }.map { it.content },
        )
    }

    @Test
    fun `改口叫新的：称呼取代旧条目，家人称呼多条并存`() {
        val store = InMemoryMemoryStore()
        val ledger = MemoryLedger(store, nowMs = { 1_000L })
        val t = ArrayList<Turn>()
        fun say(text: String, id: String) {
            t += oneRound(text, id)
            ledger.onTurns(t.toList())
        }
        say("叫我王老板", "r1")
        val old = store.profiles().single()
        say("以后叫我老王", "r2")
        val rows = store.profiles().filter { it.kind == MemoryKind.FORM_OF_ADDRESS }
        assertEquals(1, rows.size, "库里同时躺着两个称呼，家底页自相矛盾：$rows")
        assertEquals("老王", rows.single().content)
        assertEquals(old.id, rows.single().supersedes, "新条目没说不取代谁")

        say("我儿子叫小明，我女儿叫朵朵", "r3")
        assertEquals(
            listOf("儿子叫小明", "女儿叫朵朵"),
            store.profiles().filter { it.kind == MemoryKind.FAMILY_ADDRESS }.map { it.content },
            "一个车主的两个家人被压成了一条",
        )
    }

    @Test
    fun `删掉的画像不被下一轮重扫捞回来，全清才一起走`() {
        val store = InMemoryMemoryStore()
        val cursor = InMemoryProfileCursor()
        val ledger = MemoryLedger(store, nowMs = { 1_000L }, profileCursor = cursor)
        ledger.onTurns(oneRound("叫我王老板", "r1"))
        val id = store.profiles().single().id
        assertTrue(ledger.deleteProfile(id))
        assertEquals(0, store.profileCount())

        // 时间线继续变（同一条台账还在，那句话也还在）：已扫过的轮不许重扫
        ledger.onTurns(oneRound("叫我王老板", "r1") + oneRound("我不吃香菜", "r2"))
        assertEquals(listOf("不吃香菜"), store.profiles().map { it.content }, "删掉的称呼被旧句子重新抽回来了")
        assertFalse(ledger.deleteProfile(id), "删不存在的那条也报成功")

        ledger.clearAll()
        assertEquals(0, store.profileCount(), "「清空所有对话」漏了 L3")
        assertNull(store.latestSummary())
        assertEquals(0, cursor.rounds(), "全清之后游标该归零（台账也清了，是一段新对话）")
    }

    @Test
    fun `游标持久化：重启后不重扫旧轮，删掉的条目留在库里之外`() {
        val store = InMemoryMemoryStore()
        val disk = InMemoryProfileCursor()
        MemoryLedger(store, nowMs = { 1_000L }, profileCursor = disk)
            .onTurns(oneRound("叫我王老板", "r1") + oneRound("我常去怀柔农家院", "r2"))
        assertEquals(2, store.profiles().size, "两轮各一条：${store.profiles().map { it.content }}")
        assertTrue(store.profiles().first().deletable)
        val survivor = store.profiles().last()
        MemoryLedger(store, nowMs = { 2_000L }, profileCursor = disk).deleteProfile(survivor.id)

        // 进程重启：账本换新，游标与库都还在（app 侧游标存 prefs）
        val after = MemoryLedger(store, nowMs = { 3_000L }, profileCursor = disk)
        after.onTurns(oneRound("叫我王老板", "r1") + oneRound("我常去怀柔农家院", "r2"))
        assertEquals(listOf("王老板"), store.profiles().map { it.content }, "重启把删掉的画像复活了")
        assertEquals(2, disk.rounds())
    }

    @Test
    fun `台账窗口截短时钳住游标，宁可少扫也不回头重扫`() {
        val store = InMemoryMemoryStore()
        val cursor = InMemoryProfileCursor(start = 8)
        val ledger = MemoryLedger(store, nowMs = { 1_000L }, profileCursor = cursor)
        // 冷启动回灌只剩 5 轮（老轮次滚出台账）：游标钳到 5，不重扫、也不倒退
        ledger.onTurns((1..5).map { oneRound("今天天气不错", "w$it") }.flatten())
        assertEquals(5, cursor.rounds(), "游标被老窗口带回到比实际更早的位置")
        assertEquals(0, store.profileCount())
        // 新说的那轮照常进
        ledger.onTurns((1..6).map { oneRound(if (it == 6) "叫我王老板" else "今天天气不错", "w$it") }.flatten())
        assertEquals(6, cursor.rounds())
        assertEquals(listOf("王老板"), store.profiles().map { it.content })
    }

    @Test
    fun `改值走取代而不是原地改，改坏了红线的值原条目不动`() {
        val store = InMemoryMemoryStore()
        val ledger = MemoryLedger(store, nowMs = { 1_000L })
        ledger.onTurns(oneRound("叫我王老板", "r1"))
        val old = store.profiles().single()

        val next = assertNotNull(ledger.editProfile(old.id, "王总"), "家底页改值没落库")
        assertEquals(old.id, next.supersedes, "改完没说清取代哪条，「删过的痕迹」就查不回去")
        assertEquals(listOf("王总"), store.profiles().map { it.content })
        assertEquals(listOf("r1"), next.provenance, "改值不该凭空多出一个来源轮次")

        // 把密钥粘进编辑框：拒收，且原条目还在
        assertNull(ledger.editProfile(next.id, "王总 sk-abcdefghijklmnop1234"))
        assertEquals(listOf("王总"), store.profiles().map { it.content })
        // 空值不算改；改回原值也不算新条目
        assertNull(ledger.editProfile(next.id, "   "))
        assertEquals(next, ledger.editProfile(next.id, "王总"))
    }

    @Test
    fun `改值带着原 structured 一起重算：网格与掩码车牌不丢`() {
        val store = InMemoryMemoryStore()
        val ledger = MemoryLedger(store, nowMs = { 1_000L }, profileGrid = { ProfileExtractor.coarseGrid(40.42, 116.58) })
        ledger.onTurns(oneRound("我常去怀柔农家院吃饭", "r1"))
        val place = store.profiles().single()
        assertTrue(assertNotNull(place.structured).contains("N/116.6E"), place.structured)
        val after = assertNotNull(ledger.editProfile(place.id, "怀柔小院"))
        val s = assertNotNull(after.structured, "改完把 structured 丢了，家底页说不清这条存了什么")
        assertTrue(s.contains("N/116.6E") && s.contains("怀柔小院"), s)
        assertTrue(ProfileExtractor.structuredHint(after.kind, after.structured).contains("不是门牌"), s)
    }

    @Test
    fun `红线：画像一条都不进上行附录，四类开关全开也一样`() {
        val store = InMemoryMemoryStore()
        val ledger = MemoryLedger(store, nowMs = { 1_000L })
        // 先压出一份摘要（十轮），再让画像一条条长出来
        val window = rounds(filler + listOf("叫我王老板", "我不吃香菜", "我常去怀柔农家院吃饭"))
        assertNotNull(ledger.onTurns(window))
        assertNotNull(ledger.current())
        assertEquals("", ledger.appendixFor(emptySet()), "默认档就该 0 上行")
        val all = ledger.appendixFor(SummaryCompressor.L2_KINDS)
        assertTrue(all.isNotEmpty(), "四类全开时摘要该带上，否则这条回归没测到东西")

        val before = all
        val base = store.profileCount()
        ProfileExtractor.L3_ORDER.forEach { k ->
            store.putProfile(assertNotNull(ProfileExtractor.entry(ProfileExtractor.ProfileFact(k, "画像专用串$k", "r9"), 2_000L)))
        }
        assertEquals(base + 6, store.profileCount(), "六个字段各落一行（前面那窗亲口说的 3 条另算）")
        assertEquals(before, ledger.appendixFor(SummaryCompressor.L2_KINDS), "附录里混进了 L3 画像的内容")
        assertFalse(ledger.appendixFor(MemoryKind.entries.toSet()).contains("画像专用串"), "L3 恒 NEVER 破了")
        assertFalse(ledger.appendixFor(SummaryCompressor.L2_KINDS).contains("画像"), ledger.appendixFor(SummaryCompressor.L2_KINDS))
    }

    @Test
    fun `久未使用只标注不删，库里那条还在`() {
        val store = InMemoryMemoryStore()
        val ledger = MemoryLedger(store, nowMs = { 1_000L })
        ledger.onTurns(oneRound("叫我王老板", "r1"))
        val e = store.profiles().single()
        assertFalse(ledger.isProfileStale(e, atMs = 1_000L + SummaryCompressor.STALE_MS - 1))
        assertTrue(ledger.isProfileStale(e, atMs = 1_000L + SummaryCompressor.STALE_MS + 1), "沉底判据没接上（定案 3）")
        assertEquals(1, store.profileCount(), "久未使用把画像自动删了 —— 定案说的是只沉底")
        // 沉底只影响标注与上行（L3 本来就不上行），**永不自动删**：放着不管一百年也还在库里
        assertTrue(ledger.deleteProfile(e.id), "家底页那一刀删不掉，「可删」就是空话")
        assertEquals(0, store.profileCount())
    }

    @Test
    fun `新开话题只废摘要，画像留着`() {
        val store = InMemoryMemoryStore()
        val cursor = InMemoryProfileCursor()
        val ledger = MemoryLedger(store, nowMs = { 1_000L }, profileCursor = cursor)
        val window = rounds(filler + listOf("叫我王老板", "我不吃香菜", "我常去怀柔农家院吃饭"))
        assertNotNull(ledger.onTurns(window))
        val kept = store.profiles().map { it.content }
        assertTrue(kept.isNotEmpty())
        val total = SummaryCompressor.roundsOf(window)
        ledger.invalidate("新开话题", atRounds = total)
        assertNull(ledger.current(), "摘要没作废")
        assertEquals(kept, store.profiles().map { it.content }, "换话题把长期画像清了（契约 UNTIL_DELETED）")
        assertEquals(total, cursor.rounds(), "作废摘要不该把画像游标退回未扫（否则删掉的画像会复活）")
    }
}
