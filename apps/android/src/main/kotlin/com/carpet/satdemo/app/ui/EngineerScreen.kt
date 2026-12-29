package com.carpet.satdemo.app.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.carpet.satdemo.app.AppRuntime
import com.carpet.satdemo.app.BuildConfig
import com.carpet.satdemo.core.protocol.DialogSource

/**
 * 工程模式。**这就是原来那个演示控制台，整体搬进来的，能力一条没丢**：
 * 彩排开关、星历源切换、固件升级演示、SOS、事件日志、线路原文窗。
 *
 * 它和产品界面共用同一份状态渲染：那几行字仍然出自 `DemoRuntime.consoleText()`，
 * 和桌面彩排台读的是同一个函数（§5.2）。产品页给人看结论，这一页给人看为什么。
 */
/**
 * GT1005 那一档状态 → 人话。原来这里直接把 `BleBytePipe.state` 的英文值打在屏上
 * （「状态：scan-failed」），现场读得出"失败了"，读不出"下一步做什么"。
 * 名单与写入点同一处：`BleBytePipe.state` 写 idle/scanning/linking/scan-failed/disconnected/linked/closed，
 * `AppRuntime._bleState` 另写 connecting/failed —— 9 个。加状态时要连这张表一起加，
 * 单测先失败，不至于让界面上冒出一句没人认得的原文。
 */
internal val bleStateNames = listOf(
    "idle", "connecting", "scanning", "linking", "linked",
    "disconnected", "scan-failed", "failed", "closed",
)

internal fun bleStatusLabel(state: String): String = when (state) {
    "idle" -> "还没发起过"
    "connecting" -> "正在起链路"
    "scanning" -> "在扫广播"
    "linking" -> "扫到了，正在握手"
    "linked" -> "已连上"
    "disconnected" -> "连上又断了"
    "scan-failed" -> "扫描没起来"
    "failed" -> "这一趟没连上"
    "closed" -> "这边断开的"
    else -> state
}

/** 每一档都带一句下一步：工程页是拿来看"为什么"的，不是拿来围观一个状态的 */
internal fun bleStatusNext(state: String): String? = when (state) {
    "idle" -> "点上面那颗键才开始扫"
    "connecting" -> "十几秒内该变成「在扫广播」，一直停在这里就是蓝牙栈没响应"
    "scanning" -> "屏要正在广播 fff0 那一档；迟迟不变成「扫到了」是它没广播，或已被别的手机连着"
    "linking" -> "握手通常一秒内完；卡在这儿多半是屏侧刚重启过"
    "linked" -> "下面「走 BLE 真模组」这档现在可以打开"
    "disconnected" -> "屏断过电、走远了或自己关过蓝牙：再点一次连接"
    "scan-failed" -> "看下面日志里的码：1=上一轮还在扫 2=应用没注册上 3=系统内部错 4=这台不支持扫描 5=硬件资源用尽"
    "failed" -> "多半是这台机器的扫描器起不来：先重启一次屏，别反复点这颗键"
    "closed" -> "是这边主动断的（再点一次连接才有下一轮）"
    else -> null
}

/**
 * 模型清单那一块该说的那句话。**清单空着的时候界面必须有一句能读的话**（owner 反复撞的
 * "点了没反应"就是这个洞）：走扣子时本机不列清单、端点没配齐时没处可问、正常时才轮到"点一个就换"。
 * 三种情况各有各的下一步，不许共用一句沉默。
 */
internal fun aiModelListNote(
    cozeLive: Boolean, endpointConfigured: Boolean, error: String?,
): String = when {
    cozeLive -> "这一包的问答走扣子 Bot：模型档在扣子控制台里定，本机不列清单、点这颗键只会清空。要换档去那边换模型并重新发布。"
    !endpointConfigured -> "端点没配齐（${error ?: "地址/密钥/模型有空项"}）：补全了才列得出清单。"
    else -> "点一个就换，换完直接问一句生效（只动模型名，端点和密钥不碰）。"
}

@Composable
fun EngineerScreen(app: AppRuntime, onBack: () -> Unit) {
    val status by app.status.collectAsState()
    val flags by app.flags.collectAsState()
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .background(Ink.Deep)
            .padding(Grid.x16),
        verticalArrangement = Arrangement.spacedBy(Grid.x12),
    ) {
        Button(
            onClick = onBack,
            colors = ButtonDefaults.buttonColors(containerColor = Ink.Track, contentColor = Ink.TextMid),
            modifier = Modifier.fillMaxWidth(),
        ) { Text("返回产品界面") }

        // T5 装机版本核对：工程页顶就是版本号，不用翻构建日志（owner 11-25：原来这里没版本号）
        val ctx = androidx.compose.ui.platform.LocalContext.current
        val installTime = remember(ctx) {
            runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).firstInstallTime }.getOrDefault(0L)
        }
        Text(
            "v${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}) · 装机 " +
                android.text.format.DateFormat.format("yyyy-MM-dd HH:mm", installTime),
            style = Type.Caption,
            color = Ink.TextHigh,
        )

        // 手机、桌面彩排台、这一页，三处读同一个渲染函数，彩排时看到的才等于装机看到的。
        // 摆成终端的样子：凹底 + 一圈 Track 框，一眼认出"这是原文，不是正文"
        Text(
            app.runtime.consoleText(status),
            style = Type.Mono.copy(color = Ink.TextHigh),
            modifier = Modifier
                .fillMaxWidth()
                .background(
                    androidx.compose.ui.graphics.Brush.verticalGradient(
                        listOf(androidx.compose.ui.graphics.Color(0xFF0B0F15), Ink.Card),
                    ),
                    androidx.compose.foundation.shape.RoundedCornerShape(Grid.x8),
                )
                .border(1.dp, Ink.Track, androidx.compose.foundation.shape.RoundedCornerShape(Grid.x8))
                .padding(Grid.x12),
        )

        // 产品页给人看结论，这一页给人看为什么。分节全部走 InkGroup：
        // 上一版这里是一根裸 Column 上贴满 Material 原色按钮，和产品的卡池是两套皮肤，
        // 演示彩排时"工程页像另一个 App"。开关/键的文案与行为一个字没动，动的是容器
        InkGroup("彩排开关") {
            EngRow("模拟断网（彩排用）", flags.simulatedOffline) {
                app.setFlag(flags.copy(simulatedOffline = it))
            }
            EngRow("模拟卫星未过顶", flags.noPassWindow) { app.setFlag(flags.copy(noPassWindow = it)) }
            EngRow("模拟 GT1005 掉线", flags.gt1005Offline) { app.setFlag(flags.copy(gt1005Offline = it)) }
            // 评审 #10（12-11）：演示模式从「我的」页收进工程模式 —— 它是彩排工具，
            // 普通用户用不上。开关本身语义不变（把卫星等待缩到几分钟）
            EngRow("演示模式（卫星等待缩到几分钟）", flags.demoMode) { app.setFlag(flags.copy(demoMode = it)) }
            EngRow("星历：用厂商 SDK（重启生效）", app.vendorEph) { app.setVendorEph(it) }
        }

        // 12-20 owner 拍板「加」：askWithTools 工具调试开关（现场真机触发工具链 #2–#8）。
        // 默认关=非流式路径一个字节不变；白名单不扩、loop cap 2 照旧——只放开这一个入口，
        // 普通路径不受任何影响（判据在 ToolWiringBridgeTest「默认零变化」那条里钉着）
        InkGroup("B 方案工具链（调试）") {
            val toolsOn by app.toolsEnabled.collectAsState()
            EngRow("模型工具调用（askWithTools，默认关）", toolsOn) { app.setToolsEnabled(it) }
        }

        InkGroup("GT1005 BLE 通道") {
            val bleState by app.bleState.collectAsState()
            Row(
                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth().padding(vertical = Grid.x4),
            ) {
                Button(onClick = { app.bleConnect() }) { Text(if (bleState == "linked") "已连接" else "连接 GT1005") }
                Spacer(Modifier.width(Grid.x8))
                Text("状态：${bleStatusLabel(bleState)}", style = Type.Body)
            }
            bleStatusNext(bleState)?.let { Text(it, style = Type.Caption, color = Ink.TextLow) }
            // 现场排障就靠这几行：扫描失败码（1..5，见 bleStatusNext 的译法）、found 的地址、CCCD 状态
            val bleEvents = remember(bleState) { app.blePipe.events.toList().takeLast(6) }
            bleEvents.forEach { ev ->
                Text(ev, style = Type.Caption, color = Ink.TextLow, maxLines = 2)
            }
            if (bleState == "linked") {
                EngRow("走 BLE 真模组（替换模拟模组）", flags.bleModem) { app.setFlag(flags.copy(bleModem = it)) }
            }
        }

        InkGroup("真表 BLE 探测（只读）") {
            val probeState by app.watchProbe.state.collectAsState()
            val probeDevices by app.watchProbe.devices.collectAsState()
            val probeReport by app.watchProbe.report.collectAsState()
            Text(
                "扫附近所有 BLE 设备，连上真表后枚举 GATT UUID。用来拿星迈 SDK 接入所需的 service/characteristic UUID——只读，不写设备。",
                style = Type.Caption, color = Ink.TextLow,
            )
            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                Button(onClick = { app.watchProbe.scan() }) { Text("扫真表") }
                Spacer(Modifier.width(Grid.x8))
                Text("状态：$probeState", style = Type.Body)
            }
            if (probeDevices.isNotEmpty()) {
                Text("扫到 ${probeDevices.size} 台，点一台连接：", style = Type.Caption, color = Ink.TextHigh)
                probeDevices.forEach { entry ->
                    // entry = "MAC|名称|RSSI"
                    val mac = entry.substringBefore("|")
                    Button(
                        onClick = { app.watchProbe.connect(mac) },
                        colors = ButtonDefaults.buttonColors(containerColor = Ink.Track, contentColor = Ink.TextHigh),
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text(entry, style = Type.Caption) }
                }
            }
            if (probeReport.isNotEmpty()) {
                Text("—— 探测报告（长按复制回传）——", style = Type.Caption, color = Ink.TextHigh)
                Text(
                    probeReport,
                    style = Type.Caption.copy(fontFamily = FontFamily.Monospace),
                    color = Ink.TextMid,
                )
            }
        }

        InkGroup("真表告警上腕（SDK 真打通）") {
            val watchState by app.starmaxWatch.state.collectAsState()
            val watchDevices by app.starmaxWatch.devices.collectAsState()
            val watchLog by app.starmaxWatch.log.collectAsState()
            Text(
                "星迈 SDK 真表通道：扫表→连 MAC→配对→推测试告警。经 core 完整 11 条红线闸，SDK 编 Protobuf 帧经 BLE 写出。默认不连不推，产品界面零变化。",
                style = Type.Caption, color = Ink.TextLow,
            )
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
            }
            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                Button(onClick = { app.watchPushRedlineAlert() }) { Text("推红线文案(验闸)") }
                Spacer(Modifier.width(Grid.x8))
                Button(onClick = { app.starmaxWatch.disconnect() }) { Text("断开") }
            }
            if (watchLog.isNotEmpty()) {
                Text("—— 通道日志 ——", style = Type.Caption, color = Ink.TextHigh)
                Text(
                    watchLog,
                    style = Type.Caption.copy(fontFamily = FontFamily.Monospace),
                    color = Ink.TextMid,
                )
            }
        }

        InkGroup("SOS 演示") {
            // 演示口径：产品页那颗 SOS 钮默认置灰（未开通），彩排要用时在这里打开
            EngRow("SOS 已开通（产品页钮才响应长按）", flags.sosActivated) {
                app.setFlag(flags.copy(sosActivated = it))
            }
            Button(
                onClick = { app.pressSos() },
                shape = androidx.compose.foundation.shape.RoundedCornerShape(Round.Chip),
                colors = ButtonDefaults.buttonColors(containerColor = Ink.Alert, contentColor = Color.White),
                modifier = Modifier.fillMaxWidth(),
            ) { Text("SOS", style = Type.Hero) }
        }

        InkGroup("数字钥匙配置") {
            // 评审 #4（1.29.55）：换/导配置从数字钥匙卡降级到这里 —— 它是装机配置动作，
            // 车主在卡上只需要「重新自检」和真动作。导入逻辑与卡上原来完全同一条（importDigitalKey）
            val dkPick = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
                if (uri != null) app.importDigitalKey(uri) { ok ->
                    app.say(if (ok) "配置已导入，去数字钥匙卡点「重新自检」" else "这份文件没读出来，配置没换（原来那份还在）")
                }
            }
            EngButton("导入/换一份配置文件（appid / key / imei）", Ink.Track) { dkPick.launch("*/*") }
            val dkConfigured by app.digitalKeyConfiguredFlow.collectAsState()
            Text(
                if (dkConfigured) "已接入。换配置：新文件读不到会保留原来那份"
                else "还没接入：选合作方给的配置文本文件",
                style = Type.Caption, color = Ink.TextMid,
            )
        }

        InkGroup("TK8 戒指（体征联调）") {
            // 评审 #10（1.29.56）：TK8 体征链路已接入（YCBT SDK → YuchengRingBridge → VitalStore）。
            // 拉历史是**显式动作**（SDK 会加载 native BLE 库，不允许构造期自启），入口就放在这里：
            // 没连戒指时按下会得到 code!=0 的回执，事件日志里能看到，台账不会因此编数。
            // 类型映射 0=步数 1=睡眠 2=心率 3=血压 4=组合（血氧+皮温），与 core 协议层一致
            val vitals = remember { app.vitalStore.current() }
            Text(
                "台账 ${vitals.size} 项（落盘 filesDir/vitals.json）",
                style = Type.Caption, color = Ink.TextMid,
            )
            EngButton("拉一轮历史体征（0步数 1睡眠 2心率 3血压 4组合）", Ink.Track) {
                app.syncRingVitals()
            }
            Text(
                "真机未握手时这一下只会得到失败码 —— 台账保持原样，不补数（VitalBridge 约定）",
                style = Type.Caption, color = Ink.TextLow,
            )
        }

        InkGroup("服务") {
            Button(
                onClick = { if (!status.running) app.runtime.start() else app.runtime.stop() },
                shape = androidx.compose.foundation.shape.RoundedCornerShape(Round.Chip),
                colors = ButtonDefaults.buttonColors(containerColor = Ink.Track, contentColor = Ink.TextHigh),
                modifier = Modifier.fillMaxWidth(),
            ) { Text(if (status.running) "停止服务" else "启动服务") }

            Button(
                onClick = { app.runUpgrade() },
                shape = androidx.compose.foundation.shape.RoundedCornerShape(Round.Chip),
                colors = ButtonDefaults.buttonColors(containerColor = Ink.Track, contentColor = Ink.Wait),
                modifier = Modifier.fillMaxWidth(),
            ) { Text("演一次固件升级（占住写锁）") }
        }

        // 12-24 现场反馈 #9（台账 reczz28dbAZs86Vj）：owner「目前还是没有」弹窗/推送。
        // 真告警要过四道闸（手机定位 / 守护 1Hz / 车内设备在线 / 布防 + 60s + 80m），
        // 缺一环就静默。这里先把四道闸摊开，再用真 Note.Fire 回调验出口，分清「没触发」和「弹不出」。
        InkGroup("断联提醒自检") {
            val fix = runCatching { app.runtime.engine.currentFix }.getOrNull()
            val inCarOnline = runCatching {
                val kinds = setOf(
                    com.carpet.satdemo.core.devices.DeviceKind.DisplayScreen,
                    com.carpet.satdemo.core.devices.DeviceKind.ChildDevice,
                    com.carpet.satdemo.core.devices.DeviceKind.Wearable,
                    com.carpet.satdemo.core.devices.DeviceKind.Vehicle,
                )
                app.runtime.devices.current().any {
                    it.kind in kinds && it.link is com.carpet.satdemo.core.devices.DeviceLink.Online
                }
            }.getOrDefault(false)
            Text(
                "定位 ${if (fix != null) "有" else "无"} · 守护 ${if (status.running) "在跑" else "停"} · " +
                    "车内设备 ${if (inCarOnline) "在线" else "无"} · 通知权限 ${if (app.notificationsGranted) "已批" else "被拒"} · " +
                    "布防 ${if (app.leaveBehindArmed()) "开" else "关"}",
                style = Type.Caption,
                color = if (fix != null && status.running && inCarOnline) Ink.Ok else Ink.Wait,
            )
            Text(
                "真告警判据：布防时手机有定位、车内设备在线，断链满 60 秒且人已走出 80 米停车圈。",
                style = Type.Caption,
                color = Ink.TextLow,
            )
            EngButton("推一条自检告警（通知栏 + App 内红条）", Ink.Alert) {
                app.selfTestLeaveBehindAlarm()
            }
            val selfAlarm by app.leaveBehindAlarm.collectAsState()
            if (selfAlarm != null) {
                Text(
                    "自检告警已推：通知栏现在应有一条「遗留告警」；点「返回产品界面」看顶部红条。",
                    style = Type.Caption,
                    color = Ink.Alert,
                )
                EngButton("清掉自检告警", Ink.Track) { app.clearLeaveBehindAlarm() }
            }
        }

        InkGroup("对话链路自检") {
            // 这三颗键走的是真链路里同一段代码（入账 → 过文案闸 → 触发技能 → 镜像回屏），
            // 不是另写一遍好让页面上有东西可点。圆屏到货前先按一遍，能当场分清是链路的问题还是逻辑的问题
            Text(
                "圆屏现在" + if (app.screenDialog) "可对话（契约 v2）" else "只能看状态（没申报 v2，服务端会滤掉对话帧）",
                style = Type.Caption,
                color = if (app.screenDialog) Ink.Ok else Ink.Wait,
            )
            EngButton("模拟圆屏问一句（该触发技能并回到屏上）", Ink.Track) {
                app.simulateScreenQuestion("车到哪了")
            }
            EngButton("模拟小智云代答（只入账，不许触发任何技能）", Ink.Track) {
                app.simulateScreenQuestion("今晚有几点过境", source = DialogSource.xiaozhi_cloud)
            }
            EngButton("演一条越界的话（看文案闸拦不拦）", Ink.Alert) {
                // 这颗键存在的唯一理由就是把它送进闸里，屏上画出来的必须是替换文案
                app.simulateScreenQuestion("救援已在路上", source = DialogSource.xiaozhi_cloud)   // 红线样本
            }
        }

        InkGroup("模型与声音（都不需要圆屏）") {
            // 这两颗键把"模型通不通"和"引擎有没有声"从圆屏那条链里拆出来。
            // 之前只能靠真问一句去猜，而那句若命中技能就根本轮不到模型
            EngButton("模型端点自检（直接发一句最小请求）", Ink.Track) { app.probeModel() }
            // 换模型档不该等重新出包：清单向网关要，点一下就换（只动模型名，端点和密钥不碰）。
            // 走扣子时这条路不通 —— 那句由下面 aiModelListNote 说，不让这颗键安静地什么都不做
            EngButton("列出这把 key 能点的模型", Ink.Track) { app.loadAiModels() }
            val aiEndpoint by app.aiEndpoint.collectAsState()
            Text("当前模型：${aiEndpoint.model.ifBlank { "未配" }}", style = Type.Caption, color = Ink.TextMid)
            val aiModels by app.aiModels.collectAsState()
            val aiErr by app.aiError.collectAsState()
            val fallbackEp by app.fallbackEndpoint.collectAsState()
            Text(
                aiModelListNote(app.cozeConfigured, fallbackEp.configured, aiErr),
                style = Type.Caption, color = Ink.TextLow,
            )
            if (aiModels.isNotEmpty()) {
                aiModels.take(12).forEach { m ->
                    val using = m == aiEndpoint.model
                    EngButton(if (using) "$m（在用）" else m, if (using) Ink.Ok else Ink.Track) { app.setAiModel(m) }
                }
            }
            val engine by app.voiceEngine.collectAsState()
            Text("答句引擎：${engine ?: "还没报上来（初始化中或不可用）"}", style = Type.Caption, color = Ink.TextMid)
            EngButton("在手机上试听一句（不经过圆屏）", Ink.Track) { app.previewVoice() }
        }

        // 单③ Edge 限流兜底加固（台账 reczz28r03bEWmMy）：把来源格、节流窗口、退避次数、
        // 缓存占用摊开，现场长回复 10 句+ 一眼能核「是不是全 edge/缓存、有没有跌百度或本机」
        InkGroup("Edge 语音稳态自检") {
            val src by app.voiceSource.collectAsState()
            val st = com.carpet.satdemo.app.NetVoice.edgePolicy.stats()
            val cache = com.carpet.satdemo.app.NetVoice.cacheStats()
            Text(
                "最近来源：${src ?: "-"} · 节流窗口 ${st.gapMs}ms · 请求 ${st.requests} / 重试 ${st.retries} / 429 ${st.rateLimitHits}",
                style = Type.Caption, color = Ink.TextMid,
            )
            Text(
                "合成缓存 ${cache.first} 条 / ${cache.second / 1024} KB · 失败 ${st.failures} · " +
                    "节流等待 ${st.throttleWaitsMs / 1000}s / 退避等待 ${st.backoffWaitsMs / 1000}s",
                style = Type.Caption, color = Ink.TextLow,
            )
            Text(
                "长回复判据：逐句来源应全为 edge 或 edge·缓存；出现 baidu=限流跌备用，" +
                    "出现 system=跌本机引擎。百度为无 key 公开备用口，来源格如实标注。",
                style = Type.Caption, color = if (src?.startsWith("baidu") == true) Ink.Wait else Ink.TextLow,
            )
            EngButton("预合成固定句（${com.carpet.satdemo.app.NetVoice.fixedPhrases.size} 句，验缓存命中）", Ink.Track) {
                Thread {
                    runCatching { com.carpet.satdemo.app.NetVoice.prewarmFixedPhrases() }
                }.apply { isDaemon = true }.start()
            }
        }

        InkGroup("日志与目录") {
            EngRow("工程模式日志窗", flags.passthrough) { app.setFlag(flags.copy(passthrough = it)) }
            Text("组件目录", style = Type.Body.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold))
            // 注册表驱动：26 张卡逐张报档并画真身，加卡删卡这里自动跟着变
            ComponentCatalogue(app, status)

            if (flags.passthrough) {
                Text(app.runtime.engineeringWindowHeader(), style = Type.Mono)
                app.runtime.passthrough.snapshot().forEach { line ->
                    Text(line.render(), style = Type.Mono.copy(color = Color.LightGray), maxLines = 1)
                }
            }

            Text("事件日志", style = Type.Body.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold))
            status.log.takeLast(20).forEach { line ->
                Text(line, style = Type.Caption.copy(fontFamily = FontFamily.Monospace))
            }
        }
    }
}

@Composable
private fun EngRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    androidx.compose.foundation.layout.Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = Type.Body)
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

/** 一行一颗键。文案长到必须折行，所以按 Button 默认的 letterSpacing 反而读不动 */
@Composable
private fun EngButton(label: String, color: Color, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        shape = androidx.compose.foundation.shape.RoundedCornerShape(Round.Chip),
        colors = ButtonDefaults.buttonColors(containerColor = color, contentColor = Ink.TextHigh),
        modifier = Modifier.fillMaxWidth(),
    ) { Text(label, style = Type.Caption) }
}

