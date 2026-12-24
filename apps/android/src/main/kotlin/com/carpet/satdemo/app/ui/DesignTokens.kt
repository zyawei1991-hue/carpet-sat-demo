package com.carpet.satdemo.app.ui

import androidx.compose.foundation.IndicationNodeFactory
import androidx.compose.foundation.LocalIndication
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * §5.2 设计语言的代码化。**V1.10 这一版是按算出来的数字重做的，不是审美微调。**
 *
 * 上一版"乱"的三条成因全部可以量化（`tools/contrast_ladder.py` 算 WCAG 对比度，
 * 结论由 `ContrastLadderTest` 钉住，谁改色号谁就得先过这条尺子）：
 *
 *  1. **相邻底色只有 1.09:1 / 1.14:1**。深黑底下这个差肉眼读不出来，
 *     于是"卡片"和"卡里的块"看着是同一层，六张卡糊成一堵墙。现在页面→卡拉开到 **1.33:1**，
 *     并且**一屏最多用三层**（页面 / 卡 / 强调卡），层级一多就又回到猜。
 *  2. **说明文字 `TextLow` 在卡底上 3.77:1、告警红 3.75:1**，都低于 WCAG AA 正文的 4.5:1 ——
 *     而这两支颜色承担的恰恰是"下一步该干什么"。现在所有文字色在所有底色上都 **≥4.5**。
 *  3. 卡片标题与正文**同为 15sp**，层级只剩字重。现在补了 18sp 的 [Type.Title] 和 11sp 的
 *     [Type.Overline]，阶梯固定成 11 / 12.5 / 15 / 18 / 24 / 34（比值稳定在 1.2 上下）。
 *
 * 还有一条纪律上的更正：**允许描边了**。上一版写的是"不靠描边和阴影"，等于把层级全压在明度差上，
 * 而明度差在深色下天然拉不开 —— 那条原则本身把自己绑死在走不通的路上。现在结构靠
 * **明度阶梯 + 强调卡的一根描边**，语义仍然只靠颜色（§5.2 第 2 条没变：彩色只表达状态，不做装饰）。
 */
object Ink {
    /** 窗口底（V2 曜黑：比 V1.10 再压深一档，让玻璃卡和发光有处着力） */
    val Deep = Color(0xFF05070B)

    /** 分组背板：比窗口底略亮，专门用来"托"一组行，本身不当卡片读 */
    val Sunk = Color(0xFF0A0F16)

    /** 普通卡底（V2 曜黑：带透明度的玻璃片，下层内容从卡底微微透出；对 Deep 1.26:1 过"浮起来"下限） */
    val Card = Color(0xCC1A2230)

    /** 强调卡底 / 输入框底。一屏只允许极少数块用到（同玻璃档；对 Card 1.17:1） */
    val Raise = Color(0xCC232E40)

    /** 轨道、进度槽、分隔线这类结构灰，不参与语义色 */
    val Track = Color(0xFF2A3648)

    /** 描边（V2 曜黑：所有卡一律细描边，强调卡另加高光，见 [Depth.EdgeTop]） */
    val Outline = Color(0xFF37455C)

    val TextHigh = Color(0xFFF2F6FB)

    /** 次要文字、值的本色 */
    val TextMid = Color(0xFFA9B6C6)

    /** 说明文字。在卡底和强调卡底上都必须过 4.5:1（V2 实算 Raise 上 4.65:1；B 稿 CSS 的 #5D6B7E 只有 3.2，过不了尺子，实装提亮一档） */
    val TextLow = Color(0xFF8A98AB)

    /** 绿=正常 */
    val Ok = Color(0xFF3FB950)

    /** 黄=等待 */
    val Wait = Color(0xFFE3B341)

    /** 红=SOS / 告警。只有真出事才允许用它 */
    val Alert = Color(0xFFFF6B63)

    /** 青=卫星链路，同时也是唯一的动作色（V2 曜黑：从卫星蓝 #58A6FF 换成电光青 #22D3EE，卡底上 9.2:1） */
    val Sat = Color(0xFF22D3EE)

    /**
     * 语义色的"淡底"系数（徽标、图标座）。**统一走这一个数**，
     * 不许各处手写 alpha —— 手写的那些从来没算过对比度。
     */
    const val TINT = 0.16f
}

/**
 * 承托层（在 V1.10 明度阶梯之上加的一档，阶梯值和 ContrastLadderTest 的尺子一条没动）。
 *
 * 上一版缺的不是层级，是**材质**：每一档底都是平铺纯色、一根阴影没有，
 * 叠在一起读起来是"从页面上抠出来的色块"，而不是"摆在页面上的东西"。
 * 这一层给每档底配一个**受光的渐变顶**和一枚**投影**，让明度阶梯读得出纵深。
 *
 * 渐变顶受同一条尺子约束：最暗的正文 `TextLow` 压在最高的那两档上仍过 WCAG AA ——
 * CardTop 上 5.16:1、RaiseTop 上 4.59:1（按 WCAG 相对亮度实算，不是估的）。
 * 所以每档只抬 4~5 级明度；想再亮，先重算这条，别让字先糊掉。
 *
 * 这里禁止 `.copy(alpha=…)`（那是 [Ink.TINT] 单数纪律的地盘）；需要半透明底片的
 * 调用方（发光、染色投影）在自己的文件里写，别把规则带进这张表。
 */
object Depth {
    /** 普通卡底的渐变顶（压在 [Ink.Card] 上；V2 曜黑同玻璃档，只抬 4 级明度） */
    val CardTop = Color(0xCC1E2939)

    /** 强调卡底的渐变顶（压在 [Ink.Raise] 上） */
    val RaiseTop = Color(0xCC283349)

    /** 分组背板的渐变顶（压在 [Ink.Sunk] 上） */
    val SunkTop = Color(0xFF0F1622)

    /** 强调卡描边的上端高光（V2 曜黑：高光走青，与动作色同源） */
    val EdgeTop = Color(0xFF3FC9E0)

    /** 底栏玻璃（V2 曜黑：栏体半透明，滚动内容从底下透出） */
    val Bar = Color(0xE60A0F16)
    val BarTop = Color(0xEE0E1420)

    /** 卡左缘那根强调竖条（B 稿骨架：2dp 青条立在卡左，全站卡片同一根） */
    val GlowBar = Color(0x6622D3EE)

    /** 分档投影。深色底上影子本来就弱，这一档的作用是"边缘断得开"，不是写实光影。
     *  12-05 整体加了一档（2/8 → 3/12）：卡片圆角放大之后，原来的薄影撑不住新的厚度，
     *  强调卡和页面之间又糊回一层 */
    val ElevGroup = 0.dp
    val ElevCard = 6.dp
    val ElevRaised = 12.dp
    val ElevBar = 10.dp
    val ElevDial = 14.dp

    /** SOS 钮开通后那一圈红辉。满屏只有这一颗允许发光：红=出事 的语义全押在它身上 */
    val SosGlow = Color(0x59FF6B63)
}

/** 语义色 + 它的说法。UI 上不许绕开这张表自己挑颜色 */
enum class Tone(val color: Color, val label: String) {
    Ok(Ink.Ok, "正常"),
    Wait(Ink.Wait, "等待"),
    Alert(Ink.Alert, "告警"),
    Sat(Ink.Sat, "卫星链路"),
    Neutral(Ink.TextMid, "—"),
    ;

    companion object {
        fun of(ok: Boolean, wait: Boolean = false): Tone = if (ok) Ok else if (wait) Wait else Alert
    }
}

/**
 * 间距。**留白是这一版主要的层级手段**，所以按用途分档、不许混用：
 * [Page] 页面左右留白，[Group] 组与组，[Card] 卡与卡，[Inner] 卡内行与行，[Pad] 卡内边距。
 * 上一版这些位置全是 16，组和卡读起来是同一层 —— 那正是"一摞同权重方块"的来源。
 */
object Grid {
    val x4: Dp = 4.dp
    val x8: Dp = 8.dp
    val x12: Dp = 12.dp
    val x16: Dp = 16.dp
    val x24: Dp = 24.dp
    val x32: Dp = 32.dp

    val Page = 16.dp
    val Group = 28.dp
    val Card = 14.dp
    val Inner = 10.dp
    val Pad = 18.dp
}

/**
 * 圆角分两档就够：普通卡 24、强调卡 32。行内元素 12。再多一档就又成噪声。
 * 12-05 整档放大过一次（20/26/8 → 24/32/12）：owner 反馈"和网页上看到的组件不像"，
 * 差的最实在的一档就是曲率 —— 现成 Web 组件库的卡片几乎都在 20~32 这个区间，
 * 而 8dp 的 chip 在 24dp 的卡里读起来是"贴了块方角胶带"。
 */
object Round {
    /** V2 曜黑骨架：卡 18、强调卡 24（从 V1.10 的 24/32 收紧一档，玻璃片收得更利落） */
    val Card = 18.dp
    val Hero = 24.dp
    val Chip = 14.dp

    /** 顶部状态条那种胶囊：圆角等于半个高，它才读得出是"一枚状态"而不是一块方格 */
    val Pill = 20.dp
}

/**
 * 字号阶梯。**[Display] 一屏最多一个** —— 上一版给"圆屏"和"对话"两个主区各摆了一个 34sp 的数，
 * 两个重心等于没有重心，这也是"一眼看不出主次"最直接的一条。
 * 数字（连接几台、还剩几秒）用 [Hero]/[Numeric]，[Display] 只留给屏上那一个主问题。
 */
object Type {
    /** 组标题：小字 + 加字距 + 中灰，负责快速扫读时的锚点 */
    val Overline = TextStyle(
        fontSize = 11.sp,
        lineHeight = 14.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 1.1.sp,
        color = Ink.TextMid,
    )
    val Display = TextStyle(
        fontSize = 34.sp,
        lineHeight = 38.sp,
        fontWeight = FontWeight.SemiBold,
        color = Ink.TextHigh,
    )
    val Hero = TextStyle(
        fontSize = 24.sp,
        lineHeight = 30.sp,
        fontWeight = FontWeight.SemiBold,
        color = Ink.TextHigh,
    )

    /** 等宽只给数字：1Hz 刷新的秒数用比例字体会抖行 */
    val Numeric = TextStyle(
        fontSize = 24.sp,
        lineHeight = 28.sp,
        fontWeight = FontWeight.SemiBold,
        fontFamily = FontFamily.Monospace,
        color = Ink.TextHigh,
    )

    /** 卡片标题。比正文大 3sp、重一档，V2 曜黑加半格字距（标题是每屏最先被读到的字） */
    val Title = TextStyle(
        fontSize = 18.sp,
        lineHeight = 24.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 0.5.sp,
        color = Ink.TextHigh,
    )
    val Body = TextStyle(
        fontSize = 15.sp,
        lineHeight = 21.sp,
        fontWeight = FontWeight.Normal,
        color = Ink.TextHigh,
    )
    val Caption = TextStyle(
        fontSize = 12.5.sp,
        lineHeight = 17.sp,
        fontWeight = FontWeight.Normal,
        color = Ink.TextMid,
    )

    /** 线路原文、坐标这类东西必须等宽，否则一位小数错位会被读成数字变了 */
    val Mono = TextStyle(
        fontSize = 12.5.sp,
        lineHeight = 17.sp,
        fontWeight = FontWeight.Normal,
        fontFamily = FontFamily.Monospace,
        color = Ink.TextMid,
    )
}

/**
 * 按压反馈的颜色。
 *
 * Material 3 的默认 ripple 取 `colorScheme.primary`，而这套色板的主色是卫星青 ——
 * 于是每一次点按都在溅一下强调色，全站几十处。强调色只该出现在**数据、状态、以及那一颗主按钮**上，
 * 出现满屏就等于哪儿都没有重点（taste-skill app-screens §13）。
 * 换成一档很淡的白：它的作用是"我按到了"，不是"这是什么品牌"。
 */
// Compose 1.13 把 RippleTheme 升成了 ERROR 弃用（新 ripple 走 IndicationNodeFactory，性能更好）。
// 语义照旧：很淡的白=「我按到了」，不是品牌色。新 API 的强度直接由颜色 alpha 表达
internal val InkRipple: IndicationNodeFactory = ripple(color = Color.White.copy(alpha = 0.12f))

/**
 * @param liveMotion **循环类动效的总闸**（呼吸、微光、待机的缓慢起伏）。
 * 只有 [MainActivity] 传 true；单测里保持默认 false。
 * 这不是偷懒：`rememberInfiniteTransition` 这类无限动画会让 Compose 测试的 `waitForIdle()`
 * 永远不空闲，几十个截图测试会一起挂住。所以无限动画在真机跑、在单测里关，
 * 单测产出的截图仍是动效的**终态**（该在的位置、该亮的颜色都在），只是没有循环。
 * 一次性动效（入场、按压、切换、数值过渡）不吃这个闸，它们在单测里也跑完。
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun CarpetTheme(liveMotion: Boolean = false, content: @Composable () -> Unit) {
    // 系统的"移除动画"在这里进 CompositionLocal，只有这一处读设置。
    // Material 的规定：减动效是把位移和尺寸收掉，淡入和变色留着 —— 那是"我按到了"的证据
    val reduceMotion = systemReduceMotion()
    // 只借 Material 3 的深色装配（ripple、控件底色走 surface），
    // 语义色不让它动态取：主色板跟着手机壁纸变，"红"就不再只等于出事了（§5.2 第 2 条）
    CompositionLocalProvider(LocalReduceMotion provides reduceMotion, LocalLiveMotion provides liveMotion) {
        // ripple 的接管必须写在 MaterialTheme **里面**：它自己会再 provide 一枚
        // MaterialRippleTheme（默认色就是 colorScheme.primary），写在外面直接被它盖掉。
        // 这条由 FeedbackStatesRenderTest 钉住 —— 那种"看着改了、其实没生效"的改动没人会再看第二遍
        // M3 Expressive：MotionScheme.expressive 给所有 M3 组件上弹簧动效（空间弹簧 + 效果弹簧）。
        // 色板/字阶/形状仍走上面的 Ink/Round/Type —— Expressive 只接管"怎么动"，不接管"长什么样"
        MaterialExpressiveTheme(
            motionScheme = MotionScheme.expressive(),
            colorScheme = darkColorScheme(
                primary = Ink.Sat,
                onPrimary = Color(0xFF061018),
                secondary = Ink.Sat,
                background = Ink.Deep,
                surface = Ink.Card,
                surfaceVariant = Ink.Raise,
                outline = Ink.Outline,
                onBackground = Ink.TextHigh,
                onSurface = Ink.TextHigh,
                onSurfaceVariant = Ink.TextMid,
                error = Ink.Alert,
            ),
        ) {
            CompositionLocalProvider(LocalIndication provides InkRipple) { content() }
        }
    }
}
