package com.carpet.satdemo.core.ai

import java.net.URLEncoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 「附近哪修车/充电/停车」的取数层（12-05 场景表 #6 落地）。高德 Web 服务
 * `v3/place/around`，用的就是静态图/算路那把 **Web 服务档** key（`local.properties` 的
 * `amap.key`）—— 12-05 用真实 key 实称过：`infocode=10000`，pois 带 `distance/address/name`。
 *
 * 为什么住 core：手机和彩排台都要能问「附近」，跟 [Weather] 同一条理由。
 * 结果只进**聊天答句**（技能 line / 模型重说），不做地图卡标注 —— 那是另一件事，
 * 要动 MapLive 的图层，最小可用版先不动它。
 *
 * 诚实红线与 [Weather] 同款：
 * - 没定位 → 不猜城市，回「没有定位」；
 * - 没网/接口挂 → 回「没查到」，不用旧数据冒充；
 * - key 没配 → 明说这台包查不了，不静默失败。
 */
object PoiNearby {

    private const val PATH = "/v3/place/around"

    /** 默认半径。空结果时调用方会拿 [WIDE_RADIUS_M] 再问一次高德 —— 两档各自说人话 */
    const val RADIUS_M = 3000
    const val WIDE_RADIUS_M = 10_000

    /** 一条周边结果。`distanceM` 来自高德（它按我们给的位置现算的），拿不到就不写 */
    data class Place(
        val name: String,
        val address: String,
        val distanceM: Int?,
        val gcjLat: Double,
        val gcjLon: Double,
    )

    private val client = OkHttpClient.Builder()
        .connectTimeout(java.time.Duration.ofSeconds(6))
        .readTimeout(java.time.Duration.ofSeconds(8))
        .build()
    private val json = Json { ignoreUnknownKeys = true }

    fun requestUrl(key: String, keyword: String, gcjLon: Double, gcjLat: Double, radiusM: Int = RADIUS_M): String {
        val kw = URLEncoder.encode(keyword.trim(), "UTF-8")
        val loc = URLEncoder.encode("%.6f,%.6f".format(gcjLon, gcjLat), "UTF-8")
        return "https://restapi.amap.com$PATH?key=$key&location=$loc&keywords=$kw" +
            "&radius=$radiusM&offset=5&page=1&extensions=base&output=JSON"
    }

    /** 日志只能用这个：URL 里带 key，打原文等于把 key 写进日志（同 app/AMapRoute.logLine 的口径） */
    fun logLine(keyword: String, gcjLon: Double, gcjLat: Double): String =
        "https://restapi.amap.com$PATH?location=${"%.6f,%.6f".format(gcjLon, gcjLat)}" +
            "&keywords=${keyword.trim().take(20)}&radius=$RADIUS_M"

    /**
     * 查周边。**null = 这次没查成**（网络/HTTP/JSON/infocode≠10000 都算），
     * 空 list = 查成了但半径内没有 —— 两种情况对用户说的话不同，不许合并。
     */
    fun search(key: String, keyword: String, wgsLat: Double, wgsLon: Double, radiusM: Int = RADIUS_M): List<Place>? {
        if (key.isBlank()) return null
        val gcj = wgsToGcj(wgsLat, wgsLon)
        return try {
            val body = client.newCall(
                Request.Builder().url(requestUrl(key, keyword, gcj.second, gcj.first, radiusM)).build()
            ).execute().use { resp ->
                if (!resp.isSuccessful) return null
                resp.body?.string() ?: return null
            }
            parse(body)
        } catch (e: Exception) {
            null
        }
    }

    /** 只认 `infocode=10000`：高德把限流/欠费也包在 HTTP 200 里，不看 infocode 就会把报错当"没有结果" */
    internal fun parse(raw: String): List<Place>? {
        val root = try {
            json.parseToJsonElement(raw).jsonObject
        } catch (_: Exception) {
            return null
        }
        if (str(root, "infocode") != "10000") return null
        val pois = root["pois"]?.jsonArray ?: return emptyList()
        return pois.mapNotNull { p ->
            val o = p as? kotlinx.serialization.json.JsonObject ?: return@mapNotNull null
            val name = str(o, "name") ?: return@mapNotNull null
            val loc = str(o, "location")?.split(",") ?: return@mapNotNull null
            val lon = loc.getOrNull(0)?.toDoubleOrNull() ?: return@mapNotNull null
            val lat = loc.getOrNull(1)?.toDoubleOrNull() ?: return@mapNotNull null
            Place(
                name = name,
                address = str(o, "address").orEmpty().take(24),
                distanceM = str(o, "distance")?.toDoubleOrNull()?.toInt(),
                gcjLat = lat,
                gcjLon = lon,
            )
        }
    }

    /**
     * v3 的字段**有时是数组**：`address`/`tel` 一空就是 `[]`，`jsonPrimitive` 对数组会直接抛 ——
     * 探针的真实返回里就见着了。全部字段都走这一把，不猜哪个字段今天是什么形状。
     */
    private fun str(o: kotlinx.serialization.json.JsonObject, key: String): String? =
        (o[key] as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull

    // —— 问题里那件事 → 高德搜索词 ——

    /** 问句里抽出"保养网点"这类词时它得有落点：12-06 问题 ④ —— 保养 → 汽修，别让 AMap 拿空词打接口 */
    private val CATEGORY: List<Pair<String, String>> = listOf(
        "充电桩" to "充电站",
        "充电站" to "充电站",
        "充电" to "充电站",
        "加油站" to "加油站",
        "加油" to "加油站",
        "停车场" to "停车场",
        "停车" to "停车场",
        "保养网点" to "汽修",
        "保养" to "汽修",
        "修理厂" to "汽修",
        "汽修" to "汽修",
        "修车" to "汽修",
        "维修" to "汽修",
        "洗车" to "洗车",
        "4s" to "汽车4s店",
        "饭店" to "餐厅",
        "餐厅" to "餐厅",
        "吃饭" to "餐厅",
        "超市" to "超市",
        "药店" to "药店",
        "医院" to "医院",
        "厕所" to "公共厕所",
    )

    /** 抽不出类别时把问句里这些词剥掉，剩下的当搜索词（「附近有星巴克吗」→「星巴克」） */
    private val FILLERS = listOf(
        "附近", "周边", "周围", "帮我", "请问", "麻烦", "最近的", "最近", "哪里有", "哪儿有",
        "哪有", "哪里", "哪儿", "在哪", "有没有", "一下", "找找", "找", "查查", "查", "看看",
        "怎么样", "怎么", "什么", "啥", "如何", "想", "要", "有", "个", "吗", "呢", "啊",
        "吧", "嘛", "呀", "哦", "哪", "？", "?", "！", "!", "。", "，", "、",
    )

    /**
     * 问句 → 高德搜索词。null = 问句里没有可搜的东西（「附近怎么样」），
     * 这种时候该反问一句，而不是拿空词去打接口。
     */
    internal fun keywordOf(question: String?): String? {
        if (question.isNullOrBlank()) return null
        val q = question.lowercase()
        CATEGORY.firstOrNull { q.contains(it.first) }?.let { return it.second }
        var s = q
        var before = ""
        while (s != before) {
            before = s
            FILLERS.forEach { s = s.replace(it, "") }
        }
        s = s.trim()
        // 全剥光了或者剩下的是标点碎片，就当没有可搜的词
        return s.takeIf { it.isNotEmpty() && it.any { ch -> !ch.isWhitespace() && !ch.isDigit() } }
    }

    /** 一条结果给人读的那半句：距离有就带上，公里以下用米 */
    internal fun placeLine(p: Place): String {
        val dist = p.distanceM?.let {
            when {
                it < 1000 -> "${it}米"
                it < 10_000 -> "%.1f公里".format(it / 1000.0)
                else -> "${it / 1000}公里"
            } + "，"
        }.orEmpty()
        val addr = p.address.takeIf { it.isNotEmpty() }?.let { "，$it" }.orEmpty()
        return "${p.name}${if (dist.isNotEmpty()) "（$dist${addr.trimStart('，')}）" else addr}"
    }

    // —— WGS-84 → GCJ-02 ——
    // 与 app/AMapGeo 同一条公式（克拉索夫斯基椭球），各测各的（PoiTest 钉杭州量级）：
    // app 那份被 17 个文件引用，为这一把搜索把它搬进 core 不划算；搬的时机是
    // 「第三个消费方出现」的时候，不是现在。

    private const val SEMI_AXIS = 6_378_245.0
    private const val EE = 0.006_693_421_622_965_943_23

    private fun outOfChina(latDeg: Double, lonDeg: Double): Boolean =
        lonDeg < 72.004 || lonDeg > 137.8347 || latDeg < 0.8293 || latDeg > 55.8271

    /** 返回 (gcjLat, gcjLon)。境外不加偏，原值返回 */
    fun wgsToGcj(wgsLat: Double, wgsLon: Double): Pair<Double, Double> {
        if (outOfChina(wgsLat, wgsLon)) return wgsLat to wgsLon
        val dLat = offsetLat(wgsLon - 105.0, wgsLat - 35.0)
        val dLon = offsetLon(wgsLon - 105.0, wgsLat - 35.0)
        val radLat = wgsLat / 180.0 * Math.PI
        var magic = sin(radLat)
        magic = 1 - EE * magic * magic
        val sqrtMagic = sqrt(magic)
        val lat = wgsLat + (dLat * 180.0) / ((SEMI_AXIS * (1 - EE)) / (magic * sqrtMagic) * Math.PI)
        val lon = wgsLon + (dLon * 180.0) / (SEMI_AXIS / sqrtMagic * cos(radLat) * Math.PI)
        return lat to lon
    }

    private fun offsetLat(x: Double, y: Double): Double {
        var ret = -100.0 + 2 * x + 3 * y + 0.2 * y * y + 0.1 * x * y + 0.2 * sqrt(kotlin.math.abs(x))
        ret += (20 * sin(6 * x * Math.PI) + 20 * sin(2 * x * Math.PI)) * 2.0 / 3.0
        ret += (20 * sin(y * Math.PI) + 40 * sin(y / 3.0 * Math.PI)) * 2.0 / 3.0
        ret += (160 * sin(y / 12.0 * Math.PI) + 320 * sin(y * Math.PI / 30.0)) * 2.0 / 3.0
        return ret
    }

    private fun offsetLon(x: Double, y: Double): Double {
        var ret = 300.0 + x + 2 * y + 0.1 * x * x + 0.1 * x * y + 0.1 * sqrt(kotlin.math.abs(x))
        ret += (20 * sin(6 * x * Math.PI) + 20 * sin(2 * x * Math.PI)) * 2.0 / 3.0
        ret += (20 * sin(x * Math.PI) + 40 * sin(x / 3.0 * Math.PI)) * 2.0 / 3.0
        ret += (150 * sin(x / 12.0 * Math.PI) + 300 * sin(x / 30.0 * Math.PI)) * 2.0 / 3.0
        return ret
    }

    /** 两点近似球面距离（米）。只给测试和日志用量级用 */
    fun metersBetween(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val r = 6_371_000.0
        val dLat = Math.toRadians(lat2 - lat1)
        val dLon = Math.toRadians(lon2 - lon1)
        val h = sin(dLat / 2) * sin(dLat / 2) +
            cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) * sin(dLon / 2) * sin(dLon / 2)
        return 2 * r * asin(sqrt(h))
    }
}
