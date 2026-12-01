package com.carpet.satdemo.app.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/**
 * 数字钥匙（合作方风控在线）整合卡（owner 11-30：「应该把数字钥匙功能整合到一起，
 * 现在还是太乱了。然后说要上传配置文件是啥意思？哪里去搞配置文件？」）。
 *
 * 一件事本来在一页上分散在三处：**配置文件从哪来**只在那记按钮点了之后弹系统选择器时
 * 随口说一句、**车况/定位**在整车状态卡、**熄火**在常用操作里。用户要的是"钥匙这件事在哪一页的哪一块"。
 * 这一张卡就是那"一块"：接入、配置来源、自检修项、真实定位、熄火，都在同一处，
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
    configured -> "已接入：这台的熄火、车况、定位走合作方开放平台"
    else -> "未接入：需要合作方给的配置（appid / key / imei 三行文本），不是应用里能生成的东西"
}

/** 配置文件的出处。这句必须写在卡上：owner 11-30 的"哪里去搞配置文件"就是缺这一句 */
internal const val DK_SOURCE_NOTE =
    "配置从车辆网合作方对接人处取得，形如 appid=… / key=… / imei=…；导入后只存手机私有目录，不进仓库、界面不回显。"

@Composable
fun DigitalKeyCard(s: CardScope) {
    val app = s.app
    val configured by app.digitalKeyConfiguredFlow.collectAsState()
    val dk by app.digitalKey.collectAsState()
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) app.importDigitalKey(uri) { }
    }
    val tone = when {
        dk.probing -> Tone.Wait
        !configured -> Tone.Neutral
        dk.issue != null -> Tone.Alert
        else -> Tone.Ok
    }
    InkCard(icon = MIcons.key, tone = tone) {
        CardTitle(
            "数字钥匙",
            icon = MIcons.key,
            trailing = when {
                !configured -> "未接入"
                dk.probing -> "自检中"
                dk.issue != null -> "自检未过"
                else -> "已接入"
            },
        )
        Text(dkAccessLine(configured, dk.probing), style = Type.Caption, color = Ink.TextLow)
        if (!configured) Text(DK_SOURCE_NOTE, style = Type.Caption, color = Ink.TextMid)
        else Text("凭证来源：" + s.app.digitalKeySourceLabel(), style = Type.Caption, color = Ink.TextMid)
        Row(horizontalArrangement = Arrangement.spacedBy(Grid.x8)) {
            KeyAction(if (configured) "换一份配置" else "导入配置") {
                app.say(if (configured) "换配置：新文件读不到会保留原来那份" else "选择合作方给的配置文本文件（appid / key / imei）")
                pick.launch("*/*")
            }
            KeyAction("重新自检") {
                if (!configured) app.say("先导入配置，自检才有东西可查") else app.probeDigitalKey()
            }
        }
        if (configured) {
            ValueRow(
                "车辆状态",
                when {
                    dk.probing -> null
                    dk.accOn == null && dk.extVoltageDv == null -> "自检后才有数"
                    else -> (dk.accOn?.let { if (it) "点火" else "熄火" } ?: "ACC 无") +
                        (dk.extVoltageDv?.let { " · 外压 %.1fV".format(it / 10.0) } ?: "")
                },
                tone = tone,
            )
            ValueRow("定位", dk.parkAddress?.take(24) ?: if (dk.probing) null else "自检后才有")
            val charge = dk.chargePercent
            val oilMl = dk.oilVolumeMl
            ValueRow(
                "电量/油量",
                when {
                    charge != null -> "$charge%"
                    oilMl != null -> "%.1f L".format(oilMl / 1000.0)
                    else -> "该型号不上报"
                },
            )
            dkProbeAgeLine(dk.lastOkMs, System.currentTimeMillis())?.let {
                Text(it, style = Type.Mono, color = Ink.TextMid)
            }
            dk.issue?.let {
                // 自检没过要把原因留在卡上，不能只闪在提示条里：现场要照着这句话去对合作方
                Text("自检未完成：$it", style = Type.Caption, color = Ink.Alert)
            }
            Text("云端里程是区间值、油量没有油箱容量标定，所以不换算进「整车状态」那一张卡。", style = Type.Caption, color = Ink.TextLow)
        }
        OutlinedButton(
            onClick = {
                if (configured) {
                    app.remoteEngineStop()
                } else {
                    // 不再在这记按钮上直接弹系统文件选择器（owner 11-29/11-30：点了像没反应、也不知道要的是什么文件）
                    app.say("远程熄火要先接入合作方配置：点这张卡上的「导入配置」")
                }
            },
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
            shape = RoundedCornerShape(Round.Chip),
            border = BorderStroke(1.dp, Ink.Outline),
            colors = ButtonDefaults.outlinedButtonColors(
                contentColor = Ink.Alert, containerColor = Color.Transparent,
            ),
            contentPadding = PaddingValues(horizontal = Grid.x8, vertical = Grid.x4),
        ) { Text("远程熄火（不可逆）", style = Type.Body) }
        Text("熄火是车辆真动作：先发指令、只有车辆回执才算执行；结果不明时这卡不会替你重发。", style = Type.Caption, color = Ink.TextLow)
    }
}

/** 48dp 触摸下限的同一条纪律（见 SceneShell 的 MiniAction）：文字动作要撑到手指够得着 */
@Composable
internal fun KeyAction(label: String, onClick: () -> Unit) {
    OutlinedButton(
        onClick = onClick,
        modifier = Modifier.defaultMinSize(minHeight = 48.dp),
        shape = RoundedCornerShape(Round.Chip),
        border = BorderStroke(1.dp, Ink.Outline),
        colors = ButtonDefaults.outlinedButtonColors(contentColor = Ink.Sat),
    ) { Text(label, style = Type.Body, maxLines = 1) }
}
