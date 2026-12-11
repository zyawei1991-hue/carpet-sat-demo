package com.carpet.satdemo.app.ui

import com.carpet.satdemo.app.AppRuntime
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp

/**
 * 数字钥匙（合作方风控在线）整合卡（owner 11-30：「应该把数字钥匙功能整合到一起，
 * 现在还是太乱了。然后说要上传配置文件是啥意思？哪里去搞配置文件？」）。
 *
 * 一件事本来在一页上分散在三处：**配置文件从哪来**只在那记按钮点了之后弹系统选择器时
 * 随口说一句、**车况/定位**在整车状态卡、**解锁/锁门**在数字钥匙卡上。用户要的是"钥匙这件事在哪一页的哪一块"。
 * 这一张卡就是那"一块"：接入、配置来源、自检修项、真实定位、解锁/锁门，都在同一处，
 * 且未接入时**必须渲染**——它正是"要去哪拿配置"这个答案的出口。
 *
 * 数据纪律不变：全部来自 `AppRuntime.digitalKey` 那一份自检结果，卡上不许自己出网、
 * 不许换算（云端里程是区间值、油量没容量标定，所以这里只报原始修项）；
 * APPID/KEY 不进仓库、不在界面回显。
 */

/** 自检距今的说法。"上次自检 12 分钟前"比一个裸时间戳有用：现场要知道的是这数还新不新 */
internal fun dkProbeAgeLine(lastOkMs: Long?, nowMs: Long): String? {
    val at = lastOkMs ?: return null
    val sec = (nowMs - at) / 1000
    if (sec < 0) return null
    return when {
        sec < 60 -> "上次自检 ${sec} 秒前"
        sec < 3600 -> "上次自检 ${sec / 60} 分钟前"
        sec < 86400 -> "上次自检 ${sec / 3600} 小时前"
        else -> "上次自检 ${sec / 86400} 天前"
    }
}

/**
 * 三档接入状态要说得下地。「未接入」不能只写"未配置"就完了 ——
 * 现场紧接着要问的就是"那我去哪弄"，所以这一档的正文就是答案（配置来自合作方，不是应用里能生成的）。
 */
internal fun dkAccessLine(configured: Boolean, probing: Boolean): String = when {
    probing -> "自检中：鉴权 → 车况 → 定位，逐项回"
    configured -> "已接入：这台的车况、定位、解锁/锁门走合作方开放平台"
    else -> "未接入：需要合作方给的配置（appid / key / imei 三行文本），不是应用里能生成的东西"
}

/** 配置文件的出处。这句必须写在卡上：owner 11-30 的"哪里去搞配置文件"就是缺这一句 */
internal const val DK_SOURCE_NOTE =
    "配置从车辆网合作方对接人处取得，形如 appid=… / key=… / imei=…；导入后只存手机私有目录，不进仓库、界面不回显。"

/**
 * 车况三行的取词。**缺哪项、为什么缺，都得在这句里说完**（owner 12-02 记的那条：
 * 读数缺失时界面上只剩一句"没拿到"，现场分不清是没查、查了没成、还是设备本来就不报这一项）。
 * 三种情况在数据里是分得开的：`probing` / `issue`（这轮没走完）/ `lastOkMs==null`（从没查过），
 * 所以界面上不许把它们合成同一句话。字段本身出自哪一问见 `AppRuntime.probeDigitalKey`：
 * ACC、外压、电量、油量都来自车况那一问，地址来自定位那一问。
 */
internal fun dkVehicleLine(
    probing: Boolean, accOn: Boolean?, extVoltageDv: Int?, issue: String?, everOk: Boolean,
): String = when {
    accOn != null || extVoltageDv != null ->
        (accOn?.let { if (it) "点火" else "熄火" } ?: "ACC 这项没回") +
            (extVoltageDv?.let { " · 外压 %.1fV".format(it / 10.0) } ?: " · 外压这项没回")
    probing -> "自检中：车况这一问还没回来"
    issue != null -> "没数：这轮自检没走完，原因见下面「自检未完成」那行"
    !everOk -> "没数：这台还没自检过，点上面「重新自检」"
    else -> "没数：车况回包本身没带这两项，拿这句去对合作方（不是应用没读）"
}

/**
 * 定位那一行。**"有坐标没地址"和"什么都没回"是两件事**：前者是合作方那边只给了经纬度、
 * 地址解析没做或没权限，后者是这一问压根没成。混成一句"自检后才有"，现场就会去点自检而该去问合作方。
 */
internal fun dkParkLine(
    probing: Boolean, address: String?, hasCoord: Boolean, issue: String?, everOk: Boolean,
): String = when {
    !address.isNullOrBlank() -> address.take(24)
    probing -> "自检中：定位这一问还没回来"
    hasCoord -> "只有经纬度、没地址：合作方回了坐标但没做地址解析（要地址文案得请对方开解析）"
    issue != null -> "没地址：这轮自检没走完，原因见下面「自检未完成」那行"
    !everOk -> "没地址：这台还没自检过"
    else -> "没地址：定位回包是空的，这一项要找合作方确认这台设备回不回"
}

/** 电量/油量：不能没查过就断言"该型号不上报"，那句得留给合作方说 */
internal fun dkEnergyLine(
    probing: Boolean, chargePercent: Int?, oilVolumeMl: Int?, issue: String?, everOk: Boolean,
): String = when {
    chargePercent != null -> "$chargePercent%" +
        (oilVolumeMl?.let { " · 油 %.1f L".format(it / 1000.0) } ?: "")
    oilVolumeMl != null -> "油量 %.1f L（电量这项没回）".format(oilVolumeMl / 1000.0)
    probing -> "自检中：等车况回包"
    issue != null -> "没数：这轮自检没走完，原因见下面「自检未完成」那行"
    !everOk -> "没数：这台还没自检过"
    else -> "电量和油量都没回：定位器不一定接这两路，是否上报要问合作方，别在这里替它下结论"
}

/**
 * 值行的颜色。**只有真读数才配语义色**：上一版这里整行跟着卡片状态走 `Tone.Ok`，
 * 于是"没数：这台还没自检过"是绿的 —— 绿色在这套色板里唯一的说法是"正常"，
 * 给一句空白发通行证，比它旁边的红字更容易骗到现场的人（§5.2 第 2 条）。
 */
internal fun dkRowTone(hasReading: Boolean, probing: Boolean): Tone =
    if (hasReading) Tone.Ok else if (probing) Tone.Wait else Tone.Neutral

@Composable
fun DigitalKeyCard(s: CardScope) {
    val app = s.app
    val configured by app.digitalKeyConfiguredFlow.collectAsState()
    val dk by app.digitalKey.collectAsState()
    val tone = when {
        dk.probing -> Tone.Wait
        !configured -> Tone.Neutral
        dk.issue != null -> Tone.Alert
        else -> Tone.Ok
    }
    InkCard(icon = MIcons.key, tone = tone) {
        // 标题不再自己带第二枚钥匙图标：卡栏已经有一枚，两张同图并排是"配饰堆两件"，
        // 而且内联那枚和标题栏图标对不齐，截图里看就是重影
        CardTitle(
            "数字钥匙",
            trailing = when {
                !configured -> "未接入"
                dk.probing -> "自检中"
                dk.issue != null -> "自检未过"
                else -> "已接入"
            },
        )
        Text(dkAccessLine(configured, dk.probing), style = Type.Caption, color = Ink.TextLow)
        if (!configured) {
            // 评审 #4（1.29.55）：配置从哪来、凭证为什么在这里，这类"旁观者说明"收进问号浮窗，
            // 不再常驻两行占卡 —— 想知道的人点一下才看，不知道的人少读两行
            Row(horizontalArrangement = Arrangement.spacedBy(Grid.x4), verticalAlignment = Alignment.CenterVertically) {
                Text("还没接入：需要一份合作方配置", style = Type.Caption, color = Ink.TextMid)
                HelpTip("配置文件从哪来", DK_SOURCE_NOTE)
            }
        } else {
            Text("凭证来源：" + s.app.digitalKeySourceLabel(), style = Type.Caption, color = Ink.TextMid)
        }
        // **配置类动作不给框**。上一版这张卡上六枚一模一样的描边按钮，把"改这台手机上的配置"
        // 和"动那辆车"画成了同一件事，而后者才是唯一该被强调的；红也只剩给车真动作。
        // 触摸下限仍在（GhostAction 自己撑到 48dp），只是不再每枚都戴一圈边框。
        // 评审 #4（1.29.55）：换配置降级为工程模式动作 —— 换一份配置是彩排工具不是车主动作，
        // 卡上只留「重新自检」；配置导入入口在工程模式「模型与声音」组旁的「数字钥匙配置」组。
        Row(horizontalArrangement = Arrangement.spacedBy(Grid.x8)) {
            GhostAction("重新自检") {
                if (!configured) app.say("先在工程模式导入配置，自检才有东西可查") else app.probeDigitalKey()
            }
        }
        if (configured) {
            // 修订版 P1#8（owner 评论 12）：未自检过时整组车况行收成一行引导，别用三行「没数」占卡；
            // 自检过（或正在自检）才展开完整对照区。
            val everOk = dk.lastOkMs != null
            val probing = dk.probing
            if (!everOk && !probing && dk.accOn == null && dk.extVoltageDv == null && dk.parkAddress.isNullOrBlank()) {
                BlockError(dk.issue?.let { "自检未完成：$it" } ?: "没数：先点「重新自检」，鉴权→车况→定位逐项回")
                Text("自检通过后这里展开：车辆状态 / 定位 / 电量油量。", style = Type.Caption, color = Ink.TextLow)
            } else {
                val hasVehicle = dk.accOn != null || dk.extVoltageDv != null
                val hasCoord = dk.parkLng != null && dk.parkLat != null
                ValueRow(
                    "车辆状态",
                    dkVehicleLine(dk.probing, dk.accOn, dk.extVoltageDv, dk.issue, everOk),
                    tone = dkRowTone(hasVehicle, dk.probing),
                )
                ValueRow(
                    "定位",
                    dkParkLine(dk.probing, dk.parkAddress, hasCoord, dk.issue, everOk),
                    tone = dkRowTone(!dk.parkAddress.isNullOrBlank() || hasCoord, dk.probing),
                )
                ValueRow(
                    "电量/油量",
                    dkEnergyLine(dk.probing, dk.chargePercent, dk.oilVolumeMl, dk.issue, everOk),
                    tone = dkRowTone(dk.chargePercent != null || dk.oilVolumeMl != null, dk.probing),
                )
                dkProbeAgeLine(dk.lastOkMs, System.currentTimeMillis())?.let {
                    Text(it, style = Type.Mono, color = Ink.TextMid)
                }
                dk.issue?.let {
                    // 自检没过要把原因留在卡上，不能只闪在提示条里：现场要照着这句话去对合作方。
                    // 整句红字在这套深色底上和别的红一起变成噪声，改回"一点红 + 正常字色"（同 BlockError 那条纪律）
                    BlockError("自检未完成：$it")
                }
                CollapsableNote("为什么不换算进整车状态", "云端里程是区间值、油量没有油箱容量标定，所以不换算进「整车状态」那一张卡。")
            }
        }
        // —— 寻车段（评审 #5，1.29.55：寻车并入数字钥匙卡）——
        // 原「寻车」卡整卡搬进来：找车要用的两样东西（车现在在哪=合作方定位、上次停哪=记的车位）
        // 本来就和钥匙自检同源，单独一张卡等于把一件事拆两处看。
        // 「记一次车位」改口为「标记当前手机定位」—— 原话让车主以为记的是车的位置，实际记的是手机 GNSS。
        ParkingSection(s, dk.parkAddress)
        if (configured) {
            // owner 12-03 评论追问「开锁、解锁…我看还没实现」。接口文档确实有这两项，但没给正式枚举写法；
            // 12-07 实测锁门换写法后通了、解锁还不行 —— 现在两颗按钮都把**要发出去的那串原文**写出来，
            // 发送时先按这套，不通自动换另一套再试一次，通了记住并亮「上次成功」。
            // 评审 #4（1.29.55）：按钮简化成 解锁/锁门 两颗 + 图标；写法切换收进「换写法」一行 GhostAction，
            // 原文照旧完整展示（owner 截图里写法名被挤没的账还挂着，不能回退）。
            val lockDoor by app.lockDoorWire.collectAsState()
            val unlockDoor by app.unlockDoorWire.collectAsState()
            val lastSuccess by app.doorLastSuccess.collectAsState()
            Row(horizontalArrangement = Arrangement.spacedBy(Grid.x8), modifier = Modifier.fillMaxWidth()) {
                KeyAction("解锁", alert = true, fill = true, icon = MIcons.lockOpen) {
                    app.doorCommand(AppRuntime.DoorAction.Unlock)
                }
                KeyAction("锁门", alert = true, fill = true, icon = MIcons.lockClosed) {
                    app.doorCommand(AppRuntime.DoorAction.Lock)
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(Grid.x8), verticalAlignment = Alignment.CenterVertically) {
                GhostAction("解锁写法：" + unlockDoor.wire) { app.toggleUnlockDoorWire() }
                GhostAction("锁门写法：" + lockDoor.wire) { app.toggleLockDoorWire() }
            }
            lastSuccess?.let {
                Text(it, style = Type.Caption, color = Ink.TextLow)
            }
            // 该动手的下一步留在明面上（这句承担的就是"下一步该干什么"），
            // 写法为什么有两个这种工程口径收进说明里，不占第一屏
            Text("要先在「我的」放开「不可逆动作」，再点第二次才发送。", style = Type.Caption, color = Ink.TextLow)
            CollapsableNote(
                "开门怎样才算执行了",
                "是车辆真动作：先发指令、只有车辆回执才算执行，不通会自动换另一套写法再试一次。" +
                    "解锁/锁门的写法合作方都没统一，哪套通了它自己记住；" +
                    "卡上会留下发出的写法、合作方 code 和回包原文。",
            )
        }
    }
}

/**
 * 寻车段（评审 #5，1.29.55，从「寻车」卡整段并入数字钥匙卡）。
 * - trailing 改口「标记当前手机定位」：原话「记一次车位」让车主以为记的是车的位置，
 *   实际记的是手机此刻 GNSS —— 名字说真话，这是产品自己的责任。
 * - 「备注」：标记时弹一层对话框可顺手填一句（"B2 电梯口第三根柱子"），
 *   找车时和坐标一起念 —— 111m 内的三位小数指不到具体车位，备注才是真正能对上的那行字。
 * - 没定位就不摆两行 `--`：那两行说的和"还没有定位"是同一件事。
 */
@Composable
private fun ParkingSection(s: CardScope, cloudParkAddress: String?) {
    val app = s.app
    val spot by app.parkingSpot.collectAsState()
    val spotNote by app.parkingSpotNote.collectAsState()
    var noteDraftOpen by rememberSaveable { mutableStateOf(false) }
    var noteDraft by rememberSaveable { mutableStateOf("") }

    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        Row(horizontalArrangement = Arrangement.spacedBy(Grid.x8), verticalAlignment = Alignment.CenterVertically) {
            Icon(MIcons.parking, contentDescription = null, tint = Ink.TextMid, modifier = Modifier.size(18.dp))
            Text("寻车", style = Type.Title)
            HelpTip("车位是怎么记的", "标记的是**手机此刻的定位**（车机定位还没接），所以在车位上、站在车边点它才准。备注帮你记住车位号，坐标只能指到大约百米。")
        }
        Text(if (spot != null) "重标一次" else "标记当前手机定位", style = Type.Caption, color = Ink.Sat,
            modifier = Modifier
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                ) { noteDraft = spotNote ?: ""; noteDraftOpen = true }
                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                .padding(horizontal = Grid.x4),
        )
    }
    val spotV = spot
    if (spotV != null) {
        ValueRow("车位", spotV.describe())
        if (spotNote.isNotBlank()) ValueRow("备注", spotNote)
        val ageS = ((System.currentTimeMillis() - spotV.atMs) / 1000).coerceAtLeast(0)
        ValueRow("记于", if (ageS >= 3600) "%.1f 小时前".format(ageS / 3600.0)
            else if (ageS >= 60) "%.0f 分钟前".format(ageS / 60.0) else "刚刚")
    } else {
        Text("还没标记过车位：站在车边点「标记当前手机定位」；接入数字钥匙的话自检会带车的定位", style = Type.Caption, color = Ink.TextLow)
    }
    // 合作方定位优先：那是"车现在在哪"，手机记的车位只是"最后一次停车时我在哪"
    if (!cloudParkAddress.isNullOrBlank()) {
        Text("车现在的定位（数字钥匙自检）：$cloudParkAddress", style = Type.Caption, color = Ink.TextMid)
    }

    if (noteDraftOpen) {
        AlertDialog(
            onDismissRequest = { noteDraftOpen = false },
            title = { Text("标记车位", color = Ink.TextHigh) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(Grid.x8)) {
                    Text("用手机此刻的定位标记车的位置；可以顺手写一句备注（车位号、柱子、电梯口）。", color = Ink.TextMid, style = Type.Caption)
                    BasicTextField(
                        value = noteDraft,
                        onValueChange = { noteDraft = it.take(40) },
                        singleLine = true,
                        textStyle = Type.Body.copy(color = Ink.TextHigh),
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(Ink.Sunk, RoundedCornerShape(Round.Chip))
                            .padding(horizontal = Grid.x12, vertical = Grid.x8),
                        decorationBox = { inner ->
                            if (noteDraft.isEmpty()) Text("备注：B2 电梯口左转（可不填)", style = Type.Body, color = Ink.TextLow)
                            inner()
                        },
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val ok = app.recordParkingSpot()
                    if (ok) {
                        app.saveParkingSpotNote(noteDraft.trim())
                        val sp = app.parkingSpot.value
                        app.say(if (noteDraft.isBlank()) "车位记下了 ${sp?.describe()}" else "车位记下了 ${sp?.describe()}，备注：${noteDraft.trim()}")
                    } else {
                        app.say("这次没记上：手机定位无效（到开阔处等一下再点）")
                    }
                    noteDraftOpen = false
                }) { Text("标记", color = Ink.Sat) }
            },
            dismissButton = {
                TextButton(onClick = { noteDraftOpen = false }) { Text("算了", color = Ink.TextMid) }
            },
            containerColor = Ink.Card,
        )
    }
}

/**
 * 带框的动作按钮。在数字钥匙这张卡上它只剩**车辆真动作**在用：同一张卡里"改配置"和"开车门"
 * 不能长一样，而该被强调的是后者。[fill] 给单独占一行的（解锁/锁门），其余并排的不撑满。
 */
@Composable
internal fun KeyAction(label: String, alert: Boolean = false, fill: Boolean = false, icon: ImageVector? = null, onClick: () -> Unit) {
    OutlinedButton(
        onClick = onClick,
        modifier = Modifier.then(if (fill) Modifier.fillMaxWidth() else Modifier).defaultMinSize(minHeight = 48.dp),
        shape = RoundedCornerShape(Round.Chip),
        // 真动作自己带框色：普通动作外框是结构灰，车辆真动作外框是 Alert ——
        // 同卡里"改配置"和"开车门"不能长一样（上面注释的那条），现在一眼分得开。
        // 淡底只上 0.10：再亮 Alert 字压上去就掉出 AA 4.5（实算 4.5~4.7 之间），框比底用力
        border = BorderStroke(1.dp, if (alert) Ink.Alert else Ink.Outline),
        colors = ButtonDefaults.outlinedButtonColors(
            contentColor = if (alert) Ink.Alert else Ink.Sat,
            containerColor = if (alert) Ink.Alert.copy(alpha = 0.10f) else Color.Transparent,
        ),
        contentPadding = PaddingValues(horizontal = Grid.x8, vertical = Grid.x4),
    ) {
        // 颜色写在 Text 上，不指望按钮的 contentColor：[Type.Body] 自带 `color = TextHigh`，
        // 显式字色会盖掉 contentColor —— 实拍截图里 alert 按钮的字色一直被盖成白的，
        // 那枚 alert 参数从来没生效过。真动作看着和普通按钮一样，是这一版要修的第 0 条
        // 评审 #4（1.29.55）：动作按钮先给一枚语义图标，字跟着图标走——
        // 解锁/锁门这两颗字样长得太像（只差一个字），图标先行才扫得出哪颗是哪颗
        icon?.let {
            Icon(it, contentDescription = null, tint = if (alert) Ink.Alert else Ink.Sat, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(Grid.x4))
        }
        Text(label, style = Type.Body.copy(color = if (alert) Ink.Alert else Ink.Sat), maxLines = 1)
    }
}
