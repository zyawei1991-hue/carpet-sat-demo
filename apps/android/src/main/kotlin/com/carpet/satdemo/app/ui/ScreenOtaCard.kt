package com.carpet.satdemo.app.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.app.NotificationManagerCompat
import com.carpet.satdemo.app.OtaCopy
import com.carpet.satdemo.app.ScreenOtaStore
import com.carpet.satdemo.core.screen.OtaFailReason
import com.carpet.satdemo.core.screen.OtaPhase
import com.carpet.satdemo.core.watch.NotifyForward
import com.carpet.satdemo.app.ui.Grid
import com.carpet.satdemo.app.ui.Ink
import com.carpet.satdemo.app.ui.SectionHead
import com.carpet.satdemo.app.ui.Type

/**
 * 圆屏固件 OTA 的那一段（1.29.69 一期，挂在「我的设备」卡里）。
 *
 * 界面纪律两条：
 * - **只给阶段、不编百分比** —— 固件只有 4 个终态回执，没有进度数，谁编谁撒谎；
 * - 状态说的是**事实**不是愿望：「已发指令，等受理」「没递到」分开写，
 *   回滚和失败分开写（[OtaPhase.RolledBack] vs [OtaPhase.Failed]）。
 */
@Composable
fun ScreenOtaSection(
    store: ScreenOtaStore,
    onCheck: () -> Unit,
    onUpgrade: () -> Unit,
    onRetry: () -> Unit,
) {
    val phase by store.phase.collectAsState()
    val pairing by store.pairing.collectAsState()
    val bleHint by store.bleHint.collectAsState()

    // 12-29 批二④：OTA 段已提为「我的」页首屏独立卡（MeTab），卡标题「圆屏固件升级」，
    // 这里只留一句说明，不再重复 HairLine + SectionHead。
    Text("查版本、升级都在这；升级时圆屏会重启一次", style = Type.Caption, color = Ink.TextLow)
    val (line, bad) = phaseLine(phase)
    Text(line, style = Type.Caption, color = if (bad) Ink.Sat else Ink.TextMid)
    pairingLine(pairing)?.let { Text(it, style = Type.Caption, color = Ink.TextHigh) }
    // 12-21：升级链路各环节的现场提示（搜圆屏中/没搜到/握手已发）——原来只进工程页日志，页面上看不见
    bleHint?.let { Text(it, style = Type.Caption, color = Ink.TextHigh) }
    when (phase) {
        is OtaPhase.Idle -> GhostAction("检查新版本") { onCheck() }
        // 配对握手在进行/等按键时不放「升级」——手一抖就是两条指令；
        // 配对确认（Active）后放出来是安全的：那条走的是"已确认立刻发"的路
        is OtaPhase.UpdateAvailable -> when (pairing) {
            ScreenOtaStore.PairingUi.Idle, is ScreenOtaStore.PairingUi.Active -> GhostAction("升级") { onUpgrade() }
            else -> Unit
        }
        is OtaPhase.Failed, is OtaPhase.RolledBack, is OtaPhase.NeedsWifi ->
            GhostAction("重试") { onRetry() }
        else -> Unit // Checking / 进行中：不放按钮，免得手一抖发两条指令
    }
}

private fun phaseLine(p: OtaPhase): Pair<String, Boolean> = when (p) {
    is OtaPhase.Idle -> "还没查过圆屏固件版本" to false
    is OtaPhase.Checking -> "正在查版本…" to false
    is OtaPhase.UpToDate -> "已是最新：${p.current}" to false
    is OtaPhase.UpdateAvailable ->
        "有新版 ${p.latest}（当前 ${p.current}）；升级指令发给圆屏后，固件包由圆屏自己下载" to false
    is OtaPhase.AwaitingReceipt -> OtaCopy.AWAITING_RECEIPT to false
    is OtaPhase.Downloading -> "圆屏正在下载固件…" to false
    is OtaPhase.Rebooting -> "圆屏正在重启应用新固件…" to false
    is OtaPhase.Verifying -> "圆屏已回来，正在核对版本…" to false
    is OtaPhase.Success -> "升级完成：${p.from} → ${p.to}" to false
    is OtaPhase.RolledBack -> "圆屏回滚了：现在是 ${p.current}（${p.tried} 没留住），可以重试" to true
    is OtaPhase.NeedsWifi -> "圆屏没有网络：先给圆屏连上 Wi-Fi，再点重试" to true
    is OtaPhase.Failed -> {
        // 12-29 批二④：屏回 confirm_required 时给明确 BOOT 确认提示，不笼统说「要重新配对」；
        // error_operation_in_progress 给可执行的「稍后重试」。detail 仍如实附在后面留证。
        val detail = p.detail?.let { "（$it）" } ?: ""
        "没成：${reasonLine(p.reason, p.detail)}$detail" to true
    }
}

internal fun reasonLine(r: OtaFailReason, detail: String? = null): String = when (r) {
    OtaFailReason.MANIFEST_UNREACHABLE -> "查不到版本清单（网络不通或地址不对）"
    OtaFailReason.BAD_MANIFEST -> "版本清单不合法（字段缺或版本号看不懂）"
    OtaFailReason.SCREEN_OFFLINE -> "圆屏还没连上手机 —— 连上才查得到当前版本"
    OtaFailReason.NOT_DELIVERED -> "升级指令没递到圆屏（3 秒没有回执）"
    OtaFailReason.SCREEN_FAILED -> "圆屏报告升级失败"
    OtaFailReason.DOWNLOAD_TIMEOUT -> "圆屏下载超时（3 分钟没见重启）"
    OtaFailReason.VERIFY_WINDOW_EXPIRED -> "圆屏重启后 5 分钟内没验上版本"
    OtaFailReason.FW_UNREADABLE -> "圆屏报回来的固件版本号看不懂"
    OtaFailReason.PAIRING_REQUIRED ->
        if (detail?.contains("confirm", ignoreCase = true) == true) OtaCopy.CONFIRM_REQUIRED
        else OtaCopy.PAIRING_REQUIRED
    OtaFailReason.BUSY -> OtaCopy.OPERATION_IN_PROGRESS
}

private fun pairingLine(p: ScreenOtaStore.PairingUi): String? = when (p) {
    ScreenOtaStore.PairingUi.Idle -> null
    ScreenOtaStore.PairingUi.Handshaking -> "正在与圆屏配对…"
    ScreenOtaStore.PairingUi.NeedButtonPress -> OtaCopy.NEED_BUTTON_PRESS
    is ScreenOtaStore.PairingUi.Active -> "配对已确认（120 秒内有效）"
    is ScreenOtaStore.PairingUi.Failed -> "配对：${p.reason}"
}

/**
 * 手表连接/配对入口（12-21 用户要求：与「连接圆屏」同页——它也是一种硬件连接，
 * 不该只藏在工程页）。扫表只显示 GTR2 系（WatchProbe 内已过滤），连 MAC → 配对 →
 * 推测试告警验通道；红线闸在 core WatchBridge（11 条），这里只搬状态。
 * 工程页「真表 BLE 探测（只读）」保留作 UUID 枚举调试用。
 */
@Composable
fun WatchSection(app: com.carpet.satdemo.app.AppRuntime) {
    val watchState by app.starmaxWatch.state.collectAsState()
    val watchDevices by app.starmaxWatch.devices.collectAsState()
    val watchLog by app.starmaxWatch.log.collectAsState()
    SectionHead("配对手表", "表先用星迈官方 App（Runmefit）配对，再回这里连接；告警上腕走 11 条红线闸")
    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
        Button(onClick = { app.starmaxWatch.scan() }) { Text("扫表") }
        Spacer(Modifier.width(Grid.x8))
        Text("状态：$watchState", style = Type.Body)
    }
    if (watchDevices.isNotEmpty()) {
        Text("扫到 ${watchDevices.size} 台，点一台连接：", style = Type.Caption, color = Ink.TextHigh)
        watchDevices.forEach { entry ->
            val mac = entry.substringBefore("|")
            Button(
                onClick = { app.starmaxWatch.connect(mac) },
                colors = ButtonDefaults.buttonColors(containerColor = Ink.Track, contentColor = Ink.TextHigh),
                modifier = Modifier.fillMaxWidth(),
            ) { Text(entry, style = Type.Caption) }
        }
    }
    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
        Button(onClick = { app.starmaxWatch.pair() }) { Text("配对") }
        Spacer(Modifier.width(Grid.x8))
        Button(onClick = { app.watchPushTestAlert() }) { Text("推测试告警") }
        Spacer(Modifier.width(Grid.x8))
        Button(onClick = { app.starmaxWatch.disconnect() }) { Text("断开") }
    }
    JudgeTypeRow(app)
    WatchNotifyRows(app)
    if (watchLog.isNotEmpty()) {
        Text(
            watchLog,
            style = Type.Caption.copy(fontFamily = FontFamily.Monospace),
            color = Ink.TextMid,
        )
    }
}

/** 判别实验开关行（12-21）：Other=兜底类型表端大概率不渲染，Wechat=专属图标类型；推一次切一次对照 */
@Composable
private fun JudgeTypeRow(app: com.carpet.satdemo.app.AppRuntime) {
    val judge by app.starmaxWatch.judgeWechat.collectAsState()
    // 12-21 现场实测：说明文案塞进同一行 Row 会被挤成一字一行竖排——按钮一行、说明另起一行
    Column {
        Button(
            onClick = { app.starmaxWatch.judgeWechat.value = !judge },
            colors = if (judge) ButtonDefaults.buttonColors(containerColor = Ink.Track, contentColor = Ink.TextHigh)
            else ButtonDefaults.buttonColors(),
        ) {
            Text(if (judge) "推送类型：Wechat(10)·判别实验" else "推送类型：Other(18)·现状兜底")
        }
        Text(
            "表无反应时切一下类型各推一次：能显示=类型问题，仍不显示=查表端通知开关/绑定",
            style = Type.Caption, color = Ink.TextMid,
        )
    }
}

/**
 * 通知上腕开关 + 权限引导（12-22）。三条通道各一个开关（默认开），下面把三项前置条件
 * 摊开显示：通知使用权（微信/短信主干道，只能跳系统页勾选）、电话状态、短信——
 * 后两个是运行时弹窗权限，按钮就地申请。批完权限调 [AppRuntime.startMonitors] 补挂广播
 * （那里面的 WatchNotifyFeed.start 幂等，重复调没事）。
 */
@Composable
private fun WatchNotifyRows(app: com.carpet.satdemo.app.AppRuntime) {
    val ctx = LocalContext.current
    // 系统页/弹窗回来之后重算一遍权限状态：12-21 的教训，状态行要能自己更新
    var permTick by rememberSaveable { mutableStateOf(0) }
    val listenerOn = remember(permTick) {
        NotificationManagerCompat.getEnabledListenerPackages(ctx).contains(ctx.packageName)
    }
    val phoneOk = remember(permTick) {
        ContextCompat.checkSelfPermission(ctx, Manifest.permission.READ_PHONE_STATE) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED
    }
    val smsOk = remember(permTick) {
        ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECEIVE_SMS) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED
    }
    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        permTick++
        if (it) app.startMonitors() // 批下来立刻补挂广播接收器，不用等回前台
    }
    val fwdWechat by app.watchFwdWechat.collectAsState()
    val fwdSms by app.watchFwdSms.collectAsState()
    val fwdPhone by app.watchFwdPhone.collectAsState()
    val note by app.watchNotifyNote.collectAsState()
    val bound by app.listenerBound.collectAsState()
    val events by app.watchEventLog.collectAsState()

    Column {
        FwdSwitchRow("微信消息上腕", fwdWechat) { app.setWatchFwd(NotifyForward.Source.Wechat, it) }
        FwdSwitchRow("短信上腕", fwdSms) { app.setWatchFwd(NotifyForward.Source.Sms, it) }
        FwdSwitchRow("来电提醒上腕", fwdPhone) { app.setWatchFwd(NotifyForward.Source.Phone, it) }

        // 12-22 诊断专版：三行硬结论——不用看懂日志，直接把这三个词发出去就能定位
        val wxCount = events.count { it.contains("com.tencent.mm") }
        Text(
            "① 监听服务：" + if (bound) "已绑定（系统能把通知递进 App）" else "未绑定（系统没递通知进来）",
            style = Type.Caption, color = if (bound) Ink.TextMid else Ink.Sat,
        )
        Text(
            "② 微信事件：${if (wxCount > 0) "进过 ${wxCount} 条（最近见下方事件区）" else "一条都没进过 App"}",
            style = Type.Caption, color = if (wxCount > 0) Ink.TextMid else Ink.Sat,
        )
        Text("③ 自检结论：${if (note.isNotEmpty()) note else "未测（点监听自检）"}", style = Type.Caption, color = Ink.TextMid)

        // 12-22 现场二分：走通知通路推一条模拟微信，区分"通道问题"还是"事件源头问题"
        Row(verticalAlignment = Alignment.CenterVertically) {
            Button(onClick = { app.watchPushTestNotify() }) { Text("推测试通知") }
            Spacer(Modifier.width(Grid.x8))
            Button(onClick = { app.startListenerSelfTest() }) { Text("监听自检") }
            Spacer(Modifier.width(Grid.x8))
            Button(onClick = { app.exportWatchDiagnostics() }) { Text("导出诊断") }
        }

        // 12-22 诊断专版：事件环形缓冲直接列在页面上（微信来没来一目了然）
        if (events.isNotEmpty()) {
            Text("事件流（最近 ${events.size} 条）：", style = Type.Caption, color = Ink.TextMid)
            Text(
                events.takeLast(15).joinToString("\n"),
                style = Type.Caption.copy(fontFamily = FontFamily.Monospace),
                color = Ink.TextMid,
            )
        }

        // 前置条件三行：绿=已就绪；点右侧按钮去补齐
        CondRow(
            label = if (listenerOn) "通知使用权：已开启" else "通知使用权：未开启（微信/短信收不到）",
            ok = listenerOn,
            actionText = "去开启",
        ) {
            runCatching {
                ctx.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }.onFailure {
                // 个别 ROM 不认这个 action，退回本应用通知页
                runCatching {
                    ctx.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                        .setData(Uri.fromParts("package", ctx.packageName, null))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
            }
        }
        CondRow(
            label = if (phoneOk) "电话状态：已授权" else "电话状态：未授权（来电提醒收不到）",
            ok = phoneOk,
            actionText = "授权",
        ) { permLauncher.launch(Manifest.permission.READ_PHONE_STATE) }
        CondRow(
            label = if (smsOk) "短信权限：已授权" else "短信权限：未授权（短信备用通路不可用）",
            ok = smsOk,
            actionText = "授权",
        ) { permLauncher.launch(Manifest.permission.RECEIVE_SMS) }

        if (note.isNotEmpty()) {
            Text(note, style = Type.Caption, color = Ink.TextHigh)
        }
        // 12-22 鸿蒙保活引导：微信/来电都在后台进来，App 被系统管控=事件全丢。
        // 一键申请电池优化白名单；华为/鸿蒙还要在「应用启动管理」里手动放行
        Button(
            onClick = {
                runCatching {
                    ctx.startActivity(Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
                        .setData(Uri.parse("package:${ctx.packageName}"))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
            },
        ) { Text("申请后台保活（电池优化白名单）") }
        Text(
            "华为/鸿蒙必做：设置→应用→应用启动管理→本App→改为「手动管理」并打开 自启动/关联启动/后台活动 三个开关——鸿蒙默认自动管理会杀后台，微信/短信/来电事件就全收不到（华为手表能收消息走的是华为自家通道，不经本App）",
            style = Type.Caption, color = Ink.TextMid,
        )
        Text(
            "微信走通知使用权（勾选后无需其它权限）；短信另有广播备用路；来电只在响铃且能看到号码时推一次",
            style = Type.Caption, color = Ink.TextMid,
        )
    }
}

/** 一个通道一行开关（12-21 教训：一行一件事，别把开关和长文案挤进同一 Row） */
@Composable
private fun FwdSwitchRow(label: String, on: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = Type.Body, color = Ink.TextHigh)
        Spacer(Modifier.width(Grid.x8))
        Switch(
            checked = on,
            onCheckedChange = onChange,
            colors = SwitchDefaults.colors(),
        )
    }
}

/** 权限状态一行：左文案右按钮，跳系统页/弹授权都从这走 */
@Composable
private fun CondRow(label: String, ok: Boolean, actionText: String, onAction: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = Type.Caption, color = if (ok) Ink.TextMid else Ink.Sat)
        if (!ok) {
            Spacer(Modifier.width(Grid.x8))
            Button(
                onClick = onAction,
                colors = ButtonDefaults.buttonColors(containerColor = Ink.Track, contentColor = Ink.TextHigh),
            ) { Text(actionText, style = Type.Caption) }
        }
    }
}
