package com.carpet.satdemo.app

import com.carpet.satdemo.core.protocol.GeodeticPosition
import java.net.URLEncoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * 地址 → 坐标（高德 Web 服务「地理编码」）。纯解析，不碰网络，和 [AMapRoute] 同一套口径。
 *
 * 为什么单独一层：车主问的是「怎么输入我的目的地」，而导航此前只有两颗键
 * （写死的演示折线 / 熄火时记下的车位）。要让他填地址，就得把"一句话"变成"一个点"，
 * 这一步和高德算路是两回事，失败原因也完全不同 —— 地址查不到和路上没路线，下一步动作不一样。
 */
object AMapGeocode {
    private const val PATH = "/v3/geocode/geo"
    private val json = Json { ignoreUnknownKeys = true }

    fun requestUrl(key: String, address: String, city: String? = null): String {
        val a = URLEncoder.encode(address.trim(), "UTF-8")
        val c = city?.trim()?.takeIf { it.isNotEmpty() }?.let { "&city=" + URLEncoder.encode(it, "UTF-8") }.orEmpty()
        return "${AMapRoute.HOST}$PATH?address=$a$c&output=JSON&key=$key"
    }

    /** 日志只能用这个：URL 里带 key，打原文等于把 key 写进日志（同 [AMapRoute.logLine]） */
    fun logLine(address: String): String = "${AMapRoute.HOST}$PATH?address=${address.trim().take(40)}"

    /**
     * 解析地理编码返回。`location` 是 **GCJ-02**，出这个文件前一律折回 WGS-84
     * （本仓库统一坐标系），否则路线整体会偏出几十米而接口照样成功。
     */
    fun parse(raw: String): Outcome {
        val root = try {
            json.parseToJsonElement(raw) as? JsonObject ?: return Outcome.Failed(Reason.BAD_JSON)
        } catch (_: Exception) {
            return Outcome.Failed(Reason.BAD_JSON)
        }
        val info = root.str("info").orEmpty()
        val code = root.str("infocode").orEmpty()
        if (root.str("status") != "1") {
            val reason = when (code) {
                "10001" -> Reason.INVALID_KEY
                "10003" -> Reason.DAILY_QUOTA
                "10004", "10019", "10020", "10021", "10022" -> Reason.QPS_LIMIT
                "10000" -> Reason.KEY_MISSING
                else -> Reason.API_ERROR
            }
            return Outcome.Failed(reason, info, code)
        }
        val first = ((root["geocodes"] as? JsonArray)?.firstOrNull() as? JsonObject)
            ?: return Outcome.Failed(Reason.NOT_FOUND, info, code)
        val pair = first.str("location")?.split(',')?.map { it.trim() }.orEmpty()
        if (pair.size < 2) return Outcome.Failed(Reason.BAD_JSON, info, code)
        val lon = pair[0].toDoubleOrNull() ?: return Outcome.Failed(Reason.BAD_JSON, info, code)
        val lat = pair[1].toDoubleOrNull() ?: return Outcome.Failed(Reason.BAD_JSON, info, code)
        val gcj = GeodeticPosition.of(lat, lon)
        val wgs = AMapGeo.gcjToWgs(gcj)
        // 卡面/播报要说的是高德回来的那一行，不是坐标 —— 念坐标没人听得懂。
        // 直辖市那一档 `city` 回来的是字面 "[]"（序列化漏了层），它得和空串一样当"没有"：
        // 「上海市[]黄浦区」念出去，车主听到的是这个地址里有一对方括号
        val display = listOf(
            first.str("formatted_address"),
            listOf(first.str("province"), first.str("city"), first.str("district"))
                .map { it.cleanPart() }.filter { it.isNotEmpty() }.distinct().joinToString(""),
        ).map { it.cleanPart() }.filter { it.isNotEmpty() }.firstOrNull() ?: "这个地址"
        return Outcome.Ok(wgs, display)
    }

    /** 高德把"没有"写成空串、字面 `[]`、或一对引号，这几种都不许念出来（整串是、夹在中间也是） */
    private fun String?.cleanPart(): String = this?.trim()?.removeSurrounding("\"")
        ?.replace("[]", "")?.trim()?.takeIf { it.isNotEmpty() && it != "null" }.orEmpty()

    private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull

    enum class Reason {
        NO_KEY, KEY_MISSING, INVALID_KEY, DAILY_QUOTA, QPS_LIMIT, API_ERROR,
        NOT_FOUND, BAD_JSON, NETWORK,
        ;

        /** 每一档指向不同的下一步（同 [AMapRoute.Reason] 那条纪律） */
        fun line(info: String = "", code: String = ""): String = when (this) {
            NO_KEY -> "这台包没配地址服务：编译时 local.properties 里没有 amap.key"
            KEY_MISSING -> "高德说 key 没带上${tail(info, code)}"
            INVALID_KEY -> "高德说这个 key 无效（10001）：控制台里这把要开通「地理编码」"
            DAILY_QUOTA -> "高德说今天的调用量用完了（10003）：明天恢复，或在控制台提额"
            QPS_LIMIT -> "高德说请求太密（$code）：等一下再查"
            API_ERROR -> "高德返回失败${tail(info, code)}"
            NOT_FOUND -> "高德查不到这个地址：写全一点（城市 + 路名 / 小区名 / 门店名），或者从地图 App 复制完整地址"
            BAD_JSON -> "高德的地址返回读不成结构：内容不是预期的 JSON"
            NETWORK -> "连不上高德：手机这条网络不通，或被拦了"
        }

        private fun tail(info: String, code: String): String = buildString {
            if (info.isNotEmpty()) append("：").append(info)
            if (code.isNotEmpty()) append("（").append(code).append("）")
        }
    }

    sealed class Outcome {
        data class Ok(val position: GeodeticPosition, val display: String) : Outcome()
        data class Failed(val reason: Reason, val info: String = "", val code: String = "") : Outcome()

        fun message(): String = when (this) {
            is Ok -> "找到了：$display"
            is Failed -> reason.line(info, code)
        }
    }
}
