package com.carpet.satdemo.app

import com.carpet.satdemo.core.protocol.GeodeticPosition

/**
 * 高德静态地图（Web 服务）→ 一张带标记的位图 URL，路线用「面包屑点」表达。
 *
 * 和 [AMapRoute] 同一条路子：**不引地图 SDK、只复用仓库里已有的 OkHttp，新增依赖 0 个**
 * （设计依据 `docs/AMAP-ROUTE-2026-11-30.md` §2）。这条回的是 PNG 字节，不是矢量，
 * 所以界面只负责「把点画在地图上」，不负责手势缩放——现场要的是「一眼看见车在哪、这条路往哪走」，
 * 不是一台能拖的地图。
 *
 * **12-03 实测推翻了原来那条「用 paths 画折线」的设计**（同 key、本机 curl 级，逐档试过）：
 * - `paths=` 无论 6 位还是 8 位色、透明度写 `1` 还是 `0xcc`、点用 `;` 还是 `_`、带不带 location ——
 *   **一律 `status=0 / info=UNKNOWN_ERROR / infocode=20003`**。连官方文档里那条原样示例
 *   （连它自己贴的 key）现在也是 20003。也就是说这个端点的折线能力当前是坏的/没开的，
 *   我们卡上那句「高德没回图」从头到尾就是 `paths` 这一个参数造成的。
 * - `markers=` 是好的：`mid,0x3a7bd5,C:lng,lat` 与空标签 `small,0x3a7bd5,:lng,lat` 都回 image/png。
 *   但颜色必须 **6 位**（`0xRRGGBB`）——我们原先那套 `0xFF3A7BD5`（带 alpha 的 8 位）直接 20003。
 *   第二条坑只能从**图本身**看出来、日志完全看不出来：写成多个重复的 `&markers=` 参数时高德照样回
 *   200/png，但**只画其中一颗**；按文档用一个 `markers=` 加 `|` 分组，四颗带标签的 + 一串小点才全在图上。
 * - 想本地把折线叠到图上去，得先把「像素/度」定准。试着用三颗异色标记反解：1280×800 那张上
 *   测到 ≈1700 px/度，而 `256·2^z/360` 给的是 5825，且 `scale=2` 文档自己写「宽高和 zoom 都翻倍」，
 *   色块质心还互相污染（一颗只凑到 192 个像素）。**这条没称准，所以没有把一条没定过标的线画上去**——
 *   一条漂在路上的假线比不画更坏。折线要真做，得走实时地图 SDK 或等高德答复，见台账该行。
 *
 * **URL 构造是纯函数**：坐标进、字符串出，不碰网络、不碰 key。这样在没有 key 的机器上整层也验得完
 * （见 `AMapStaticTest`）。坐标系照 [AMapRoute] 的教训：传进来的 WGS-84 必须先转 GCJ-02 再拼 URL，
 * 少转这一步整张图偏出几十到几百米，而接口照样 200。
 */
object AMapStatic {
    const val HOST = "https://restapi.amap.com"
    private const val PATH = "/v3/staticmap"

    /** 高清屏用 2 倍图：同样的 size 拿到两倍的物理像素 */
    private const val SCALE = 2
    /** 高德文档：size 最大 1024*1024；演示够看即可，别贪大占内存 */
    private const val MAX_W = 640
    private const val MAX_H = 400

    /** 文档写死「标注最大数 10 个」——超了整条请求被判错，所以拼 URL 前自己先夹住 */
    const val MAX_MARKERS = 10

    /**
     * 一条路线在这张图上最多给几颗面包屑点。
     *
     * 因为 `paths` 当前不可用（上面那段实测），路线只能靠沿路撒点表达走向。
     * 撒太密会把带标签的四颗（车/起点/终点/手机）挤掉配额，6 颗在 640 宽的缩略图上刚好读得出弯。
     */
    const val MAX_BREADCRUMBS = 6

    /**
     * 从一条路线里均匀取几颗**中间**点（首尾留给带标签的起点/终点标记，不重复占配额）。
     * 少于上限就原样返回——不许悄悄多点或少点，卡上报的数就是这个数。
     */
    fun sample(points: List<GeodeticPosition>, max: Int = MAX_BREADCRUMBS): List<GeodeticPosition> {
        if (max <= 0 || points.size <= max + 2) return points.drop(1).dropLast(1)
        return (1..max).map { i -> points[(points.size * i / (max + 1)).coerceIn(0, points.size - 1)] }
    }

    /** 一个地图标记：WGS-84 坐标 + 一个标签（文档允许 [0-9]、[A-Z]、单个中文字） */
    data class Marker(
        val pos: GeodeticPosition,
        val label: String,
        val color: String = COLOR_POINT,
    )

    /**
     * 一条路线：一串 WGS-84 点。
     *
     * 名字还叫 Path，但它**不再进 `paths=` 参数**——现在只用来 ① 参与算视野范围，
     * ② 被 [sample] 取成面包屑标记。留着这个类型是为了让调用方继续传整条线，
     * 哪天 `paths` 通了改一行就恢复成真折线。
     */
    data class Path(
        val points: List<GeodeticPosition>,
    )

    // 颜色一律 6 位十六进制：实测 8 位（带 alpha）会被判 20003
    const val COLOR_VEHICLE = "0x3a7bd5"
    const val COLOR_DEST = "0x2fa84f"
    const val COLOR_SELF = "0x8a8f98"
    const val COLOR_POINT = "0xe0662c"
    const val COLOR_ROUTE = "0x3a7bd5"

    /** 高德 labels 只吃这几个字符，超出的我们主动裁掉而不是让整条 URL 被判非法 */
    private val LABEL_OK = Regex("[0-9A-Za-z\\u4e00-\\u9fa5]")
    private fun sanitizeLabel(raw: String): String {
        val kept = raw.filter { it.toString().matches(LABEL_OK) }
        if (kept.isEmpty()) return "A"
        // 中文按文档只支持单个字，多了会被判参数错
        return if (kept[0].code in 0x4e00..0x9fa5) kept.substring(0, 1) else kept.take(4)
    }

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
     * `path` 不进 `paths=`（实测那条必 20003），只被 [sample] 取成面包屑小点。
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
        val labeled = markers.take(MAX_MARKERS)
        val crumbs = if (path == null) emptyList() else sample(path.points, (MAX_MARKERS - labeled.size).coerceAtLeast(0))
        if (labeled.isEmpty() && crumbs.isEmpty()) return null

        val w = width.coerceIn(1, MAX_W)
        val h = height.coerceIn(1, MAX_H)

        val all = labeled.map { it.pos } + crumbs
        val params = StringBuilder()
        val center = centerOf(all)
        if (center != null) params.append("&location=").append(gcj(center))
        val z = zoom ?: zoomToFit(all, w, h)
        params.append("&zoom=").append(z)
        params.append("&size=").append(w).append('*').append(h)
        params.append("&scale=").append(SCALE)
        params.append("&traffic=0")

        // **一个** `markers=` 参数、里面用 `|` 分组：这是文档的写法，也是 12-03 看图称出来的唯一能全画出来的写法。
        // 之前那种"每个标记各来一段 `&markers=`"看着更清楚，但高德只认其中一颗——图上是光秃秃一个点，
        // 车标/终点/起点全丢了，而且它还回 200/png，所以从日志上完全看不出来。
        val groups = buildList {
            labeled.forEach { m -> add("mid,${m.color},${sanitizeLabel(m.label)}:${gcj(m.pos)}") }
            if (crumbs.isNotEmpty()) {
                // 面包屑同色同尺寸，合成一组、点与点用 `;` 分隔，URL 比一颗一段短三成
                add("small,$COLOR_ROUTE,:" + crumbs.joinToString(";") { gcj(it) })
            }
        }
        params.append("&markers=").append(groups.joinToString("|"))

        return "$HOST$PATH?key=$key$params"
    }

    /** 日志专用：URL 里带 key，打原文等于把 key 写进日志（不回显那条纪律在这里的落点） */
    fun logLine(markers: List<Marker>, path: Path?): String = buildString {
        append("$HOST$PATH?markers=").append(markers.size)
        append("&crumbs=").append(sample(path?.points.orEmpty(), (MAX_MARKERS - markers.size).coerceAtLeast(0)).size)
        append("&points=").append((path?.points?.size ?: 0))
    }

    /**
     * 中心 [center] 定好之后，把离得太远的东西挑出去别画。
     *
     * 为什么要有这一步：车位的最后定位可能来自合作方那台一直在上海的设备，而人此刻在几百公里外。
     * 拿它和脚下的路线同框，`zoomToFit` 只能退到 z=3 —— 一张中国地图，看着跟图坏了一样，
     * 而它其实是"诚实把所有点都装进去"的结果。**宁可不画那个点，也不能把这一带画糊。**
     * 被挑出去的标签要原样报回调用方，卡上必须点名，不许悄悄少画。
     */
    fun fitAround(
        center: GeodeticPosition,
        markers: List<Marker>,
        path: Path?,
        maxKm: Double = MAX_SPAN_KM,
    ): Pair<List<Marker>, Path?> {
        val limit = maxKm * 1000.0
        val keep = markers.filter { it.pos.distanceMetersTo(center) <= limit }
        // 折线看中心点：路线整条在别处（演示兜底线在杭州、人在上海）时，画半条比不画更容易被读成"路通了"
        val keepPath = path?.takeIf { p ->
            p.points.size < 2 || centerOf(p.points)?.let { it.distanceMetersTo(center) <= limit } == true
        }
        return keep to keepPath
    }

    /** 超过这个跨度就不再硬塞进同一张图（城市内通勤与近郊游都在它以内） */
    const val MAX_SPAN_KM = 60.0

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
