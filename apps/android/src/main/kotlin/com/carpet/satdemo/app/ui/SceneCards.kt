package com.carpet.satdemo.app.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.carpet.satdemo.app.AppRuntime
import com.carpet.satdemo.app.MaintStore
import com.carpet.satdemo.app.ScreenOtaStore
import com.carpet.satdemo.core.screen.OtaFailReason
import com.carpet.satdemo.core.screen.OtaPhase
import com.carpet.satdemo.core.ai.TurnFrom
import com.carpet.satdemo.core.ai.TurnScene
import com.carpet.satdemo.core.ai.Domain
import com.carpet.satdemo.core.memory.FullTurn
import com.carpet.satdemo.core.memory.Speaker
import com.carpet.satdemo.core.memory.MemoryEntry
import com.carpet.satdemo.core.memory.MemoryKind
import com.carpet.satdemo.core.memory.SummaryCompressor
import com.carpet.satdemo.core.devices.Device
import com.carpet.satdemo.core.devices.DeviceKind
import com.carpet.satdemo.core.devices.DeviceLink
import com.carpet.satdemo.core.maint.Severity
import com.carpet.satdemo.core.maint.Suggestion
import com.carpet.satdemo.core.maint.WorkOrderCodec
import com.carpet.satdemo.core.vehicle.ReadingBoard
import com.carpet.satdemo.core.vehicle.ReadingKey
import com.carpet.satdemo.core.vehicle.TIRE_KEYS
import com.carpet.satdemo.core.vehicle.ValueSource
import com.carpet.satdemo.core.devices.Tone as CoreTone
import com.carpet.satdemo.core.screen.ScreenLinkServer
import kotlin.math.roundToInt

/**
 * 用车养车 / 亲子 / 健康 / 分身 四个场景包的卡片。
 *
 * **这一整份文件里的数字都不是测出来的**，是场景壳的占位。之所以现在就画出来：
 * 前装车到底开放哪些数据还没定（§9 的外部依赖），而"卡片长什么样、要哪几个字段"
 * 是我们可以先定下来的东西 —— 等答复的时候改的是取数，不是版式。
 *
 * 改的就是取数 —— 这是字面意思。车辆那几张卡现在读的是 [CardScope.board] 那一帧读数，
 * 每条目带着它自己的来源档，「示意」那个标是读数自己说出来的（[InkCard.mock]），
 * 不是卡片画上去的。接上 OBD/TPMS 那天，桩自己消失，版式一行不动。
 */

@Composable
fun VehicleStatusCard(s: CardScope) {
    /**
     * 手填信号在**这一层**订阅，不是只在下面那段折叠里读。
     *
     * 上面那几行数值是这里算出来的，而 `maint` 那份读数快照是同步 getter（不是 flow）——
     * 只在子段里 `collectAsState` 的话，填完一个数只有子段重组，「累计里程」那行还停在桩值上。
     * 第一轮 Robolectric 实拍就是红在那：点「满箱」之后屏上没有「满箱 · 你填的」。
     */
    val manualTick = s.app.maint.manualTick.collectAsState().value
    val b = s.board()
    val parked = s.status.snapshot?.sentinel?.armed == true
    val keys = listOf(ReadingKey.RangeKm, ReadingKey.FuelFraction, ReadingKey.OdometerKm) + TIRE_KEYS
    // 打不打标由这一组读数的来源决定：掺了桩就标，全真就自己把标摘掉
    InkCard(icon = MIcons.vehicle, mock = b.badge(keys) != null) {
        // 评审 #3：标题行原来挂着「示意」说明（旧文案"示意数据 · 未接真源"嫌长），
        // 现在按 owner 原话收成两个字 —— 是示意数据就直说"示意数据"，来源细节留在 MockChip 顶部说明里
        CardTitle(
            "整车状态",
            trailing = if (parked) "哨兵布防中" else if (b.badge(keys) != null) "示意数据" else "熄火停车",
        )
        ValueRow("剩余续航", b.text(ReadingKey.RangeKm, "%.0f km"))
        val fuel = b.of(ReadingKey.FuelFraction)
        ValueRow("油量", fuel?.value?.let { fuelLine(it) + b.userNote(ReadingKey.FuelFraction) })
        // 四格表针只是把上面那行字**画**出来（quarter 刻度就是 fuelLine 的分母），
        // 不引入任何新判断；续航不敢画半圆仪表 —— 没有满量程的真数，画刻度就是编
        fuel?.let { FuelTicks(it.value) }
        ValueRow("胎压", b.tireLine()?.plus(b.userNote(*TIRE_KEYS.toTypedArray())))
        // 四只轮各一颗点：实心绿=正常、黄=偏低（和 tireLine 的阈值同一条）、空心=没读到。
        // 结论仍由那行字给，点只负责"偏低的是哪只附近"扫读的直觉，不替代文字
        if (TIRE_KEYS.mapNotNull { b.of(it) }.isNotEmpty()) TireDots(b)
        // `%.0f` 不是笔误：读数是 Double，`%,d` 会在运行时抛 IllegalFormatConversionException，
        // 而这一行只在**有数**的时候才走到 —— 空态截图永远拍不到它
        ValueRow("累计里程", b.text(ReadingKey.OdometerKm, "%,.0f km")?.plus(b.userNote(ReadingKey.OdometerKm)))
        // 评审 #3：状态下面跟一条以小羊身份说的养车提示。话由数据来，不另编：
        // 有到期建议就念第一条的 headline（"该做的事"卡里那条），没有就按"清洁、
        // 有没有堵"这类万年有效的提醒说一句 —— 不写"该换机油了"这种没有数据撑着的具体判断
        val hint = carHint(s, b)
        if (hint != null) {
            Text(
                "小羊说：$hint",
                style = Type.Caption,
                color = Ink.TextLow,
                modifier = Modifier.padding(top = Grid.x4),
            )
        }
        // —— 手填段（工单 reczz28damGo0XkI）：摆在读数下面、待办上面。
        // 它是上面那几行的**出处**，不是另一件事；放在「该做的事」之后会让人以为待办是另一套数算的。
        VehicleManualSection(s, manualTick)
        // —— 养车待办段（评审 #6，1.29.55 三卡合一：整车状态+该做的事+能耗不再各占一张卡）——
        // 同一帧读数、同一张卡的三个视角，拆开读要上下翻三次。该做的事的完整勾选交互保留，
        // 能耗画在最后（纯示意，垫底）。
        VehicleServiceSection(s)
        VehicleEnergySection(s)
    }
}

/**
 * 车况卡的手填段（工单 `reczz28damGo0XkI`）。
 *
 * 为什么现在就要有这条路：合作方平台的口径已经称清（`docs/DIGITAL-KEY-EVAL-2026-11-25.md` §1）——
 * 里程给的是**区间值**、油量只在带油感线的特定型号上有、**胎压接口根本没有**。
 * 所以"手填"不是等不到接口时的临时遮羞布，是这三项长期的取数路径，接口进来后里程也只降级成校准入口。
 *
 * 三条纪律，都在这一段里说：
 *  - **逐项覆盖**：填一项算一项，没填的照旧打「示意数据」；
 *  - **说清是什么时候填的**：读数带着填写时刻，界面上念「N 天前填的」，不伪装成刚读到的；
 *  - **续航不给填**：那条只有车厂接口是真的，让车主填一个数等于我们自己编一个再让他信。
 */
@Composable
private fun VehicleManualSection(s: CardScope, tick: Int) {
    val maint = s.app.maint
    // tick 由上层订阅后传下来（上层也要订阅，否则上面那几行数值不重算）。
    // 下面这几段文案读的是 DataStore 快照，填一次翻一格才有新的算
    val filled = remember(tick) { maint.manualFilledCount() }
    val odoPh = remember(tick) { odoPlaceholder(maint) }
    val fuelPh = remember(tick) { fuelStatus(maint) }
    val tirePhs = remember(tick) { TIRE_KEYS.map { tirePlaceholder(maint, it) } }
    MaintFold(
        "我填的读数",
        if (filled == 0) "没接上车时照仪表盘抄" else "已填 $filled 项 · 打「你填的」标",
        trailingIcon = {
            HelpTip(
                "我填的读数",
                "剩余续航不给手填：只有车厂接口那条是真的，填一个数等于让我们自己编一个再让你信。\n\n" +
                    "胎压按 0.1 bar 填整数（2.5 bar 填 25）。填过的项之后，「该做的事」那几条的依据就换成你填的数。",
            )
        },
    ) {
        // 里程：整公里。占位里带着当前生效值 + 来历，所以不用再配一行标签
        TextInputRow(placeholder = odoPh) { v ->
            val kept = v.coerceIn(0, MaintStore.MAX_ODO_KM)
            maint.setOdometerKm(kept)
            s.app.say(
                "记下了：累计里程 %,d km".format(kept) +
                    if (v > MaintStore.MAX_ODO_KM) "（超过 999,999 km 装不进保养单，按上限记）" else ""
            )
        }
        // 油量按四格点，不让人想小数：车主在加油站看到的本来就是表针刻度
        Text(fuelPh, style = Type.Caption, color = Ink.TextMid)
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(Grid.x4),
        ) {
            FUEL_LABELS.forEachIndexed { q, label ->
                GhostAction(label) {
                    maint.setFuelQuarter(q)
                    s.app.say("记下了：油量 ${fuelLine(q / 4.0)}")
                }
            }
        }
        TIRE_KEYS.forEachIndexed { i, key ->
            TextInputRow(placeholder = tirePhs[i]) { deci ->
                maint.setTireDeci(key, deci)
                s.app.say("记下了：${key.label} %.1f bar".format(deci.coerceIn(0, 99) / 10.0))
            }
        }
        if (filled > 0) {
            GhostAction("都改回示意") {
                maint.clearManualReadings()
                s.app.say("改回去了：这几项又按示意数据算，保养单也回到没填过里程的样子")
            }
        }
    }
}

private val FUEL_LABELS = listOf("见底", "1/4", "2/4", "3/4", "满箱")

/** 「填于 N 天前」。同一天填的直说今天，别摆一个 0 天前 */
private fun ageLabel(atMs: Long): String {
    if (atMs <= 0L) return "今天填的"
    val days = ((System.currentTimeMillis() - atMs) / 86_400_000L).toInt()
    return if (days <= 0) "今天填的" else "$days 天前填的"
}

/** 这一组读数是不是**全部**都来自车主手填。掺着桩就不说「你填的」—— 那由卡顶那个「示意数据」标承担 */
private fun ReadingBoard.userNote(vararg keys: ReadingKey): String {
    val rs = keys.mapNotNull { of(it) }
    return if (rs.isNotEmpty() && rs.all { it.source == ValueSource.User }) " · 你填的" else ""
}

/** 生效值从 [MaintStore.board] 拿，不在这里重算一遍取数规则 —— 两处各算一次迟早会算出两个数 */
private fun odoPlaceholder(maint: MaintStore): String {
    val b = maint.board(null, null, maint.quotaReal)
    val shown = b.of(ReadingKey.OdometerKm)?.value?.roundToInt() ?: MaintStore.DEFAULT_ODOMETER_KM
    return if (maint.odometerKm() != null) {
        "累计里程 · 你填的 %,d km · %s（再填一次覆盖）".format(shown, ageLabel(maint.odometerAtMs()))
    } else {
        "累计里程 · 现在 %,d km（示意），照仪表盘上的总里程填".format(shown)
    }
}

private fun fuelStatus(maint: MaintStore): String {
    val q = maint.fuelQuarter() ?: return "油量 · 没填，现在按示意的 ${fuelLine(0.75)} 算"
    val b = maint.board(null, null, maint.quotaReal)
    val frac = b.of(ReadingKey.FuelFraction)?.value ?: (q / 4.0)
    return "油量 · 你填的 ${fuelLine(frac)} · %s".format(ageLabel(maint.fuelAtMs()))
}

private fun tirePlaceholder(maint: MaintStore, key: ReadingKey): String {
    val b = maint.board(null, null, maint.quotaReal)
    val shown = b.of(key)?.value ?: 0.0
    return if (maint.tireDeci(key) != null) {
        "${key.label} · 你填的 %.1f bar · %s".format(shown, ageLabel(maint.tireAtMs()))
    } else {
        "${key.label} · 现在 %.1f bar（示意），按 0.1 bar 填：2.5 填 25".format(shown)
    }
}

/** 「该做的事」段（评审 #6 从 VehicleServiceCard 整段并入整车状态卡）。
 *  不是推荐流：每一条都说得出自己是哪两条读数算出来的、判据是谁定的。
 *  免责声明整段一条置底：去重后每种出处一行（保持原文整句），「示意」语义由整车状态卡的 mock 标承担 */
@Composable
private fun VehicleServiceSection(s: CardScope) {
    val maint = s.app.maint
    val scene by s.scene.collectAsState()
    val selected by maint.selected.collectAsState()
    val mine = run {
        val all = maint.suggest(s.board())
        // 视图按页（D11）：车辆页是全集，亲子页只留挂着孩子那一条
        if (scene == Scene.Kids) all.filter { it.sceneKey == "kids" } else all
    }
    val picked = mine.filter { selected.contains(it.code) }
    val tone = when (mine.firstOrNull()?.severity) {
        Severity.Due -> Tone.Alert
        Severity.Soon -> Tone.Wait
        else -> Tone.Neutral
    }
    Row(
        modifier = Modifier.fillMaxWidth().padding(top = Grid.x8),
        horizontalArrangement = Arrangement.spacedBy(Grid.x8),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(MIcons.task, contentDescription = null, tint = tone.color, modifier = Modifier.size(18.dp))
        Text("该做的事", style = Type.Title, modifier = Modifier.weight(1f))
        if (mine.isNotEmpty()) Text("${mine.size} 项", style = Type.Caption, color = Ink.TextLow)
    }
    if (mine.isEmpty()) {
        Text(
            if (scene == Scene.Kids) "还没有孩子那几条。打开「车上有孩子」，滤芯会提前提醒"
            else "现在没有到期的项目（保养手册还没接入，只按读数判断）",
            style = Type.Caption,
            color = Ink.TextLow,
        )
        return
    }
    mine.forEach { sg ->
        SuggestionRow(sg, selected.contains(sg.code)) { maint.toggle(sg.code) }
    }
    mine.map { listOfNotNull(it.badge, it.judgement.source.badge) }.flatten().distinct().forEach { mark ->
        Text(mark, style = Type.Overline, color = Ink.Wait, modifier = Modifier.padding(top = Grid.x4))
    }
    MaintFold(
        "生成保养单",
        if (picked.isEmpty()) "勾中的才进保养单" else "已勾 ${picked.size} 项",
    ) { OrderSection(s, maint, picked) }
    MaintFold(
        "这些提醒是按什么算的",
        maint.criteria.badge ?: "已按保养手册算",
        trailingIcon = {
            HelpTip(
                "这些提醒是按什么算的",
                "保养间隔和标准胎压还没拿到手册，现在按 10,000 km / 12 个月、2.5 bar 算，所以这几条带着「示意」标。",
            )
        },
    ) {
        TextInputRow(
            placeholder = "上次保养时里程 · 现在 %,d km".format(maint.lastServiceKm()),
        ) { v -> maint.setLastServiceKm(v); s.app.say("记下了：上次保养在 %,d km".format(v)) }
        TextInputRow(
            placeholder = "上次保养距今 · 现在 %d 天".format(maint.lastServiceDays()),
        ) { v -> maint.setLastServiceDays(v); s.app.say("记下了：上次保养是 $v 天前") }
        TextInputRow(
            placeholder = "上次换空调滤芯 · 现在 %d 天".format(maint.filterDays()),
        ) { v -> maint.setFilterDays(v); s.app.say("记下了：滤芯是 $v 天前换的") }
        ToggleBoolRow("车上有急救包", maint.hasKit()) {
            maint.setHasKit(it)
            s.app.say(if (it) "记下了：车上有应急包" else "记下了：车上没有应急包")
        }
        ToggleBoolRow("车上有孩子", maint.hasChild()) {
            maint.setHasChild(it)
            s.app.say(if (it) "记下了：车上有孩子，滤芯那条会提前提醒" else "记下了：车里不带孩子")
        }
    }
}

/** 能耗段（评审 #6 从 VehicleEnergyCard 整段并入）。三段合一根条，纯示意垫底 */
@Composable
private fun VehicleEnergySection(s: CardScope) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(top = Grid.x8),
        horizontalArrangement = Arrangement.spacedBy(Grid.x8),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(MIcons.battery, contentDescription = null, tint = Ink.TextMid, modifier = Modifier.size(18.dp))
        Text("能耗", style = Type.Title, modifier = Modifier.weight(1f))
        Text("近 30 天", style = Type.Caption, color = Ink.TextLow)
    }
    // 这三项加起来是 100%，所以是一根条的三段。原来画成三根独立进度条，
    // 第二第三根在截图里看着像画坏了的空槽
    StackedBar(listOf(78 to Ink.Ok, 14 to Ink.Wait, 8 to Ink.Track))
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(Grid.x12),
    ) {
        LegendDot(Ink.Ok, "驱动", "78%")
        LegendDot(Ink.Wait, "空调", "14%")
        LegendDot(Ink.Track, "待机", "8%")
    }
    ValueRow("平均电耗", "15.8 kWh/100km")
}

/** 评审 #3 的那句话：取一条真的到期建议说事，一条都没有就给一句通用但不编数的叮嘱 */
private fun carHint(s: CardScope, b: ReadingBoard): String? {
    val due = s.app.maint.suggest(b).minByOrNull { it.severity.ordinal }
    if (due != null) return due.headline
    val fuel = b.of(ReadingKey.FuelFraction)?.value
    return when {
        fuel != null && fuel < 0.15 -> "油快见底了，路过加油站顺路加满，别等亮灯。"
        else -> "这周记得看一眼胎压再出门，轮胎合适了油也省。"
    }
}

/** 油量四格：n 格实心 = n/4 箱。底色用 Track（结构灰），填充实色用 TextMid —— 油量高低本身不是状态，
 *  见底的那句结论由 fuelLine 的文字说，颜色不许抢它的戏 */
@Composable
private fun FuelTicks(fraction: Double) {
    val n = (fraction * 4).roundToInt().coerceIn(0, 4)
    Row(horizontalArrangement = Arrangement.spacedBy(Grid.x4)) {
        repeat(4) { i ->
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(6.dp)
                    .background(if (i < n) Ink.TextMid else Ink.Track, RoundedCornerShape(Grid.x4)),
            )
        }
    }
}

/** 每只轮一颗胎压点。阈值和 [tireLine] 共用同一个数，两处结论不许打架 */
@Composable
private fun TireDots(b: ReadingBoard) {
    Row(horizontalArrangement = Arrangement.spacedBy(Grid.x8), verticalAlignment = Alignment.CenterVertically) {
        TIRE_KEYS.forEach { k ->
            val r = b.of(k)
            Box(
                modifier = Modifier
                    .size(10.dp)
                    .background(
                        when {
                            r == null -> Color.Transparent
                            r.value < 2.2 -> Ink.Wait
                            else -> Ink.Ok
                        },
                        CircleShape,
                    )
                    .border(1.dp, if (r == null) Ink.Track else Color.Transparent, CircleShape),
            )
        }
        Text("绿=正常 · 黄=偏低 · 空心=没读到", style = Type.Overline, color = Ink.TextLow)
    }
}

/** 油量说成四分之几，不说 0.75 —— 车主在加油站对的是表针刻度，不是小数 */
private fun fuelLine(fraction: Double): String {
    val n = (fraction * 4).roundToInt().coerceIn(0, 4)
    return if (n == 4) "满箱" else if (n == 0) "见底" else "$n/4 箱"
}

/** 四轮胎压一行报完。高低档结论比 bar 数字好读：车主要做的是"要不要补气"，不是单位换算 */
private fun ReadingBoard.tireLine(): String? {
    val ts = TIRE_KEYS.mapNotNull { of(it) }
    if (ts.isEmpty()) return null
    val low = ts.count { it.value < 2.2 }
    return when {
        low == 0 -> "四只胎压都正常"
        ts.size == 4 -> "有 $low 只偏低，去补口气"
        else -> "读到了 ${ts.size} 只，有 $low 只偏低"
    }
}

/** 一条读数按格式念出来。没有就是没有，不补一个看起来像数的 0 */
private fun ReadingBoard.text(key: ReadingKey, fmt: String): String? =
    of(key)?.let { fmt.format(it.value) }

// 寻车卡（vehicle.find）随 1.29.55 #5 并入数字钥匙卡（KeyCards.kt ParkingSection）：
// 「记一次车位」改口「标记当前手机定位」并加了备注弹窗。这里不再保留旧卡 ——
// 同一件事长两张卡，改一处漏一处。


/**
 * 「复制全文」的成与不成。**不能靠"我调用了写剪贴板"就说复制好了**（owner 12-02 那条
 * "复制了粘不上"的疑案就是这么来的）：写进去之后从系统剪贴板读回来对一遍，对得上才报成功。
 * 读不回来是有的系统给的状态（不是失败），那句必须和"对不上"分开说，否则现场会以为复制坏了又白点一次。
 */
internal fun clipboardCopyLine(expected: String, readback: String?): String = when {
    readback == null ->
        "已送进剪贴板，但这台手机不让我们读回来核对：粘贴到输入框看一眼才算数"
    readback.trim() == expected.trim() ->
        "复制好了（${expected.length} 字，已读回核对）"
    else ->
        "剪贴板里不是这张单：可能被别的应用占了，再点一次复制"
}

@Composable
private fun OrderSection(s: CardScope, maint: MaintStore, picked: List<Suggestion>) {
    if (picked.isEmpty()) {
        Text("勾选上面的事，选中的会拼成一张保养单", style = Type.Caption, color = Ink.TextLow)
        return
    }
    val order = maint.order(picked)
    val bytes = WorkOrderCodec.encode(order)
    // 工单原文（Mono 那一行）收进展开区：那是给维修厂机器读的编码，车主核对勾选项
    // 用的是上面那几行人话。展开才出现，日常这卡不再挂一串编码
    var detail by rememberSaveable { mutableStateOf(false) }
    GhostAction(if (detail) "收起工单原文" else "看工单原文") { detail = !detail }
    if (detail) {
        Text(
            WorkOrderCodec.describe(WorkOrderCodec.decode(bytes)),
            style = Type.Mono,
            color = Ink.TextMid,
        )
    }
    Text(
        if (WorkOrderCodec.fits(s.app.usage().budget)) "这张保养单能一次发出去"
        else "这张保养单太长了，卫星一次发不完，少勾几项",
        style = Type.Caption,
        color = if (WorkOrderCodec.fits(s.app.usage().budget)) Ink.TextLow else Ink.Wait,
    )
    // 两句实话：车架号得接上 OBD 才读得到；上行还没接，所以这张单现在只在手机里
    if (!maint.vinReal) Text("车架号是编的：接上车上诊断盒（OBD）才读得到后 6 位", style = Type.Caption, color = Ink.Wait)
    val base by s.scene.collectAsState()
    val choice by s.privacyChoice.collectAsState()
    Text(
        if (maint.canSendOut(base.profile.basePrivacy, choice)) {
            "卫星发送还没接通，这张单现在只在手机里；可以先复制出来核对"
        } else {
            "按现在的隐私档，保养单只留在手机里，不会发出去"
        },
        style = Type.Caption,
        color = Ink.TextLow,
    )
    val ctx = LocalContext.current
    Row(horizontalArrangement = Arrangement.spacedBy(Grid.x8)) {
        GhostAction("复制全文") {
            val text = WorkOrderCodec.describe(WorkOrderCodec.decode(bytes))
            val sys = ctx.getSystemService(android.content.ClipboardManager::class.java)
            runCatching { sys?.setPrimaryClip(android.content.ClipData.newPlainText("保养单", text)) }
            // 读回来对一遍：写了不等于在，别的进程随时能盖掉；对不上就说对不上
            val back = runCatching {
                sys?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(ctx)?.toString()
            }.getOrNull()
            s.app.say(clipboardCopyLine(text, back))
        }
        GhostAction("清空勾选") { maint.clearSelected() }
    }
}

@Composable
private fun SuggestionRow(sg: Suggestion, checked: Boolean, onToggle: () -> Unit) {
    val tone = when (sg.severity) {
        Severity.Due -> Tone.Alert
        Severity.Soon -> Tone.Wait
        Severity.Note -> Tone.Neutral
    }
    // 整行可点：勾选框只有 40dp，让人在手机上瞄准一个小方块点十次是设计者的失败
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onToggle)
            .defaultMinSize(minHeight = 48.dp),
        horizontalArrangement = Arrangement.spacedBy(Grid.x8),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked = checked, onCheckedChange = { onToggle() })
        // weight(1f) 不是好看：没有它，右边那枚「到点」按自身宽度量，长说明会直接压在它上面
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Grid.x4)) {
            // chip 与标题同一行、顶部对齐：居中压在四行小字旁边，字号 1.3 时它像属于第二行
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(Grid.x8),
                verticalAlignment = Alignment.Top,
            ) {
                Text(sg.headline, style = Type.Body, color = Ink.TextHigh, modifier = Modifier.weight(1f))
                Badge(sg.severity.label, tone)
            }
            Text("${sg.detail} · 依据 ${sg.judgement.text}", style = Type.Caption, color = Ink.TextMid)
        }
    }
}

/** 卡片内的折叠区。和 [CollapsableNote] 同一个形状，区别是里面装的是控件不是一段话 */
@Composable
private fun MaintFold(
    label: String,
    hint: String,
    trailingIcon: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val reduce = LocalReduceMotion.current
    var open by rememberSaveable(label) { mutableStateOf(false) }
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .clickable { open = !open }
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
                Text(hint, style = Type.Caption, color = Ink.TextLow, modifier = Modifier.weight(1f))
            }
            trailingIcon?.invoke()
        }
        AnimatedVisibility(visible = open, enter = Motion.expandIn(reduce), exit = Motion.expandOut(reduce)) {
            Column(
                modifier = Modifier.padding(top = Grid.x8),
                verticalArrangement = Arrangement.spacedBy(Grid.x8),
                content = content,
            )
        }
    }
}

/**
 * 车主填一个数。**框内实心底、不描边**：卡片已经是一个框，框里再套一个框就是"乱"的来处
 * （和首页那条发问栏同一条理由）。当前生效值写在占位里，所以不用再配一行标签。
 */
@Composable
private fun TextInputRow(placeholder: String, onCommit: (Int) -> Unit) {
    var draft by rememberSaveable(placeholder) { mutableStateOf("") }
    val commit = {
        val v = draft.filter { it.isDigit() }
        if (v.isNotEmpty()) onCommit(v.toInt())
        draft = ""
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(Ink.Sunk, RoundedCornerShape(Round.Chip)),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BasicTextField(
            value = draft,
            onValueChange = { d -> if (d.all { it.isDigit() } && d.length <= 7) draft = d },
            modifier = Modifier.weight(1f),
            singleLine = true,
            textStyle = Type.Body.copy(color = Ink.TextHigh),
            cursorBrush = SolidColor(Ink.Sat),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { commit() }),
            decorationBox = { inner ->
                Box(modifier = Modifier.padding(horizontal = Grid.x12, vertical = Grid.x8)) {
                    if (draft.isEmpty()) Text(placeholder, style = Type.Body, color = Ink.TextLow)
                    inner()
                }
            },
        )
        GhostAction("记", onClick = commit)
    }
}

/** 开关量。「车上有孩子」这一条会改掉一条判据，所以它得是个能核对的开关，不是卡片角落的一颗芯片 */
@Composable
private fun ToggleBoolRow(title: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onChange(!checked) }
            .defaultMinSize(minHeight = 48.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, style = Type.Body, modifier = Modifier.weight(1f).padding(end = Grid.x12))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}


/**
 * 亲子三张卡（owner 2026-11-19「产品自己说话」）：**只展示手机此刻真的知道的东西** ——
 * 孩子设备台账（[CardScope.devices] 里 ChildDevice 那几台）、生效隐私档（底座和家长取更严）、
 * 屏上原话（[CardScope.chat] 里 family 那几条）、模型端点（[CardScope.aiEndpoint]）。
 * 上一版这三张里全是编的（37 分钟屏幕时长、5 个新词、"孩子问了 3 次为什么"），
 * 换一组新的假数没有意义，没真源的读数直接删掉、给如实空态。
 *
 * 这三张**不打**「示意数据 · 未接真源」标：标由屏上内容的 source 驱动（§3），
 * 屏上现在每一条都是真源——台账、生效隐私档、对话时间线、端点。
 * 「孩子的设备 0 台」如实说 0 台，这不是示意数据，是实况。
 */
@Composable
fun KidsControlCard(s: CardScope) {
    val kids = s.devices.collectAsState().value.filter { it.kind == DeviceKind.ChildDevice }
    val base = s.scene.collectAsState().value.profile.basePrivacy
    val choice = s.privacyChoice.collectAsState().value
    InkCard(icon = MIcons.kid) {
        CardTitle("亲子管控", trailing = "孩子的设备 ${kids.size} 台")
        if (kids.isEmpty()) {
            Text(
                "还没接入孩子的设备。限时、白名单要等设备加进来才能管",
                style = Type.Caption,
                color = Ink.TextLow,
            )
        } else {
            kids.forEach { d -> ValueRow(d.title, linkLabel(d.link), tone = uiTone(d.tone)) }
        }
        ValueRow("生效隐私档", PrivacyTier.effective(base, choice).label)
        Text("场景默认和家长设置取更严的那个", style = Type.Caption, color = Ink.TextLow)
    }
}

@Composable
fun KidsGrowthCard(s: CardScope) {
    InkCard(icon = MIcons.growth) {
        CardTitle("成长记录")
        Text(
            "还没有记录。新词、打卡、录音存在孩子设备本机，接入后这里才有数",
            style = Type.Caption,
            color = Ink.TextLow,
        )
    }
}

@Composable
fun KidsAiCard(s: CardScope) {
    val endpoint = s.aiEndpoint.collectAsState().value
    val quote = s.chat.collectAsState().value.lastOrNull {
        it.scene == TurnScene.family && it.from == TurnFrom.Ai && it.text.isNotBlank()
    }
    InkCard(icon = MIcons.model) {
        CardTitle("AI 育儿", trailing = "只摘要，不判断")
        if (quote == null) {
            Text("屏上亲子页还没聊过天，这里就没有可引用的原话", style = Type.Caption, color = Ink.TextLow)
        } else {
            Text("「${quote.text}」", style = Type.Body)
        }
        ValueRow(
            "模型端点",
            if (endpoint.configured) endpoint.model else "没配模型：回答走手机内置话术",
            tone = if (endpoint.configured) Tone.Ok else Tone.Wait,
        )
        Text(
            "AI 不给孩子下结论，也不替家长处罚",
            style = Type.Caption,
            color = Ink.TextLow,
        )
    }
}

@Composable
fun HealthVitalsCard(s: CardScope) {
    // 评审 #10（1.29.56）：TK8 戒指体征链路接进来了（新机2 出力，契约 docs/VITALS-DATA-CONTRACT.md）。
    // 卡片只画 [VitalCardModel.rows] 给的投影 —— 判来源/补"—"全在 core 那一层，这里不再有写死的 72bpm。
    // UI 不套 30 分钟新鲜闸（那是给模型正文的那条，历史同步来的睡眠/步数本来就"旧"）：
    // 改用**测量时刻注脚** —— 卡尾写"测量于多久前"，过老的读数不会被误读成"现在"（§4 契约：展示口径 APP 自定）
    val store = s.app.vitalStore.current()
    val rows = com.carpet.satdemo.core.vitals.VitalCardModel.rows(store)
    val readings = rows.filter { it.hasValue }
    // 标题尾注和 mock 徽标由数据自己说：有 Stub 读数 → 示意；一条都没有 → 戒指链路的实况（不是缺卡）
    val hasStub = readings.any { it.badge != null }
    InkCard(icon = MIcons.health, mock = hasStub) {
        CardTitle(
            "体征",
            trailing = when {
                readings.isEmpty() -> com.carpet.satdemo.core.vitals.VitalCardModel.statusText(
                    com.carpet.satdemo.core.devices.DeviceLink.Absent,
                )
                hasStub -> "示意数据"
                else -> "戒指 ${readings.size} 项"
            },
        )
        // 血压拆两个单值 Kind 但共用测量时刻（owner 12-10 拍板）：相邻两行合成一行画，
        // 收/舒各一格，缺一边就照实写缺的那边 —— 不拿一边冒充整条
        val sbp = rows.first { it.kind == com.carpet.satdemo.core.vitals.VitalKind.SystolicPressure }
        val dbp = rows.first { it.kind == com.carpet.satdemo.core.vitals.VitalKind.DiastolicPressure }
        rows.filter { it.kind !in BP_PAIR }.forEach { r -> VitalRow(r) }
        VitalRow(sbp, trailing = "/")
        VitalRow(dbp, leading = true)
        // 最近一次真测量的时刻。Stub 编的数不配拥有时刻 —— 只有 real 源才参与这一行
        val latest = store.filter { it.source.real }.maxOfOrNull { it.takenAtMs }
        val ageNote = latest?.let { "测量于 " + measuredAge(it, System.currentTimeMillis()) }
        Text(
            when {
                readings.isEmpty() -> "还没读到体征。戒指接上并同步一轮之后，这里的格子里才有数 —— 不编数字"
                ageNote != null -> "$ageNote · 异常会走卫星告诉家人"
                else -> "数字带角标的是演示桩，未接真戒指 —— 不冒充实测"
            },
            style = Type.Caption,
            color = if (readings.isEmpty()) Ink.TextLow else Ink.Wait,
        )
    }
}

/** 台账时刻 → 人话时差。和设备卡 [elapsed] 同一档口径，正负都收进"刚才" */
private fun measuredAge(takenAtMs: Long, nowMs: Long): String {
    val sec = ((nowMs - takenAtMs) / 1000).coerceAtLeast(0)
    val m = sec / 60
    return when {
        m < 1 -> "刚刚"
        m < 60 -> "$m 分钟前"
        m < 60 * 24 -> "${m / 60} 小时前"
        else -> "${m / 60 / 24} 天前"
    }
}

/** 血压这一对（收缩/舒张）在 [HealthVitalsCard] 里按 owner 拍板合成一行，别处仍按两个 Kind 走 */
private val BP_PAIR = setOf(
    com.carpet.satdemo.core.vitals.VitalKind.SystolicPressure,
    com.carpet.satdemo.core.vitals.VitalKind.DiastolicPressure,
)

/**
 * 体征一行。**字段全来自 [com.carpet.satdemo.core.vitals.VitalCardModel.Row]**，这里只管排版：
 * 没值画灰的 —（hasValue=false 的约定），Stub/User 的角标照字画，真源不带角。
 */
@Composable
private fun VitalRow(
    r: com.carpet.satdemo.core.vitals.VitalCardModel.Row,
    leading: Boolean = false,
    trailing: String? = null,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(r.kind.label, style = Type.Caption.copy(lineHeight = 21.sp), modifier = Modifier.padding(end = Grid.x12))
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Grid.x8)) {
            r.badge?.let { Text(it, style = Type.Overline.copy(color = Ink.Wait, letterSpacing = 0.2.sp)) }
            Text(
                if (leading) (if (r.hasValue) r.value else com.carpet.satdemo.core.vitals.VitalCardModel.NO_VALUE)
                else (if (trailing != null && r.hasValue) "${r.value} $trailing" else r.value),
                style = if (r.hasValue) Type.Body else Type.Body.copy(color = Ink.TextLow),
            )
        }
    }
}

/** 名称 + 状态的一行。打卡和养车那几张示意卡共用这个形状 */
@Composable
private fun RowWork(name: String, state: String, tone: Tone) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(name, style = Type.Body)
        Text(state, style = Type.Caption.copy(color = if (tone === Tone.Neutral) Ink.TextMid else tone.color))
    }
}

@Composable
fun HealthCheckinCard(s: CardScope) {
    InkCard(icon = MIcons.checkin, mock = s.mock(Capability.HealthBand)) {
        CardTitle("今日打卡")
        RowWork("血压", "08:12 已完成", Tone.Ok)
        RowWork("用药", "21:00 待完成", Tone.Wait)
        RowWork("步数", "4,120 / 6,000", Tone.Neutral)
    }
}

@Composable
fun HealthAgentCard(s: CardScope) {
    InkCard(icon = MIcons.agent, mock = s.mock(Capability.AiAgent)) {
        CardTitle("健康主理人")
        Text("「用药还差一次。要不要现在提醒？」", style = Type.Body)
        Text("可选：提醒一次 / 今天不提醒 / 转给家人（示意卡，演示里点不了）", style = Type.Caption, color = Ink.TextLow)
    }
}

/**
 * 分身卡（域批 0：**三行假数换成真源**，IA §8-2 那一条的落点）。
 *
 * 原来这里是 `今日代答 9 条 / 转真人 2 条 / 被否决 1 条` 三行写死的数 —— 架构 §3.5 判它"只有壳"判得对。
 * 现在三件事各归各位：
 * ① 代答开关是**真开关**（判定在 `DialogBridge.proxyEnabled`，关掉之后屏起的句子只入账不代答）；
 * ② 域与人格道读 [AppRuntime.chatDomain] / [AppRuntime.chatLane]，那两条是从 SceneRecognizer
 *    同源的那条滞回道上来的，界面不自己再猜一遍场景；
 * ③ 承诺条数**没有数据源就写"还没接"**，不给 0 冒充（IA §8-2 原话）。
 * 「它记得你这些」这一行**指向**家底页（Tab4 隐私中心那一节），内容不在这里复制一份。
 */
@Composable
fun AvatarCard(s: CardScope) {
    val proxy = s.app.avatarProxyFlow.collectAsState().value
    val domain = s.app.chatDomain.collectAsState().value
    val lane = s.app.chatLane.collectAsState().value
    val facts = s.app.memoryFacts()
    val profiles = s.app.memoryProfiles.collectAsState().value
    val up = s.app.memoryEgress.collectAsState().value
    InkCard(icon = MIcons.model, mock = false) {
        CardTitle("分身", trailing = if (proxy) "代答中" else "已暂停")
        KidsToggleRow(
            title = "让分身替我回一句",
            hint = if (proxy) "圆屏说上来的话由车宠答，答句一律标 AI" else "已暂停：屏上的话只进台账，不替车主回",
            checked = proxy,
        ) { s.app.setAvatarProxy(it) }
        HairLine()
        ValueRow("此刻在哪条道", "${domain.label}域 · ${laneLabel(lane)}")
        // 「转真人 / 被否决」那两行原来是写死的数。A2A 那条链路没接之前，这里只许说"还没接"
        ValueRow("今日代答", "还没接（A2A 代回消息未实装）", Tone.Wait)
        ValueRow(
            "它记得你这些",
            when {
                // 画像不等满十轮：车主亲口说一句就在家底页躺着，所以这里两个数分开报，不合成"共 N 条"
                facts.isEmpty() && profiles.isEmpty() -> "还没压出摘要（不满 10 轮）"
                else -> "${facts.size} 条要点 · ${profiles.size} 条画像"
            },
            Tone.Neutral,
        )
        Text(
            if (s.app.memoryEgressHeldByKids())
                "孩子在听这一窗（${domain.label}域）：四类全开也不上行 · 画像一条都不出手机 · 逐条开关在「我的 → 隐私中心」"
            else
                "记忆上行 ${up.size} / ${SummaryCompressor.L2_KINDS.size} 类（默认 0 类）· 画像恒不上行 · 逐条开关在「我的 → 隐私中心」",
            style = Type.Caption,
            color = if (s.app.memoryEgressHeldByKids()) Ink.Wait else Ink.Sat,
            modifier = Modifier
                .fillMaxWidth()
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                ) { s.app.openTab(AppRuntime.Tab.Me) }
                .padding(top = Grid.x4),
        )
        // 红线③ 的口径要说实话：AI 身份是**逐条标在记录里的**（模型答与本机规则答分开写），
        // 不是答句开头念一句"我是 AI"。原话"先告诉对方是 AI"比实现多承诺了一层，12-13 改准
        Text("代答的每一句都以 AI 身份入账，模型答的和规则答的分开标", style = Type.Caption, color = Ink.Wait)
    }
}

/** 五档人格道的人读名字。用现词（对话 chip 与场景页标题里就是这几个），不另造一套说法 */
private fun laneLabel(scene: TurnScene?): String = when (scene) {
    TurnScene.vehicle -> "车载守护"
    TurnScene.family -> "亲子陪伴"
    TurnScene.story -> "讲故事"
    TurnScene.english -> "英语陪练"
    TurnScene.assistant -> "通用助手"
    null -> "还没识别过"
}

@Composable
fun A2aCard(s: CardScope) {
    InkCard(icon = MIcons.chat, mock = s.mock(Capability.AiAgent)) {
        CardTitle("分身社交")
        ValueRow("在线对象", "3")
        ValueRow("待授权共享", "位置 · 行程")
    }
}

@Composable
fun ShareObjectsCard(s: CardScope) {
    InkCard(icon = MIcons.share, mock = s.mock(Capability.Account)) {
        CardTitle("共享对象")
        RowWork("妈妈", "位置 · 全程可见", Tone.Ok)
        RowWork("车队群", "位置 · 仅越界时", Tone.Wait)
        RowWork("保险公司", "未授权", Tone.Neutral)
    }
}

/**
 * 订阅与流量包。**资费套餐是桩（等 §11 的 P0 答复），额度这一行不是** ——
 * 它读的是用量页同一个 [AppRuntime.usage]。两张卡对同一个数说出两句话，
 * 是 §5.2 最后一条明令禁止的那种事，所以这里宁可空着也不写 180/300。
 */
@Composable
fun SubscriptionCard(s: CardScope) {
    val u = s.app.usage()
    InkCard(icon = MIcons.plan, mock = s.mock(Capability.Account)) {
        CardTitle("订阅与流量包")
        ValueRow(
            "卫星消息额度",
            if (u.capacity > 0) "${u.handedOver} / ${u.capacity} 条" else "卫星终端没连上，还没有数",
            if (u.pressure >= 0.9f) Tone.Alert else Tone.Neutral,
        )
        // **一条用满 0 的进度条不是"零"，是一条没人能读懂的横线**。
        // 0/50 那三个字已经把额度说完了，条只在真的开始占用之后才有信息
        if (u.pressure > 0f) ProgressBar(u.pressure, if (u.pressure >= 0.9f) Tone.Alert else Tone.Wait)
        ValueRow("到期", "2026-12-01")
        ValueRow("套餐", "守护版")
    }
}

/**
 * 隐私中心。**"生效档位 = 底座默认 与 家长设置 里更严的那个"这条规则是真的**（§6 第 3 条），
 * 两个输入里底座档位是按场景声明的（SceneProfile.basePrivacy），家长这一档由用户在这一屏选。
 *
 * 家长端管控三件套（owner 2026-12-12 拍板 A/B/C）都收在这张卡里：A 内容档和 B 时段闸
 * 是两枚真开关，C 出网闸不另设开关（拍板原文：跟随家长隐私档，不另起第三套）——
 * 所以 C 只有一行说明，讲清楚"保养工单/寻车分享这些出网请求，取的就是上面选的档"。
 */
@Composable
fun PrivacyCard(s: CardScope) {
    val picked = s.privacyChoice.collectAsState().value
    val base = s.scene.collectAsState().value.profile.basePrivacy
    val eff = PrivacyTier.effective(base, picked)
    // StateFlow 订阅（不是裸 getter）：开关翻面时这卡要跟着重组，提示行文案才换得动
    val kidsFilter = s.app.kidsFilterFlow.collectAsState().value
    val kidsQuiet = s.app.kidsQuietFlow.collectAsState().value
    InkCard(icon = MIcons.privacy, mock = s.mock(Capability.Account)) {
        CardTitle("隐私中心", trailing = "取更严的那个")
        TierRow("场景默认", base, null)
        HairLine()
        TierRow("家长设置", picked) { s.app.setPrivacyChoice(it) }
        HairLine()
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("生效档位", style = Type.Body, color = Ink.TextMid)
            Badge(eff.label, if (eff === PrivacyTier.Strict) Tone.Ok else Tone.Wait)
        }
        HairLine()
        KidsToggleRow(
            title = "儿童内容分级（标准档）",
            hint = if (kidsFilter) "亲子对话过兜底词表，踩线整句换话术" else "已关：亲子对话不再过词表，家长自担内容",
            checked = kidsFilter,
        ) { s.app.setKidsFilter(it) }
        KidsToggleRow(
            title = "夜间静默 21:30–06:30",
            hint = if (kidsQuiet) "夜里亲子对话只答一句晚安，不走模型" else "已关：亲子对话夜间照常走模型",
            checked = kidsQuiet,
        ) { s.app.setKidsQuiet(it) }
        HairLine()
        // 家底页（记忆批 A）：入口「它记得你这些」，12-13 定案挂在隐私中心里的一节、不加 Tab
        MemoryHarbor(s)
        Text(
            "出网说明：保养工单、寻车分享这些要出网的请求，跟随上面的家长隐私档，没有单独的开关",
            style = Type.Caption,
            color = Ink.TextLow,
            modifier = Modifier.padding(top = Grid.x4),
        )
    }
}

/**
 * 家长管控那一枚开关。和 [Tabs] 里的 ToggleRow 同一版式（行可点 + 右侧 Switch），
 * 但这张卡里说明文字更长，行高与折行按这里自己的长文排 —— 不共享是为了不把
 * 「我的」页的行距口径硬搬进隐私卡。
 */
@Composable
private fun KidsToggleRow(title: String, hint: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onChange(!checked) }
            .defaultMinSize(minHeight = 48.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = Grid.x12)) {
            Text(title, style = Type.Body)
            Text(hint, style = Type.Caption, color = Ink.TextLow)
        }
        // Switch 自带 onCheckedChange 会自己消费点击，不会冒泡到行的 clickable —— 不双触发
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

/**
 * **家底页**（记忆批 A）。入口名就叫「它记得你这些」，挂在隐私中心里的一节 ——
 * 12-13 定案：Tab4「我的」→ 隐私中心内一节，**不加 Tab**（`docs/TWIN-MEMORY-IA-2026-12-13.md` §8）。
 *
 * 界面上必须能读出契约那三条，缺一条这一节就只是装饰：
 * ① **记了什么**：逐条列出摘要要点（值已脱敏，车牌是掩码后的）；
 * ② **默认一条都不上行**：四类要点各一枚开关，全默认关，开着的那几类才进 prompt；
 * ③ **删得掉**：清空是 L1+L2+L3 三层级联（A-1），不是只把聊天列表擦掉。
 *
 * 版式沿用这张卡自己的行距（[KidsToggleRow] 那一枚开关的行），不新造一套控件。
 */
@Composable
private fun MemoryHarbor(s: CardScope) {
    val summary = s.app.memorySummary.collectAsState().value
    val up = s.app.memoryEgress.collectAsState().value
    val profiles = s.app.memoryProfiles.collectAsState().value
    val fullTurns = s.app.memoryFullTurns.collectAsState().value
    val speaker = s.app.speakerOverride.collectAsState().value
    val facts = remember(summary) { s.app.memoryFacts() }
    var wipeOpen by rememberSaveable { mutableStateOf(false) }
    var turnWipeOpen by rememberSaveable { mutableStateOf(false) }

    CardTitle(
        "它记得你这些",
        trailing = buildString {
            if (facts.isNotEmpty()) append("${facts.size} 条要点")
            if (profiles.isNotEmpty()) {
                if (isNotEmpty()) append(" · ")
                append("${profiles.size} 条画像")
            }
            if (fullTurns.isNotEmpty()) {
                if (isNotEmpty()) append(" · ")
                append("${fullTurns.size} 轮原文")
            }
            if (isEmpty()) append("还没压出摘要")
        },
    )
    Text(
        "聊满 10 轮在本机压一次（纯规则，不上传、不引模型）。下面每一类都要**显式打开**才会进模型上下文，默认全关。",
        style = Type.Caption,
        color = Ink.TextLow,
    )
    HairLine()
    // 四类要点各一枚开关。当前摘要里没有这一类时也照样摆 —— 开关管的是"以后这类上不上行"，
    // 只摆有内容的那几类会让用户以为"没列出来就是没记"
    SummaryCompressor.L2_KINDS.forEach { kind ->
        val n = facts.count { it.kind == kind }
        KidsToggleRow(
            title = SummaryCompressor.label(kind),
            hint = when {
                n == 0 -> "这一类还没记到"
                kind in up -> "本机记了 $n 条 · 正在上行"
                else -> "本机记了 $n 条 · 未上行"
            },
            checked = kind in up,
        ) { s.app.setMemoryEgress(kind, it) }
    }
    if (facts.isNotEmpty()) {
        HairLine()
        facts.forEach { f -> ValueRow(SummaryCompressor.label(f.kind), f.text) }
        ValueRow("来自", "${summary?.provenance?.size ?: 0} 轮对话 · 存本机", Tone.Neutral)
    }
    if (profiles.isEmpty()) {
        // 批 A 只落 L2、库里没这张表时才会走到这句（批 B 之后是"说了才记"的空态提示）。
        // 说"还没说过"，不说"0 条"——0 条会被读成"这功能没记东西"
        Text(
            "画像条目：你亲口说过「叫我X」「我常去X」「我不吃X」这类声明才会记一条，顺带提一句不算 · 恒不上行",
            style = Type.Caption,
            color = Ink.TextLow,
        )
    } else {
        HairLine()
        ProfileRows(s, profiles)
    }
    // ── 全量对话原文（owner 12-17 第一批）：可见 + 可单条删 + 一键全清 ──────────────
    HairLine()
    FullTurnRows(s, fullTurns, speaker, { turnWipeOpen = true })
    HairLine()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { wipeOpen = true }
            .defaultMinSize(minHeight = 48.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text("清空所有对话与记忆", style = Type.Body, color = Ink.Alert)
            Text("台账 + 摘要 + 画像一起清，不可恢复", style = Type.Caption, color = Ink.TextLow)
        }
        Badge("A-1 级联", Tone.Wait)
    }
    if (wipeOpen) {
        AlertDialog(
            onDismissRequest = { wipeOpen = false },
            title = { Text("清空所有对话与记忆", color = Ink.TextHigh) },
            text = {
                Text(
                    "这一步同时清三层：对话台账（含圆屏那边说过的话）、本机摘要、画像条目，" +
                        "并断掉模型的上下文。只想换个话题的话，用对话页的「新开话题」——那一步保留记录、只废掉摘要。",
                    color = Ink.TextMid,
                    style = Type.Caption,
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    s.app.clearAllChatAndMemory()
                    wipeOpen = false
                }) { Text("确认清空", color = Ink.Alert) }
            },
            dismissButton = {
                TextButton(onClick = { wipeOpen = false }) { Text("算了", color = Ink.TextMid) }
            },
            containerColor = Ink.Card,
        )
    }
    if (turnWipeOpen) {
        AlertDialog(
            onDismissRequest = { turnWipeOpen = false },
            title = { Text("清空全量对话原文", color = Ink.TextHigh) },
            text = {
                Text(
                    "只清逐轮原文这一层（${fullTurns.size} 轮），不动摘要与画像。清了之后家底页的这一节立刻见底，" +
                        "不可恢复。要连对话台账一起清，用上面的「清空所有对话与记忆」。",
                    color = Ink.TextMid,
                    style = Type.Caption,
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    s.app.clearMemoryFullTurns()
                    turnWipeOpen = false
                }) { Text("确认清空原文", color = Ink.Alert) }
            },
            dismissButton = {
                TextButton(onClick = { turnWipeOpen = false }) { Text("算了", color = Ink.TextMid) }
            },
            containerColor = Ink.Card,
        )
    }
}

/** speaker 标签的人话（家底页展示用；只是标注，不影响上行） */
private fun speakerLabel(sp: Speaker): String = when (sp) {
    Speaker.adult -> "家长"
    Speaker.child -> "小朋友"
    Speaker.ai -> "它"
    Speaker.unknown -> "没认出"
}

/**
 * **全量对话原文那一段**（owner 12-17 第一批）。家底页要兑现四条：
 * ① **看得见**：逐轮列出「问 / 答」，敏感的那一轮显示占位（原值没入库）；
 * ② **删得掉**：每轮一个「删这轮」；另有一键全清（只清这一层，不动摘要/画像）；
 * ③ **只沉底不自动删**：不随会话窗口淘汰，留到用户主动清（C5-A）；
 * ④ **speaker 只是标注**：顶部一个自动/家长/小朋友三档切换，切的是"以后怎么标注"，不动任何上行开关。
 */
@Composable
private fun FullTurnRows(
    s: CardScope,
    turns: List<FullTurn>,
    speakerOverride: Speaker?,
    onClear: () -> Unit,
) {
    Text("逐轮原文 · 只沉在本机，不自动删", style = Type.Body, color = Ink.TextHigh)
    // C3：手动开关为主，亲子道默认推断兜底；三档里"自动"＝按场景推断，另两档＝家长显式覆盖
    val modes = listOf(null to "自动", Speaker.adult to "家长", Speaker.child to "小朋友")
    ChipBand(
        items = modes.map { (sp, label) ->
            ChipSpec(label = label, selected = speakerOverride == sp) {
                s.app.setSpeakerOverride(sp)
            }
        },
    )
    Text(
        "说话人只是记忆标注，不影响谁的话上行。",
        style = Type.Caption,
        color = Ink.TextLow,
    )
    if (turns.isEmpty()) {
        Text("还没有逐轮原文 · 聊过之后这里才有", style = Type.Caption, color = Ink.TextLow)
    } else {
        // 12-24 现场反馈 #24（台账 reczz28qzcsxQXg3）：原文一多「我的」页就一屏到底。
        // 默认只沉最近 3 轮，更早的收在一条展开入口后面（与首页气泡「只看最近几句」同口径），
        // 一条不删，用户想翻随时展开。
        var expanded by rememberSaveable { mutableStateOf(false) }
        val folded = 3
        val shown = if (expanded || turns.size <= folded) turns else turns.takeLast(folded)
        HairLine()
        shown.forEach { t ->
            val head = buildString {
                append(t.dayKey).append(" · ").append(speakerLabel(t.speaker))
                t.scene?.let { append(" · ").append(it) }
                if (t.redacted) append(" · 已脱敏")
            }
            ValueRow(head, t.question, Tone.Neutral)
            t.answer?.let { ValueRow("答", it, Tone.Neutral) }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = { s.app.deleteMemoryFullTurn(t.turnId) }) {
                    Text("删这轮", style = Type.Caption, color = Ink.TextLow)
                }
            }
            HairLine()
        }
        if (turns.size > folded) {
            GhostAction(
                if (expanded) "收起，只看最近 $folded 轮"
                else "看更早的 ${turns.size - folded} 轮（共 ${turns.size} 轮）",
            ) { expanded = !expanded }
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { onClear() }
                .defaultMinSize(minHeight = 48.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("一键清空逐轮原文（${turns.size} 轮）", style = Type.Body, color = Ink.Alert)
            Badge("只清这一层", Tone.Wait)
        }
    }
}

/**
 * **L3 画像那一段**（记忆批 B）。三条界面上必须读得出的口径，缺一条这一段就只是装饰：
 * ① **一条一项 + 按域分组**（IA §4）：车/家/生活三个小标题，一条事实只有下行，多域引用不复制；
 *    域是读取侧投影（`Domain.ofProfileKind`），**库里没有 domains 这一列**（批 A 的定案在批 B 仍然成立）；
 * ② **逐条 删｜改｜看来源**（契约 §4.3 / §5.3）：删是真删一行，改是"新条目取代旧条目"，
 *    看来源念的是车主自己那句话；
 * ③ **恒不上行**（契约 §4.2 L3 固定 `NEVER`）：这一段**没有开关**。上面那四枚逐条开关管的是
 *    L2 摘要，画像这一层一个字都不出手机 —— 少承诺一个"可以点开"，比多摆四枚假开关诚实。
 *    （IA §9 批 B 原文里的"per-field 显式上行开关"按同日定案 4 收回到 L2，此处按定案落。）
 *
 * 久未使用的条目只加一枚「久未用」标注、**不自动删也不重排行**（定案 3 + 契约 §5.3 注记：
 * L3 的沉底 = 停止上行 + 标注，而上行本来就为 0；重排会让"我刚删的是哪条"对不上）。
 */
@Composable
private fun ProfileRows(s: CardScope, profiles: List<MemoryEntry>) {
    var opened by rememberSaveable { mutableStateOf<String?>(null) }
    // 存 id 不存条目：改值是新条目取代旧条目，抓住旧对象会让这一行的文案停在改之前
    var editing by remember { mutableStateOf<String?>(null) }

    Text(
        "画像条目 ${profiles.size} 条 · 逐条可删可改 · 恒不上行（不离开这台手机）",
        style = Type.Caption,
        color = Ink.TextMid,
    )
    listOf(Domain.CAR, Domain.HOME, Domain.LIFE).forEach { d ->
        val rows = profiles.filter { Domain.ofProfileKind(it.kind) == d }
        if (rows.isEmpty()) return@forEach      // 这一域一条都没记就不占一行标题
        HairLine()
        Text("${d.label}域", style = Type.Caption.copy(lineHeight = 21.sp), color = Ink.TextLow)
        rows.forEach { e ->
            ProfileRow(
                s,
                e,
                open = opened == e.id,
                editing = editing == e.id,
                onToggle = { opened = if (opened == e.id) null else e.id },
                onEditStart = { editing = it },
                onEditEnd = { editing = null },
            )
        }
    }
}

@Composable
private fun ProfileRow(
    s: CardScope,
    e: MemoryEntry,
    open: Boolean,
    editing: Boolean,
    onToggle: () -> Unit,
    onEditStart: (String) -> Unit,
    onEditEnd: () -> Unit,
) {
    val stale = s.app.memoryProfileStale(e)
    Column(modifier = Modifier.fillMaxWidth().padding(vertical = Grid.x4)) {
        if (editing) {
            ProfileEditField(s, e, onDone = onEditEnd)
            return@Column
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f).padding(end = Grid.x12)) {
                // 值用正文字号、标签用小字：这一行是"记着的那件事"本身，不是又一行的说明
                Text(e.content, style = Type.Body, color = Ink.TextHigh)
                Text(SummaryCompressor.label(e.kind) + if (stale) " · 久未用（只标注，不自动删）" else "", style = Type.Caption, color = Ink.TextLow)
            }
            GhostAction("来源", onClick = onToggle)
            GhostAction("改", onClick = { onEditStart(e.id) })
            GhostAction("删", onClick = { s.app.deleteMemoryProfile(e.id) })
        }
        if (open) {
            Text(s.app.memoryProfileSource(e), style = Type.Caption, color = Ink.TextLow)
            Text(s.app.memoryProfileHint(e), style = Type.Caption, color = Ink.TextLow)
        }
    }
}

/**
 * 改一条画像（契约 §1 L3「可改可删」）——**就地改**，不弹模态。
 *
 * 三点界面事实，一条都不许含糊：
 * · 改的是**值**，不是删了重加 —— 落库是新条目取代旧条目（`supersedes` 指旧行），家底页仍是一行；
 * · **改完照样过红线闸**：粘进密钥、门牌、健康数值会当场说"没过红线，原条目没改"，
 *   而不是悄悄存下或悄悄丢弃（契约 §5.1「值不进日志」在这里的界面同调）；
 * · 空值不算改（清空请用「删」）。
 *
 * 为什么不用 AlertDialog（上一版是模态）：**Robolectric 下「对话框里的输入框」永远闲不下来**
 * （12-13 拆因：对话框 + BasicTextField 六种摆法、含关掉 decorFitsSystemWindows，全部 60 秒 AppNotIdle；
 * 而同一枚输入框不在对话框里 —— 抢焦点、点击聚焦、打字 —— 都在 1 秒内 idle）。
 * 那一格红的话，"改"这一条就只剩 API 单测、没有界面兑现。改成就地编辑既更符合"改这一行的值"这个动作本身
 * （你要改的那句话一直看得见），也让家底页实拍能真把这一刀钉住。
 */
@Composable
private fun ProfileEditField(s: CardScope, e: MemoryEntry, onDone: () -> Unit) {
    var draft by remember(e.id) { mutableStateOf(e.content) }
    var refused by remember(e.id) { mutableStateOf(false) }
    val label = SummaryCompressor.label(e.kind)
    Column(verticalArrangement = Arrangement.spacedBy(Grid.x8)) {
        Text("改这一条$label · 本机留存、恒不上行", style = Type.Caption, color = Ink.TextMid)
        Row(modifier = Modifier.fillMaxWidth().background(Ink.Sunk, RoundedCornerShape(Round.Chip))) {
            BasicTextField(
                value = draft,
                onValueChange = { d -> draft = d; refused = false },
                modifier = Modifier.weight(1f),
                singleLine = true,
                textStyle = Type.Body.copy(color = Ink.TextHigh),
                cursorBrush = SolidColor(Ink.Sat),
                decorationBox = { inner ->
                    Box(modifier = Modifier.padding(horizontal = Grid.x12, vertical = Grid.x8)) {
                        if (draft.isEmpty()) Text(label, style = Type.Body, color = Ink.TextLow)
                        inner()
                    }
                },
            )
        }
        if (refused) Text("这串内容没过记忆红线（凭据 / 健康数值 / 精确位置），原条目没改", style = Type.Caption, color = Ink.Alert)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(Grid.x8, Alignment.End),
        ) {
            GhostAction("算了") { onDone() }
            GhostAction("保存") {
                val v = draft.trim()
                refused = v.isNotEmpty() && !s.app.editMemoryProfile(e.id, v)
                if (!refused) onDone()
            }
        }
    }
}

/**
 * 一档隐私。**不排成"标签 — 芯片 — 说明"三列**：384dp（Mate60）上三列装不下，
 * 最右那一列被压成一字一行的竖排、左边留一整片空白 —— Row 不换行，装不下就只能拆字。
 *
 * **也不能横向滚**。上一版把三列改成"一行 + 横向滚动"，结果第三枚「本地留存，仅 SOS 出网」
 * 被容器边切掉后半截（整页截图里就在「只上传必要字段」右边）—— 而这是隐私档：
 * 用户选的是"我的数据去哪儿"，选项被切一半等于让他猜。改成折行，三枚都在，一枚都不缺字。
 *
 * 只读的那一档（底座默认）不给三枚可点的芯片：它不能选，画成能选的样子是骗人。
 */
@Composable
private fun TierRow(label: String, tier: PrivacyTier, onPick: ((PrivacyTier) -> Unit)?) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = Grid.x4),
        verticalArrangement = Arrangement.spacedBy(Grid.x8),
    ) {
        Text(label, style = Type.Body, color = Ink.TextMid)
        if (onPick == null) {
            Text(tier.label, style = Type.Caption, color = Ink.TextLow)
        } else {
            // 两枚一行：这三档名字长短差很多（「全量上传」约 74dp，「本地留存，仅 SOS 出网」约 154dp），
            // 三枚挤一行在 360dp 上就超宽 —— 不换行的那一行会把最后一枚切掉半截，
            // 而隐私档被切掉的那半截恰恰是最该看清的一档
            ChipBand(
                PrivacyTier.entries.map { t -> ChipSpec(t.label, selected = t === tier) { onPick(t) } },
                perRow = 2,
            )
        }
    }
}

/**
 * 设备与底座中心（V1.24：终端层的一等入口，不只是场景里的一张卡）。
 *
 * 三层架构里终端层的规则是：**设备是一等公民，在线 / 离线 / 不在场三态分明** ——
 * [com.carpet.satdemo.core.devices.DeviceLink] 本来就是四态，这里照台账念，不在卡片里再判一次色。
 * 圆屏的**配对表单整个从首页搬到这里**（首页只留状态）：允许接入开关、白名单、编号输入、
 * 接入点、配对说明 —— 一次性配置动作归「我的设备」，天天看的状态归首页。
 *
 * 台账放在场景之外，所以切场景、切 Tab 都不会让一台设备从页面上消失再出现（§5.3 硬要求 #2）。
 */
@Composable
fun DeviceManagerCard(s: CardScope) {
    val st = s.status
    val list = s.devices.collectAsState().value
    val now = System.currentTimeMillis()
    val allowed = s.app.allowedScreens()
    val acceptScreens by s.flags.collectAsState()
    var draft by rememberSaveable { mutableStateOf("") }
    InkCard(icon = MIcons.terminal) {
        // 评审 #8（12-11 00:00）：「设备与底座」现在是"手机是中心、可以接不同硬件"的产品概念，
        // 卡上只留普通用户要的两件事 —— 手机的守护/常驻状态、配对新圆屏入口。
        // 配对细节、接入点、白名单这些"装好之后基本不再碰"的配置整体收进下方高级折叠。
        CardTitle("我的设备", trailing = if (st.running) "守护运行中" else "守护已停", trailingLive = st.running)
        // 这一行必须是"钉住了没"，不是"守护开着没"：权限没批的时候 1Hz 照跑，
        // 但锁屏久了会被系统冻住，报"运行中"就是假话
        ValueRow(
            "常驻",
            when {
                !st.running -> "没跑起来"
                s.app.guardPinned -> "后台常驻，锁屏也不断"
                else -> "只在 App 开着时跑：定位权限没批，锁屏会停"
            },
        )
        // 评审 #9（12-11 00:01）：守护服务到底是啥，一句话说清 —— 它就是断联提醒的底座；
        // 断联了怎么提醒也明说（App 内红条 + 通知栏），不让人对着开关猜。
        Text(
            "守护服务是断联提醒的底座：车走远了、手机和车上设备断了联系，就提醒你。" +
                "提醒走 App 通知栏；关掉守护断联提醒一起停",
            style = Type.Caption,
            color = Ink.TextMid,
        )
        if (list.isEmpty()) {
            Text("还没有设备。开启守护后会自动登记", style = Type.Caption)
        }
        list.forEach { d -> LedgerRow(s.app, d, now) }

        HairLine()
        // ── 配对入口（12-07 修订版 #20）：一级只留三件事 —— 连接状态（上面那摞台账）、
        // 配对新设备入口（这一格）、已连接设备列表。开关/接入点/白名单是"装好之后基本不再碰"
        // 的配置，收进下面的高级折叠；默认就是允许接入，别让用户先过一道开关才连得上屏
        SectionHead("配对新圆屏", "输入屏身上的编号；同一 Wi-Fi 下屏自己也能找上门")
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(Grid.x8),
            verticalAlignment = Alignment.Bottom,
        ) {
            Box(modifier = Modifier.weight(1f)) {
                OutlinedTextField(
                    value = draft,
                    onValueChange = { draft = it },
                    label = { Text("圆屏编号", style = Type.Caption) },
                    singleLine = true,
                    textStyle = Type.Body,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = Ink.Sat,
                        unfocusedBorderColor = Ink.Track,
                        focusedTextColor = Ink.TextHigh,
                        unfocusedTextColor = Ink.TextHigh,
                    ),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { if (s.app.pairScreen(draft)) draft = "" }),
                )
            }
            Button(
                onClick = { if (s.app.pairScreen(draft)) draft = "" },
                colors = ButtonDefaults.buttonColors(containerColor = Ink.Sat, contentColor = Ink.Deep),
            ) { Text("加入") }
        }
        // 出厂那个 id 一旦被移出白名单，现场就没有第二台屏能顶上来了，所以这里必须能放回去
        if (!allowed.contains(ScreenLinkServer.DEFAULT_SCREEN_ID)) {
            Button(
                onClick = { s.app.allowScreen(ScreenLinkServer.DEFAULT_SCREEN_ID) },
                colors = ButtonDefaults.buttonColors(containerColor = Ink.Track, contentColor = Ink.TextHigh),
            ) { Text("放回出厂那台圆屏", style = Type.Caption) }
        }
        CollapsableNote(
            "配对怎么做",
            "两种接法，选一种：\n" +
                "① 常用：手机开 2.4GHz 热点，圆屏出厂就找手机（屏上什么都不用填）。\n" +
                "② 同一个路由器：手机和圆屏连同一个 Wi-Fi 也行，第一次要在屏上「设置→WI-FI→接入点」把高级折叠里的接入点地址原样打进去（之后屏自己记住，不用再填）。\n" +
                "拨不通先看两点：路由器有没有开「AP 隔离」（开了两台设备互相看不见，换 ① 或关掉它）；手机上是不是同时开着热点。",
        )
        // ── 圆屏固件 OTA（1.29.69 一期）：查版本 / 升级 / 重试，进度只给阶段不给百分比
        ScreenOtaSection(
            store = s.app.screenOta,
            onCheck = { s.app.screenOtaCheck() },
            onUpgrade = { s.app.screenOtaUpgrade() },
            onRetry = { s.app.screenOtaRetry() },
        )
        // ── 手表连接/配对（12-21 用户要求：与「连接圆屏」同页同级——它也是一种硬件连接，
        // 不该只藏在工程页）：扫表（GTR2 系过滤）→ 连 MAC → 配对 → 推测试告警验通道。
        // 红线闸在 core（WatchBridge 11 条），UI 只搬状态
        WatchSection(app = s.app)
        // 12-29 批二④：OTA 入口已上移「我的」页首屏独立卡（Tabs.kt MeTab，台账 reczz28lHlsXPJqM）。
        // ── 高级折叠（评审 #8）：接入开关 / 接入点 / 白名单 / 配对细节整包收进来。
        // 普通用户连接只走上面「配对新圆屏」一格，这一折叠默认不开 ──
        MaintFold(
            "高级 · 配对细节与白名单",
            if (acceptScreens.acceptScreens) "允许接入已开" else "允许接入已关",
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(vertical = Grid.x4).defaultMinSize(minHeight = 48.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("允许圆屏接入", style = Type.Body, modifier = Modifier.weight(1f))
                Switch(checked = acceptScreens.acceptScreens, onCheckedChange = { s.app.setFlag(acceptScreens.copy(acceptScreens = it)) })
            }
            // **接入点必须直给**（V1.18 那条理由仍然成立）：同一个路由器下接不上，
            // 唯一要动手的就是把这一行抄到屏上。ws:// 前缀车主抄的时候用不上，留纯地址
            ValueRow("接入点", st.localIp?.let { "$it:${ScreenLinkServer.PORT}" }, mono = true)
            // 关着的时候屏**连得上 Wi-Fi、只是进不来**，体感和"热点连不上"一模一样（owner 12-03 那句）。
            // 这一句排在这儿是为了让第一嫌疑先被自己看见，不用去翻屏的串口。
            if (!acceptScreens.acceptScreens) {
                // 整句红字在这套深色底上会变成"一片红"而不是"一处红"，和 BlockError 同一族：
                // 红只占那一点，正文用正常字色，读的人才知道红指的是这件事坏了、而不是这段是广告
                BlockError("「允许圆屏接入」现在是关的：屏能连上热点，但手机不放它进来。要连屏先开这一枚。")
            }
            if (allowed.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(Grid.x8)) {
                    SectionHead("白名单", "点一下移出，并立刻断开")
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(Grid.x8),
                    ) {
                        allowed.forEach { id ->
                            // 台账里那台的链接状态才是"现在通不通"；只认白名单会把"填过号但从没来过"画成绿的
                            val link = list.firstOrNull { it.title == id }?.link
                            Box(
                                modifier = Modifier
                                    .clickable { s.app.revokeScreen(id) }
                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Badge(
                                    id,
                                    when (link) {
                                        is DeviceLink.Online -> Tone.Ok
                                        is DeviceLink.Degraded -> Tone.Wait
                                        is DeviceLink.Connecting -> Tone.Wait
                                        is DeviceLink.Offline -> Tone.Alert
                                        else -> Tone.Neutral
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LedgerRow(app: AppRuntime, d: Device, now: Long) {
    Column(verticalArrangement = Arrangement.spacedBy(Grid.x4)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(d.title, style = Type.Body)
            Badge(linkLabel(d.link), uiTone(d.tone))
        }
        d.detail.forEach { Text(it, style = Type.Caption, color = Ink.TextMid) }
        when (val l = d.link) {
            is DeviceLink.Offline -> Text(l.why ?: "已离线", style = Type.Caption, color = Ink.Alert)
            is DeviceLink.Degraded -> Text(l.why, style = Type.Caption, color = Ink.Wait)
            is DeviceLink.Online -> Text("在线 ${elapsed(now - l.since)}", style = Type.Caption)
            is DeviceLink.Connecting -> Text("接入中 ${elapsed(now - l.since)}", style = Type.Caption)
            DeviceLink.Absent -> Unit
        }
        if (d.actions.contains("revoke")) {
            Button(
                onClick = { app.revokeScreen(d.title) },
                colors = ButtonDefaults.buttonColors(containerColor = Ink.Track, contentColor = Ink.TextHigh),
            ) { Text("移出白名单并断开", style = Type.Caption) }
        }
    }
}

private fun linkLabel(l: DeviceLink): String = when (l) {
    is DeviceLink.Online -> "在线"
    is DeviceLink.Degraded -> "在线但有问题"
    is DeviceLink.Connecting -> "接入中"
    is DeviceLink.Offline -> "离线"
    DeviceLink.Absent -> "不在场"
}

/** 台账那一行的颜色语义只能从 [Device.tone] 出，卡片这边只做一次枚举换算 */
private fun uiTone(t: CoreTone): Tone = when (t) {
    CoreTone.Ok -> Tone.Ok
    CoreTone.Wait -> Tone.Wait
    CoreTone.Alert -> Tone.Alert
    CoreTone.Neutral -> Tone.Neutral
}

private fun elapsed(ms: Long): String {
    val sec = (ms / 1000).coerceAtLeast(0)
    val m = sec / 60
    return when {
        m >= 60 -> "${m / 60} 小时 ${m % 60} 分"
        m > 0 -> "$m 分多"
        else -> "$sec 秒"
    }
}
