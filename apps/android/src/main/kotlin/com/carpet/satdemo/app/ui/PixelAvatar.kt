package com.carpet.satdemo.app.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.carpet.satdemo.core.protocol.UiEmotion

/**
 * 手机上的那只小墨 —— v4 定稿，和圆屏同源。
 *
 * 这里曾经是上游 Muse 默认角色的逐像素拷贝（版权占位，docs/AVATAR.md §5）。
 * owner 拍板后整体换成原创小墨：身体像素由 apps/android/tools/gen_xiaomo_avatar.py
 * 从屏侧同一批源图机械转换（5 态原样 + 2 态同脚本派生），一格都没手画。
 *
 * 情绪→姿态照屏侧 README §5.4 的建议表接线（那张表还没上板验完；有出入以屏侧为准再同步）：
 * neutral→IDLE · happy/excited→HAPPY · worried/thinking→THINKING（ERROR 是报警脸，不给 worried）
 * · sad→IDLE+低 level（只压暗铃铛，不另造脸）· sleepy→闭眼（屏侧是 asleep 标志，App 没有那条通道，
 *   用同脚本派生的 SLEEPY 脸表达同一意图）· null→IDLE（#34 的教训：不许保持上一帧）。
 *
 * 铃铛是这块屏的链路灯：屏侧运行时画、烤图里没有，这里也留到渲染时按 draw_bell 同几何静态补上。
 * dim（未接入）时 accent 一支不许出现 —— 和镜像卡那条红线是同一件事（V1.10.9）。
 */
internal class XiaomoPose(val name: String, val grid: IntArray, val lowLevel: Boolean = false)

internal fun poseFor(emotion: UiEmotion?): XiaomoPose = when (emotion) {
    null, UiEmotion.neutral -> XiaomoPose("IDLE", XiaomoAvatarData.IDLE)
    UiEmotion.happy, UiEmotion.excited -> XiaomoPose("HAPPY", XiaomoAvatarData.HAPPY)
    UiEmotion.sad -> XiaomoPose("IDLE", XiaomoAvatarData.IDLE, lowLevel = true)
    UiEmotion.worried, UiEmotion.thinking -> XiaomoPose("THINKING", XiaomoAvatarData.THINKING)
    UiEmotion.sleepy -> XiaomoPose("SLEEPY", XiaomoAvatarData.SLEEPY)
}

/** 语义色 = accent 族（只经铃铛进像素）；结构色 = 身体 20 色板。dim 判定据此，不维护第二张表 */
internal val SCHEME: Set<Int> = XiaomoAvatarData.SCHEME_COLORS
internal val STRUCT: Set<Int> = XiaomoAvatarData.PALETTE.filter { it != 0 }.toSet()

private fun lowLevelOf(c: Int): Int =
    0xFF000000.toInt() or
        (((c shr 16 and 0xFF) / 2) shl 16) or
        (((c shr 8 and 0xFF) / 2) shl 8) or
        ((c and 0xFF) / 2)

/** 逐帧等价物：身体查表 + 铃铛按屏侧 draw_bell 几何盖章。纯函数，不碰 Android 类 */
internal fun avatarPixels(pose: XiaomoPose, dim: Boolean = false): IntArray {
    val px = IntArray(XiaomoAvatarData.G * XiaomoAvatarData.G)
    pose.grid.forEachIndexed { i, idx ->
        val c = XiaomoAvatarData.PALETTE_FULL[idx]
        if (c != 0) px[i] = c
    }
    val accent = XiaomoAvatarData.ACCENT.getValue(pose.name).let {
        when {
            dim -> XiaomoAvatarData.PALETTE_FULL[XiaomoAvatarData.greyIndex(it)]
            pose.lowLevel -> lowLevelOf(it)
            else -> it
        }
    }
    stampBell(px, accent)
    return px
}

/** 屏侧 draw_bell：cx=32，挂绳从下颌 y38 起，铃 5×4 图章底沿吃 accent，一粒白高光 */
private fun stampBell(px: IntArray, accent: Int) {
    val cx = XiaomoAvatarData.BELL_CX
    val by = XiaomoAvatarData.BELL_BY
    for (y in XiaomoAvatarData.BELL_TOP until by - 1) px[y * 64 + cx] = XiaomoAvatarData.CORD
    XiaomoAvatarData.BELL_PATTERN.forEachIndexed { row, line ->
        line.forEachIndexed { col, ch ->
            val c = when (ch) {
                '#' -> XiaomoAvatarData.GOLD
                'o' -> accent
                else -> return@forEachIndexed
            }
            px[(by - 2 + row) * 64 + cx - 2 + col] = c
        }
    }
    px[(by - 1) * 64 + cx - 1] = XiaomoAvatarData.SHINE
}

@Composable
fun PixelAvatar(emotion: UiEmotion?, modifier: Modifier = Modifier, diameter: Dp = 120.dp, live: Boolean = true) {
    val bmp = remember(emotion, live) {
        Bitmap.createBitmap(avatarPixels(poseFor(emotion), dim = !live), XiaomoAvatarData.G, XiaomoAvatarData.G, Bitmap.Config.ARGB_8888).asImageBitmap()
    }
    Canvas(modifier = modifier.size(diameter)) {
        drawImage(
            image = bmp,
            dstSize = IntSize(size.width.toInt(), size.height.toInt()),
            filterQuality = FilterQuality.None,
        )
    }
}
