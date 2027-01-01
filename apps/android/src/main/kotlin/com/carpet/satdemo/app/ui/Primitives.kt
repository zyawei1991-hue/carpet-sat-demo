@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package com.carpet.satdemo.app.ui

import android.provider.Settings
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.delay
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * Material 3 官方 motion 的本地化取值（参考 nowinandroid / Tivi 的用法，都是 Apache-2.0）。
 * 只留三档：**内容换页**用 slide+fade，**状态变化**用 tween，**进出场**用展开/收起。
 * 不自创第四种 —— 动效一多，用户会以为每个动画都对应一个功能。
 *
 * 每个规格都要调用方传 [reduce]（值来自 [LocalReduceMotion]）：`transitionSpec`、`enter`、`exit`
 * 这些 lambda **不是** Composable，读不了 CompositionLocal，所以只能在外面取好再传进来。
 * 系统"移除动画"打开时位移和尺寸动画收掉，淡入淡出和颜色变化留着 ——
 * Material 的要求是**减动效，不是取消反馈**，那两样才是"我按到了"的证据，
 * 全砍成瞬变会让界面读起来像死机。
 */
object Motion {
    const val Fast = 160
    const val Normal = 260
    const val Slow = 420

    /** 减动效时保留的那一档：位移归零，淡入淡出不归零 */
    const val FadeOnly = 120

    /** M3 的 emphasized 缓动：起步果断、收尾稳住。默认的 FastOutSlowIn 在短距离上看着像匀速 */
    private val Emphasized = CubicBezierEasing(0.2f, 0f, 0f, 1f)

    /** 出场比入场快。拖长的反馈会被读成延迟 */
    private val EmphasizedExit = CubicBezierEasing(0.3f, 0f, 0.8f, 0.15f)

    /** 换场景：横向推入。方向跟着"往哪边切"，反着推会让人怀疑自己按错了 */
    fun slideForward(forward: Boolean, reduce: Boolean): ContentTransform =
        if (reduce) fadeOnly()
        else (slideInHorizontally(tween(Normal, easing = Emphasized)) { if (forward) it / 6 else -it / 6 } +
            fadeIn(tween(Fast))).togetherWith(
            slideOutHorizontally(tween(Normal, easing = EmphasizedExit)) { if (forward) -it / 6 else it / 6 } +
            fadeOut(tween(Fast)),
        )

    /** 换 Tab 那一档：轻微上推 + 淡入淡出 */
    fun tabChange(reduce: Boolean): ContentTransform =
        if (reduce) fadeOnly()
        else (slideInVertically(tween(Normal, easing = Emphasized)) { it / 12 } + fadeIn(tween(FadeOnly)))
            .togetherWith(slideOutVertically(tween(Normal, easing = EmphasizedExit)) { -it / 12 } + fadeOut(tween(FadeOnly)))

    /** 数值/颜色这类"值本身在动"的规格。减动效时压到最短，不压成 0 —— 0 会让数字凭空换 */
    fun tweenSpec(reduce: Boolean): FiniteAnimationSpec<Float> = tween(dur(Normal, reduce, min = 90), easing = Emphasized)
    fun colorSpec(reduce: Boolean): FiniteAnimationSpec<Color> = tween(dur(Normal, reduce, min = 90))

    /** 行内的值换了（电量、车位、状态）：只淡 + 1/3 行高的上移（21dp 那档约 7dp）。
     *  不用 [slideForward]：横向推出会把右边那列数字推出去，一行值跳一下页面就在晃 */
    fun valueSwap(reduce: Boolean): ContentTransform =
        if (reduce) fadeOnly()
        else (slideInVertically(tween(Normal, easing = Emphasized)) { it / 3 } + fadeIn(tween(Fast)))
            .togetherWith(slideOutVertically(tween(Normal, easing = EmphasizedExit)) { -it / 3 } + fadeOut(tween(Fast)))

    /** 展开/收起统一用这一对。以前各处手写出入动画，四个地方四种时长 */
    fun expandIn(reduce: Boolean): EnterTransition =
        fadeIn(tween(if (reduce) FadeOnly else Fast)) +
            expandVertically(if (reduce) tween(0) else tween(Normal, easing = Emphasized))
    fun expandOut(reduce: Boolean): ExitTransition =
        fadeOut(tween(if (reduce) FadeOnly else Fast)) +
            shrinkVertically(if (reduce) tween(0) else tween(Normal, easing = EmphasizedExit))

    /** 时长都过这里。[min] 是"减动效也不许归零"的下限 */
    fun dur(ms: Int, reduce: Boolean, min: Int = 0): Int = if (reduce) min else ms

    /**
     * 卡片入场的错峰间隔。**第 [index] 张晚 [index]*45ms 出现，最多错 5 档**（第 6 张之后不再往后推）。
     * 上限是算出来的：一屏 8 张卡若每张都往后推，最后一张要 360ms 才开始动，
     * 用户读到的不是"依次浮现"而是"这页卡了一半"。纯函数，交给单测钉。
     */
    fun enterDelayMs(index: Int): Int = min(index.coerceAtLeast(0), 5) * 45

    /** 按压缩放。0.975 这一档是量出来的：0.95 在 48dp 高的按钮上像被压扁，0.99 读不出反馈 */
    fun pressSpec(reduce: Boolean): FiniteAnimationSpec<Float> =
        tween(dur(120, reduce, min = 60), easing = Emphasized)

    /** 入场用的淡入+轻微上移。减动效时只剩淡入 */
    fun enterSpec(reduce: Boolean): FiniteAnimationSpec<Float> =
        tween(dur(Normal, reduce, min = FadeOnly), easing = Emphasized)

    private fun fadeOnly(): ContentTransform =
        fadeIn(tween(FadeOnly)) togetherWith fadeOut(tween(FadeOnly))
}

/**
 * 循环类动效的总闸，由 [CarpetTheme] 的 `liveMotion` 注进来。
 * 真机开、单测关（无限动画会把 `waitForIdle` 钉住），理由见 [CarpetTheme] 的说明。
 */
val LocalLiveMotion = staticCompositionLocalOf { false }

/**
 * 按压缩放：按下去收到 0.975，抬手用 emphasized 回弹。
 *
 * 这条是"质感"最实在的一处。之前自定义控件只有"颜色变了半档" —— 深色底上的涟漪本来就淡，
 * 而手指挡住的那一下恰好把它遮住了。缩放不一样：它是**整枚控件在动**，眼睛看得见。
 *
 * **必须放在链条最前**：graphicsLayer 只包它之后的绘制，写在 background 之后的话
 * 缩放的只有里面那几个字，底不动，看着像字从框里滑出去。
 *
 * @param source 和 [Modifier.pressRipple]、`clickable` 用**同一枚** interactionSource，
 *   否则 pressed 态读不到。Material 控件（Button/OutlinedButton）把 src 传进
 *   `interactionSource=` 参数即可，它自带涟漪，这里只补缩放。
 */
@Composable
fun Modifier.pressScale(source: MutableInteractionSource, reduce: Boolean = LocalReduceMotion.current): Modifier {
    val pressed by source.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.975f else 1f, Motion.pressSpec(reduce), label = "press")
    return this.graphicsLayer { scaleX = scale; scaleY = scale }
}

/**
 * 自定义控件的涟漪（Material 控件不用调，自己带）。
 *
 * **必须放在 background/border 之后**：Modifier 链条里靠前的先画，
 * 涟漪若挂在底色之前，会被自己那层不透明的底整片盖住 —— 加了等于没加。
 */
@Composable
fun Modifier.pressRipple(source: MutableInteractionSource): Modifier =
    indication(source, LocalIndication.current)

/**
 * 卡片入场：淡入 + 14dp 上移，按 [index] 错峰（[Motion.enterDelayMs]）。
 * `index < 0` 是不入场（页面自己决定哪一批要动）。
 *
 * 减动效时位移归零、淡入留着（和 [Motion.expandIn] 同一档纪律）。
 * 一次性动画，不吃 [LocalLiveMotion]：单测里也跑完，`waitForIdle` 会把它推到终态，
 * 所以截图看到的仍是"落位之后"的样子。
 */
@Composable
fun Modifier.cardEnter(index: Int): Modifier {
    if (index < 0) return this
    val reduce = LocalReduceMotion.current
    val density = LocalDensity.current
    // **不按 index 重建这份状态**：用户"上移"一张卡时它的序号会变，
    // 若把 index 当 key，已经落位的卡片会先淡掉再重新浮现，读起来像页面重画了一遍
    var shown by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(index) {
        if (!shown) {
            delay(Motion.enterDelayMs(index).toLong())
            shown = true
        }
    }
    val progress by animateFloatAsState(if (shown) 1f else 0f, Motion.enterSpec(reduce), label = "enter")
    val shiftPx = with(density) { 14.dp.toPx() }
    return this.graphicsLayer {
        alpha = progress
        translationY = (1f - progress) * shiftPx
    }
}

/**
 * 系统的"移除动画"。值由 [CarpetTheme] 用 [systemReduceMotion] 注进来，界面各处只读它，
 * 自己不查设置。默认 false：查不到（比如单测里的假 Context）就当动画开着。
 */
val LocalReduceMotion = staticCompositionLocalOf { false }

/**
 * 读系统的动画开关。这里只能用 `*_animation_scale`：`AccessibilityManager.isReduceMotionEnabled()`
 * 是 API 35 才有的，本工程 compileSdk 34，编译期就碰不到那个字段。
 * 三个 scale 都读 —— 厂商 ROM 把动画关掉时改的并不统一，只认一个会在某些机器上漏掉。
 */
@Composable
internal fun systemReduceMotion(): Boolean {
    val ctx = LocalContext.current
    return remember(ctx) {
        listOf(
            Settings.Global.TRANSITION_ANIMATION_SCALE,
            Settings.Global.ANIMATOR_DURATION_SCALE,
            Settings.Global.WINDOW_ANIMATION_SCALE,
        ).any { key ->
            runCatching { Settings.Global.getFloat(ctx.contentResolver, key, 1f) }.getOrDefault(1f) == 0f
        }
    }
}

/**
 * 卡片。**层级只有三档，一屏不许用出第四档**（[Level]）：
 *  - [Level.Plain] 默认：卡底，无描边 —— 绝大多数卡片；
 *  - [Level.Raised] 强调：更亮一档的底 + 一根描边，**一屏最多一个**，给当前主问题；
 *  - [Level.Group] 分组背板：更暗一档 + 无内边距，用来把若干 [RowLine] 收进同一个标题下。
 *
 * 之前所有卡都是同一档、同一间距，读起来就是"一摞同权重方块"。分档不是审美，
 * 是让用户扫一眼就知道该先看哪一块。
 *
 * @param mock 非空时在卡片角上打「示意数据」徽标。**桩数据必须可辨** ——
 *   前装车开不开放数据还没定，演示时观众把示意读成实测，比少一张卡片损失大得多。
 */
@Composable
fun InkCard(
    modifier: Modifier = Modifier,
    level: Level? = null,
    tone: Tone = Tone.Neutral,
    mock: Boolean = false,
    emphasis: Boolean = false,
    icon: ImageVector? = null,
    enterIndex: Int = LocalCardEnter.current,
    content: @Composable ColumnScope.() -> Unit,
) {
    // null = "这张卡不表态"，交给页面。卡片自己挑档，一屏就会同时出现好几张强调卡
    val lvl = level ?: LocalCardLevel.current
    val shape = if (lvl === Level.Raised) RoundedCornerShape(Round.Hero) else RoundedCornerShape(Round.Card)
    // 承托：每档底从 [Depth] 的受光顶铺到自己的本色，再加一枚分档投影。
    // 渐变只抬 4~5 级明度（TextLow 压最高的那两档仍有 5.16/4.59:1，见 Depth 的注释），
    // 它负责的是"这块东西有厚度"，层级仍然由明度阶梯那三档承担 —— 别拿渐变当第四档用
    val top = when (lvl) {
        Level.Plain -> Depth.CardTop
        Level.Raised -> Depth.RaiseTop
        Level.Group -> Depth.SunkTop
    }
    val bg = when (lvl) {
        Level.Plain -> Ink.Card
        Level.Raised -> Ink.Raise
        Level.Group -> Ink.Sunk
    }
    val elev = when (lvl) {
        Level.Plain -> Depth.ElevCard
        Level.Raised -> Depth.ElevRaised
        Level.Group -> Depth.ElevGroup
    }
    val box = modifier
        .fillMaxWidth()
        .cardEnter(enterIndex)
        .shadow(elev, shape)
        .background(androidx.compose.ui.graphics.Brush.verticalGradient(listOf(top, bg)), shape)
    // V2 曜黑骨架（12-23 拍板 B 稿）：所有卡一律 1dp 细描边 —— 玻璃卡底在深页上明度差小，
    // 描边负责"边缘断得开"；强调卡那根描边上端再吃 [Depth.EdgeTop] 的青高光
    val edged = when (lvl) {
        Level.Raised -> box.border(1.dp, androidx.compose.ui.graphics.Brush.verticalGradient(listOf(Depth.EdgeTop, Ink.Outline)), shape)
        Level.Group -> box
        Level.Plain -> box.border(1.dp, Ink.Outline, shape)
    }
    Box(
        modifier = edged,
    ) {
        // B 稿卡左缘那根强调竖条：2dp 青条全高贴左卡缘（画在 padding **外**、上下各缩 12dp
        // 避开 18dp 圆角），全站卡片同一根。Group 背板不是卡，不立条
        if (lvl !== Level.Group) {
            Box(
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .padding(vertical = 12.dp)
                    .width(2.dp)
                    .fillMaxHeight()
                    .background(Depth.GlowBar, RoundedCornerShape(1.dp)),
            )
        }
        Box(
            modifier = Modifier.then(if (lvl === Level.Group) Modifier else Modifier.padding(Grid.Pad)),
        ) {
        // 图标列在最左，内容整体右移：**每张卡的标题从同一条竖线起排**
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(Grid.x12),
            verticalAlignment = Alignment.Top,
        ) {
            if (icon != null || emphasis) {
                Column(verticalArrangement = Arrangement.spacedBy(Grid.x8)) {
                    icon?.let {
                        // **一张 20dp 的灰图标，不是一枚 36dp 的染色方块**。
                        // 每张卡开头挂一枚色块，是生成式仪表盘最典型的那 tell（taste-skill
                        // app-screens §13：icon in a tinted square on every card，23 张真页面里 0 张这么干）。
                        // 图标只管"这一排说的是哪件事"，颜色还给状态和数据（§5.2 第 2 条）。
                        // 顶部垫 4dp：让它和 18sp 的标题落在同一条带上，而不是压在标题第一行上面
                        Icon(
                            it,
                            contentDescription = null,
                            tint = Ink.TextMid,
                            modifier = Modifier.size(20.dp).padding(top = Grid.x4),
                        )
                    }
                    if (emphasis) Dot(tone, modifier = Modifier.padding(start = Grid.x4))
                }
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(Grid.Inner),
            ) {
                content()
                // 「示意数据」挂在**卡尾**，不挂卡头。它原来占掉第一行，
                // 于是左边那枚图标对齐的是标注、而不是标题 —— 每张桩数据卡的标题都比图标低一行。
                // 挪到末尾之后图标和标题重新对齐，标注仍然逐卡挂着，一个字没少
                if (mock) MockChip()
            }
        }
        }
    }
}

/** 卡片的三档层级。见 [InkCard] */
enum class Level { Plain, Raised, Group }

/**
 * 页面替卡片挑的档。卡片不传 `level` 时读这个孔，所以"谁是本页的主问题"写在流里、
 * 不写在卡片里 —— 同一张卡换个场景未必还是主角，卡片自己说不了。
 */
val LocalCardLevel = staticCompositionLocalOf { Level.Plain }

/**
 * 页面替卡片排的入场序号（-1 = 不动）。和 [LocalCardLevel] 同一个理由：
 * **第几张由流决定，不由卡片决定**。给每张 InkCard 手写一个序号，加一张卡就得重排一遍，
 * 漏掉那张就不入场；从流里注进来，卡片只管自己长什么样。
 */
val LocalCardEnter = staticCompositionLocalOf { -1 }

/**
 * 分组背板：一个标题 + 若干行。**组内不再各是一张卡**，
 * 因为"每组一张卡"才是上一版最直接的乱源 —— 六个独立方块之间全是同一种间距。
 */
@Composable
fun InkGroup(
    title: String,
    trailing: String? = null,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    InkCard(modifier = modifier, level = Level.Group) {
        Column(modifier = Modifier.padding(horizontal = Grid.x16, vertical = Grid.x12)) {
            RowLineHead(title, trailing)
            content()
        }
    }
}

@Composable
private fun RowLineHead(title: String, trailing: String?) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // **组标题必须比组里的行大**。上一版这里用 Overline（11sp），而 RowLine 的标签是 Body（15sp）——
        // 标题比它管的每一行都小，分组这件事就只剩代码里知道，屏幕上读不出来。整页截图第一条实拍的层级 bug。
        Text(title, style = Type.Title)
        trailing?.let { Text(it, style = Type.Caption, color = Ink.TextLow) }
    }
}

/**
 * 值缺失时屏幕上那三个字。
 *
 * 原来这里是 `"--"`：整页截图里「接入点 --」「卡号 --」看着像字段没渲染出来，
 * 而它恰恰是最该说人话的地方 —— "--" 不告诉用户是"没有这个东西"还是"App 没读到"。
 * 两个破折号在等宽字体下还会被读成一串范围符号。
 */
const val NoValue = "没拿到"

/** 组里的一行。行与行之间一根 [HairLine]，比"每行一张卡"密得多也好读得多 */
@Composable
fun RowLine(
    label: String,
    value: String?,
    tone: Tone = Tone.Neutral,
    mono: Boolean = false,
    warming: Boolean = false,
    onClick: (() -> Unit)? = null,
    /** 设备连接页的「接入点」要长按复制；不传时与旧版点击行为一字不差 */
    onLongClick: (() -> Unit)? = null,
) {
    val reduce = LocalReduceMotion.current
    val src = remember { MutableInteractionSource() }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(
                if (onClick != null || onLongClick != null) {
                    val tap = Modifier.combinedClickable(
                        interactionSource = src,
                        indication = null,
                        onClick = { onClick?.invoke() },
                        onLongClick = onLongClick,
                    )
                    Modifier.pressScale(src, reduce)
                        .then(tap)
                        .pressRipple(src)
                        .defaultMinSize(minHeight = 48.dp)
                } else Modifier,
            )
            .padding(vertical = Grid.Inner),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = Type.Body.copy(color = Ink.TextMid), modifier = Modifier.padding(end = Grid.x12))
        if (warming) {
            if (LocalLiveMotion.current) {
                androidx.compose.material3.ContainedLoadingIndicator(
                    modifier = Modifier.size(20.dp),
                    containerColor = Color.Transparent,
                    indicatorColor = Ink.TextMid,
                )
            } else {
                SkeletonBar(width = 56.dp)
            }
        }
        else AnimatedContent(targetState = value, transitionSpec = { Motion.valueSwap(reduce) }, label = "line") { v ->
            Text(
                v ?: NoValue,
                // 等宽只换字体、不掉字号：值比标签小一档会被读成"这行不重要"，而它恰恰是这行的答案
                style = if (mono) Type.Body.copy(fontFamily = FontFamily.Monospace) else Type.Body,
                color = when {
                    v == null -> Ink.TextLow
                    tone !== Tone.Neutral -> tone.color
                    else -> Ink.TextHigh
                },
            )
        }
    }
}

/** 一根分隔线。只用于组内行与行之间，不许拿来当"卡片边框"用 */
@Composable
fun HairLine(modifier: Modifier = Modifier) {
    Box(modifier = modifier.fillMaxWidth().height(1.dp).background(Ink.Track))
}

/**
 * 值还没到：占一条和真值同高的灰条。
 *
 * 它存在的理由是把**"还没到**"和**"取不到"**分成两件事。这两件事以前都画 `--`，
 * 而用户分不清 —— 分不清就会去点刷新、然后以为 App 坏了。
 * 纪律三条：**不闪（shimmer 是装饰，不是进度）、不动、和真值同高**，
 * 这样第一条数据落地时整张卡一行都不会位移。
 *
 * [height] 跟着它要替的那个值走：24sp 的大数字就垫 24dp 高的条，13dp 的行给 13dp。
 * 一律用同一种高度的灰条，读起来是"一排在加载"，而不是"这一块本来就是空的"。
 *
 * [color] 必须比它站的那个底再亮一档。截图里栽过一次：气泡底本来就是 `Track`，
 * 条也用 `Track`，拍出来是一颗完全空的气泡 —— 看着像坏了。
 */
@Composable
fun SkeletonBar(
    modifier: Modifier = Modifier,
    width: Dp = 72.dp,
    height: Dp = 13.dp,
    color: Color = Ink.Track,
) {
    Box(
        modifier = modifier
            .size(width, height)
            .background(color, RoundedCornerShape(6.dp)),
    )
}

/**
 * 空状态卡。**没有数据的时候，它只许占一行。**
 *
 * 这条是照着截图加的：「下次过境」在还没取到星历时，照样画了 104dp 的倒计时环、
 * 56dp 的弧线、72dp 的指北针 —— 一张四百多 dp 高的卡里只有三个 `--`。
 * 大图元是**为数据准备的**，没数据还画，就是把空态当内容渲染，
 * 整页因此显得既空又坏。有数了再换回带环的那版，一行代码的事。
 */
@Composable
fun EmptyCard(
    title: String,
    icon: ImageVector,
    hint: String,
    action: String? = null,
    onAction: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    InkCard(modifier = modifier, icon = icon) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(Grid.x12),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(Grid.x4),
            ) {
                Text(title, style = Type.Title)
                Text(hint, style = Type.Caption, color = Ink.TextLow)
            }
            if (action != null && onAction != null) GhostAction(action, onClick = onAction)
        }
    }
}

/**
 * 文字型次要动作。**不再画成一颗灰底大按钮**：一屏五颗按钮的时候，没有一颗是重点。
 * 但它的**手指区域仍然要到 48dp**（Material 的下限）—— "长得轻"和"点得着"是两件事，
 * 之前为了轻把它做成了一行 25dp 高的字，实测要很准地戳中间才按得到。
 */
@Composable
fun GhostAction(
    text: String,
    modifier: Modifier = Modifier,
    /** 没配 amap.key 时「导航到这里」置灰但保留入口，不让用户以为功能丢了 */
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val src = remember { MutableInteractionSource() }
    val reduce = LocalReduceMotion.current
    Box(
        modifier = modifier
            .then(if (enabled) Modifier.pressScale(src, reduce) else Modifier)
            .then(
                if (enabled) Modifier.clickable(interactionSource = src, indication = null, onClick = onClick)
                else Modifier,
            )
            .then(if (enabled) Modifier.pressRipple(src) else Modifier)
            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
            .padding(horizontal = Grid.x8),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text,
            style = Type.Caption.copy(
                color = if (enabled) Ink.Sat else Ink.TextLow,
                fontWeight = FontWeight.SemiBold,
            ),
        )
    }
}

/**
 * 块内错误。**坏掉的那一块里说清三件事**：什么没拿到、最后一次拿到是几点、能做什么。
 *
 * 三条纪律，都是从截图里逼出来的：
 *  - **不做整屏横幅**。一条卡坏了就在这一条里说，跳到别处去解释，用户找不到"是哪儿坏了"；
 *  - **红只用在那 8dp 的一点上**，正文保持正常字色。整段红字在这套深色底上不但不显眼，
 *    反而和别的红一起变成一片噪声（一张卡里两处红就已经数不出重点了）；
 *  - **卡片的标题和框都留着**。空掉的块最容易被整块删掉，那一删就把"这里本来有什么"也删没了，
 *    用户下次来认不出这是同一处。
 *
 * [lastOkAtMs] 只填**成功**取到数据的时刻。没成功过就传 null，这一句整行不写；
 * 拿"最后一次尝试"去凑，连着失败几次之后会报出一个刚刚过去的时间，
 * 用户读到的意思是"数据是新的"，恰好说反了。
 * [onRetry] 没成真动作就别传：按下去什么都不发生的按钮，比没有按钮更让人怀疑 App 坏了。
 */
@Composable
fun BlockError(
    reason: String,
    lastOkAtMs: Long? = null,
    busy: Boolean = false,
    retry: String = "重试",
    onRetry: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(Grid.x8),
        // **顶对齐**。居中那版在 384dp 上被拍到：句子一换行，红点正落在第二行「重试」左边，
        // 读起来像是给"重试"这个动作标了红 —— 红点标的应该是"这一整块坏了"
        verticalAlignment = Alignment.Top,
    ) {
        // 红点贴第一行字：8dp 的点在 21dp 的高上居中，就是这 7dp
        Dot(Tone.Alert, modifier = Modifier.padding(top = 7.dp))
        Column(
            modifier = Modifier.weight(1f).announceChange(),
            verticalArrangement = Arrangement.spacedBy(Grid.x4),
        ) {
            Text(reason, style = Type.Body, color = Ink.TextHigh)
            clockTime(lastOkAtMs)?.let { Text("上次成功是 $it", style = Type.Caption, color = Ink.TextMid) }
        }
        if (onRetry != null) {
            if (busy) {
                // 和 GhostAction 同一块尺寸：重算那一下把"重试"换成"正在重算"，卡片不该跟着抖一下
                Box(
                    modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp).padding(horizontal = Grid.x8),
                    contentAlignment = Alignment.Center,
                ) {
                    Text("正在重算", style = Type.Caption.copy(color = Ink.TextMid, fontWeight = FontWeight.SemiBold))
                }
            } else {
                GhostAction(retry, onClick = onRetry)
            }
        }
    }
}

/** epoch 毫秒 → 钟表写法「09:14」。null 原样返回 null，让调用方决定那一行写不写 */
internal fun clockTime(epochMs: Long?): String? {
    if (epochMs == null) return null
    return CLOCK_FMT.format(Instant.ofEpochMilli(epochMs).atZone(ZoneId.systemDefault()))
}

private val CLOCK_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")

/**
 * 小节标题。**它必须大过自己那行说明**：上一版标题 11sp、说明 12.5sp，
 * 屏幕上是说明在领读、标题在当注脚 —— 这条只有整页截图能看出来，读代码看不出来。
 * 12-05 起标题左边立一根 3dp 的**受光侧棱**（EdgeTop→Outline，纯结构色，不吃语义色）：
 * 卡片流里小节和卡片的开头都是一条平齐的字，扫读时没有"从这儿起一节"的落点，
 * 这根棱就是那个落点 —— 它标的是"段落"，不是"状态"。
 */
@Composable
fun SectionHead(title: String, note: String? = null, modifier: Modifier = Modifier) {
    Row(modifier = modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Grid.x12), verticalAlignment = Alignment.Top) {
        Box(
            modifier = Modifier
                .padding(top = 3.dp)
                .width(3.dp)
                .height(16.dp)
                .background(
                    androidx.compose.ui.graphics.Brush.verticalGradient(listOf(Depth.EdgeTop, Ink.Outline)),
                    CircleShape,
                ),
        )
        Column(verticalArrangement = Arrangement.spacedBy(Grid.x4)) {
            Text(title, style = Type.Body.copy(fontWeight = FontWeight.SemiBold, color = Ink.TextHigh))
            note?.let { Text(it, style = Type.Caption, color = Ink.TextLow) }
        }
    }
}

/**
 * 顶部状态栏。**一条栏，三段，不三枚胶囊。**
 *
 * 上一版是三枚各自带底色的 pill，三枚 pill 之间的间距和卡片间距一模一样 ——
 * 于是它在屏幕上读起来就是"三张卡"，首屏凭空多出三个方块。现在合成一根背板、
 * 段与段之间一根 [Ink.Track] 细线：一个视觉单元，回答一个问题。
 *
 * **没数据用 [Tone.Neutral]，画空心圈。** 之前"未连 / -- / 没跑"三格全上琥珀 [Ink.Wait]，
 * 而 Wait 在这套色里是"正在等一个已知会来的东西"，用户看到的是"三处告警"。
 * 没连上和正在等本来就不该一个颜色，形上也分开：实心=有状态，空心=还不知道。
 *
 * **段按权重分宽度、装不下只走省略号，绝不折行。** Row 不换行，非权重的子节点只能按
 * 自身宽度量：411dp（Pixel 口径）上三枚芯片 + 一颗 SOS 刚好塞满，我据此以为没问题；
 * 384dp（华为 Mate60）上余量一负，被挤的那一枚就把字**竖着拆成两列**（真机照片第一条）。
 * 只按一种视口自测，等于没测。
 */
@Composable
fun StatusRail(items: List<RailItem>, modifier: Modifier = Modifier) {
    val railShape = RoundedCornerShape(Round.Pill)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .shadow(Depth.ElevCard, railShape)
            .background(
                androidx.compose.ui.graphics.Brush.verticalGradient(listOf(Depth.SunkTop, Ink.Sunk)),
                railShape,
            )
            .padding(horizontal = Grid.x12, vertical = Grid.x8),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        items.forEachIndexed { i, item ->
            if (i > 0) {
                Box(
                    modifier = Modifier
                        .padding(horizontal = Grid.x12)
                        .width(1.dp)
                        .height(16.dp)
                        .background(Ink.Track),
                )
            }
            Row(
                modifier = Modifier.weight(1f, fill = false),
                horizontalArrangement = Arrangement.spacedBy(Grid.x8),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // 点不缩，标签不缩，缩的只可能是那个"值"—— 它是这行里唯一可推断的信息
                Dot(item.tone)
                Text(
                    item.label,
                    style = Type.Caption.copy(color = Ink.TextHigh, fontWeight = FontWeight.Medium),
                    maxLines = 1,
                )
                item.value?.let {
                    Text(
                        it,
                        style = Type.Caption,
                        color = if (item.tone === Tone.Neutral) Ink.TextLow else item.tone.color,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

data class RailItem(val label: String, val value: String? = null, val tone: Tone)

/**
 * 选择器 chip（场景、权限档这种"选一档"的地方）。
 *
 * **选中用实底 + 深色字，不用"语义色 + 同色字"**。之前那种是 `Sat.copy(alpha=0.22)` 的淡底上
 * 再写一支 `Sat` 的字，算下来只有 **4.43:1**（低于 AA 的 4.5）—— 淡底把自己的字压糊了，
 * 而这类 chip 恰恰是"我现在在哪一档"的唯一线索。实底 Sat 配 [Ink.Deep] 是 7.5:1，
 * 顺带也和 M3 的 filter chip 选中态对上了。
 *
 * 选中态的**底、描边、字色一起淡入淡出**，描边两档都画（1dp 宽度不变）。
 * 换档时若只有底色出现/消失，整排在测量上会跳 1dp，那一排的字会左右轻轻一挪 ——
 * 分段选择器最忌讳的就是"我按的那一枚看起来换了位置"。
 *
 * 12-05 改档（owner「和现成组件不像」）：未选中不再是"一根描边飘在卡底上"，
 * 而是**一枚压暗一档的实心胶囊**（[Ink.Sunk]，比页面底还沉，绝不与卡底争明度阶梯），
 * 描边退到 [Ink.Track]。整排读起来才是"一组可点的控件"，而不是"几段带框的字"。
 * 对比尺子没动：TextHigh 压在 Sunk 上仍过 AA（ContrastLadderTest 那条全组合断言覆盖）。
 */
@Composable
fun Chip(label: String, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit = {}) {
    val shape = RoundedCornerShape(Round.Chip)
    val src = remember { MutableInteractionSource() }
    val reduce = LocalReduceMotion.current
    val spec = Motion.colorSpec(reduce)
    val fill by animateColorAsState(if (selected) Ink.Sat else Ink.Sunk, spec, label = "chipFill")
    val edge by animateColorAsState(if (selected) Ink.Sat else Ink.Track, spec, label = "chipEdge")
    val ink by animateColorAsState(if (selected) Ink.Deep else Ink.TextHigh, spec, label = "chipInk")
    Box(
        modifier = modifier
            .pressScale(src, reduce)
            .clickable(interactionSource = src, indication = null, onClick = onClick)
            // 触摸区 48dp 是硬要求，但**视觉框不必跟着撑到 48dp**：
            // 之前 defaultMinSize(minHeight=48) 把描边画到 48dp，于是"车在哪""下次过境"这种
            // 五个字的问句读起来是三个空箱子 —— Mate 60 那张实拍里就地发问条就是这么崩的。
            // M3 的 filter chip 本来就是小视觉框 + 大触摸区，minimumInteractiveComponentSize
            // 只做测量下限、内容居中，描边回到字本身的高度
            .minimumInteractiveComponentSize()
            // 未选中填的是**比页面底还沉的 Sunk**（见类注释的 12-05 改档）：它比卡底暗一档，
            // 所以既不会"比卡片还抢眼"，也不再是几段带框的字。选中仍是实底，对比度那条不变
            .clip(shape)
            .background(fill, shape)
            .border(1.dp, edge, shape)
            // 涟漪挂在底色之后（见 [pressRipple]）：这一枚自己有实底，挂前面就看不见了
            .pressRipple(src)
            .padding(horizontal = Grid.x12, vertical = Grid.x8),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            style = Type.Caption.copy(
                color = ink,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            ),
        )
    }
}

/**
 * 页面主分段切换条（12-30 owner 拍板「按 A」：台账 reczz28kGMyWeO2d / reczz28raJcpsXCD）。
 *
 * 和 [Chip] 分开：筛选 chip 是"选一档"，分段条是"这一页现在看哪一段"，两者同形就把主次抹平了。
 * 三段等宽、总高 48dp、[Ink.Sunk] 容器底 + 1dp [Ink.Track] 分界；选中态三重编码 =
 * [Ink.Sat] 实底 + [Type.Body] 加粗 + 底部 3dp [Ink.TextHigh] 指示条，未选中 [Ink.TextMid] 常规字重。
 * 整段可点并带 Role.Tab / selected 语义，选中下标由调用方 rememberSaveable 持有（转屏不丢）。
 */
@Composable
fun SectionTabBar(
    items: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(Round.Chip)
    val reduce = LocalReduceMotion.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(48.dp)
            .clip(shape)
            .background(Ink.Sunk, shape),
    ) {
        items.forEachIndexed { i, label ->
            val isSelected = i == selectedIndex
            val src = remember(i) { MutableInteractionSource() }
            val fill by animateColorAsState(
                if (isSelected) Ink.Sat else Color.Transparent,
                Motion.colorSpec(reduce),
                label = "sectionTabFill",
            )
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .pressScale(src, reduce)
                    .clickable(interactionSource = src, indication = null, onClick = { onSelect(i) })
                    .semantics { role = Role.Tab; selected = isSelected }
                    .background(fill)
                    .pressRipple(src),
                contentAlignment = Alignment.Center,
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Text(
                        label,
                        style = Type.Body.copy(
                            color = if (isSelected) Ink.Deep else Ink.TextMid,
                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                        ),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Box(
                        Modifier
                            .size(width = 24.dp, height = 3.dp)
                            .background(if (isSelected) Ink.TextHigh else Color.Transparent, RoundedCornerShape(2.dp)),
                    )
                }
            }
            if (i < items.lastIndex) {
                Box(Modifier.width(1.dp).fillMaxHeight().background(Ink.Track))
            }
        }
    }
}

/** 一排芯片里的一枚：写什么、现在选没选、按下去干什么 */
class ChipSpec(val label: String, val selected: Boolean, val onSelect: () -> Unit)

/**
 * 选一档的芯片带，**每行最多 [perRow] 枚**。
 *
 * 为什么不是 `FlowRow` 让它自己折：这一版 Compose 的 FlowRow 没有 `maxItemsInPerRow`
 * （传了直接编译不过），让它自己折，384dp 上五枚场景就量出 4+1 —— 第五枚一个人掉在第二行。
 * 五选一是**一排控件**，不是列表：掉下来的那一枚会被读成"哦，另外还有一个别的"，
 * 而它明明是同一组的第五个选项。手工分带就是为了让它稳定落成 3+2。
 *
 * 为什么也不是横向滚动那条带：滚动会把最后一枚切掉半截（隐私档那枚「本地留存，仅 SOS 出网」
 * 就是这么被切掉的），而切掉的恰恰是最该看清的一档。
 *
 * 每行的宽度上限按 360dp / 字号 1.3 量过：场景三枚 283dp、权限档三枚 251dp、
 * 隐私档两枚 264dp，都还在 328dp 里 —— 分带不会把字挤成竖排。
 */
@Composable
fun ChipBand(items: List<ChipSpec>, perRow: Int = 3, modifier: Modifier = Modifier) {
    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(Grid.x8)) {
        items.chunked(perRow).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(Grid.x8)) {
                row.forEach { Chip(it.label, selected = it.selected, onClick = it.onSelect) }
            }
        }
    }
}

/**
 * 长说明文字。**默认收起，点标题才展开** —— 上一版把"配对为什么是这三步""为什么不先做自动发现"
 * 这类工程说明直接摊在首页正文里，那是把 changelog 当界面用，也是"信息乱"最实在的来源。
 * 该说的话一句没少，只是不再抢第一屏的注意力。
 */
@Composable
fun CollapsableNote(
    label: String,
    text: String,
    tone: Tone = Tone.Neutral,
    expandedByDefault: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val reduce = LocalReduceMotion.current
    val src = remember { MutableInteractionSource() }
    var open by rememberSaveable(label) { mutableStateOf(expandedByDefault) }
    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .pressScale(src, reduce)
                .clickable(interactionSource = src, indication = null, onClick = { open = !open })
                .pressRipple(src)
                .defaultMinSize(minHeight = 48.dp),
            horizontalArrangement = Arrangement.spacedBy(Grid.x8),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                if (open) MIcons.collapse else MIcons.expand,
                contentDescription = null,
                tint = Ink.TextLow,
                modifier = Modifier.size(14.dp),
            )
            Text(label, style = Type.Caption.copy(color = Ink.Sat))
        }
        AnimatedVisibility(visible = open, enter = Motion.expandIn(reduce), exit = Motion.expandOut(reduce)) {
            Text(
                text,
                style = Type.Caption,
                color = if (tone === Tone.Neutral) Ink.TextLow else tone.color,
                modifier = Modifier.padding(top = Grid.x8),
            )
        }
    }
}

/** 语义图标底座。**图标只当"这张卡讲什么"用，不当装饰**（§5.2 第 4 条） */
@Composable
fun IconBadge(icon: ImageVector, tint: Color, modifier: Modifier = Modifier, size: Int = 36) {
    Box(
        modifier = modifier
            .size(size.dp)
            .background(tint.copy(alpha = Ink.TINT), RoundedCornerShape(Grid.x8)),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size((size - 14).dp))
    }
}

/**
 * 语义点。§5.2 第 4 条：形要有语义，所以这个点只用来标状态，不当装饰。
 * **[Tone.Neutral] 画空心圈**：实心=系统知道现在是什么状态，空心=还不知道。
 * 上一版"没连上"和"正在等"都是实心黄点，用户读到的是三处故障。
 */
@Composable
fun Dot(tone: Tone, modifier: Modifier = Modifier) {
    val reduce = LocalReduceMotion.current
    val c by animateColorAsState(tone.color, Motion.colorSpec(reduce), label = "dot")
    if (tone === Tone.Neutral) {
        Box(
            modifier = modifier
                .size(Grid.x8)
                .border(1.5.dp, Ink.TextLow, CircleShape),
        )
    } else {
        Box(
            modifier = modifier
                .size(Grid.x8)
                .background(c, CircleShape),
        )
    }
}

/**
 * 「示意数据」标。**必须一直挂着，但它可以很轻** ——
 * 之前它是一枚带底的 12.5sp 琥珀砖，一页出现三次，比它标注的数字还抢眼，
 * "诚实标注"这条要求反过来变成了噪声。现在去掉底色、降到 11sp，只留一颗点：
 * 读得见，但不抢。文字一个字没减，"未接真源"这半句恰恰是最要紧的那半。
 */
@Composable
fun MockChip() {
    Row(
        horizontalArrangement = Arrangement.spacedBy(Grid.x4),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(modifier = Modifier.size(5.dp).background(Ink.Wait, CircleShape))
        Text(
            "示意数据 · 未接真源",
            style = Type.Overline.copy(color = Ink.Wait, letterSpacing = 0.2.sp, lineHeight = 14.sp),
        )
    }
}

/**
 * 右上角问号浮窗（评审 #2 12-11：像"这个功能是啥意思"这类**旁观者视角的说明文字**
 * 不许再常驻卡里，全部收进浮窗 —— 用户想知道的时候点一下才看）。
 * 用法：[CardTitle] 的 trailing 槽里放它，或标题行旁任意位置。点开后弹一层对话框，
 * 关闭路径只有"点外面/点知道了"，不引入新页面。
 */
@Composable
fun HelpTip(title: String, body: String) {
    var open by rememberSaveable { mutableStateOf(false) }
    IconButton(onClick = { open = true }, modifier = Modifier.size(48.dp)) {
        Icon(
            MIcons.help,            contentDescription = "什么是$title",
            tint = Ink.TextMid,
            modifier = Modifier.size(20.dp),
        )
    }
    if (open) {
        AlertDialog(
            onDismissRequest = { open = false },
            title = { Text(title, color = Ink.TextHigh) },
            text = { Text(body, color = Ink.TextMid) },
            confirmButton = { TextButton(onClick = { open = false }) { Text("知道了", color = Ink.Sat) } },
            containerColor = Ink.Card,
        )
    }
}

/**
 * 确认类动作的一下触觉反馈（ui-ux-pro-max UX #27：确认/重要动作用、别滥用）。
 * 目前只挂在三类地方：SOS 布防的分段、守护类开关（哨兵/围栏/守护服务）落下的那一刻、
 * 圆屏连上的那一下。导航、翻页、勾选一律不震 —— 满屏都在震等于没有反馈。
 */
@Composable
fun rememberConfirmHaptic(): () -> Unit {
    val haptics = LocalHapticFeedback.current
    return remember(haptics) { { haptics.performHapticFeedback(HapticFeedbackType.LongPress) } }
}

/** 告警/状态突变要被读出来（UX #44：错误不能只靠颜色）。挂在状态文本的容器上 */
fun Modifier.announceChange(): Modifier = semantics { liveRegion = LiveRegionMode.Polite }

/**
 * 一颗"它还活着"的点。**只在 [LocalLiveMotion] 开着时呼吸**（真机开、单测关，理由见 [CarpetTheme]），
 * 且减动效时彻底静止 —— 呼吸表达的是"进程在跑"，系统关了动画的用户不需要这个信号，
 * 那一句文案（"守护运行中"）本身已经把事实说完了。
 *
 * 只给**持续为真**的状态用（守护在跑、链路在连）。一次性反馈不挂它：
 * 一颗不会停的点会让人以为还有东西在加载。
 */
@Composable
fun LiveDot(tone: Tone = Tone.Ok, modifier: Modifier = Modifier) {
    val base = tone.color
    val dot = modifier.size(7.dp)
    // 呼吸这条**只在真机且系统动画开着时创建**。rememberInfiniteTransition 一旦建起来就永远在打帧，
    // 会把 Robolectric 的 waitForIdle 钉死（这正是 [LocalLiveMotion] 存在的理由），所以它必须在分支里，
    // 不能"建了但不播"
    if (LocalLiveMotion.current && !LocalReduceMotion.current) {
        val trans = rememberInfiniteTransition(label = "live")
        val breath by trans.animateFloat(
            initialValue = 1f,
            targetValue = 0.42f,
            animationSpec = infiniteRepeatable(
                animation = tween(1100, easing = CubicBezierEasing(0.4f, 0f, 0.6f, 1f)),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "liveAlpha",
        )
        Box(dot.graphicsLayer { alpha = breath }.background(base, CircleShape))
    } else {
        Box(dot.background(base, CircleShape))
    }
}

/** 状态徽标。文案由调用方给，颜色只从 Tone 里取 */
@Composable
fun Badge(text: String, tone: Tone) {
    Box(
        modifier = Modifier
            .background(tone.color.copy(alpha = Ink.TINT), RoundedCornerShape(Round.Chip))
            .padding(horizontal = Grid.x8, vertical = Grid.x4),
    ) {
        Text(text, style = Type.Caption.copy(color = tone.color, fontWeight = FontWeight.SemiBold))
    }
}

/**
 * 卡片标题。**18sp 的 [Type.Title] 是这一版新增的那一档** ——
 * 上一版标题借用 15sp 正文加粗，和正文只差字重，扫读时抓不到锚点。
 */
@Composable
fun CardTitle(
    text: String,
    trailing: String? = null,
    trailingAction: (() -> Unit)? = null,
    icon: ImageVector? = null,
    tone: Tone = Tone.Neutral,
    trailingLive: Boolean = false,
    /** 12-30 HelpTip 统一挂槽：问号浮窗一律走这里，不再在标题行外另起 Row */
    trailingIcon: (@Composable () -> Unit)? = null,
) {
    val src = remember { MutableInteractionSource() }
    val reduce = LocalReduceMotion.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(Grid.x8),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            icon?.let {
                Icon(
                    it,
                    contentDescription = null,
                    tint = if (tone === Tone.Neutral) Ink.TextMid else tone.color,
                    modifier = Modifier.size(18.dp),
                )
            }
            Text(text, style = Type.Title)
        }
        if (trailing != null || trailingIcon != null) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(Grid.x4),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                trailing?.let { t ->
                    // 同一个槽位里，"状态"和"能按的动作"必须长得不一样：
                    // 之前"记一次车位"和"熄火停车"都是灰字，用户只能靠试才知道哪个能按。
                    // 动作那一只 clickable 写在 padding 外面，撑出来的空白也算触摸区（48dp 下限）
                    if (trailingAction == null) {
                        Row(horizontalArrangement = Arrangement.spacedBy(Grid.x8), verticalAlignment = Alignment.CenterVertically) {
                            // 那颗呼吸点只替"这一行是活的"作证，文案本身仍然把状态说全 ——
                            // 关掉动画的机器上它不出现，那句话也就不会失去含义
                            if (trailingLive) LiveDot()
                            Text(t, style = Type.Caption, color = Ink.TextLow)
                        }
                    } else Box(
                        modifier = Modifier
                            .pressScale(src, reduce)
                            .clickable(interactionSource = src, indication = null, onClick = trailingAction)
                            .pressRipple(src)
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(t, style = Type.Caption, color = Ink.Sat, modifier = Modifier.padding(horizontal = Grid.x4))
                    }
                }
                trailingIcon?.invoke()
            }
        }
    }
}

/**
 * 首屏那一个主问题的大数字块。**[Display] 一屏只许出现一次**（唯一例外是 SOS 倒计时环，
 * 它出事时才出现，那时全页重心本来就该在它身上）。
 * 上一版"圆屏 0 台在线"和"对话"各摆了一个大字号块，两个重心等于没有重心。
 *
 * **只允许给真数据用** —— 桩数据不配有这个字号，它就该待在带「示意数据」徽标的小字行里。
 */
@Composable
fun HeroStat(
    icon: ImageVector,
    value: String,
    unit: String? = null,
    caption: String,
    tone: Tone = Tone.Neutral,
    display: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val reduce = LocalReduceMotion.current
    val color = if (tone === Tone.Neutral) Ink.TextHigh else tone.color
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Grid.x16),
    ) {
        IconBadge(icon, color, size = if (display) 52 else 44)
        Column(verticalArrangement = Arrangement.spacedBy(Grid.x4)) {
            Row(
                verticalAlignment = Alignment.Bottom,
                horizontalArrangement = Arrangement.spacedBy(Grid.x4),
            ) {
                AnimatedContent(targetState = value, transitionSpec = { Motion.slideForward(true, reduce) }, label = "hero") { t ->
                    Text(t, style = (if (display) Type.Display else Type.Hero).copy(color = color))
                }
                unit?.let { Text(it, style = Type.Body, color = Ink.TextMid) }
            }
            Text(caption, style = Type.Caption)
        }
    }
}

/** 一行"标签 — 值"。缺数据传 null，这里画「没拿到」而不是 0 —— 0 是个看起来像事实的谎。
 *  [warming] 是另一件事：源头已接、第一条还没回来，画灰条不画杠。
 *
 *  值换了走 [Motion.valueSwap]（淡 + 1/3 行高）：**跳变要看得见**，否则用户分不清
 *  "它自己变了"和"我刚才没看"。位移压在三分之一行高，一行值抖一下不该把整页带着晃。 */
@Composable
fun ValueRow(
    label: String,
    value: String?,
    tone: Tone = Tone.Neutral,
    mono: Boolean = false,
    warming: Boolean = false,
) {
    val reduce = LocalReduceMotion.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        // 标签 12.5、值 15：行高统一到值的 21，两个字号才落在同一条基线带上。
        // 行距交给卡片的 Column 管，这里不再自己加 padding
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = Type.Caption.copy(lineHeight = 21.sp), modifier = Modifier.padding(end = Grid.x12))
        if (warming) {
            if (LocalLiveMotion.current) {
                androidx.compose.material3.ContainedLoadingIndicator(
                    modifier = Modifier.size(20.dp),
                    containerColor = Color.Transparent,
                    indicatorColor = Ink.TextMid,
                )
            } else {
                SkeletonBar(width = 56.dp)
            }
        }
        else AnimatedContent(targetState = value, transitionSpec = { Motion.valueSwap(reduce) }, label = "value") { v ->
            Text(
                v ?: NoValue,
                // 等宽只换字体、不掉字号：值比标签小一档会被读成"这行不重要"，而它恰恰是这行的答案
                style = if (mono) Type.Body.copy(fontFamily = FontFamily.Monospace) else Type.Body,
                color = when {
                    v == null -> Ink.TextLow
                    tone !== Tone.Neutral -> tone.color
                    else -> Ink.TextHigh
                },
            )
        }
    }
}

/**
 * 倒计时环。**圆环 = 剩余**（§5.2 第 4 条）。
 * fraction 是"还剩多少"，不是"已经过了多少" —— 反过来会让人以为窗口在变大。
 *
 * **这个环只留给"整圈就是全部"的场景**（SOS 那三秒：0→100% 每一步都对应一个动作）。
 * 过境倒计时原来是画在它上面的，12 分钟的视野里"还剩 9 分"只有 6% 的弧，
 * 真机照片里那根细绿弧看着像仪表坏了 —— 已改到 [PassWindowCard] 的时间条上。
 *
 * **中间那串数字一行装得下才算数**：原来是 [Type.Hero]（24sp 比例字体）写"9 分 21 秒"，
 * 104dp 的圆里量不到那么宽，于是折成两行、孤零零一个"秒"字压在环的描边上（真机照片第二条）。
 * 现在换成 [Type.Numeric]（等宽、1Hz 跳秒不抖行）+ maxLines=1 硬约束：
 * 装不下宁可裁，绝不让它拆行把卡撑歪。
 */
@Composable
fun CountdownRing(
    fraction: Float,
    center: String,
    tone: Tone,
    modifier: Modifier = Modifier,
    sub: String? = null,
) {
    val reduce = LocalReduceMotion.current
    // 1Hz 的跳变直接画会一格一格地抖，动一下眼睛才读得出"在倒计时"而不是"数字变了"
    val f by animateFloatAsState(fraction.coerceIn(0f, 1f), Motion.tweenSpec(reduce), label = "ring")
    val c by animateColorAsState(tone.color, Motion.colorSpec(reduce), label = "ringColor")
    Box(modifier = modifier.size(104.dp), contentAlignment = Alignment.Center) {
        Canvas(modifier = Modifier.matchParentSize()) {
            val track = Stroke(width = 6.dp.toPx(), cap = StrokeCap.Round)
            // 画在包围盒内侧：半径减一个线宽，否则圆环会被裁掉一边
            val box = Size(size.minDimension - track.width * 2f, size.minDimension - track.width * 2f)
            val origin = Offset((size.width - box.width) / 2f, (size.height - box.height) / 2f)
            drawArc(
                color = Ink.Track,
                startAngle = -90f,
                sweepAngle = 360f,
                useCenter = false,
                topLeft = origin,
                size = box,
                style = track,
            )
            if (f > 0f) {
                drawArc(
                    color = c,
                    startAngle = -90f,
                    sweepAngle = 360f * f,
                    useCenter = false,
                    topLeft = origin,
                    size = box,
                    style = track,
                )
            }
        }
        // 内径 = 104 - 2×(线宽 6 + 留白 6) ≈ 76dp：给这串数字的实际可用宽度就是这个数，
        // "9:21" 四个等宽字符 24sp 约 58dp，留得下；再长就会被裁，所以调用方给的是钟表写法
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(Grid.x4),
        ) {
            Text(
                center,
                style = Type.Numeric.copy(color = c),
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Clip,
            )
            sub?.let {
                Text(
                    it,
                    style = Type.Caption,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.width(88.dp),
                )
            }
        }
    }
}

/**
 * 朝向指引。**点 = 该把天线/车头朝哪边**，正北 0° 顺时针（aim_az 的口径）。
 *
 * 指针**从 hub 往外画，不穿过圆心**：上一版是从圆心拉一条 4dp 粗的线到边上，
 * 而中间那枚 "N45°" 正好钉在圆心上 —— 真机照片里那条线把自家标签切成两半，
 * 这张卡最要紧的两个信息（方向、度数）互相盖住了。现在圆心让给文字，指针只做指针。
 *
 * 尺寸从 72dp 降到 56dp：它旁边已经写了"朝 45°（东北）"，一个 56dp 的盘足够说明方位，
 * 再大就是抢整张卡的注意力。
 */
@Composable
fun AimDial(azimuthDeg: Double, tone: Tone = Tone.Sat, modifier: Modifier = Modifier) {
    val c = if (tone === Tone.Neutral) Ink.TextMid else tone.color
    Box(modifier = modifier.size(56.dp), contentAlignment = Alignment.Center) {
        Canvas(modifier = Modifier.matchParentSize()) {
            val hub = Offset(size.width / 2f, size.height / 2f)
            val r = size.minDimension / 2f - 5.dp.toPx()
            drawCircle(color = Ink.Track, radius = r, center = hub, style = Stroke(width = 2.dp.toPx()))
            // 正北那根刻度：没有它，"盘上那根线"和"北偏东 45°"之间要靠用户自己推
            drawLine(
                color = Ink.Outline,
                start = Offset(hub.x, hub.y - r),
                end = Offset(hub.x, hub.y - r + 5.dp.toPx()),
                strokeWidth = 2.dp.toPx(),
                cap = StrokeCap.Round,
            )
            val a = Math.toRadians(azimuthDeg - 90.0).toFloat()
            val ux = cos(a)
            val uy = sin(a)
            // 从 0.34r 起画：圆心那格留给标签，指针尾部不越过去
            drawLine(
                color = c,
                start = Offset(hub.x + r * 0.34f * ux, hub.y + r * 0.34f * uy),
                end = Offset(hub.x + r * ux, hub.y + r * uy),
                strokeWidth = 3.5.dp.toPx(),
                cap = StrokeCap.Round,
            )
        }
        Text(
            "${azimuthDeg.toInt()}°",
            style = Type.Caption.copy(color = c, fontWeight = FontWeight.SemiBold),
            maxLines = 1,
        )
    }
}

/**
 * 进度条（固件升级用，屏上那排按钮的禁用态看它）。
 * 自己画，不用 Material 的 LinearProgressIndicator：它在 M3 各版本里签名动过，
 * 为一个条把自己绑死在某个 BOM 版本上不划算。
 */
@Composable
fun ProgressBar(fraction: Float, tone: Tone = Tone.Wait, modifier: Modifier = Modifier) {
    val reduce = LocalReduceMotion.current
    val f by animateFloatAsState(fraction.coerceIn(0f, 1f), Motion.tweenSpec(reduce), label = "bar")
    val c by animateColorAsState(tone.color, Motion.colorSpec(reduce), label = "barColor")
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(Grid.x8)
            .background(Ink.Track, CircleShape),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth(f)
                .height(Grid.x8)
                .background(c, CircleShape),
        )
    }
}

/**
 * 占比分段条。**加起来是 100% 的几项，画一根分段条，不画几根独立进度条** ——
 * 能耗那张卡原来就是三根：驱动 78% 一根、空调 14% 一根、待机 8% 一根，
 * 后两根在截图里看着像画坏了的空槽，而且三根条并不能让人读出"这是一整体被分成三份"。
 */
@Composable
fun StackedBar(parts: List<Pair<Int, Color>>, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(Grid.x8)
            .clip(CircleShape),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        parts.forEach { (v, c) ->
            if (v > 0) Box(modifier = Modifier.weight(v.toFloat()).fillMaxHeight().background(c))
        }
    }
}

/** 分段条的图例：一颗点 + 名字 + 数。点和条上的颜色一一对应，不另设第二套色 */
@Composable
fun LegendDot(color: Color, label: String, value: String, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(Grid.x4),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(modifier = Modifier.size(6.dp).background(color, CircleShape))
        Text("$label $value", style = Type.Caption, color = Ink.TextMid)
    }
}

/** 纵向占位。层级现在主要靠留白承担，所以这里给一个显式的名字，别处再写 24.dp 就该被问为什么 */
@Composable
fun Gap(size: Int = 16) {
    Spacer(modifier = Modifier.height(size.dp))
}

/** 旧的组标题。V1.10 起改成 [SectionHead]，这里保留是为了让还没改完的卡片不至于编译不过 */
@Composable
fun SectionLabel(text: String, modifier: Modifier = Modifier) {
    Text(text.uppercase(), style = Type.Overline, modifier = modifier.padding(top = Grid.x4))
}
