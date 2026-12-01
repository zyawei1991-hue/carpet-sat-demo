package com.carpet.satdemo.app

import com.carpet.satdemo.core.nav.NavShapes
import com.carpet.satdemo.core.protocol.GeodeticPosition
import com.carpet.satdemo.core.protocol.NavManeuver
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * 高德路径规划（Web 服务）→ 我们自己的路线结构。设计依据 `docs/AMAP-ROUTE-2026-11-30.md` §2、§3。
 *
 * **这里刻意不引高德 SDK**：`core` 一行都不许沾 SDK 类型（否则"纯 JVM 跑完整条业务链"当场作废），
 * 而 Web 服务只复用仓库里已有的 OkHttp，新增依赖 0 个。体积那条 11-30 已被 owner 取消，
 * 不再是理由（`docs/APP-CHANGES-2026-11-30.md` §1）。
 * 代价是拿不到实时引导回调，1 Hz 那一拍由 [RouteNavFeed] 自己把定位投影到折线上算（同文档 §1 末段）。
 *
 * 解析和映射都是**纯函数**：语料进、结构出，不碰网络。这样在没有 key 的机器上整层也验得完。
 */
object AMapRoute {
    const val HOST = "https://restapi.amap.com"
    private const val PATH = "/v3/direction/driving"

    /** 10 = 躲避拥堵 + 路程较短 + 尽量省时间，与高德地图 App 的默认策略一致；会回多条路线 */
    const val DEFAULT_STRATEGY = 10

    private val json = Json { ignoreUnknownKeys = true }

    /**
     * 起终点传 **WGS-84**（本仓库的统一坐标系），出去前转成高德要的 GCJ-02。
     * 少转这一步，整条路线会整体偏出 50~700 米，而接口照样返回成功。
     */
    fun requestUrl(
        key: String,
        originWgs: GeodeticPosition,
        destWgs: GeodeticPosition,
        strategy: Int = DEFAULT_STRATEGY,
    ): String = "$HOST$PATH?origin=${coord(originWgs)}&destination=${coord(destWgs)}" +
        "&strategy=$strategy&extensions=all&output=JSON&key=$key"

    /** 日志只能用这个：URL 里带 key，打原文等于把 key 写进日志（口径是不回显） */
    fun logLine(
        originWgs: GeodeticPosition,
        destWgs: GeodeticPosition,
        strategy: Int = DEFAULT_STRATEGY,
    ): String = "$HOST$PATH?origin=${coord(originWgs)}&destination=${coord(destWgs)}&strategy=$strategy"

    /** 高德要求经纬度小数位 ≤6，多打一位都可能被判参数错 */
    private fun coord(p: GeodeticPosition): String {
        val g = AMapGeo.wgsToGcj(p)
        return "%.6f,%.6f".format(g.longitude.degrees, g.latitude.degrees)
    }

    /**
     * 解析驾车返回。失败分成六张脸，**不许并成一个"失败了"**：
     * key 无效、日配额用完、瞬时流控、高德说参数/无路、结构不对、网络不通——
     * 现场念出来的那句必须指向不同的下一步。
     */
    fun parse(raw: String): Outcome {
        val root = try {
            json.parseToJsonElement(raw) as? JsonObject ?: return Outcome.Failed(Reason.BAD_JSON)
        } catch (_: Exception) {
            return Outcome.Failed(Reason.BAD_JSON)
        }
        val status = root.str("status")
        val info = root.str("info").orEmpty()
        val code = root.str("infocode").orEmpty()
        if (status != "1") {
            val reason = when (code) {
                "10001" -> Reason.INVALID_KEY
                "10003" -> Reason.DAILY_QUOTA
                "10004", "10019", "10020", "10021", "10022" -> Reason.QPS_LIMIT
                "10000" -> Reason.KEY_MISSING
                else -> Reason.API_ERROR
            }
            return Outcome.Failed(reason, info, code)
        }
        val paths = ((root["route"] as? JsonObject)?.get("paths") as? JsonArray)
            ?: return Outcome.Failed(Reason.API_ERROR, info.ifEmpty { "route.paths 这个键不在" }, code)
        if (paths.isEmpty()) return Outcome.Failed(Reason.NO_ROUTE, info, code)
        val picked = paths.firstOrNull() as? JsonObject ?: return Outcome.Failed(Reason.NO_ROUTE, info, code)
        val steps = (picked["steps"] as? JsonArray)?.mapNotNull { step(it as? JsonObject) }.orEmpty()
        if (steps.isEmpty()) return Outcome.Failed(Reason.STEPS_EMPTY, info, code)
        return Outcome.Ok(
            PlannedRoute(
                steps = steps,
                // 高德自己的 distance 是整条路的，比逐步相加准；缺了才退化成相加
                totalM = picked.str("distance")?.toIntOrNull() ?: steps.sumOf { it.lenM },
                etaSec = picked.str("duration")?.toLongOrNull() ?: 0L,
                candidates = paths.size,
                restricted = picked.str("restriction") == "1",
                tollMeters = picked.str("toll_distance")?.toIntOrNull() ?: 0,
            ),
        )
    }

    private fun step(o: JsonObject?): RouteStep? {
        o ?: return null
        val path = polylineToPath(o.str("polyline"))
        if (path.isEmpty()) return null
        val man = maneuverOf(o.str("action"), o.str("assistant_action"))
        return RouteStep(
            maneuver = man,
            lenM = o.str("distance")?.toIntOrNull() ?: 0,
            // 高德没路名时给的是空串或字面 "[]"（数组序列化漏了层），两种都当没有
            road = o.str("road")?.takeIf { it.isNotBlank() && it != "[]" },
            instruction = o.str("instruction").orEmpty(),
            path = path,
            segType = segTypeOf(man),
            exitNo = exitNoOf(o.str("assistant_action")),
        )
    }

    /** `116.481247,39.990704;116.481270,39.990726` —— **经度在前**，和我们内部 (纬度, 经度) 的顺序相反 */
    fun polylineToPath(polyline: String?): List<GeodeticPosition> {
        if (polyline.isNullOrBlank()) return emptyList()
        return polyline.split(';').mapNotNull { pair ->
            val parts = pair.split(',')
            if (parts.size < 2) return@mapNotNull null
            val lon = parts[0].trim().toDoubleOrNull() ?: return@mapNotNull null
            val lat = parts[1].trim().toDoubleOrNull() ?: return@mapNotNull null
            GeodeticPosition.of(lat, lon)
        }
    }

    /**
     * 动作词 → 我们的码表。**对不上就返回 null，不许猜**：把"减速行驶"画成"直行"，
     * 是替司机做了一个高德没做过的决定。`protocol/nav-frame.md` §3 对屏侧写的是同一句话。
     *
     * 取词优先级：**辅助动作更具体时以它为准**（"直行 + 进入匝道"要画匝道，"直行 + 到达收费站"要画收费站），
     * 否则用主要动作。两个都空 = 这一拍没有动作。
     */
    fun maneuverOf(action: String?, assistant: String?): NavManeuver? {
        val a = action?.trim().orEmpty()
        val s = assistant?.trim().orEmpty()
        if (s.isNotEmpty()) SPECIFIC_ASSISTANT[s]?.let { return it }
        if (a.isNotEmpty() && a != NONE_ACTION) ACTION[a]?.let { return it }
        if (s.isNotEmpty() && s != NONE_ASSISTANT) ASSISTANT[s]?.let { return it }
        return null
    }

    /**
     * 这个词官方文档里有没有、我们有没有下过判断。给测试用：
     * 高德哪天新增一档，必须在这儿显式表态，而不是悄悄落到"没动作"。
     */
    fun hasVerdict(action: String?, assistant: String?): Boolean {
        val a = action?.trim().orEmpty()
        val s = assistant?.trim().orEmpty()
        if (a.isNotEmpty() && a != NONE_ACTION && !ACTION.containsKey(a) && !DELIBERATELY_UNMAPPED.contains(a)) return false
        if (s.isNotEmpty() && s != NONE_ASSISTANT &&
            !SPECIFIC_ASSISTANT.containsKey(s) && !ASSISTANT.containsKey(s) &&
            !DELIBERATELY_UNMAPPED.contains(s) && !isJunctionExit(s)
        ) return false
        return true
    }

    /**
     * "到达复杂路口，走右边第二出口"这一类是**分档描述**，不是动作词：
     * 箭头仍由主要动作那一列给，我们只从里面抽出口号填 `exit_no`。
     */
    private fun isJunctionExit(s: String) = s.contains("出口") && s.contains("复杂路口")

    /** 出口号 */
    private fun exitNoOf(assistant: String?): Int? {
        val s = assistant ?: return null
        return CN_EXIT.entries.firstOrNull { s.contains(it.key) }?.value
    }

    private fun segTypeOf(m: NavManeuver?): Int = when (m) {
        NavManeuver.on_ramp, NavManeuver.off_ramp -> NavShapes.TYPE_RAMP
        NavManeuver.roundabout_enter, NavManeuver.roundabout_exit -> NavShapes.TYPE_ROUNDABOUT
        else -> NavShapes.TYPE_MAIN
    }

    private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull

    private const val NONE_ACTION = "无基本导航动作"
    private const val NONE_ASSISTANT = "无辅助导航动作"

    /** 主要动作：官方文档列了 14 个，这里 12 个 —— 少了 [DELIBERATELY_UNMAPPED] 里那两类 */
    private val ACTION = mapOf(
        "左转" to NavManeuver.turn_left,
        "右转" to NavManeuver.turn_right,
        "向左前方行驶" to NavManeuver.slight_left,
        "向右前方行驶" to NavManeuver.slight_right,
        "向左后方行驶" to NavManeuver.sharp_left,
        "向右后方行驶" to NavManeuver.sharp_right,
        "左转调头" to NavManeuver.uturn,
        "直行" to NavManeuver.straight,
        "靠左" to NavManeuver.fork_left,
        "靠右" to NavManeuver.fork_right,
        "进入环岛" to NavManeuver.roundabout_enter,
        "离开环岛" to NavManeuver.roundabout_exit,
    )

    /** 辅助动作里比主要动作更具体的那几个，优先级高于 `action` */
    private val SPECIFIC_ASSISTANT = mapOf(
        "到达目的地的" to NavManeuver.destination,
        "到达目的地" to NavManeuver.destination,
        "到达收费站" to NavManeuver.toll_gate,
        "进入匝道" to NavManeuver.on_ramp,
        "进入高速" to NavManeuver.on_ramp,
        "到达出口" to NavManeuver.off_ramp,
        "进入中间岔道" to NavManeuver.fork_center,
        "进入中间道路" to NavManeuver.fork_center,
        "进入左岔路" to NavManeuver.fork_left,
        "进入左侧道路" to NavManeuver.fork_left,
        "靠左行驶进入主路" to NavManeuver.fork_left,
        "靠左行驶进入辅路" to NavManeuver.fork_left,
        "进入左转专用道" to NavManeuver.fork_left,
        "进入右岔路" to NavManeuver.fork_right,
        "进入右侧道路" to NavManeuver.fork_right,
        "靠右行驶进入主路" to NavManeuver.fork_right,
        "靠右行驶进入辅路" to NavManeuver.fork_right,
        "靠右行驶进入右转专用道" to NavManeuver.fork_right,
        "进入右转专用道" to NavManeuver.fork_right,
        "绕环岛左转" to NavManeuver.roundabout_exit,
        "绕环岛右转" to NavManeuver.roundabout_exit,
        "绕环岛直行" to NavManeuver.roundabout_exit,
        "绕环岛调头" to NavManeuver.roundabout_exit,
    )

    /** 剩下的辅助动作都是"接着走 / 掉头"，只在主要动作空着时兜一下 */
    private val ASSISTANT = mapOf(
        "进入主路" to NavManeuver.straight,
        "进入辅路" to NavManeuver.straight,
        "进入隧道" to NavManeuver.straight,
        "沿当前道路行驶" to NavManeuver.straight,
        "沿主路行驶" to NavManeuver.straight,
        "沿辅路行驶" to NavManeuver.straight,
        "进入调头专用路" to NavManeuver.uturn,
        "往前走" to NavManeuver.straight,
        "往后走" to NavManeuver.uturn,
    )

    /**
     * 文档里存在、但**我们判成"没有对应箭头"**的词。写出来是为了让测试能说清这是想过不要的，不是漏的：
     * [NavManeuver] 里没有一个能表达它，硬套一个就是假造（"到达服务区"画成"到达终点"最典型）。
     */
    val DELIBERATELY_UNMAPPED = setOf(
        "减速行驶",
        "到达服务区",
        "到达途经地",
        "进入轮渡",
        "驶离轮渡",
        "小环岛不数出口",
        "通过人行横道",
        "通过过街天桥",
        "通过地下通道",
        "通过广场",
        "到道路斜对面",
    )

    private val CN_EXIT = mapOf("第一出口" to 1, "第二出口" to 2, "第三出口" to 3, "第四出口" to 4, "第五出口" to 5)

    enum class Reason {
        NO_KEY, KEY_MISSING, INVALID_KEY, DAILY_QUOTA, QPS_LIMIT, API_ERROR,
        NO_ROUTE, STEPS_EMPTY, BAD_JSON, NETWORK,
        ;

        /**
         * 现场要念出来的那一句。**每一档指向不同的下一步**，这是"失败原因必须可分辨"在这儿的具体形状：
         * 全都回"算路失败"的话，owner 只能把五种病当一种病复测。
         */
        fun line(info: String = "", code: String = ""): String = when (this) {
            NO_KEY -> "这台包没配路线服务：编译时 local.properties 里没有 amap.key"
            KEY_MISSING -> "高德说 key 没带上${tail(info, code)}"
            INVALID_KEY -> "高德说这个 key 无效（10001）：去控制台核对是不是建成了 Android 平台的 key"
            DAILY_QUOTA -> "高德说今天的调用量用完了（10003）：明天恢复，或在控制台提额"
            QPS_LIMIT -> "高德说请求太密（$code）：这一轮别连着点「开始导航」"
            API_ERROR -> "高德返回失败${tail(info, code)}"
            NO_ROUTE -> "这两点之间高德说没有可行车的路线"
            STEPS_EMPTY -> "高德给了路线但一个分段都没有：多半是没带 extensions=all，动作字段整个缺"
            BAD_JSON -> "高德的返回读不成结构：内容不是预期的 JSON"
            NETWORK -> "连不上高德：手机这条网络不通，或被拦了"
        }

        private fun tail(info: String, code: String): String = buildString {
            if (info.isNotEmpty()) append("：").append(info)
            if (code.isNotEmpty()) append("（").append(code).append("）")
        }
    }

    sealed class Outcome {
        data class Ok(val route: PlannedRoute) : Outcome()
        data class Failed(val reason: Reason, val info: String = "", val code: String = "") : Outcome()

        fun message(): String = when (this) {
            is Ok -> "路线算好了"
            is Failed -> reason.line(info, code)
        }
    }
}

/** 一段路：动作词、长度、路名、这一段的几何、给屏的段型、环岛出口号 */
data class RouteStep(
    val maneuver: NavManeuver?,
    val lenM: Int,
    val road: String?,
    val instruction: String,
    val path: List<GeodeticPosition>,
    val segType: Int,
    val exitNo: Int? = null,
)

/**
 * 一次算路的结果。`candidates` 是高德一共回了几条、我们取了第一条——
 * 卡上要敢说这个数：悄悄拿了一条备选方案当主路线，是"看着正常但不对"那一类。
 */
data class PlannedRoute(
    val steps: List<RouteStep>,
    val totalM: Int,
    val etaSec: Long,
    val candidates: Int,
    val restricted: Boolean,
    val tollMeters: Int,
) {
    /** 折线全量（GCJ-02）。相邻段首尾重复一个点，按累计里程投影不受影响 */
    val polyline: List<GeodeticPosition> by lazy {
        val out = ArrayList<GeodeticPosition>(steps.sumOf { it.path.size })
        steps.forEach { out += it.path }
        out
    }

    /** 每个折线点属于第几段，喂 `NavShapes.project` 的段型表 */
    val segTypes: List<Int> by lazy {
        val out = ArrayList<Int>(steps.sumOf { it.path.size })
        steps.forEach { s -> repeat(s.path.size) { out += s.segType } }
        out
    }

    /** 每一段起点在折线上的下标，投影时靠它把"沿线里程"换回段号 */
    val stepStartIndex: List<Int> by lazy {
        val out = ArrayList<Int>(steps.size)
        var acc = 0
        steps.forEach { s -> out += acc; acc += s.path.size }
        out
    }
}
