package com.carpet.satdemo.app

import com.carpet.satdemo.core.protocol.GeodeticPosition
import java.net.URLEncoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 输入关键词 → 候选地址列表（高德 Web 服务「输入提示」`/v3/assistant/inputtips`）。纯解析，不碰网络。
 *
 * 为什么不是继续用 [AMapGeocode]：那一条走地理编码，只取 `geocodes[0]`，
 * 而且不传城市时高德在全国范围匹配。「金茂大厦」这种全国重名的词，第一条就可能是西北那座 ——
 * 这正是 12-11 那个 bug 的根因。高德自己在 App 里用的是输入提示：一边按城市/定位出候选，
 * 一边让人选一个再算路，不会替人把第一个当目的地。这一层把同一套口径搬过来。
 *
 * 本市优先怎么落：请求带 `location`（当前定位，GCJ-02）—— 高德按它把近的排前面；
 * 不写 `citylimit=true`，外地同名 Still 要看得见，只是排后面。回来再按球面距离本地重排一次，
 * 这样即便高德给的序不对（现场那次"大西北排第一"），屏上第一颗仍是离车最近的那座。
 * 没有定位时不编一个城市：保持高德原序，并在卡上明说"无法按本市排"。
 */
object AMapInputTips {
    private const val PATH = "/v3/assistant/inputtips"
    const val OFFSET = 10
    private val json = Json { ignoreUnknownKeys = true }

    /**
     * `city` 有就带（调用方若知道城市名）；没有就靠 `location` 让高德按当前位置倾斜。
     * 两个都不写 = 全国范围，返回序由高德定，[rankNearest] 也就无从重排 —— 调用方须说明。
     */
    fun requestUrl(
        key: String,
        keywords: String,
        city: String? = null,
        originWgs: GeodeticPosition? = null,
    ): String {
        val kw = URLEncoder.encode(keywords.trim(), "UTF-8")
        val c = city?.trim()?.takeIf { it.isNotEmpty() }
            ?.let { "&city=" + URLEncoder.encode(it, "UTF-8") }.orEmpty()
        val loc = originWgs?.let {
            val g = AMapGeo.wgsToGcj(it)
            "&location=" + URLEncoder.encode(
                "%.6f,%.6f".format(g.longitude.degrees, g.latitude.degrees), "UTF-8"
            )
        }.orEmpty()
        return "${AMapRoute.HOST}$PATH?key=$key&keywords=$kw$c$loc&offset=$OFFSET&page=1&output=JSON"
    }

    /** 日志只能用这个：URL 里带 key，打原文等于把 key 写进日志（同 [AMapRoute.logLine]） */
    fun logLine(keywords: String): String =
        "${AMapRoute.HOST}$PATH?keywords=${keywords.trim().take(20)}&offset=$OFFSET"

    /** 一条候选。`location` 已从高德的 GCJ-02 折回 WGS-84（本仓库统一坐标系） */
    data class Tip(
        val name: String,
        val district: String,
        val address: String,
        val adcode: String,
        val position: GeodeticPosition,
        /** 离当前定位的米数；没有定位时是 null，卡上不许拿它冒充"0 米" */
        val distanceM: Int? = null,
    ) {
        val display: String get() = buildString {
            append(name)
            // 再清一次：Tip 也可能由调用方直接构造（测试/别处），不能只在 parse 那道门清
            val where = listOf(district, address)
                .map { it.trim().removeSurrounding("\"").replace("[]", "").trim() }
                .filter { it.isNotEmpty() && it != "null" }.distinct()
            if (where.isNotEmpty()) append(" · ").append(where.joinToString(""))
        }
    }

    /**
     * 解析输入提示返回。`tips` 为空是"有响应但没候选"，和失败是两回事（同 [AMapGeocode.parse] 的纪律）。
     * 失败原因直接沿用 [AMapGeocode.Reason]，六种病六种说法，不在这一层另立一套。
     */
    fun parse(raw: String): Outcome {
        val root = try {
            json.parseToJsonElement(raw) as? JsonObject ?: return Outcome.Failed(AMapGeocode.Reason.BAD_JSON)
        } catch (_: Exception) {
            return Outcome.Failed(AMapGeocode.Reason.BAD_JSON)
        }
        if (root.str("status") != "1") {
            val code = root.str("infocode").orEmpty()
            val reason = when (code) {
                "10001" -> AMapGeocode.Reason.INVALID_KEY
                "10003" -> AMapGeocode.Reason.DAILY_QUOTA
                "10004", "10019", "10020", "10021", "10022" -> AMapGeocode.Reason.QPS_LIMIT
                "10000" -> AMapGeocode.Reason.KEY_MISSING
                else -> AMapGeocode.Reason.API_ERROR
            }
            return Outcome.Failed(reason, root.str("info").orEmpty(), code)
        }
        val arr = root["tips"] as? JsonArray ?: return Outcome.Ok(emptyList())
        val tips = arr.mapNotNull { el ->
            val o = el as? JsonObject ?: return@mapNotNull null
            val name = o.str("name")?.cleanPart().orEmpty()
            if (name.isEmpty()) return@mapNotNull null
            val pair = o.str("location")?.split(',')?.map { it.trim() }.orEmpty()
            if (pair.size < 2) return@mapNotNull null // 没有坐标的候选不能拿去算路
            val lon = pair[0].toDoubleOrNull() ?: return@mapNotNull null
            val lat = pair[1].toDoubleOrNull() ?: return@mapNotNull null
            val wgs = AMapGeo.gcjToWgs(GeodeticPosition.of(lat, lon))
            Tip(
                name = name,
                district = o.str("district").cleanPart(),
                address = o.str("address").cleanPart().take(40),
                adcode = o.str("adcode").cleanPart(),
                position = wgs,
            )
        }
        return Outcome.Ok(tips)
    }

    /** 高德把空值写成空串、`[]` 或一对引号，几种都不许念出来（同 [AMapGeocode] 的口径） */
    private fun String?.cleanPart(): String = this?.trim()?.removeSurrounding("\"")
        ?.replace("[]", "")?.trim()?.takeIf { it.isNotEmpty() && it != "null" }.orEmpty()

    private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull

    /**
     * 按离当前定位的球面距离升序排，并把米数回填进候选（近的=本市优先）。
     * 没定位就原样返回、距离留 null —— 不编一个杭州点冒充"本市"。稳定排序，等距时保持高德原序。
     */
    fun rankNearest(tips: List<Tip>, originWgs: GeodeticPosition?): List<Tip> {
        if (originWgs == null) return tips
        return tips
            .map { it.copy(distanceM = distanceMeters(originWgs, it.position).toInt()) }
            .sortedBy { it.distanceM ?: Int.MAX_VALUE }
    }

    /** 球面距离（米）。只给排序和卡上"约 X 公里"用，量级够、不是测绘级 */
    fun distanceMeters(a: GeodeticPosition, b: GeodeticPosition): Double {
        val r = 6_371_000.0
        val dLat = Math.toRadians(b.latitude.degrees - a.latitude.degrees)
        val dLon = Math.toRadians(b.longitude.degrees - a.longitude.degrees)
        val h = sin(dLat / 2) * sin(dLat / 2) +
            cos(Math.toRadians(a.latitude.degrees)) * cos(Math.toRadians(b.latitude.degrees)) *
            sin(dLon / 2) * sin(dLon / 2)
        return 2 * r * asin(sqrt(h))
    }

    sealed class Outcome {
        data class Ok(val tips: List<Tip>) : Outcome()
        data class Failed(val reason: AMapGeocode.Reason, val info: String = "", val code: String = "") : Outcome()

        fun message(): String = when (this) {
            is Ok -> "找到 ${tips.size} 个候选"
            is Failed -> reason.line(info, code)
        }
    }
}
