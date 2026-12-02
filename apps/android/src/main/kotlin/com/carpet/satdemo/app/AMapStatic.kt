package com.carpet.satdemo.app

import com.carpet.satdemo.core.protocol.GeodeticPosition

/**
 * 高德静态地图（Web 服务）→ 一张带标记与路线折线的位图 URL。
 *
 * 和 [AMapRoute] 同一条路子：**不引地图 SDK、只复用仓库里已有的 OkHttp，新增依赖 0 个**
 * （设计依据 `docs/AMAP-ROUTE-2026-11-30.md` §2）。这条回的是 PNG 字节，不是矢量，
 * 所以界面只负责「把点画在地图上」，不负责手势缩放——现场要的是「一眼看见车在哪、这条路怎么走」，
 * 不是一台能拖的地图。
 *
 * **URL 构造是纯函数**：坐标进、字符串出，不碰网络、不碰 key。这样在没有 key 的机器上整层也验得完
 * （见 `AMapStaticTest`）。坐标系照 [AMapRoute] 的教训：传进来的 WGS-84 必须先转 GCJ-02 再拼 URL，
 * 少转这一步整张图偏出几十到几百米，而接口照样 200。
 */
object AMapStatic {
    const val HOST = "https://restapi.amap.com"
    private const val PATH = "/v3/staticmap"

    /** 高清屏用 2 倍图：同样的 size 拿到两倍的物理像素，折线不发虚 */
    private const val SCALE = 2
    /** 高德静态图单边最长 1024（scale=2 时对应 size 里的逻辑值），演示够看即可，别贪大占内存 */
    private const val MAX_W = 640
    private const val MAX_H = 400

    /** 一个地图标记：WGS-84 坐标 + 一个拉丁标签（高德静态图标记标签不支持中文，标签靠卡上图例解释） */
    data class Marker(
        val pos: GeodeticPosition,
        val label: String,
        val color: String = COLOR_POINT,
    )

    /** 一条折线：一串 WGS-84 点，按声明序连 */
    data class Path(
        val points: List<GeodeticPosition>,
        val color: String = COLOR_ROUTE,
        val weight: Int = 6,
    )

    const val COLOR_VEHICLE = "0xFF3A7BD5"
    const val COLOR_DEST = "0xFF2FA84F"
    const val COLOR_SELF = "0xFF8A8F98"
    const val COLOR_POINT = "0xFFE0662C"
    const val COLOR_ROUTE = "0xFF3A7BD5"

    /** 高德 labels 只吃这几个字符，超出的我们主动裁掉而不是让整条 URL 被判非法 */
    private val LABEL_OK = Regex("[0-9A-Za-z]")
    private fun sanitizeLabel(raw: String): String =
        raw.filter { it.toString().matches(LABEL_OK) }.take(4).ifEmpty { "A" }

    /** 高德要求经纬度小数位 ≤6，多打一位都可能被判参数错（与 [AMapRoute] 同一条纪律） */
    private fun gcj(p: GeodeticPosition): String {
        val g = AMapGeo.wgsToGcj(p)
        return "%.6f,%.6f".format(g.longitude.degrees, g.latitude.degrees)
    }

    /**
     * 组一条静态图 URL。**markers 与 path 至少有一个**，两者都空时返回 null——
     * 没有内容的地图不该去要一张空图，那一格由卡上的文案说话。
     *
     * `zoom` 留空则按所有点的包围盒自动算一档，让车与终点同框；显式给值时以给值为准。
     */
    fun requestUrl(
        key: String,
        markers: List<Marker>,
        path: Path? = null,
        width: Int = MAX_W,
        height: Int = MAX_H,
        zoom: Int? = null,
    ): String? {
        if (key.isBlank()) return null
        val pathPoints = path?.points.orEmpty()
        if (markers.isEmpty() && pathPoints.isEmpty()) return null

        val w = width.coerceIn(1, MAX_W)
        val h = height.coerceIn(1, MAX_H)

        val params = StringBuilder()
        val center = centerOf(markers.map { it.pos } + pathPoints)
        if (center != null) params.append("&location=").append(gcj(center))
        val z = zoom ?: zoomToFit(markers.map { it.pos } + pathPoints, w, h)
        params.append("&zoom=").append(z)
        params.append("&size=").append(w).append('*').append(h)
        params.append("&scale=").append(SCALE)
        params.append("&offset=0&traffic=0")

        // 每个 marker 单独一段 markers=（不同标签/颜色不能挤在一组里），高德按重复参数解析
        markers.forEach { m ->
            params.append("&markers=").append("mid,${m.color},${sanitizeLabel(m.label)}:${gcj(m.pos)}")
        }

        // paths：weight,color,透明度:lng,lat_lng,lat …（下划线分隔，与请求 URL 的逗号区分开）
        if (pathPoints.isNotEmpty()) {
            val joined = pathPoints.joinToString("_") { gcj(it) }
            params.append("&paths=").append("${path!!.weight},${path.color},0xcc:$joined")
        }

        return "$HOST$PATH?key=$key$params"
    }

    /** 日志专用：URL 里带 key，打原文等于把 key 写进日志（不回显那条纪律在这里的落点） */
    fun logLine(markers: List<Marker>, path: Path?): String = buildString {
        append("$HOST$PATH?markers=").append(markers.size)
        append("&points=").append((path?.points?.size ?: 0))
    }

    /** 所有点的中心（简单经纬度均值——中国范围内足够，不做球面加权）。空集返回 null */
    fun centerOf(points: List<GeodeticPosition>): GeodeticPosition? {
        if (points.isEmpty()) return null
        var lat = 0.0
        var lon = 0.0
        points.forEach { lat += it.latitude.degrees; lon += it.longitude.degrees }
        return GeodeticPosition.of(lat / points.size, lon / points.size)
    }

    /** 一张瓦片覆盖的经度跨度（zoom 基准）——高德切片体系每级 256px 铺满 360° */
    private const val TILE_DEG = 360.0 / 256.0

    /**
     * 按包围盒 + 画布尺寸估一档 zoom。经验式来自切片定义：`degrees_per_px ≈ 360 / (256 · 2^z)`，
     * 于是让经度（或纬度）跨度落进 `视口 × viewFrac` 像素里，反解出 `z = log2(系数 · 像素 / 跨度)`。
     * 视口越宽，同一跨度能给的 zoom 越大——所以 widthPx/heightPx 真的进了公式，不是摆设。
     * 单点或退化包围盒给城市级 14；结果夹在 3~17（高德 18 是楼级，演示用不到，太深反而看不见全貌）。
     */
    fun zoomToFit(points: List<GeodeticPosition>, widthPx: Int, heightPx: Int): Int {
        if (points.size < 2) return 14
        var minLat = Double.MAX_VALUE; var maxLat = -Double.MAX_VALUE
        var minLon = Double.MAX_VALUE; var maxLon = -Double.MAX_VALUE
        points.forEach {
            val la = it.latitude.degrees; val lo = it.longitude.degrees
            if (la < minLat) minLat = la; if (la > maxLat) maxLat = la
            if (lo < minLon) minLon = lo; if (lo > maxLon) maxLon = lo
        }
        val spanLon = (maxLon - minLon).coerceAtLeast(1e-6)
        val spanLat = (maxLat - minLat).coerceAtLeast(1e-6)
        // 视口两边各留 30% 余量（viewFrac=0.7），免得端点贴边被标记本身盖住
        val viewFrac = 0.7
        // 经度：整幅 360°，按宽度像素折算
        val byLon = Math.log(TILE_DEG * widthPx * viewFrac / spanLon) / Math.log(2.0)
        // 纬度：墨卡托在高纬被拉伸，这里保守按 170° 主跨折算，取更浅的一档保证同框
        val byLat = Math.log(TILE_DEG * heightPx * viewFrac / spanLat) / Math.log(2.0)
        val raw = minOf(byLon, byLat).toInt()
        return raw.coerceIn(3, 17)
    }
}
