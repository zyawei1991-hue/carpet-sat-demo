package com.carpet.satdemo.core.memory

import com.carpet.satdemo.core.ai.Turn
import com.carpet.satdemo.core.ai.TurnFrom
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * **L3 结构化画像的本机抽取器**（批 B；`docs/MEMORY-DATA-CONTRACT.md` §2.1 / `docs/TWIN-MEMORY-IA-2026-12-13.md` §9）。
 *
 * 与 [SummaryCompressor]（L2）**故意不共用词表**：两层认的是不同的话。
 * L2 要的是"这一窗聊出了什么"，宽口径、含累计次数推断（光说一句"去了趟农家院"，两次就算常去）；
 * L3 要的是契约 §2.2 那一档 `USER_EXPLICIT` —— **车主亲口把这件事当成一条长期事实说出来**才算。
 * 共用词表等于把 L2 的推断口径悄悄灌进画像，而画像是"改一条顶一条"的持久面。
 * 同一份词表两处各写一遍的风险（早晚判岔）在这里小于把"猜的"写成"他说的"的风险。
 *
 * 三条纪律：
 * ① **只认车主本人的话**（`from == TurnFrom.Me`）。AI 自己说过的"您常去怀柔"一旦能被抽进画像，
 *    就是模型把自己的猜测当成车主说过的既定事实（契约 §2.2「模型侧只读不写库」同一方向）；
 * ② **红线在生成信封之前把死**（[MemoryRedlines]）：凭据 / 健康数值 / 门牌轨迹一律不出条目，
 *    车牌按 §5.2 掩码；
 * ③ **一条一项**：每个槽位出一条候选，正文就是那一条事实本身，不合并成一段人读摘要
 *    —— 家底页要能逐条改、逐条删（§5.3「看不见删不掉的记忆不做」）。
 *
 * 不引模型、不引外部记忆服务（Mem0 那条不接，契约 §3）。
 */
object ProfileExtractor {

    /**
     * L3 的六个字段（定案 1：**先定死这 6 个，不扩字段**）。顺序 = 家底页的展示顺序，
     * 也是同域内多字段并存时的排序口径，别再在界面里排第二套。
     */
    val L3_ORDER: List<MemoryKind> = listOf(
        MemoryKind.FORM_OF_ADDRESS,
        MemoryKind.FAMILY_ADDRESS,
        MemoryKind.FREQUENT_PLACE,
        MemoryKind.TASTE,
        MemoryKind.VEHICLE_HABIT,
        MemoryKind.REMINDER_PREF,
    )

    val L3_KINDS: Set<MemoryKind> = L3_ORDER.toSet()

    /**
     * 只有一个当前值的字段：说新的就把旧的**取代**（supersedes），不并列两条。
     * 只有 [MemoryKind.FORM_OF_ADDRESS] —— 车主的称呼是一个现值（"叫王老板"之后改口"叫老王"）。
     * [MemoryKind.FAMILY_ADDRESS] 不在此列：一个车主有多个家人，各占一条才是"一条一项"。
     */
    val SINGLE_VALUED: Set<MemoryKind> = setOf(MemoryKind.FORM_OF_ADDRESS)

    /** 一条画像候选。[text] 是最终正文（还没过掩码，[entry] 里才掩），[structured] 按 §2.1 那张表 */
    data class ProfileFact(
        val kind: MemoryKind,
        val text: String,
        val turnId: String,
        val structured: String? = null,
    ) {
        /** 同一件事的比对键：一条一项靠它去重（同 kind 同值 = 已记过，不并列第二条） */
        val key: String get() = "${kind.name}|$text"
    }

    // ── 句式模板（只收"明确声明"的形状，判命中不判语义）────────────────────────────

    private val ADDRESS = listOf(
        Regex("(?:叫我|喊我|称呼我|以后叫我|你可以叫我|你叫我|改口叫我|就叫我)([\\u4e00-\\u9fa5A-Za-z][\\u4e00-\\u9fa5A-Za-z0-9]{0,7})"),
        Regex("我的(?:名字|名称|大名)(?:是|叫|：|:)([\\u4e00-\\u9fa5]{1,8})"),
        Regex("请(?:叫|喊|称)我([\\u4e00-\\u9fa5A-Za-z][\\u4e00-\\u9fa5A-Za-z0-9]{0,7})"),
    )

    /** 关系词长的一定排在前：正则取最左匹配，`爸|爸爸` 会把「我爸爸叫」抽成「爸」+ 半截字 */
    private const val REL =
        "爸妈|爸爸|妈妈|爷爷|奶奶|外公|外婆|叔叔|阿姨|舅舅|姑姑|哥哥|嫂子|姐姐|姐夫|弟弟|妹妹|" +
            "儿子|女儿|闺女|老公|老婆|媳妇|爱人|先生|男朋友|女朋友|爸|妈|哥|姐"

    /** 「我儿子叫小明」 */
    private val FAMILY_CALL = Regex("(?:我的|咱们家)?($REL)(?:平时|一般|通常|都)?(?:叫|喊|称呼|叫做|是)([\\u4e00-\\u9fa5A-Za-z]{1,6})")

    /** 「小明是我儿子」—— 同一件事的反向说法，也要能落进同一条 */
    private val FAMILY_REV = Regex("([\\u4e00-\\u9fa5]{2,6})(?:好像|就是|才是)?是我($REL)")

    /** 家人称呼停用词：抽出来是这些就是话术不是称呼（「我是我妈」这种回指） */
    private val FAMILY_STOP = listOf("谁", "什么", "自己", "本人", "名字", "他", "她", "你", "我")

    private const val PLACE_CHARS = "\\u4e00-\\u9fa5A-Za-z0-9"
    private const val PLACE_TAIL = "(?:玩|吃饭|转转|逛逛|看看|坐坐|歇|休息|遛|走走|买东西|充电|洗车|加油|接人|办事|了|过|待|一趟|$|[，,。.!？?])"

    /**
     * 地点**必须带频率声明**（常/经常/每次/以后都…）才算一条画像。
     * 没有频率词的那句"去了趟农家院"只进 L2 的累计判断，不进 L3 —— 一次行程不是习惯。
     */
    private val PLACE_HABIT =
        Regex("(?:我|我们|一家人|我们全家)?(?:常|经常|总|老是|每次|每周|周末|平时|一般|习惯|以后都|常带娃)(?:去|到|跑)(?:了)?([$PLACE_CHARS]{2,12}?)$PLACE_TAIL")

    /** 与 L2 同一批停用词的理由一致：流水词，或一句话把人指向健康 */
    private val PLACE_STOP = listOf(
        "上班", "下班", "回家", "公司", "家里", "这儿", "这里", "那里", "哪里", "哪儿",
        "医院", "急诊", "药房", "药店", "厕所", "洗手间",
    )

    private val TASTE_NO =
        Regex("(?:我)?(?:不吃|不喝|忌口|别放|不要放|不放|少放|不喜欢吃|不爱吃|吃不了|不能碰)([\\u4e00-\\u9fa5]{1,6})")
    private val TASTE_ADJ = Regex("(?:少|不要|别)(?:放|加)?(盐|糖|油|辣|葱|姜|蒜|醋)(?:一点|些|儿)?")
    private val TASTE_YES = Regex("(?:我)?(?:爱吃|爱喝|喜欢(?:吃|喝)|最爱吃|经常点)([\\u4e00-\\u9fa5]{1,6})")
    private val ALLERGY = Regex("(?:我|孩子他妈)?对([\\u4e00-\\u9fa5]{1,6})过敏")

    /** 与 L2 同一口径：抽出来是这些就是流水词，不是忌口 */
    private val TASTE_STOP = listOf("这个", "那个", "这些", "那些", "什么", "它", "了", "吧", "呀", "啊", "太", "很", "都", "一起", "完", "东西", "吃", "喝")

    /**
     * 用车习惯**只收定性档位**（IA §4：车域只存定性档位，不存逐次行程）。
     * 与 L2 同一条理由：逐次行程一旦成为画像，"上周你去过加油站"就成了可以被随口说出来的事。
     */
    private val FUEL =
        Regex("(?:我|这车|车子)?(?:一般|平时|通常|都|就|只|一直)?(?:加|用|喝)(9[258]|0号|0#|柴油|纯电|混动|慢充|快充)")
    private val STYLE = Regex("(?:我|这车|车子)(?:开得|开的|平时开|一般开)(?:比较|挺|很|蛮)?(猛|稳|温柔|快|慢)")
    private val PARK =
        Regex("(?:习惯|喜欢|一般|平时|通常|都)(?:把车)?停(?:在|放)?([$PLACE_CHARS]{2,10}?)(?:，|。|里|面|$)")

    /** 「7点30」「7:30」「7点半」都收，"七点"这种汉字数字不收 —— 判字面不判语义，与 L2 同一条纪律 */
    private val REMIND_TIMED = Regex(
        "(每[天周月]|早上|上午|中午|下午|晚上)?\\s*(\\d{1,2})\\s*[:：点]\\s*(\\d{0,2}|半)\\s*(?:记得?|帮我|给我|麻烦)?(?:提醒|叫|通知|喊)(?:我|一下)?([\\u4e00-\\u9fa5A-Za-z0-9]{0,20})",
    )
    private val REMIND_STOP = listOf("一下", "什么", "这个", "这个事", "那个", "我", "了", "吧", "吗", "呢", "他", "她")

    // ── 抽取 ────────────────────────────────────────────────────────────────────

    /**
     * 从时间线里取**还没扫过的那些轮**（[fromRound] 之后的，含）抽画像候选。
     * 幂等：同一个窗口喂两次得到同一份候选（落地侧 [MemoryLedger.mergeProfile] 再按 [ProfileFact.key] 去重）。
     *
     * [grid] = 说这句话时的粗略网格（约 10 公里一格），只挂在 [MemoryKind.FREQUENT_PLACE] 上；
     * 没有定位就传 null，**不许编一个坐标冒充 GPS**。
     */
    fun extract(turns: List<Turn>, fromRound: Int = 0, grid: CoarseGrid? = null): List<ProfileFact> {
        val out = LinkedHashMap<String, ProfileFact>()   // key = kind|text，先到先得（保留首次那轮的 turnId）
        val order = SummaryCompressor.questionTurnIds(turns)
        if (order.isEmpty()) return emptyList()
        val unseen = order.drop(fromRound.coerceAtLeast(0)).toSet()
        if (unseen.isEmpty()) return emptyList()

        turns.filter { !it.divider && it.from == TurnFrom.Me && it.turnId in unseen }.forEach { t ->
            val q = t.text.trim()
            if (q.isEmpty()) return@forEach
            // 整轮红线第一道：踩线的那一轮一个字都不参与抽取（日志只说类别，不回显原文）
            if (MemoryRedlines.turnVerdict(q) != Redline.Clean) return@forEach
            clauses(q).forEach { c ->
                ADDRESS.forEach { r ->
                    r.find(c)?.groupValues?.get(1)?.takeIf { it.length >= 2 && it !in FAMILY_STOP }?.let {
                        add(out, MemoryKind.FORM_OF_ADDRESS, clean(it), t.turnId)
                    }
                }

                FAMILY_CALL.find(c)?.let { g ->
                    val rel = g.groupValues[1]
                    val name = clean(g.groupValues[2])
                    if (name.length >= 2 && name !in FAMILY_STOP) add(out, MemoryKind.FAMILY_ADDRESS, "${rel}叫$name", t.turnId)
                } ?: FAMILY_REV.find(c)?.let { g ->
                    val name = clean(g.groupValues[1])
                    val rel = g.groupValues[2]
                    if (name.length >= 2 && name !in FAMILY_STOP) add(out, MemoryKind.FAMILY_ADDRESS, "${rel}叫$name", t.turnId)
                }

                PLACE_HABIT.find(c)?.groupValues?.get(1)?.let { raw ->
                    val v = clean(raw)
                    if (v.length >= 2 && PLACE_STOP.none { v.contains(it) }) {
                        add(out, MemoryKind.FREQUENT_PLACE, v, t.turnId, placeStructured(v, grid))
                    }
                }

                ALLERGY.find(c)?.groupValues?.get(1)?.takeIf { it.length >= 1 && it !in TASTE_STOP }?.let {
                    add(out, MemoryKind.TASTE, "对${clean(it)}过敏", t.turnId)
                } ?: TASTE_NO.find(c)?.groupValues?.get(1)?.takeIf { it.isNotEmpty() && it !in TASTE_STOP }?.let {
                    // 「不吃香菜」这类整句本身就是事实，正文留着说法而不是只留槽位
                    add(out, MemoryKind.TASTE, normalizeTaste(c, clean(it)), t.turnId)
                } ?: TASTE_ADJ.find(c)?.groupValues?.get(1)?.let {
                    add(out, MemoryKind.TASTE, "少放${clean(it)}", t.turnId)
                } ?: TASTE_YES.find(c)?.groupValues?.get(1)?.takeIf { it.isNotEmpty() && it !in TASTE_STOP }?.let {
                    add(out, MemoryKind.TASTE, "爱吃${clean(it)}", t.turnId)
                }

                FUEL.find(c)?.groupValues?.get(1)?.let {
                    val v = clean(it)
                    add(out, MemoryKind.VEHICLE_HABIT, "加$v", t.turnId, vehicleStructured(q, "加$v"))
                } ?: STYLE.find(c)?.groupValues?.get(1)?.let {
                    add(out, MemoryKind.VEHICLE_HABIT, "开得${clean(it)}", t.turnId, vehicleStructured(q, "开得${clean(it)}"))
                } ?: PARK.find(c)?.groupValues?.get(1)?.let {
                    val v = clean(it)
                    if (v.length >= 2 && PLACE_STOP.none { s -> v.contains(s) }) {
                        add(out, MemoryKind.VEHICLE_HABIT, "常停在$v", t.turnId, vehicleStructured(q, "常停在$v"))
                    }
                }

                REMIND_TIMED.find(c)?.let { g ->
                    val whenWord = g.groupValues[1].takeIf { it.isNotBlank() } ?: "每天"
                    val hh = g.groupValues[2].toIntOrNull()
                    val mm = if (g.groupValues[3] == "半") 30 else (g.groupValues[3].toIntOrNull() ?: 0)
                    val topic = clean(g.groupValues[4])
                    if (hh != null && hh in 0..23 && mm in 0..59) {
                        val line = "$whenWord %02d:%02d 提醒".format(hh, mm) +
                            if (topic.length >= 2 && topic !in REMIND_STOP) "：$topic" else ""
                        add(out, MemoryKind.REMINDER_PREF, line, t.turnId, remindStructured(hh, mm, topic))
                    }
                }
            }
        }
        return out.values
            // 第二道闸（§5.1）：门牌/经纬度/健康这类候选在这一刀丢，不等到落库；
            // [entry] 里还会再判一次 —— 家底页"改值"那条路径进来的正文绕得开这里，绕不开那里
            .filter { MemoryRedlines.factVerdict(it.text) == Redline.Clean }
            .map { it.copy(text = MemoryRedlines.maskPlate(it.text)) }
    }

    /**
     * 「我不吃香菜」→ 正文留着"不吃香菜"而不是"香菜"：画像是给用户核对的，
     * 光一个槽位词她看不出这条是忌口还是爱吃。同一小句里的否定/肯定词决定说法。
     */
    private fun normalizeTaste(clause: String, v: String): String = when {
        clause.contains("不吃") || clause.contains("吃不了") || clause.contains("不能碰") -> "不吃$v"
        clause.contains("不喝") -> "不喝$v"
        clause.contains("忌口") -> "忌口$v"
        clause.contains("别放") || clause.contains("不要放") || clause.contains("不放") -> "不放$v"
        clause.contains("少放") -> "少放$v"
        clause.contains("不喜欢吃") || clause.contains("不爱吃") -> "不爱吃$v"
        else -> "不吃$v"
    }

    private fun add(into: MutableMap<String, ProfileFact>, kind: MemoryKind, text: String, turnId: String, structured: String? = null) {
        val v = text.trim()
        if (v.isBlank() || turnId.isBlank()) return           // 来源必填：答不出"哪句来的"就不该有这条
        into.putIfAbsent("$kind|$v", ProfileFact(kind, v, turnId, structured))
    }

    /** 收尾标点与尾巴（与 [SummaryCompressor] 同一份字面，两处不一致就该有一处红） */
    private fun clean(s: String): String =
        s.trim().trimEnd('，', ',', '。', '！', '？', '的', '了', '吧', '呀', '啊', '去', '到')

    private fun clauses(text: String): List<String> =
        text.split('。', '！', '？', '，', ',', '；', ';', '\n', '、').map { it.trim() }.filter { it.isNotEmpty() }

    // ── structured（契约 §2.1 那张表，别处不许自造形状）───────────────────────────

    /**
     * 说过这句话时的**粗略网格**。[precisionKm] 明写在条目里，界面上也念出来 ——
     * 「常去地点」存的是"用户自己起的名字 + 一大格"，不是门牌、不是轨迹（§5.1 第三条）。
     */
    data class CoarseGrid(val grid: String, val precisionKm: Int)

    /** 按 [precisionKm] 那一格取中点，形状照契约样例 `"40.3N/116.6E"`。越界坐标一律不接 */
    fun coarseGrid(latDegrees: Double, lonDegrees: Double, precisionKm: Int = GRID_PRECISION_KM): CoarseGrid? {
        if (latDegrees !in -90.0..90.0 || lonDegrees !in -180.0..180.0) return null
        if (abs(latDegrees) < 0.0001 && abs(lonDegrees) < 0.0001) return null   // (0,0) = 没定位，别记
        val step = precisionKm / 111.0
        val lat = (latDegrees / step).roundToInt() * step
        val lon = (lonDegrees / step).roundToInt() * step
        val ns = if (lat >= 0) "N" else "S"
        val ew = if (lon >= 0) "E" else "W"
        return CoarseGrid("%.1f%s/%.1f%s".format(abs(lat), ns, abs(lon), ew), precisionKm)
    }

    /** 10 公里一格。IA 里这个数是**未称**的默认，比契约样例的 1 公里更粗 —— 取严不取松 */
    const val GRID_PRECISION_KM = 10

    private fun placeStructured(label: String, grid: CoarseGrid?): String = buildJsonObject {
        put("label", label)
        if (grid != null) {
            put("grid", grid.grid)
            put("precisionKm", grid.precisionKm)
        }
    }.toString()

    /**
     * `{plateMasked, habit}`：车牌在这一格就已经是掩码后的（§5.2），原号一个字符都不落。
     * 车牌按**整轮**找而不是按小句：「我车牌沪A12345，习惯停在万象城」说的是同一辆车，
     * 逗号把它切成两个小句不代表车牌和习惯无关 —— 按小句找会把这条的 plateMasked 落成空。
     */
    private fun vehicleStructured(text: String, habit: String): String = buildJsonObject {
        put("plateMasked", MemoryRedlines.firstMaskedPlate(text) ?: "")
        put("habit", habit)
    }.toString()

    private fun remindStructured(hour: Int, minute: Int, topic: String): String = buildJsonObject {
        put("hour", hour)
        put("minute", minute)
        if (topic.isNotBlank()) put("topic", topic)
    }.toString()

    /** 家底页"看来源"那一格念的话：把 structured 翻回人话，缺字段就说缺 */
    fun structuredHint(kind: MemoryKind, structured: String?): String {
        val o = runCatching {
            structured?.let { (json.parseToJsonElement(it) as? JsonObject) }
        }.getOrNull() ?: return "存本机"
        return when (kind) {
            MemoryKind.FREQUENT_PLACE -> {
                val g = o["grid"]?.jsonPrimitive?.content
                val p = o["precisionKm"]?.jsonPrimitive?.content?.toIntOrNull()
                if (g == null) "只存名字，没存位置 · 存本机" else "说过时的大致区域 $g（约 ${p ?: GRID_PRECISION_KM} 公里一格）· 不是门牌、不是轨迹"
            }
            MemoryKind.VEHICLE_HABIT -> {
                val plate = o["plateMasked"]?.jsonPrimitive?.content
                if (plate.isNullOrBlank()) "没提到车牌 · 存本机" else "车牌按掩码存：$plate"
            }
            MemoryKind.REMINDER_PREF -> {
                val hh = o["hour"]?.jsonPrimitive?.content?.toIntOrNull()
                val mm = o["minute"]?.jsonPrimitive?.content?.toIntOrNull()
                if (hh == null) "存本机" else "%02d:%02d".format(hh, mm ?: 0)
            }
            else -> "存本机"
        }
    }

    /**
     * 用户在家底页改了正文之后，把 structured 跟着改值重算一遍（§2.1 那张表的形状不许改完就散）。
     * 地点保住原来那一格网格（改的是名字，不是位置），用车保住已掩码的车牌，提醒按新说法重取事项。
     */
    fun restructure(kind: MemoryKind, newText: String, previous: String?): String? {
        val prev = runCatching { previous?.let { json.parseToJsonElement(it) as? JsonObject } }.getOrNull()
        return when (kind) {
            MemoryKind.FREQUENT_PLACE -> placeStructured(
                newText,
                prev?.let { o ->
                    val g = o["grid"]?.jsonPrimitive?.content ?: return@let null
                    CoarseGrid(g, o["precisionKm"]?.jsonPrimitive?.content?.toIntOrNull() ?: GRID_PRECISION_KM)
                },
            )
            MemoryKind.VEHICLE_HABIT -> buildJsonObject {
                put("plateMasked", prev?.get("plateMasked")?.jsonPrimitive?.content ?: "")
                put("habit", newText)
            }.toString()
            MemoryKind.REMINDER_PREF -> {
                val hh = prev?.get("hour")?.jsonPrimitive?.content?.toIntOrNull() ?: return null
                buildJsonObject {
                    put("hour", hh)
                    put("minute", prev["minute"]?.jsonPrimitive?.content?.toIntOrNull() ?: 0)
                    put("topic", newText.substringAfter("：", "").ifBlank { newText })
                }.toString()
            }
            else -> null
        }
    }

    // ── 信封 ────────────────────────────────────────────────────────────────────

    /**
     * 候选 → 一条 L3 记忆（契约 §2 的统一信封）。任何一道不合格都返回 null 而不是"降级存一条"：
     * 答不出来源、踩红线、`STUB` 来源、kind 不属于那六个 —— 都当没这条，不给家底页留一行假的。
     */
    fun entry(f: ProfileFact, atMs: Long, supersedes: String? = null): MemoryEntry? {
        if (!f.kind.isProfileField) return null
        if (f.turnId.isBlank() || f.text.isBlank()) return null                 // provenance 必填（§2）
        if (MemoryRedlines.factVerdict(f.text) != Redline.Clean) return null     // 门牌/健康/凭据在这一刀丢
        val content = MemoryRedlines.maskPlate(f.text)                           // 车牌必掩码
        return MemoryEntry(
            id = memoryId(MemoryLayer.L3_PROFILE, f.kind, content, listOf(f.turnId)),
            layer = MemoryLayer.L3_PROFILE,
            kind = f.kind,
            content = content,
            structured = f.structured,
            // L3 = 车主明确说出来的那一档（契约 §2.2 末句：本批 L2 为 DERIVED，L3 为 USER_EXPLICIT）
            source = MemorySource.USER_EXPLICIT,
            createdAtMs = atMs,
            provenance = listOf(f.turnId),
            storage = MemoryStorage.LOCAL,
            // §4.2「NEVER：L3 固定这一档」+ owner 12-13 定案 4。这一条是家底页那句"画像一个字都不出手机"的根据
            egress = MemoryEgress.NEVER,
            sensitivity = MemorySensitivity.PERSONAL,
            retention = MemoryRetention.UNTIL_DELETED,                            // 留到用户删，久未使用只沉底不自动删
            redacted = true,
            visible = true,                                                       // L3 六字段必须可见…
            deletable = true,                                                     // …必须可单条删（§5.3）
            supersedes = supersedes,
        )
    }

    /** 老记录可能带未知 kind（枚举只加不删），解 structured 时坏行就当没有 */
    private val json = Json { ignoreUnknownKeys = true }
}
