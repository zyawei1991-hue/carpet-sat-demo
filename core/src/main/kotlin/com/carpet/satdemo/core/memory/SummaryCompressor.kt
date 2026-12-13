package com.carpet.satdemo.core.memory

import com.carpet.satdemo.core.ai.Turn
import com.carpet.satdemo.core.ai.TurnFrom
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/**
 * **规则/抽取式压缩**（owner 12-13 定案：批 A 不引任何模型 —— 词表 + 槽位模板把旧话压成事实要点）。
 *
 * 为什么先不上模型：批 A 要称的正是"摘要到底有没有改善多轮指涉"（`docs/TWIN-MEMORY-IA-2026-12-13.md` §9）。
 * 没称出来之前选模型，等于为未验证的收益先付隐私面和包体积。所以这里刻意只做字面模板：
 * 压不出来的隐含事实（"他好像不太爱去人多的地方"）**就让它压不出来**，那是批 A 要量化的上限，不是要现在补的洞。
 *
 * 三条纪律：
 * ① **红线在写入前把死**（[MemoryRedlines]）：凭据 / 健康数值 / 精确轨迹一律不落，门牌丢掉只留自起名；
 * ② **儿童档单向隔离**（架构 §6 红线第三条）：同小句里有未成年称谓的条目属 childScoped，
 *    **永不进摘要** —— 在这里就不生成，不给下游"忘了过滤"的机会；
 * ③ **压不出东西就返回 null**，不留一条空摘要冒充"记过了"。
 */
object SummaryCompressor {

    /** 每 10 轮压一次（契约 §4.1 `ROLLING`）。一轮 = 一个 turnId 的一问一答 */
    const val EVERY_ROUNDS = 10

    /** 一份摘要最多带几条：它在 system 附录里占位，太长等于把窗口让给历史 */
    const val MAX_FACTS = 8

    /** 光秃秃的"去X"要在这个窗口里出现够这么多次才算常去（一次"去了趟农家院"不是习惯） */
    private const val PLACE_MIN_MENTIONS = 2

    /**
     * L2 摘要允许的字段（白名单，不是全集）。契约 §2.1 那 6 个 L3 字段里 `FAMILY_ADDRESS` 不在列 ——
     * 家人称呼涉及未成年人与第三方，默认只本地（IA §4 那张表的「允许进 L2 摘要」列）。
     * 剩下的也**逐条显式开启后才真的进 prompt**（owner 12-13 定案 4）。
     */
    val L2_KINDS: Set<MemoryKind> = setOf(
        MemoryKind.FORM_OF_ADDRESS,
        MemoryKind.FREQUENT_PLACE,
        MemoryKind.TASTE,
        MemoryKind.VEHICLE_HABIT,
        MemoryKind.REMINDER_PREF,
    )

    /** 家底页与附录里给这一类起的人读名字（界面说人话，存储与日志用枚举名） */
    fun label(kind: MemoryKind): String = when (kind) {
        MemoryKind.FORM_OF_ADDRESS -> "称呼"
        MemoryKind.FAMILY_ADDRESS -> "家人称呼"
        MemoryKind.FREQUENT_PLACE -> "常去"
        MemoryKind.TASTE -> "忌口/口味"
        MemoryKind.VEHICLE_HABIT -> "用车习惯"
        MemoryKind.REMINDER_PREF -> "提醒偏好"
        MemoryKind.FACT_SUMMARY -> "事实要点"
        MemoryKind.TURN -> "一轮问答"
    }

    // ── 轮次与触发 ──────────────────────────────────────────────────────────────

    /**
     * 时间线里**问句**的轮次 id，按出现顺序去重。分隔线不算（它是排版记号，不是一轮对话）。
     * 为什么不数 Turn 条数：一问一答是两条 Turn，数条数会把"10 轮"写成"20 条"，而验收文档说的是轮。
     *
     * L3 画像（批 B）的窗口切片也走这一份（`ProfileExtractor.extract` 的 `fromRound`）：
     * 两层若各数各的轮，"扫到新窗口"和"满 10 轮"就会对不上，同一条声明可能被扫两次或一次都不扫。
     */
    fun questionTurnIds(turns: List<Turn>): List<String> =
        turns.filter { !it.divider && it.from == TurnFrom.Me }.map { it.turnId }.distinct()

    /** 轮数 = [questionTurnIds] 的长度 */
    fun roundsOf(turns: List<Turn>): Int = questionTurnIds(turns).size

    /**
     * 该不该压这一次。[lastRounds] = 上次压缩时已累计到第几轮（宿主内存里持着，不落盘）。
     * 满 [EVERY_ROUNDS] 才压 —— 一窗一窗压，不是每句话压一次。
     */
    fun shouldCompress(rounds: Int, lastRounds: Int): Boolean = rounds - lastRounds >= EVERY_ROUNDS

    // ── 词表与槽位模板 ──────────────────────────────────────────────────────────

    /** 未成年称谓。同小句命中即 childScoped，这一条永不进摘要 */
    private val CHILD_WORDS = listOf(
        "孩子", "娃", "儿子", "女儿", "闺女", "宝宝", "小朋友", "孙子", "孙女",
        "幼儿园", "小学", "一年级", "二年级", "三年级",
    )

    private val ADDRESS = listOf(
        // 「叫我老板」「你喊我小李」
        Regex("(?:叫我|喊我|称呼我|以后叫我|你可以叫我|你叫我)([\\u4e00-\\u9fa5A-Za-z][\\u4e00-\\u9fa5A-Za-z0-9]{0,7})"),
        // 「我的名字是张三」。不用「我叫X」：那三个字在中文里更像"我叫他去"，误抽率太高
        Regex("我的(?:名字|名称)(?:是|叫|：|:)([\\u4e00-\\u9fa5]{1,8})"),
    )

    /** 明确带频率词的地点，一次就够 —— "常去"这个词本身就是习惯声明 */
    private val PLACE_HABIT =
        Regex("(?:常|经常|总|每次|每周|周末|平时|一般|习惯)(?:去|到|跑)(?:了)?([$PLACE_CHARS]{2,12}?)$PLACE_TAIL")

    /** 光秃秃的"去X"：靠窗口内出现次数够 [PLACE_MIN_MENTIONS] 才算常去 */
    private val PLACE_BARE = Regex("(?:我|我们)?(?:去|到)([$PLACE_CHARS]{2,12}?)$PLACE_TAIL")

    /** 地点停用词：要么是流水账（上班/回家），要么一句话就把人指向健康（医院/急诊） */
    private val PLACE_STOP = listOf(
        "上班", "下班", "回家", "公司", "家里", "这儿", "这里", "那里", "哪里", "哪儿",
        "医院", "急诊", "药房", "药店", "厕所", "洗手间",
    )

    private val TASTE = listOf(
        Regex("(?:我)?(?:不吃|不喝|忌口|别放|不要放|不喜欢吃|不爱吃|吃不了|不能碰)([\\u4e00-\\u9fa5]{1,6})"),
        Regex("(?:少|不要|别)(?:放|加)?(盐|糖|油|辣|葱|姜|蒜|醋)(?:一点|些|儿)?"),
        Regex("对([\\u4e00-\\u9fa5]{1,6})过敏"),
    )

    /** 抽出来是这些就算流水词而不是忌口（"不吃这个"≠ 忌口"这个"） */
    private val TASTE_STOP = listOf("这个", "那个", "这些", "那些", "什么", "它", "了", "吧", "呀", "啊", "太", "很", "都", "一起", "完", "东西")

    /**
     * 用车习惯**只收定性档位**（IA §4：车域只存定性档位，不存逐次行程）。
     * 所以这里没有"跑了 X 公里 / 今天去哪了"这类模板 —— 逐次行程一旦进摘要，
     * "上周你去过加油站"就成了模型可以随口说出来的事。
     */
    private val HABIT = listOf(
        Regex("(?:我一般|我平时|我通常|平时|一般|这车|车子?)(?:都|就|只)?(?:加|用|喝)(9[258]|0号|柴油|纯电|混动|慢充)"),
        Regex("(?:我|这车|车子)(?:开得|开的|平时开)(?:比较|挺|很|蛮)?(猛|稳|温柔|快|慢)"),
        Regex("(?:习惯|喜欢|一般|平时)(?:把车)?停(?:在|放)?([\\u4e00-\\u9fa5A-Za-z0-9]{2,10}?)(?:，|。|里|面|$)"),
    )

    private val REMIND_TIMED = Regex(
        "(每[天周月]|早上|上午|中午|下午|晚上)?\\s*(\\d{1,2})\\s*[:：点]\\s*(\\d{0,2})\\s*(?:记得?|帮我)?(?:提醒|叫|通知|喊)(?:我|一下)?([\\u4e00-\\u9fa5A-Za-z0-9]{0,20})",
    )
    private val REMIND_BARE = Regex("(?:记得|帮我|麻烦)?(?:提醒|通知)(?:我)([\\u4e00-\\u9fa5A-Za-z0-9]{2,20})")

    /** 提醒内容的这些值是流水词，不是事项 */
    private val REMIND_STOP = listOf("一下", "什么", "这个", "这个事", "那个", "我", "了", "吧", "吗", "呢", "他", "她")

    /** 地名可取字符与收尾（两条地点模板共用，免得两处对不上） */
    private const val PLACE_CHARS = "\\u4e00-\\u9fa5A-Za-z0-9"
    private const val PLACE_TAIL = "(?:玩|吃饭|转转|逛逛|看看|坐坐|歇|休息|遛|走走|买东西|充电|洗车|加油|接人|办事|了|过|待|一趟|$|[，,。.!？?])"

    // ── 抽取 ────────────────────────────────────────────────────────────────────

    /**
     * 从一批轮次里抽事实要点。**幂等**：同一个窗口喂两次得到同一份结果（单测钉这条）——
     * 触发点挂在时间线变更上，重复触发是常态而不是异常。
     * 返回顺序 = 抽取顺序（新窗口在前、上一份摘要合并在后，见 [build]）。
     */
    fun extract(turns: List<Turn>): List<MemoryFact> {
        val out = LinkedHashMap<String, MemoryFact>()   // key = kind|text，先到先得（保留首次的 turnId）
        val mentions = LinkedHashMap<String, Pair<String, String>>()  // 归一化地名 -> (显示值, 首轮 id)
        val counts = HashMap<String, Int>()

        turns.filter { !it.divider }.forEach { t ->
            val q = t.text.trim()
            if (q.isEmpty()) return@forEach
            // 整轮红线：踩线的那一轮一个字都不参与抽取（日志只说类别，不回显原文）
            if (MemoryRedlines.turnVerdict(q) != Redline.Clean) return@forEach
            clauses(q).forEach { c ->
                val child = CHILD_WORDS.any { c.contains(it) }

                ADDRESS.forEach { r ->
                    r.find(c)?.groupValues?.get(1)?.takeIf { it.length >= 2 }?.let {
                        put(out, MemoryKind.FORM_OF_ADDRESS, "叫「${clean(it)}」", t.turnId, c, child)
                    }
                }

                PLACE_HABIT.find(c)?.groupValues?.get(1)?.let {
                    put(out, MemoryKind.FREQUENT_PLACE, clean(it), t.turnId, c, child)
                } ?: PLACE_BARE.find(c)?.groupValues?.get(1)?.let { p ->
                    val v = clean(p)
                    if (v.length >= 2 && PLACE_STOP.none { v.contains(it) }) {
                        mentions.putIfAbsent(v, v to t.turnId)
                        counts[v] = (counts[v] ?: 0) + 1
                    }
                }

                TASTE.forEach { r ->
                    r.find(c)?.groupValues?.drop(1)?.firstOrNull { it.isNotEmpty() && it !in TASTE_STOP }?.let {
                        put(out, MemoryKind.TASTE, clean(it), t.turnId, c, child)
                    }
                }

                HABIT.forEach { r ->
                    r.find(c)?.groupValues?.drop(1)?.filter { it.isNotEmpty() }?.joinToString("")?.takeIf { it.isNotEmpty() }?.let {
                        put(out, MemoryKind.VEHICLE_HABIT, clean(it), t.turnId, c, child)
                    }
                }

                val timed = REMIND_TIMED.find(c)
                if (timed != null) {
                    val g = timed.groupValues
                    val whenWord = g[1].takeIf { it.isNotBlank() } ?: "每天"
                    val hh = g[2].toIntOrNull()
                    val mm = g[3].toIntOrNull() ?: 0
                    val topic = clean(g[4])
                    if (hh != null && hh in 0..23 && mm in 0..59) {
                        val line = "$whenWord %02d:%02d 提醒".format(hh, mm) + if (topic.length >= 2 && topic !in REMIND_STOP) "：$topic" else ""
                        put(out, MemoryKind.REMINDER_PREF, line, t.turnId, c, child)
                    }
                } else {
                    REMIND_BARE.find(c)?.groupValues?.get(1)?.let { raw ->
                        val topic = clean(raw)
                        if (topic.length >= 2 && topic !in REMIND_STOP) {
                            put(out, MemoryKind.REMINDER_PREF, "提醒：$topic", t.turnId, c, child)
                        }
                    }
                }
            }
        }

        mentions.forEach { (k, v) ->
            if ((counts[k] ?: 0) >= PLACE_MIN_MENTIONS) put(out, MemoryKind.FREQUENT_PLACE, v.first, v.second, v.first, false)
        }

        return out.values
            .filter { it.kind in L2_KINDS }                                    // 家人称呼那一类压根没进来
            .filter { MemoryRedlines.factVerdict(it.text) == Redline.Clean }    // 门牌/轨迹在这一刀丢
            .map { it.copy(text = MemoryRedlines.maskPlate(it.text)) }          // 车牌必掩码
            .distinctBy { it.kind to it.text }
    }

    /**
     * 唯一的收集入口：一处判完"停用词 / 儿童档 / 长度"，两处各写一份迟早判岔。
     * [childScoped] 的那条直接不收 —— 儿童域单向隔离（架构 §6 红线第三条）。
     */
    private fun put(
        into: MutableMap<String, MemoryFact>,
        kind: MemoryKind,
        text: String,
        turnId: String,
        clause: String,
        childScopedClause: Boolean,
    ) {
        val v = text.trim()
        if (v.isBlank()) return
        if (childScopedClause || CHILD_WORDS.any { clause.contains(it) }) return
        if (kind == MemoryKind.FREQUENT_PLACE && (v.length < 2 || PLACE_STOP.any { v.contains(it) })) return
        if (kind == MemoryKind.TASTE && (v in TASTE_STOP || v.length < 1)) return
        into.putIfAbsent("${kind.name}|$v", MemoryFact(kind, v, turnId))
    }

    /** 收尾标点与"的/了"这类尾巴：抽出来的槽位经常挂着它们 */
    private fun clean(s: String): String = s.trim().trimEnd('，', ',', '。', '！', '？', '的', '了', '吧', '呀', '啊', '去', '到')

    /** 小句切分与红线闸同一口径（[MemoryRedlines] 里是私有件，这里要按小句抽，所以各留一份但字面一致） */
    private fun clauses(text: String): List<String> =
        text.split('。', '！', '？', '，', ',', '；', ';', '\n', '、').map { it.trim() }.filter { it.isNotEmpty() }

    // ── 合成与呈现 ──────────────────────────────────────────────────────────────

    /**
     * 出一份新摘要：本窗口抽到的要点**合并进上一份**（滚动而不是另起），同 (kind,text) 去重，
     * 条数截到 [MAX_FACTS]（新的挤旧的：最近说过的偏好更可能马上被引用）。
     * 一个要点都没有 → null，不落一条空摘要。
     */
    fun build(turns: List<Turn>, prev: MemoryEntry?, nowMs: Long): MemoryEntry? {
        val fresh = extract(turns)
        val merged = (fresh + decodeFacts(prev?.structured)).distinctBy { it.kind to it.text }.take(MAX_FACTS)
        if (merged.isEmpty()) return null
        val content = renderContent(merged)
        val provenance = turns.filter { !it.divider }.map { it.turnId }.distinct().takeLast(24)
        return MemoryEntry(
            id = memoryId(MemoryLayer.L2_SUMMARY, MemoryKind.FACT_SUMMARY, content, provenance),
            layer = MemoryLayer.L2_SUMMARY,
            kind = MemoryKind.FACT_SUMMARY,
            content = content,
            structured = encodeFacts(merged),
            // 抽取器推出来的 = DERIVED（用户明确说的那一路属 L3 画像，批 B）
            source = MemorySource.DERIVED,
            createdAtMs = nowMs,
            provenance = provenance,
            storage = MemoryStorage.LOCAL,
            // 档位定义未动（契约 §4.2）；**默认不带**是 owner 12-13 定案 4，落在 [appendix] 的显式开启上
            egress = MemoryEgress.GATED_C,
            sensitivity = MemorySensitivity.PERSONAL,
            retention = MemoryRetention.ROLLING,
            redacted = true,
            visible = true,
            deletable = true,
            supersedes = prev?.id,
        )
    }

    /** 人读正文（家底页显示的就是这一段）。类别名走 [label]，不出现枚举名 */
    private fun renderContent(facts: List<MemoryFact>): String =
        facts.joinToString("\n") { "· ${label(it.kind)}：${it.text}" }

    /**
     * 进 prompt 的那段附录。**逐条显式开启**：[allowed] 里没有的类别一个字都不出现；
     * 空集合 = 默认档 = 0 上行（批 A 的默认状态，也是红线回归要钉的那一条）。
     * 明写"不是这轮的原话"：模型得知道拿到的是压缩要点，不然会把"常去怀柔"答成"这次要去怀柔"。
     */
    fun appendix(entry: MemoryEntry?, allowed: Set<MemoryKind>, nowMs: Long = System.currentTimeMillis()): String {
        if (entry == null || entry.stub) return ""
        if (entry.egress == MemoryEgress.NEVER || allowed.isEmpty()) return ""
        val facts = decodeFacts(entry.structured).filter { it.kind in allowed }
        if (facts.isEmpty()) return ""
        return "记忆摘要（本机规则式压缩，不是这一轮的原话）：\n" +
            facts.joinToString("\n") { "· ${label(it.kind)}：${it.text}" } + "\n"
    }

    /** 久未使用的沉底判据（owner 12-13 定案 3：**只停上行，不自动删**）。L2 是 ROLLING，不参与沉底 */
    fun isStale(entry: MemoryEntry, nowMs: Long, afterMs: Long = STALE_MS): Boolean =
        entry.retention == MemoryRetention.UNTIL_DELETED && nowMs - maxOf(entry.createdAtMs, entry.lastUsedAtMs) > afterMs

    /** 90 天。这个数是 IA 里标着**未称**的默认值，家底页上线后按现场反馈调，不当定论 */
    const val STALE_MS = 90L * 24 * 60 * 60 * 1000

    // ── structured 的编解码（JSON 文本，形状见 [MemoryFact] 的注释）───────────────

    private val json = Json { ignoreUnknownKeys = true }

    fun encodeFacts(facts: List<MemoryFact>): String = buildJsonObject {
        put("facts", buildJsonArray {
            facts.forEach { f ->
                add(buildJsonObject {
                    put("kind", f.kind.name)
                    put("text", f.text)
                    put("turn", f.turnId)
                })
            }
        })
    }.toString()

    /** 解不出来就当没有：一条坏行不许把整个摘要面拖崩，更不许悄悄变成"全放行" */
    fun decodeFacts(structured: String?): List<MemoryFact> {
        if (structured.isNullOrBlank()) return emptyList()
        return runCatching {
            val arr = json.parseToJsonElement(structured).jsonObject["facts"]?.jsonArray ?: return emptyList()
            arr.mapNotNull { el ->
                val o = (el as? JsonObject) ?: return@mapNotNull null
                val kind = MemoryKind.entries.firstOrNull { it.name == o["kind"]?.jsonPrimitive?.content } ?: return@mapNotNull null
                val text = o["text"]?.jsonPrimitive?.content ?: return@mapNotNull null
                MemoryFact(kind, text, o["turn"]?.jsonPrimitive?.content ?: "")
            }
        }.getOrDefault(emptyList())
    }
}
