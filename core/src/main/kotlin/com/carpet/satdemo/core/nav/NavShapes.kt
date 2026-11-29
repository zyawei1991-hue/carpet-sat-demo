package com.carpet.satdemo.core.nav

import com.carpet.satdemo.core.protocol.CommandPayload
import com.carpet.satdemo.core.protocol.CommandType
import com.carpet.satdemo.core.protocol.GeodeticPosition
import com.carpet.satdemo.core.protocol.MsgType
import com.carpet.satdemo.core.protocol.ScreenMessage
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlin.math.cos
import kotlin.math.roundToInt

/**
 * 导航几何帧 `command{cmd:"nav_shape"}` 的生成侧。契约见 `protocol/nav-frame.md` §4，
 * 分片纪律照 `core/ai/PhotoChunks.kt`：**不新开 frame `t`**，在不认识的 cmd 上老固件只丢帧。
 *
 * 坐标系：不往屏上传经纬度，上传的是**相对锚点的平面米制坐标**（东、北，int16）。
 * 三个理由，都和屏那块板子有关：
 *  1. ESP32-S3 上做度转米要算 `cos(lat)`，浮点libm 的开销在 1Hz 重绘那一圈里不划算，
 *     而手机侧算一次、屏侧只做加减和旋转，是这条链上最省的分工；
 *  2. 折线最终要按车头朝向反向旋转后平移，本来就得在平面坐标里做；
 *  3. 传绝对经纬度就得约定小数位数，1e-5 度在低纬度约 1.1 米、高纬度不到 1 米，
 *     两边对精度的理解不会一致。int16 米是**恰好够又恰好不暧昧**的那个口径。
 */

/** 一个形状点：相对锚点向东、向北各多少米，加一段道路类型。 */
data class NavPoint(val eastM: Int, val northM: Int, val segType: Int)

object NavShapes {

    /** 段类型。只分四类：再多屏侧也画不出区别，紧凑档一个字节里只剩 3 位可用 */
    const val TYPE_MAIN = 0
    const val TYPE_RAMP = 1
    const val TYPE_ROUNDABOUT = 2

    /** 路口内连接段（两灯之间那一段直线），屏画细一档 */
    const val TYPE_CROSSING = 3
    const val MAX_SEG_TYPE = 3

    /**
     * 一帧装多少个点。64 点 × JSON 里约 9 字符 + 骨架 ≈ 640 字节，离 [JSON_LIMIT] 很远；
     * 再大一档就会顶到屏侧 `SCREEN_LINK_MAX_FRAME 4096`，那儿是**静默丢帧**、串口一个错都不报。
     */
    const val CHUNK_POINTS = 64

    /** 一条折线的点数上限。500 米走廊按 5 米采样才 100 点，512 是十倍裕量 */
    const val MAX_POINTS = 512

    /** 屏侧组帧上限，与固件 `SCREEN_LINK_MAX_FRAME` 对齐（同 PhotoChunks 的口径） */
    const val JSON_LIMIT = 3800

    /** 锚点之外还能不能落在 int16 里。超了整条不发 —— 一条被截断的折线比没有折线更容易让人走错 */
    const val INT16_M = 32767

    /**
     * 度转米。球近似，只服务折线投影，不用 [GeodeticPosition.distanceMetersTo] 的大圆公式逐点算。
     * 500 米窗口里这条近似的误差在分米级，画在 240×240 的玻璃上不足一个像素。
     */
    private const val METERS_PER_DEG = 111_320.0

    /**
     * 把一串经纬度投影成以 `anchor` 为原点的平面点。
     *
     * 超出 int16 范围的点直接丢弃整条（返回空表）而不是逐点裁：路线一路跑到 30 公里外
     * 说明锚点选错了或者采样没截窗，那种情况下画出一条"看起来正常"的折线比不画更危险。
     */
    fun project(anchor: GeodeticPosition, path: List<GeodeticPosition>, segTypes: List<Int> = emptyList()): List<NavPoint> {
        if (path.isEmpty() || path.size > MAX_POINTS) return emptyList()
        val cosLat = cos(Math.toRadians(anchor.latitude.degrees))
        val out = ArrayList<NavPoint>(path.size)
        for ((i, p) in path.withIndex()) {
            val e = ((p.longitude.degrees - anchor.longitude.degrees) * METERS_PER_DEG * cosLat).roundToInt()
            val n = ((p.latitude.degrees - anchor.latitude.degrees) * METERS_PER_DEG).roundToInt()
            if (kotlin.math.abs(e) > INT16_M || kotlin.math.abs(n) > INT16_M) return emptyList()
            val t = segTypes.getOrElse(i) { TYPE_MAIN }.coerceIn(0, MAX_SEG_TYPE)
            out += NavPoint(e, n, t)
        }
        return out
    }

    /**
     * CRC-16/CCITT-FALSE（多项式 0x1021、初值 0xFFFF、不反转、无输出异或）。
     *
     * 校验的是**规范字节序**：每个点 东 2 字节（小端 int16）+ 北 2 字节 + 段类型 1 字节，
     * 5 字节一点，全条连起来。这一份字节序同时是紧凑档的载荷格式
     * （`protocol/nav-frame.md` §4.3），所以它不是凭空发明的中间量 —— 屏侧解完点后按同一
     * 规则重算就能对上，不需要先把 JSON 原文重新拼一遍（原文里键序、空格都不受我们控制）。
     */
    fun crc16(points: List<NavPoint>): Int {
        var crc = 0xFFFF
        for (p in points) {
            val bytes = packPoint(p)
            for (b in bytes) {
                crc = crc xor ((b.toInt() and 0xFF) shl 8)
                repeat(8) {
                    crc = if (crc and 0x8000 != 0) (crc shl 1) xor 0x1021 else crc shl 1
                }
                crc = crc and 0xFFFF
            }
        }
        return crc
    }

    /** 单点的规范 5 字节。CRC 和紧凑档共用这一份定义，两处不许各写一遍 */
    fun packPoint(p: NavPoint): ByteArray = byteArrayOf(
        (p.eastM and 0xFF).toByte(),
        ((p.eastM shr 8) and 0xFF).toByte(),
        (p.northM and 0xFF).toByte(),
        ((p.northM shr 8) and 0xFF).toByte(),
        (p.segType and 0xFF).toByte(),
    )

    /** 整条折线的规范字节（CRC 的输入，也是紧凑档的载荷体） */
    fun pack(points: List<NavPoint>): ByteArray = points.flatMap { packPoint(it).toList() }.toByteArray()

    /**
     * 一条折线 → 一串 `nav_shape` 帧。空输入、超限、编码后超 [JSON_LIMIT] 一律返回空表，
     * 由调用方给出"这一轮为什么没底图"的可见反馈 —— 半条路线比没有路线更容易让人走错。
     *
     * `crc` 是**整条**的校验，每一帧都带同样的值：屏收齐 `total_seq` 帧后重算一次比对，
     * 对不上就整条丢。逐帧校验会让"丢了第 3 帧补齐第 4 帧"这种情形无法判定。
     */
    fun commands(shapeId: String, anchor: GeodeticPosition, points: List<NavPoint>, tsMs: Long): List<ScreenMessage> {
        if (shapeId.isEmpty() || points.isEmpty() || points.size > MAX_POINTS) return emptyList()
        val total = (points.size + CHUNK_POINTS - 1) / CHUNK_POINTS
        val crc = crc16(points)
        val out = ArrayList<ScreenMessage>(total)
        for ((seq, start) in (0 until points.size step CHUNK_POINTS).withIndex()) {
            val slice = points.subList(start, minOf(start + CHUNK_POINTS, points.size))
            val frame = ScreenMessage(
                t = MsgType.command,
                seq = seq.toLong(),
                ts = tsMs,
                command = CommandPayload(
                    cmd = CommandType.nav_shape,
                    args = buildJsonObject {
                        put("shape_id", JsonPrimitive(shapeId))
                        put("seq", JsonPrimitive(seq))
                        put("total_seq", JsonPrimitive(total))
                        put("crc", JsonPrimitive(crc))
                        // 锚点只在第一帧：后面各帧的几何都相对同一个原点，重复传只会让"哪一帧的锚点算数"变成新问题
                        if (seq == 0) {
                            put("anchor", buildJsonArray {
                                add(JsonPrimitive(anchor.latitude.degrees))
                                add(JsonPrimitive(anchor.longitude.degrees))
                            })
                        }
                        put("pts", JsonArray(slice.map { p ->
                            buildJsonArray {
                                add(JsonPrimitive(p.eastM))
                                add(JsonPrimitive(p.northM))
                                add(JsonPrimitive(p.segType))
                            }
                        }))
                    },
                ),
            )
            val size = frame.encode().toByteArray(Charsets.UTF_8).size
            check(size <= JSON_LIMIT) { "nav_shape 第 $seq 帧编出来 $size 字节，超了屏侧 $JSON_LIMIT 的组帧上限" }
            out += frame
        }
        return out
    }
}
