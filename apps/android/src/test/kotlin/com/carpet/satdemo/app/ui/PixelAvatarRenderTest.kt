package com.carpet.satdemo.app.ui

import com.carpet.satdemo.core.protocol.UiEmotion
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 小墨 v4 在 App 侧的渲染契约。
 *
 * 像素来自 gen_xiaomo_avatar.py 从屏侧源图机械转换的烤表（工具本身就是守卫）；
 * 这里锁的是屏侧 README §5.4 的接线表 —— 哪些情绪落同一张脸、哪个姿势不许出现。
 * 不用 Compose 规则拍：avatarPixels() 是纯函数，挂掉时报的是"接线错了"，不是"渲染环境坏了"。
 *
 * 对照表顺序（第一行四个、第二行三个）：neutral / happy / excited / sad / worried / sleepy / thinking
 */
class PixelAvatarRenderTest {

    private val order = listOf(
        UiEmotion.neutral, UiEmotion.happy, UiEmotion.excited, UiEmotion.sad,
        UiEmotion.worried, UiEmotion.sleepy, UiEmotion.thinking,
    )

    /** §5.4 建议表（还没上板验完，屏侧如有出入以屏侧为准同步这里） */
    @Test
    fun `情绪按屏侧54表落姿`() {
        val expectPose = mapOf(
            UiEmotion.neutral to "IDLE",
            UiEmotion.happy to "HAPPY",
            UiEmotion.excited to "HAPPY", // 两只嘴念同一句：excited 不另造脸
            UiEmotion.sad to "IDLE",      // sad 是 IDLE 的压暗档，不是新姿势
            UiEmotion.worried to "THINKING", // ERROR 是报警脸，不给 worried
            UiEmotion.thinking to "THINKING",
            UiEmotion.sleepy to "SLEEPY",
        )
        for ((e, pose) in expectPose) {
            val got = poseFor(e)
            assertEquals("$e 落的姿态不对", pose, got.name)
            assertEquals("$e 的姿势不是 64×64 网格", 64 * 64, got.grid.size)
        }
        assertTrue("sad 没有压暗", poseFor(UiEmotion.sad).lowLevel)
        assertTrue("只有 sad 许压暗", order.filter { poseFor(it).lowLevel } == listOf(UiEmotion.sad))
        // 烤表里的 6 张非派生姿势 = 屏侧烤图同源；SLEEPY/THINKING 是同脚本派生
        val legal = setOf(
            XiaomoAvatarData.IDLE, XiaomoAvatarData.LISTENING, XiaomoAvatarData.SPEAKING,
            XiaomoAvatarData.HAPPY, XiaomoAvatarData.ERROR, XiaomoAvatarData.SLEEPY,
            XiaomoAvatarData.THINKING,
        )
        for (e in order + listOf<UiEmotion?>(null)) {
            assertTrue("$e 的姿势表不是仓库里那批烤表之一", legal.any { it === poseFor(e).grid })
        }
    }

    /** #34 的教训：没情绪必须落回 IDLE，不许保持上一帧脸 */
    @Test
    fun `null 情绪回落 IDLE`() {
        val p = poseFor(null)
        assertEquals("IDLE", p.name)
        assertTrue("null 回落还带压暗", !p.lowLevel)
    }

    /** 各档姿势本身要画得出来、不许顶边；同姿势的几档情绪像素相同是映射的本意 */
    @Test
    fun `五张脸都画得出来`() {
        for (pose in listOf("IDLE", "HAPPY", "THINKING", "SLEEPY", "ERROR")) {
            val grid = when (pose) {
                "IDLE" -> XiaomoAvatarData.IDLE
                "HAPPY" -> XiaomoAvatarData.HAPPY
                "THINKING" -> XiaomoAvatarData.THINKING
                "SLEEPY" -> XiaomoAvatarData.SLEEPY
                else -> XiaomoAvatarData.ERROR
            }
            val px = avatarPixels(XiaomoPose(pose, grid))
            val ink = px.count { it != 0 }
            assertTrue("$pose 几乎没画东西：$ink 个像素", ink > 700)
            // 上限防描边扩散把整张画布涂满（看着"挺满"其实是画坏了）
            assertTrue("$pose 画到整张画布都满了：$ink 个像素", ink < 2600)
            // 顶边不许触边（呆毛顶出去=源图裁错）；底边允许蹄子着地那几像素——
            // 屏侧源图本来站到底，烤表一个像素都不许动，所以守卫是"只有蹄能触底"
            val top = (0 until 64).count { px[it] != 0 }
            val bottomRow = (0 until 64).map { x -> x to px[63 * 64 + x] }.filter { it.second != 0 }
            assertTrue("$pose 顶到画布上沿了：顶边 $top 个像素", top == 0)
            assertTrue("$pose 底边触地像素过多（$bottomRow），不像蹄着地", bottomRow.size <= 8)
            // 六档姿势各自不同（把 5 张映射脸 + LISTENING/SPEAKING 屏侧态都跑一遍）
            assertEquals(pose, 4096, px.size)
        }
        val sigs = listOf(
            XiaomoAvatarData.IDLE, XiaomoAvatarData.HAPPY, XiaomoAvatarData.THINKING,
            XiaomoAvatarData.SLEEPY, XiaomoAvatarData.ERROR, XiaomoAvatarData.LISTENING,
            XiaomoAvatarData.SPEAKING,
        ).map { grid -> grid.foldIndexed(0L) { i, acc, c -> acc * 31L + (i.toLong() * 7L + c) } }
        assertTrue("有两档姿势烤成了同一张脸", sigs.distinct().size == sigs.size)
    }

    /** 未接入时辉光退成结构灰：镜像卡那条红线的 App 侧（V1.10.9） */
    @Test
    fun `未接入时铃铛不吃状态色`() {
        val live = avatarPixels(poseFor(UiEmotion.thinking))
        val dim = avatarPixels(poseFor(UiEmotion.thinking), dim = true)
        // 真正的红线是 accent 一支都不许出现，所以直接拿状态色表来比
        val leaked = dim.filter { it != 0 }.filter { SCHEME.contains(it) }.distinct()
        assertTrue("未接入还在用状态色：" + leaked.map { Integer.toHexString(it) }, leaked.isEmpty())
        assertTrue("dim 和 live 一模一样，dim 参数没起作用", live.toList() != dim.toList())
        // 反过来也得成立：亮着的时候铃铛确实在吃 accent，不然上面那条空断言永远绿
        val used = live.filter { it != 0 }.filter { SCHEME.contains(it) }.distinct()
        assertTrue("live 那版也没在用状态色，说明色表和渲染脱钩了", used.isNotEmpty())
    }

    /** sad 的压暗档只动 accent：身体像素和 IDLE 完全一致，压的是铃铛那粒 */
    @Test
    fun `sad 压暗不动身体`() {
        val plain = avatarPixels(poseFor(UiEmotion.neutral))
        val sad = avatarPixels(poseFor(UiEmotion.sad))
        val diff = (0 until 4096).filter { plain[it] != sad[it] }
        assertTrue("sad 和 IDLE 没有任何差异，lowLevel 没起作用", diff.isNotEmpty())
        assertTrue("差异全在铃铛区才叫压暗档，实际越界：" + diff.map { it % 64 to it / 64 }
            .filter { (x, y) -> !(x in 29..35 && y in 37..46) }.take(5),
            diff.all { (it % 64 in 29..35) && (it / 64 in 37..46) })
    }

    /** 色表同源守卫：调色板里不许有第三类颜色，dim 灰档不许撞已有色 */
    @Test
    fun `状态色表覆盖所有非结构像素`() {
        val unknown = XiaomoAvatarData.PALETTE
            .filter { it != 0 }
            .filter { !STRUCT.contains(it) }
            .filter { !SCHEME.contains(it) }
            .distinct()
        assertTrue("调色板里有既不是结构色、也不在状态色表里的颜色：" +
            unknown.map { Integer.toHexString(it) }, unknown.isEmpty())
        val clash = XiaomoAvatarData.GREYS.filter { XiaomoAvatarData.PALETTE.contains(it) }
        assertTrue("dim 灰档撞了已有调色板色：" + clash.map { Integer.toHexString(it) }, clash.isEmpty())
        // 金铃不许被 dim 搬走：它必须留在结构色里
        assertTrue("金铃不在结构色集合里", XiaomoAvatarData.GOLD.let { STRUCT.contains(it) })
    }

    /** 只用来看一眼：这台机器打不开 PNG，ASCII 是唯一的"眼睛" */
    @Test
    fun `ASCII 对照`() {
        val dir = File("build/screenshots").apply { mkdirs() }
        val structTags = mapOf(
            XiaomoAvatarData.SHINE to 'o',        // 白高光
            0xFF3A2B22.toInt() to '#',            // 硬描边/挂绳（C_OUT=C_CORD）
            0xFF8C8268.toInt() to 'C',            // 外圈淡描边
            0xFFB3A98F.toInt() to '1',            // 白绒 dark→high
            0xFFD3C9AE.toInt() to '2',
            0xFFEAE2CA.toInt() to '3',
            0xFFFBF5E6.toInt() to '4',
            0xFF10151E.toInt() to 'S',            // 炭黑脸/耳/呆毛/蹄
            0xFF1B2330.toInt() to 's',
            0xFF262F40.toInt() to 'z',
            XiaomoAvatarData.PALETTE[10] to 'e',  // C_IRIS 米色眼
            0xFFC9C0AB.toInt() to 'b',            // C_BROW
            0xFFF4AAA0.toInt() to '(',            // 腮红
            0xFFEA8F8E.toInt() to ')',
            0xFFD8C9AC.toInt() to '=',            // C_MOUTH
            0xFFE86A7A.toInt() to 'x',            // C_TONGUE
            XiaomoAvatarData.GOLD to 'B',         // 铃身金
            XiaomoAvatarData.GOLD_D to '8',
            0xFF8A93A6.toInt() to 'u',            // C_EDGE 黑件收口
        )
        // sad 档的 accent 是压暗版（半亮度），它和原色同族，也算 '*' 不算色表外
        val lowScheme = XiaomoAvatarData.ACCENT.values.map { acc ->
            0xFF000000.toInt() or (((acc shr 16 and 0xFF) / 2) shl 16) or
                (((acc shr 8 and 0xFF) / 2) shl 8) or ((acc and 0xFF) / 2)
        }.toSet()
        val sb = StringBuilder()
        for (e in order) {
            val px = avatarPixels(poseFor(e))
            sb.append("=== $e (${poseFor(e).name}${if (poseFor(e).lowLevel) "+low" else ""})\n")
            for (y in 0 until 64) {
                for (x in 0 until 64) {
                    val c = px[y * 64 + x]
                    sb.append(
                        when {
                            c == 0 -> '.'
                            structTags[c] != null -> structTags.getValue(c)
                            SCHEME.contains(c) || lowScheme.contains(c) -> '*'
                            else -> '?'
                        }
                    )
                }
                sb.append('\n')
            }
        }
        File(dir, "avatar-ascii.txt").writeText(sb.toString())
        // 出图不许满屏 '?'： '?' 意味着渲染里出现了色表外的来源
        val dump = sb.toString()
        assertTrue("渲染出现色表外颜色（'?'），检查 PALETTE 与 avatarPixels 是否同源",
            countChar(dump, '?') <= 0)
    }

    private fun countChar(s: String, ch: Char): Int {
        var n = 0
        for (c in s) if (c == ch) n++
        return n
    }

    /** 对照表出图：五档映射脸 + 压暗/灰化两列，供人眼复核 */
    @Test
    fun `对照表出图`() {
        val scale = 4
        val pad = 12
        val cell = 64 * scale
        val cols = 4
        val variants = listOf<Pair<String, IntArray>>(
            "neutral" to avatarPixels(poseFor(UiEmotion.neutral)),
            "happy" to avatarPixels(poseFor(UiEmotion.happy)),
            "excited(=happy)" to avatarPixels(poseFor(UiEmotion.excited)),
            "sad(idle+low)" to avatarPixels(poseFor(UiEmotion.sad)),
            "worried(=thinking)" to avatarPixels(poseFor(UiEmotion.worried)),
            "sleepy" to avatarPixels(poseFor(UiEmotion.sleepy)),
            "thinking" to avatarPixels(poseFor(UiEmotion.thinking)),
            "thinking-off" to avatarPixels(poseFor(UiEmotion.thinking), dim = true),
        )
        val rows = (variants.size + cols - 1) / cols
        val w = cols * cell + (cols + 1) * pad
        val h = rows * cell + (rows + 1) * pad
        val sheet = IntArray(w * h) { WindowBg }
        variants.forEachIndexed { idx, (_, px) ->
            val r = idx / cols
            val c = idx % cols
            val ox = pad + c * (cell + pad)
            val oy = pad + r * (cell + pad)
            for (y in 0 until cell) for (x in 0 until cell) {
                val p = px[(y / scale) * 64 + (x / scale)]
                sheet[(oy + y) * w + ox + x] = if (p == 0) WindowBg else p
            }
        }
        val dir = File("build/screenshots")
        dir.mkdirs()
        writePng(File(dir, "avatar-7-emotions.png"), w, h, sheet)
    }
}
