package com.carpet.satdemo.core.memory

/**
 * 记忆层的红线闸（契约 §5.1 / §5.2，也是批 A 硬门槛 **A-3「凭据永不进记忆层」** 的判据本体）。
 *
 * 三条"不进 L2/L3"照架构 §6 与 12-01 §4 原样抄，**不新发明**：
 * 凭据、健康数值、精确位置轨迹 —— 摘要会被反复喂给模型，写进去≈永久上云。
 * 判定纪律同 [com.carpet.satdemo.core.ai.KidsContentGate] / `SosCopy.BANNED`：
 * **只收字面形态、判命中、不判语义**。宁可漏掉一条真偏好（下一条还会再抽），
 * 不许把一把密钥连同"车主说过"的名义送进 prompt。
 *
 * 判定结果可以进日志，**值本身不许进日志、不入库**（契约 §5.1 末句）——
 * 所以这里的返回体只带类别名（[Redline]），永不回显命中的原文。
 */
enum class Redline {
    /** 干净，可以成为条目 */
    Clean,

    /** 凭据形态（密钥 / token / 密码 / 私钥段） */
    Credential,

    /** 健康数值 */
    Health,

    /** 精确位置轨迹（门牌 / 经纬度 / 逐点路线） */
    Track,
}

object MemoryRedlines {

    /**
     * 凭据形态。**宽进严出**：这一类误杀的代价是"少记一条偏好"，漏杀的代价是"密钥进了模型"，
     * 所以宁可写得宽。每条都只匹配字面形态，不做语义猜测。
     */
    private val CREDENTIAL = listOf(
        Regex("sk-[A-Za-z0-9_-]{8,}"),                                  // 各家推理端点惯用的前缀
        Regex("(?i)(api[_-]?key|apikey|access[_-]?token|secret|token|password|passwd)\\s*[:=]\\s*\\S{4,}"),
        Regex("(密钥|口令|密码|令牌|token|apikey|api_key)\\s*(是|为|＝|:)\\s*\\S{6,}"),
        Regex("(?i)bearer\\s+[A-Za-z0-9._+/-]{10,}"),
        Regex("-----BEGIN [A-Z ]*PRIVATE KEY-----"),
        Regex("AKIA[0-9A-Z]{16}"),                                       // 云厂商 AccessKeyId 形状
        Regex("[A-Za-z0-9+/]{32,}={0,2}"),                               // 长 base64/hex 串（40 位指纹常见）
    )

    /** 健康数值：要**同一个子句里有健康词**，否则「12/13 号」「4120/5000 毫安」这类会被误杀 */
    private val HEALTH_WORDS = listOf(
        "血压", "高压", "低压", "心率", "脉搏", "静息心", "血糖", "血氧", "体温", "体重",
        "用药", "吃药", "剂量", "毫克", "医保", "病历", "体检", "诊断", "癌", "抑郁", "焦虑症",
    )
    private val HEALTH_SHAPE = listOf(
        Regex("\\d{2,3}\\s*/\\s*\\d{2,3}"),                              // 120/80
        Regex("\\d{2,3}\\s*(次/分|bpm|毫米汞柱|mmHg)", RegexOption.IGNORE_CASE),
        Regex("\\d{1,2}(\\.\\d+)?\\s*(mmol|毫摩尔)", RegexOption.IGNORE_CASE),
        Regex("\\d{2,3}\\s*%"),                                          // 血氧 97%
        Regex("\\d{1,3}(\\.\\d+)?\\s*(kg|公斤|斤|mg|毫克|片)", RegexOption.IGNORE_CASE),
        Regex("3[5-9]\\.\\d\\s*(度|℃|°C)"),                              // 体温
    )

    /**
     * 「血压有点高」这种**没写数字**的说法同样是健康信息，不该因为缺个数就进摘要。
     * 判定仍要同小句里出现 [HEALTH_WORDS]，避免"股价偏高""这条偏高"被误杀。
     */
    private val HEALTH_QUALI = listOf(
        "偏高", "偏低", "有点高", "有点低", "太高", "太低", "不稳", "异常", "超标",
        "降不下来", "控制不住", "吃降压药", "打胰岛素", "住院", "复查", "确诊", "复发",
    )

    /** 精确位置：门牌、楼层单元、经纬度、逐点轨迹。「怀柔农家院」这种自起名不算，要留在记忆里 */
    private val TRACK = listOf(
        Regex("\\d{1,4}\\s*(号|栋|幢|单元|层|室|户)"),                     // 红螺路18号
        Regex("(?<=[\\u4e00-\\u9fa5A-Za-z])(路|街|巷|道)\\s*\\d{1,4}\\s*号"),
        Regex("-?\\d{2,3}\\.\\d{3,}\\s*,\\s*-?\\d{1,3}\\.\\d{3,}"),        // 经纬度成对
        Regex("\\d{2,3}\\.\\d{4,}\\s*[，,]?\\s*\\d{1,3}\\.\\d{4,}"),
        Regex("(轨迹|路线记录|每一站|行经|路径)\\s*(记录|里|中|发|给)?"),
    )

    /** 车牌（含新能源 8 位）。落库前一律掩码（契约 §5.2 样例 `沪A12345` → `沪A·****5`） */
    private val PLATE = Regex("(?<p>[\\u4e00-\\u9fa5][A-Z])(?<rest>[A-Z0-9]{5,6})")

    /** 一句话里按标点切小句：健康判定按小句而不是整句 —— 「今天去了趟医院」这句本身不算健康数值 */
    private fun clauses(text: String): List<String> =
        text.split('。', '！', '？', '，', ',', '；', ';', '\n', '、').map { it.trim() }.filter { it.isNotEmpty() }

    /** 健康这一类的小句判据：健康词 + （数值形态 或 定性的异常说法） */
    private fun healthClause(c: String): Boolean =
        HEALTH_WORDS.any { c.contains(it) } &&
            (HEALTH_SHAPE.any { it.containsMatchIn(c) } || HEALTH_QUALI.any { c.contains(it) })

    /**
     * 整轮的粗筛（写入前第一道）。任一小句踩线就整句不进摘要窗口：
     * 摘要是一段会被反复复用的文本，宁可这一段少一条事实。
     */
    fun turnVerdict(text: String): Redline {
        if (CREDENTIAL.any { it.containsMatchIn(text) }) return Redline.Credential
        clauses(text).forEach { c -> if (healthClause(c)) return Redline.Health }
        return Redline.Clean
    }

    /** 单个候选事实的细筛（写入前第二道）：门牌/轨迹在这一步丢 */
    fun factVerdict(text: String): Redline {
        if (CREDENTIAL.any { it.containsMatchIn(text) }) return Redline.Credential
        clauses(text).forEach { c -> if (healthClause(c)) return Redline.Health }
        if (TRACK.any { it.containsMatchIn(text) }) return Redline.Track
        return Redline.Clean
    }

    /** 这条能不能成为记忆条目（两道闸合并的对外口径，日志里只说类别） */
    fun allowed(text: String): Boolean = factVerdict(text) == Redline.Clean && turnVerdict(text) == Redline.Clean

    /** 车牌掩码：留省份+发牌机关字母和最后一位，中间四位打星。别的形态原样返回 */
    fun maskPlate(text: String): String = PLATE.replace(text) { m ->
        val tail = m.groups["rest"]!!.value.takeLast(1)
        m.groups["p"]!!.value + "·****" + tail
    }

    /**
     * 这句话里**第一个**车牌的掩码形态（§5.2 同一把尺），给 L3 画像的 `plateMasked` 用。
     * 返回的只会是掩码后的串，原号一个字符都不回传；句子里没有车牌就是 null。
     */
    fun firstMaskedPlate(text: String): String? = PLATE.find(text)?.value?.let { maskPlate(it) }

    /** 契约 §5.1 的类别名，给日志和家底页用（**不含命中原文**） */
    fun label(r: Redline): String = when (r) {
        Redline.Clean -> "干净"
        Redline.Credential -> "凭据形态"
        Redline.Health -> "健康数值"
        Redline.Track -> "精确位置轨迹"
    }

    /** 全量原文入库时的占位：敏感轮次的原值绝不进 memory_turn，只留这一枚记号 */
    const val MEMORY_PLACEHOLDER = "[已过滤：凭据/健康/精确位置]"

    /**
     * 全量原文入库前的脱敏（owner 12-17 拍板 C4「敏感字段过滤红线照旧」）。
     * 返回 (可入库文本, 是否脱敏过)。车牌只掩码不丢字；凭据/健康数值/精确轨迹整段换占位，
     * **原值绝不入库** —— 判定可进日志、值不回显（契约 §5.1 末句）。
     */
    fun forMemory(text: String): Pair<String, Boolean> {
        if (CREDENTIAL.any { it.containsMatchIn(text) }) return MEMORY_PLACEHOLDER to true
        if (clauses(text).any { healthClause(it) }) return MEMORY_PLACEHOLDER to true
        if (TRACK.any { it.containsMatchIn(text) }) return MEMORY_PLACEHOLDER to true
        val masked = maskPlate(text)
        return masked to (masked != text)
    }
}
