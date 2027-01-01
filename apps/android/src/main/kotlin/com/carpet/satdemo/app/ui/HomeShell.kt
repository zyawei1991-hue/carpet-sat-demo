@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package com.carpet.satdemo.app.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.carpet.satdemo.app.AppRuntime
import com.carpet.satdemo.app.ScheduledSend
import com.carpet.satdemo.app.ScheduleStatus
import com.carpet.satdemo.app.PhotoOutcome
import com.carpet.satdemo.app.PhotoReport
import com.carpet.satdemo.app.ScreenVoice
import com.carpet.satdemo.app.VoiceTone
import com.carpet.satdemo.core.ai.ReplySource
import com.carpet.satdemo.core.ai.Turn
import com.carpet.satdemo.core.ai.TurnFrom
import com.carpet.satdemo.core.devices.DeviceLink
import com.carpet.satdemo.core.engine.DemoEngine
import com.carpet.satdemo.core.protocol.DialogOrigin
import com.carpet.satdemo.core.protocol.ScreenPage
import com.carpet.satdemo.core.runtime.DemoRuntime
import com.carpet.satdemo.app.ui.viewmodel.AssistantUiState
import com.carpet.satdemo.app.ui.viewmodel.DockUiState
import com.carpet.satdemo.app.ui.viewmodel.AskBarUiState
import com.carpet.satdemo.app.ui.viewmodel.HomeUiState
import com.carpet.satdemo.app.ui.viewmodel.HomeViewModel
import com.carpet.satdemo.app.ui.viewmodel.homeVm

/**
 * 首页（V1.10 按算出来的层级重排）。
 *
 * 上一版这里有两个 34sp 的大数块（圆屏、对话）和六张同一档的卡 —— **两个重心等于没有重心**。
 * 现在一屏仍只有一张 [Level.Raised]（对话）。圆屏那张是平卡，但它里面是一块 [ScreenMirror]：
 * **强调档只有一张，画面不必让给文字** —— 那枚圆画的就是这一秒推给屏的那一帧，
 * 卫星仍是那条兜底栏，工程长说明一律收进 [CollapsableNote]，不再摊在正文里。
 *
 * 三件事没动，因为它们不是排版问题：**SOS 长按入口不许藏**、**每条回答逐条标来源**、
 * **卫星那两张卡展开后仍是同一张 [RenderCard]**（手机和圆屏不许各解释一遍同一个状态）。
 */
@Composable
fun HomeShell(app: AppRuntime, status: DemoRuntime.Status, modifier: Modifier = Modifier) {
    val reduce = LocalReduceMotion.current
    val scope = CardScope(app, status)
    val vm = homeVm(app)
    val state by vm.uiState.collectAsState()
    var editing by rememberSaveable { mutableStateOf(false) }
    var satOpen by rememberSaveable { mutableStateOf(false) }
    var moreCards by rememberSaveable { mutableStateOf(false) }

    // 首帧 status==Loading：先不画。这一帧两张卡都没有内容，画出来就是一闪白
    val ready = state as? HomeUiState.Ready ?: return

    Column(
        modifier = modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = Grid.Page)
            .padding(top = Grid.x12, bottom = Grid.x24),
        verticalArrangement = Arrangement.spacedBy(Grid.Group),
    ) {
        HomeRail(app, status, ready.guardOn)
        // ① 首页唯一的重心就是「它」：一张卡 = 它的脸（镜像圆）+ 和它说话。
        // 上一版"AI 助手"和"它"是两张卡，同一个存在被拆成工程概念和宠物概念各说各话；
        // 现在人格只有一个 —— AI 能力是它"会什么"，圆屏是它"在哪"，都归进这一张
        PetCard(
            app, vm, status, ready.assistant, ready.dock, ready.scheduled,
            onManage = { vm.openDeviceCenter() },
        )
        // ② 它之下是**当下上下文**：圆屏自己报上来的那一页，对应的卡提到卡片流最前面。
        // 屏在车辆页 = 车里有人正在看它，那一张就是现在最要紧的事
        val pinned = contextKey(status.screenPage)
        if (pinned != null) ContextPin(scope, pinned)
        SatelliteStrip(app, status, open = satOpen, onToggle = { satOpen = !satOpen }, cancelLine = ready.cancelLine)
        // 那两张卡默认收着。兜底条上那句"展开完整链路卡"必须真能点开，否则它是一句谎
        AnimatedVisibility(visible = satOpen, enter = Motion.expandIn(reduce), exit = Motion.expandOut(reduce)) {
            Column(verticalArrangement = Arrangement.spacedBy(Grid.Card)) {
                RenderCard("link", scope)
                RenderCard("pass", scope)
            }
        }

        SceneSwitcher(app)
        // 过境卡由上面那条兜底栏给，卡片流里不能再出现第二次。
        // 置顶卡同理：它已经在上面画过一次，卡片流里滤掉 —— 同一张卡一屏两张是"乱"的直接来源。
        // 一上来摊十张同权重的卡就是"乱"的本体，所以默认只出前两张
        val stream = ready.stream.filter { it != pinned }
        CardStream(if (moreCards) stream else stream.take(2), scope)
        // 展开与编辑合成一行。之前是上下两条同样式的蓝字（"展开其余 5 张卡"、"编辑卡片流"），
        // 加上场景切换器那句"更多场景（2）"，首屏底部一共三条 builder 口径的链接 ——
        // 那是我们自己排卡片用的工具，车主不需要每次开 App 都看见
        if (ready.stream.size > 2) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { moreCards = !moreCards }
                    .defaultMinSize(minHeight = 48.dp)
                    .padding(horizontal = Grid.x8, vertical = Grid.x4),
                horizontalArrangement = Arrangement.spacedBy(Grid.x8),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    if (moreCards) MIcons.collapse else MIcons.expand,
                    contentDescription = null,
                    tint = Ink.Sat,
                    modifier = Modifier.size(14.dp),
                )
                Text(
                    if (moreCards) "收起" else "展开另外 ${ready.stream.size - 2} 项",
                    style = Type.Caption,
                    color = Ink.Sat,
                )
                Box(modifier = Modifier.weight(1f))
                // **排列只在卡片流展开后才给**。上一版这一行左"再看 4 张卡"右"排列这些卡"，
                // 两个动作性质不同（一个是看，一个是改）却同权重同行，而收起态里那四张卡根本不在屏上 ——
                // 排一个看不见的列表，本身就是个奇怪的产品
                if (moreCards) {
                    Box(
                        modifier = Modifier
                            .clickable { editing = !editing }
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            if (editing) "完成" else "调整顺序",
                            style = Type.Caption,
                            color = Ink.TextLow,
                        )
                    }
                }
            }
        }
        if (editing) CardManager(app, ready.managed, ready.hidden)
    }
}

/**
 * 顶部状态栏：一眼回答"这两台今天能不能用"。
 * **它不是装饰** —— 之前这三个数散在三张卡里，用户要滚到第二、三屏才知道屏没连上。
 *
 * **没数据一律 [Tone.Neutral]（空心圈），不许再用琥珀凑一个"等待"。**
 * 上一版这三格是 未连 / -- / 没跑 三个实心黄点，整条栏看着像三处故障；
 * 而"还没连上"其实是个中性事实，只有"正在等一个已知会来的东西"才配得上 Wait。
 */
@Composable
private fun HomeRail(app: AppRuntime, st: DemoRuntime.Status, guardOn: Boolean) {
    val sat = st.snapshot?.sat
    val left = sat?.nextPassInS
    val dockTone = when {
        st.serverError != null -> Tone.Alert
        st.clients > 0 -> Tone.Ok
        else -> Tone.Neutral
    }
    val satTone = when {
        sat != null && !sat.moduleOk -> Tone.Alert
        left == null -> Tone.Neutral
        left <= 0 -> Tone.Ok
        else -> Tone.Sat
    }
    StatusRail(
        listOf(
            RailItem("它", if (st.clients > 0) "在场" else "不在", dockTone),
            RailItem(
                "卫星",
                when {
                    sat?.moduleOk == false -> "离线"
                    left == null -> "没拿到"
                    left <= 0 -> "能发"
                    // **倒计时不在这里出现**。上一版同一个 `561s` 一屏写三遍：这条栏一次、
                    // 兜底卡正文一次、兜底卡右下角那个 24sp 大数再一次。
                    // 这条栏的本分是"这台今天能不能用"，那是状态不是读数 —— 数字留给兜底卡那一处
                    else -> null
                },
                satTone,
            ),
            RailItem("守护", if (guardOn) "在跑" else "未开", if (guardOn) Tone.Ok else Tone.Neutral),
        ),
    )
    // SOS 不在这条里。它原来钉在这行的右端，理由是"不滚动就能按到"—— 判断对，位置错：
    // 384dp（Mate60）上三枚芯片 + 一颗钮装不下，被挤的只能是那颗钮，全页最要紧的入口
    // 被拆成两行竖排。现在它在底部导航栏正中（[SosDial]），四个页面都在，也不挡任何内容
}

/**
 * 首页唯一的重心：**它**。只有这一张卡用 [Level.Raised]（更亮的底 + 一根描边）。
 *
 * 上一版"AI 助手"（对话大卡）和"它"（圆屏状态卡）是两张卡 —— 同一个存在被拆成
 * 工程概念和宠物概念各说各话，用户要问"AI 助手和这个它什么关系"。现在人格只有一个：
 * 这一张卡 = 它的脸（圆屏镜像，在场时）+ 和它说话（问、答、输入）+ 它的设置（齿轮）。
 * 场景切换器仍归 [SceneSwitcher]：变装是它换皮，不是换人。
 *
 * 状态只说一次：在场/不在场只出现在标题行 trailing，圆和镜像注脚不再重复这个判断。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PetCard(
    app: AppRuntime,
    vm: HomeViewModel,
    st: DemoRuntime.Status,
    a: AssistantUiState,
    dock: DockUiState,
    scheduled: List<ScheduledSend>,
    onManage: () -> Unit,
) {
    val reduce = LocalReduceMotion.current
    var draft by rememberSaveable { mutableStateOf("") }
    var configuring by rememberSaveable { mutableStateOf(false) }
    var historyOpen by rememberSaveable { mutableStateOf(false) }
    var scheduleOpen by rememberSaveable { mutableStateOf(false) }
    // 英语陪练（12-05 场景表 #11）：开关开着时，这张卡上发的话走 TurnScene.english ——
    // 人格换成陪练、历史单独一条道；关掉就回到原来的守护问答，别的场景一字不动
    var tutorMode by rememberSaveable { mutableStateOf(false) }
    val listenState by vm.listenState.collectAsState()
    val online = st.clients > 0
    val hadOnline = remember { mutableStateOf(false) }
    val confirmHaptic = rememberConfirmHaptic()
    LaunchedEffect(online) {
        if (online && !hadOnline.value) confirmHaptic()
        hadOnline.value = online
    }
    val called = app.petCalled()

    // 会话式消息发送（reczz28dbAZs6PIy，owner 12-16 A 口径）：照片意图就地拉系统 Picker，
    // 和「我的」页相册卡同一个 setAlbumPick 门；不给发送另起页面、不动发送链路。
    val photoPick = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) app.setAlbumPick(uri)
    }
    // 输入框统一出口：认出"看照片/发条消息"就走发送门，其余照旧问 AI（VM 里分类）。
    // 无论哪条路，提交后都清输入框 —— 和改动前的行为一致，别让车主重复按发送
    fun submitDraft() {
        if (draft.isBlank()) return
        vm.submit(
            draft,
            tutorMode,
            onPickPhoto = { photoPick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
        )
        draft = ""
    }

    InkCard(level = Level.Raised, tone = when {
        st.serverError != null -> Tone.Alert
        online -> Tone.Ok
        else -> Tone.Neutral
    }) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(Grid.x8),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(called, style = Type.Title, modifier = Modifier.weight(1f))
            Text(if (online) "在场" else "不在场", style = Type.Caption, color = Ink.TextLow)
            IconButton(onClick = { configuring = !configuring }) {
                Icon(MIcons.settings, contentDescription = "它的设置", tint = Ink.TextLow, modifier = Modifier.size(18.dp))
            }
        }

        // 它的脸：连着的时候是真镜像（手机推给屏的那一帧），没连上时是预览示意。
        // 圆底下不再有"在场/不在场"的注脚 —— 标题行已经说了，圆只负责"它此刻看着什么"
        Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            ScreenMirror(
                snap = st.snapshot,
                online = online && st.serverError == null,
                page = st.screenPage,
                line = dock.screenLine,
            )
        }
        MirrorCaption(
            snap = st.snapshot,
            online = online,
            serverError = st.serverError,
            page = st.screenPage,
            modifier = Modifier.align(Alignment.CenterHorizontally),
        )

        // 离线的下一步在这里说完，不再单开一卡：来过没握上手是编号/开关的事，
        // 一条 TCP 都没到过是网络的事；怎么配（热点、路由器、AP 隔离）归「我的设备」
        if (!online) {
            Text(
                when {
                    st.serverError != null -> "服务没启动：重启 App 再试"
                    st.attempts > 0 -> "$called 连过 ${st.attempts} 次没成功，去「我的 → 我的设备」查编号和开关"
                    else -> "还没连上$called：去「我的 → 我的设备」配对"
                },
                style = Type.Body,
                color = Ink.TextMid,
                modifier = Modifier.announceChange(),
            )
            GhostAction("去我的设备") { onManage() }
        }

        // 模型没答上来的**具体原因**要摆出来，而不是让车主对着"未接模型"猜
        a.error?.let { err ->
            Text(
                "它这次没答上来：$err",
                style = Type.Caption,
                color = Ink.Alert,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (a.probing) Text("它正在想…", style = Type.Caption, color = Ink.Wait)

        val shown = if (historyOpen) a.chat else a.chat.takeLast(3)
        shown.forEach { line -> Bubble(app, line, a.endpoint.configured) }
        ThinkingSlot(visible = a.thinking)
        if (a.chat.size > 3) {
            GhostAction(if (historyOpen) "只看最近几句" else "看更早的 ${a.chat.size - 3} 句") {
                historyOpen = !historyOpen
            }
        }
        if (a.screenDialog && a.chat.isEmpty() && online) {
            Text("它说的话也会出现在这里", style = Type.Caption, color = Ink.Ok)
        }

        InkField(
            value = draft,
            onValueChange = { draft = it },
            placeholder = when {
                tutorMode -> "说两句英语，它陪你练"
                online -> "跟${called}说一句"
                else -> "它不在场；话可以先写下来"
            },
            onSubmit = { submitDraft() },
            trailing = {
                IconButton(onClick = { submitDraft() }) {
                    Icon(MIcons.send, contentDescription = "发送", tint = Ink.Sat)
                }
                VoiceMicButton(
                    app = app,
                    listening = listenState.first,
                    transcribing = listenState.second,
                )
            },
        )

        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(Grid.x8),
            verticalArrangement = Arrangement.spacedBy(Grid.x8),
        ) {
            // 开关是一颗选中的 Chip，不是新页面也不是新卡片：陪练是「它」的一种说话方式，
            // 开着时底下那些快捷问句也进陪练，不给用户留"这句走的是哪个模式"的猜谜
            Chip("英语陪练", selected = tutorMode) { tutorMode = !tutorMode }
            // 会话式消息发送第一批（reczz28dbAZs6PIy）：两颗发送 Chip 只把命令写进输入框，
            // 真正发送仍走同一个 submitDraft 出口 —— 不绕过意图路由、不另起页面
            Chip("给它看张照片", selected = false) { draft = "给它看张照片" }
            Chip("发条报平安", selected = false) { draft = "给它发条消息：报平安" }
            // 定时发送（reczz28dbAZs6PIy 第二批 Q1-Q4）：这颗 Chip 只把定时命令写进输入框，
            // 真正排定仍走同一个 submitDraft 出口；清单在下面就地查看/取消，不另起页面。
            Chip("定时发一条", selected = false) { draft = "明天9点发：报平安" }
            listOf("有信号吗", "卫星什么时候来", "额度还剩多少", "车在哪").forEach { q ->
                Chip(q, selected = false) { vm.ask(q, tutorMode) }
            }
        }

        // 定时清单：沿用 PetCard，不另起页。Pending 可取消，Missed 给"现在补发/取消"——
        // 无静默作废（Q3）。产品口径那句如实写在清单里，别让用户以为是系统闹钟（Q2）。
        if (scheduled.isNotEmpty() || scheduleOpen) {
            GhostAction(if (scheduleOpen) "收起定时清单" else "查看定时清单（${scheduled.size}）") {
                scheduleOpen = !scheduleOpen
            }
        }
        AnimatedVisibility(visible = scheduleOpen, enter = Motion.expandIn(reduce), exit = Motion.expandOut(reduce)) {
            Column(verticalArrangement = Arrangement.spacedBy(Grid.x8)) {
                Text(ChatScheduleRouter.productNote, style = Type.Caption, color = Ink.TextLow)
                if (scheduled.isEmpty()) {
                    Text("还没有排定的消息：输入框里写「明天9点发：报平安」就能定时", style = Type.Caption, color = Ink.TextMid)
                }
                scheduled.forEach { item ->
                    ScheduleRow(item, onCancel = { vm.cancelScheduled(item.id) }, onRetry = { vm.retryScheduled(item.id) })
                }
            }
        }

        AnimatedVisibility(visible = configuring, enter = Motion.expandIn(reduce), exit = Motion.expandOut(reduce)) {
            VoiceSettingsBlock(vm, a)
        }
    }
}

/**
 * 定时清单里的一行。状态话走 [ScheduledSend.statusLine] 单源（不在这里另拼"已送达"）；
 * Missed 项把"现在补发/取消"两个动作摆出来由人决定 —— 隔久了意图可能变了，不自动发（Q3）。
 */
@Composable
private fun ScheduleRow(item: ScheduledSend, onCancel: () -> Unit, onRetry: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(Grid.x8),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            item.statusLine(),
            style = Type.Body,
            color = if (item.status == ScheduleStatus.Missed) Ink.Alert else Ink.TextMid,
            modifier = Modifier.weight(1f),
        )
        if (item.status == ScheduleStatus.Missed) {
            GhostAction(ChatScheduleRouter.missedActions.first) { onRetry() }
        }
        if (item.status == ScheduleStatus.Pending || item.status == ScheduleStatus.Missed) {
            GhostAction(ChatScheduleRouter.missedActions.second) { onCancel() }
        }
    }
}

/**
 * 「它」卡齿轮里那一段：声音、语气、发声设备 —— 都是"它怎么说话"的调理，一个块。
 * 原来散在对话卡底部的这堆设置按"它"的口径归拢：左上先说谁在念，再说在哪念，
 * 音色由上面的「音色（网络播报用）」一行统一管；旧「换一个声音」入口 12-30 已清死代码。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun VoiceSettingsBlock(vm: HomeViewModel, s: AssistantUiState) {
    var volumeNote by rememberSaveable { mutableStateOf<String?>(null) }
    Column(verticalArrangement = Arrangement.spacedBy(Grid.x8)) {
        // 车主只关心两件事：谁在念、在哪念。三档声音差别很大，但不需要名词解释谁是谁
        ValueRow(
            "答句声音",
            when (s.source) {
                "azure" -> "晓伊 · 手机和圆屏同一个声音"
                "edge" -> "${com.carpet.satdemo.core.ai.VoiceCatalog.byId(s.voiceId).display.substringBefore("（")} · 手机和圆屏同一个声音"
                "baidu" -> "备用网络声音（晓伊没连上时用）"
                else -> s.engine ?: "手机自带语音"
            },
        )
        s.voiceIssue?.let { issue ->
            Text(issue, style = Type.Caption, color = Ink.Wait, maxLines = 3, overflow = TextOverflow.Ellipsis)
        }
        if (s.screenDialog && s.screenProtocol in 1..2) {
            Text(
                "这块屏还不会出声，声音先用手机的；屏升级后会自动切过去",
                style = Type.Caption,
                color = Ink.TextLow,
            )
        }
        // 单④ TTS 音色选择：Edge 中文音色目录（≥6 档），选中即生效；试听沿用下面那颗「试听一句」，
        // 试听读的就是当前选中的音色（NetVoice/PCM 都带所选 voice id，换音色不串缓存）
        Text("音色（网络播报用）", style = Type.Caption, color = Ink.TextLow)
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(Grid.x8),
            verticalArrangement = Arrangement.spacedBy(Grid.x8),
        ) {
            s.voiceCatalog.forEach { v ->
                Chip(v.display, selected = v.voiceId == s.voiceId) { vm.setVoiceId(v.voiceId) }
            }
        }
        Text("语气", style = Type.Caption, color = Ink.TextLow)
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(Grid.x8),
            verticalArrangement = Arrangement.spacedBy(Grid.x8),
        ) {
            VoiceTone.all.forEach { t ->
                Chip(t.label, selected = t.id == s.tone.id) { vm.setTone(t) }
            }
        }
        Text("用哪台设备说话（从手机上问时）", style = Type.Caption, color = Ink.TextLow)
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(Grid.x8),
            verticalArrangement = Arrangement.spacedBy(Grid.x8),
        ) {
            ScreenVoice.ScreenDevice.entries.forEach { d ->
                Chip(d.label, selected = d == s.answerDevice) { vm.setAnswerDevice(d) }
            }
        }
        // 圆屏扬声器音量（1.29.51 APP 侧先落）。三步档 + 关：协议只有 pct 一根轴，
        // 滑条的连续手感换来的是"到底调没调上"说不清；档位跳变用户看得见、也报得出。
        // 固件没跟 audio_volume handler 之前，这里调了屏上不会有变化 —— 文案要如实说，
        // 别把"发出去了"报成"调好了"（broadcast 的 written 台数只到传输层为止）
        Text("圆屏音量（当前 ${s.screenVolume}%）", style = Type.Caption, color = Ink.TextLow)
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(Grid.x8),
            verticalArrangement = Arrangement.spacedBy(Grid.x8),
        ) {
            listOf(0, 30, 60, 100).forEach { pct ->
                Chip(if (pct == 0) "静音" else "$pct%", selected = pct == s.screenVolume) {
                    val written = vm.setScreenVolume(pct)
                    volumeNote = when {
                        written == null -> "音量没发出去，再试一次"
                        written == 0 -> "已发 $pct%，但圆屏没连上（或固件不支持），连上后重调"
                        else -> null
                    }
                }
            }
        }
        volumeNote?.let { note ->
            Text(note, style = Type.Caption, color = Ink.Wait, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        GhostAction(if (s.previewing) "正在念…" else "试听一句") {
            if (!s.previewing) vm.previewVoice()
        }
        GhostAction("看它现在能做什么") { vm.openSkills() }
    }
}

/**
 * 车辆页、家人页顶上那一根**就地发问条**：一个输入框、三枚这一页自己的快捷问句、这一页最近两条对话。
 *
 * 为什么不复用首页那张 [AssistantHero]：那张是首屏主角（三行对话 + 五枚快捷问 + 一枚齿轮），
 * 四个 Tab 里各摆一张一样的大卡就是每页都在抢主角 —— 上一轮说的"乱"有一半在这儿。
 * 这一根只做"能问"这一件事，并且**只列这一页的那串对话**：
 * 记录全产品只有一份（[com.carpet.satdemo.core.ai.ConversationLog]），这里按 [scene] 取的是视图。
 *
 * [page] 是屏自己报上来的那一页（`page_report`）。换算得上就说一句，换算不上什么都不说 ——
 * 这句是"这条线此刻通了"的凭据，不是一段功能介绍。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SceneAsk(
    app: AppRuntime,
    s: AskBarUiState,
    screenOnThisPage: Boolean,
    placeholder: String,
    prompts: List<String>,
    onAsk: (String) -> Unit,
) {
    val reduce = LocalReduceMotion.current
    var draft by rememberSaveable { mutableStateOf("") }
    val ask = { q: String -> if (q.isNotBlank()) { onAsk(q); draft = "" } }

    InkCard(level = Level.Group) {
        // **和首页那张同一个上下序**：先看见这一页已经说过的话，再看见输入框，最后一排快捷问句。
        // 之前把输入框摆在最上面，四个 Tab 之间"对话在上、输入在下"这一条就断了 —— 那是"乱"的一种
        s.turns.forEach { Bubble(app, it, s.modelConfigured) }
        ThinkingSlot(visible = s.waiting)
        if (screenOnThisPage) {
            Text("它正在这一页 · 它说的话会出现在这里", style = Type.Caption, color = Ink.Ok)
        }
        InkField(
            value = draft,
            onValueChange = { draft = it },
            placeholder = placeholder,
            onSubmit = { ask(draft) },
            trailing = {
                IconButton(onClick = { ask(draft) }) {
                    Icon(MIcons.send, contentDescription = "发送", tint = Ink.Sat)
                }
            },
        )
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(Grid.x8),
            verticalArrangement = Arrangement.spacedBy(Grid.x8),
        ) {
            prompts.forEach { q -> Chip(q, selected = false) { ask(q) } }
        }
    }
}

/**
 * 输入框。**用实心底，不用描边框**：Material 的 OutlinedTextField 会在卡里再画一个框，
 * 而卡片本身已经是一个框 —— 框套框是"乱"的直接来源之一。
 * 占位文就是这一屏的操作说明，所以不再另写一行"还没有对话，问一句"。
 */
@Composable
internal fun InkField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    onSubmit: () -> Unit,
    trailing: @Composable () -> Unit,
) {
    // 发送（和首页那枚麦克风）画在实心底**里面**。以前它们站在盒子外面的卡片底色上，
    // 一个控件读成两块 —— Mate 60 实拍里"箭头孤零零飘在右边"就是这个
    Row(
        modifier = Modifier
            .fillMaxWidth()
            // 输入槽是"凹"的：顶边压暗一档做出内影的方向，和卡片的"凸"（[InkCard] 的受光顶）反向。
            // 仍然实心无框 —— 上面注释的"框套框"一条不破
            .background(
                androidx.compose.ui.graphics.Brush.verticalGradient(
                    listOf(androidx.compose.ui.graphics.Color(0xFF0B0F15), Ink.Sunk),
                ),
                RoundedCornerShape(Round.Chip),
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            modifier = Modifier.weight(1f),
            singleLine = true,
            textStyle = Type.Body.copy(color = Ink.TextHigh),
            cursorBrush = SolidColor(Ink.Sat),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
            keyboardActions = KeyboardActions(onSend = { onSubmit() }),
            decorationBox = { inner ->
                Box(modifier = Modifier.padding(horizontal = Grid.x12, vertical = Grid.x8)) {
                    // 占位文和敲进去的字同一档字号。原来是 Caption 配 Body，
                    // 第一个字敲下去整行会跳一下大小
                    if (value.isEmpty()) Text(placeholder, style = Type.Body, color = Ink.TextLow)
                    inner()
                }
            },
        )
        trailing()
    }
}

/**
 * 输入框那枚麦克风：**按住说话，松手出题**。
 *
 * 链路全部在 [com.carpet.satdemo.app.AppRuntime] 里（录音 → ASR 转写 → askAi，供应商 AppRuntime.asr 决定），
 * 这里只管三件事：按下/松开的手势、按住时的红色状态、没权限时替用户去要一次。
 *
 * 没配 key（当前供应商的 apiKey 空着打的包）或转写中，按钮退回灰档 —— 它得和
 * "语音（未接）"那版长得一样，只是现在按下去有真话说了。
 */
@Composable
internal fun VoiceMicButton(app: AppRuntime, listening: Boolean, transcribing: Boolean) {
    val ctx = LocalContext.current
    // 权限弹窗关掉之后（不管给没给）重算一次"能不能直接录"。
    var permTick by rememberSaveable { mutableStateOf(0) }
    val hasMic = remember(permTick) { app.micPermissionGranted(ctx) }

    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        permTick++
        if (!it) app.say("没给录音权限，语音输入用不了")
    }

    val enabled = app.voiceInputConfigured && !transcribing
    val tint = when {
        transcribing -> Ink.Wait
        listening -> Ink.Alert
        else -> Ink.TextMid
    }

    val holdModifier = Modifier.pointerInput(enabled, hasMic) {
        if (!enabled) return@pointerInput
        awaitPointerEventScope {
            while (true) {
                // 按下即录；没权限时这一下改成去要权限，不要静默
                awaitFirstDown(requireUnconsumed = false)
                if (!hasMic) {
                    launcher.launch(android.Manifest.permission.RECORD_AUDIO)
                } else {
                    val started = app.startVoiceInput()
                    // 等抬起（或手势取消），再把这段送出去
                    var cancelled = false
                    while (true) {
                        val ev = awaitPointerEvent()
                        val change = ev.changes.firstOrNull() ?: break
                        if (!change.pressed) break
                        if (ev.changes.any { it.isConsumed }) { cancelled = true; break }
                    }
                    if (started) {
                        if (cancelled) app.cancelVoiceInput() else app.stopVoiceInput()
                    }
                }
                // 抬起后等一个"全松手"的稳定点，防止连击
                waitForUpOrCancellation()
            }
        }
    }

    Box(
        modifier = if (listening) {
            Modifier.background(Ink.Alert.copy(alpha = Ink.TINT), RoundedCornerShape(Round.Chip))
        } else {
            Modifier
        },
    ) {
        IconButton(
            onClick = { if (!enabled) app.say(if (transcribing) "正在转写，稍等" else "这台包没开通语音输入") },
            modifier = holdModifier,
        ) {
            Icon(
                MIcons.mic,
                contentDescription = when {
                    transcribing -> "转写中"
                    listening -> "松开结束"
                    else -> "按住说话"
                },
                tint = tint,
            )
        }
    }
}

/**
 * 「这条还在路上」的那口气。
 *
 * 形状直接用回答气泡的形状，里面放两条灰条：位置、宽度、底色都和真回答一致，
 * 回答落地时只是把条换成字，**整块不往下跳**。
 * 不加闪烁、不加转圈的点 —— 它要说的是"等着，有结果"，不是"程序在动"。
 */
@Composable
internal fun ThinkingBubble(modifier: Modifier = Modifier) {
    Row(modifier = modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Start) {
        Column(
            modifier = Modifier
                .widthIn(max = 300.dp)
                .background(Ink.Track, RoundedCornerShape(Round.Card))
                .padding(horizontal = Grid.x12, vertical = Grid.Inner),
            verticalArrangement = Arrangement.spacedBy(Grid.x4),
        ) {
            // 等模型的那一下换成 Expressive 波浪加载（12-09 小样）。单测里 LiveMotion=false，
            // 仍走骨架条终态 —— 无限动画会挂死 waitForIdle（见 CarpetTheme 注释）
            if (LocalLiveMotion.current) {
                androidx.compose.material3.ContainedLoadingIndicator(
                    modifier = Modifier.size(28.dp),
                    containerColor = Color.Transparent,
                    indicatorColor = Ink.TextMid,
                )
            } else {
                SkeletonBar(width = 132.dp, color = Ink.TextLow)
                SkeletonBar(width = 76.dp, color = Ink.TextLow)
            }
        }
    }
}

/**
 * 「思考中」的统一出入口（P0 1.29.54 #2）：**最短可见 800ms**。
 * 回答快的时候气泡一闪就没了，评审看到的是"没看到思考中这个状态" ——
 * 不是没有，是 <300ms 就被答案顶掉。这里记住第一次变 true 的时刻，最短挂 800ms 才退场；
 * 减动效的机器同样受益（骨架条闪一下比看不见更让人困惑）。三处调用点共用这一条。
 */
@Composable
internal fun ThinkingSlot(visible: Boolean, modifier: Modifier = Modifier) {
    val reduce = LocalReduceMotion.current
    var shownAt by rememberSaveable { mutableStateOf(0L) }
    val clock = remember { System::currentTimeMillis }
    // visible 翻 true 记时刻；翻 false 时如果挂得还不够短，先留在场上等满
    var hold by remember { mutableStateOf(false) }
    LaunchedEffect(visible) {
        if (visible) {
            shownAt = clock()
            hold = false
        } else if (shownAt > 0 && clock() - shownAt < 800) {
            hold = true
            kotlinx.coroutines.delay(800 - (clock() - shownAt))
            hold = false
        }
    }
    AnimatedVisibility(
        visible = visible || hold,
        enter = Motion.expandIn(reduce),
        exit = Motion.expandOut(reduce),
        modifier = modifier,
    ) {
        ThinkingBubble()
    }
}

/** 一条对话。左右对齐就够，不做头像、不做气泡尾巴 —— 那两个都会把一屏能看的条数压掉一条 */
@Composable
internal fun Bubble(app: AppRuntime, line: Turn, modelConfigured: Boolean) {
    val mine = line.from == TurnFrom.Me
    Row(
        // 评审 #4（12-11）：气泡原来直接顶到卡片边（widthIn 上限一到就贴边），观感很丑；
        // 两端留一档呼吸位，气泡与卡片边永远有一线间隙
        modifier = Modifier.fillMaxWidth().padding(horizontal = Grid.x4),
        horizontalArrangement = if (mine) Arrangement.End else Arrangement.Start,
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 300.dp)
                // 气泡底必须比卡片底再亮一档：画成同色就等于没画，用户读不出哪两行是它说的
                .background(if (mine) Ink.Sat.copy(alpha = Ink.TINT) else Ink.Track, RoundedCornerShape(Round.Card))
                .padding(horizontal = Grid.x12, vertical = Grid.Inner),
            verticalArrangement = Arrangement.spacedBy(Grid.x4),
        ) {
            // 圆屏起的那一轮，问和答都要标。车主想知道的是"刚才是不是有人站在车那边跟屏说话"
            if (line.via == DialogOrigin.screen) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(Grid.x4),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(MIcons.dock, contentDescription = null, tint = Ink.Wait, modifier = Modifier.size(13.dp))
                    Text("它", style = Type.Caption, color = Ink.Wait)
                }
            }
            Text(line.text, style = Type.Body)
            // 消息管理页·会话化第一步（owner 12-12 定稿 B 版）：卫星消息自己发的这一条，
            // 气泡下挂发送状态，没交出去的给「重发」。普通对话轮的 turnId 不带 satmsg- 前缀，不受影响
            if (mine && line.turnId.startsWith("satmsg-")) SatSendStatus(app, line)
            // 第二批：推图的消息挂两格（写进通道 / 屏报相册页），不给单条重发 —— 口径见 SatPhotoStatus
            if (mine && line.turnId.startsWith("satphoto-")) SatPhotoStatus(app, line)
            // 评审 #1（12-11）：回答涉及位置/天气时在气泡里跟一张小卡 ——
            // owner 原话"用户问附近哪里能换轮胎……把商户的位置以卡片的形式展示出来，
            // 点击该位置可以一键导航"。点卡开全屏地图页（那才是能点能拖的导航），
            // 气泡里这张只负责"看见了、点得动"。天气同理收进同一格
            if (!mine && BubbleCard.isPlaceLike(line.text)) BubblePlaceCard(app, line.text)
            if (!mine) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(Grid.x8),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        when {
                            !line.ours -> MIcons.voice
                            line.source.live -> MIcons.model
                            line.proactive -> MIcons.agent
                            else -> MIcons.ledger
                        },
                        contentDescription = null,
                        tint = Ink.TextMid,
                        modifier = Modifier.size(14.dp),
                    )
                    Text(
                        sourceLabel(line, modelConfigured),
                        style = Type.Caption,
                        color = if (line.ours) Ink.TextLow else Ink.Wait,
                    )
                    // 写的是技能名（"圆屏怎么连"），不是注册表 id（"dock.pair"）——
                    // 后者是我们内部的键名，车主看见只会看见一个键名
                    line.skill?.let { Text("· ${app.skillTitle(it)}", style = Type.Caption, color = Ink.TextLow) }
                }
            }
        }
    }
}

/**
 * 卫星消息气泡下的状态行 + 重发入口（消息管理页·会话化第一步）。
 *
 * 状态查的是引擎台账 [DemoRuntime.Status.presetLog]（turnId 里挂的 id），与卫星卡、日志念
 * 同一份账 —— 补发把档位顶上去时，气泡这行跟着动。不做新页面、不加新数据：
 * 「重发」点下去就是 [AppRuntime.sendPreset] 同一条门，台账里老实多一条新发送。
 */
@Composable
private fun SatSendStatus(app: AppRuntime, line: Turn) {
    val st by app.status.collectAsState()
    // turnId 形如 satmsg-<台账id>-<发送秒>。id 只在进程内唯一，回灌的历史轮次会重号，
    // 所以要连发送秒和文本一起对 —— 对不上就按"账上不追"说，绝不拿别人的档位糊这条
    val tail = line.turnId.removePrefix("satmsg-").split('-')
    val id = tail.getOrNull(0)?.toIntOrNull() ?: -1
    val atSec = tail.getOrNull(1)?.toLongOrNull()
    val p = st.presetLog.firstOrNull { it.id == id && it.atSec == atSec && it.text == line.text }
    Row(
        horizontalArrangement = Arrangement.spacedBy(Grid.x4),
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.testTag("bubble-sat-status"),
    ) {
        Icon(MIcons.satelliteTx, contentDescription = null, tint = satBadgeTone(p), modifier = Modifier.size(13.dp))
        Text(presetBubbleBadge(p), style = Type.Caption, color = satBadgeTone(p), modifier = Modifier.announceChange())
    }
    if (presetResendable(p)) {
        Text(
            "重发这条",
            style = Type.Caption.copy(color = Ink.Sat),
            modifier = Modifier
                .testTag("bubble-sat-resend")
                .clickable { app.sendPreset(line.text) },
        )
    }
}

/**
 * 气泡下的状态话。尺子是 [DemoEngine.PresetSend.statusLine] 那一套，只改一件事：
 * 不复述消息本身（气泡里已经有了）。p=null = 这条翻出台账（16 条封顶）或换过进程 ——
 * 明说账上不追，不编一个可能过期的档位。红线同 §6.1：任何一档都不许出现"对方已收到/已送达"。
 */
internal fun presetBubbleBadge(p: DemoEngine.PresetSend?): String = when {
    p == null -> "这条已翻出发送台账：状态不再追，重发算新发一条"
    p.stage == DemoEngine.PresetStage.InPhoneQueue && p.frames == 0 -> "编不出帧，这条没发出去"
    p.stage == DemoEngine.PresetStage.InPhoneQueue -> "排在手机上，等发送窗口 · ${p.frames} 片"
    p.stage == DemoEngine.PresetStage.HandedToTerminal -> "已交给卫星模组，排队等发 · ${p.frames} 片"
    else -> "卫星已收下，对方收没收到还不能确认 · ${p.frames} 片"
}

/**
 * 只有还压在手机里的才给重发（含编不出帧那条）：已交模组/卫星的再按一次就是重复上星，
 * 界面不能教用户拿卫星通道当刷新按钮。台账查不到（p=null）给重发 —— 那时唯一诚实的动作
 * 就是明说"重发算新发一条"。
 */
internal fun presetResendable(p: DemoEngine.PresetSend?): Boolean =
    p == null || p.stage == DemoEngine.PresetStage.InPhoneQueue

/** 状态行配色：没发出去的刺眼，还在手机里的等候色，交出去的淡一档，卫星收下的用主色 */
private fun satBadgeTone(p: DemoEngine.PresetSend?): Color = when {
    p == null -> Ink.TextLow
    p.stage == DemoEngine.PresetStage.InPhoneQueue && p.frames == 0 -> Ink.Alert
    p.stage == DemoEngine.PresetStage.InPhoneQueue -> Ink.Wait
    p.stage == DemoEngine.PresetStage.HandedToTerminal -> Ink.TextMid
    else -> Ink.Sat
}

/**
 * 照片气泡下的两格（消息管理页·会话化第二批，owner 定稿：照片分「写进通道」「屏报相册页」）。
 *
 * 两格必须分开念，不许并成一句"已推"（PhotoPush.kt 的契约原话）：`photo_chunk` 这一层**不 ack**，
 * 写进发送通道 ≠ 屏画出来了；只有屏自己报了相册页，才算"屏上那张是它"。
 * 挂的是台账现查 + 屏报页的活值，[PAGE_WAIT_MS] 的等待尺与 Tabs.albumPushLine 同一把。
 *
 * 不给「重发这条」：照片的重发是相册卡「重推最近这几张」的**批**语义（≤3 张、只存推成过的），
 * 单条气泡没有可复推的那一张（URI 早失效），挂个假按钮比不挂更坏。没走成的那一格指路过去。
 */
@Composable
private fun SatPhotoStatus(app: AppRuntime, line: Turn) {
    val log by app.photoLog.collectAsState()
    val st by app.status.collectAsState()
    // turnId = satphoto-<台账id>-<落账毫秒>。复合键的理由同 satmsg：进程重启后序号会从 1 重来
    val tail = line.turnId.removePrefix("satphoto-").split('-')
    val id = tail.getOrNull(0)?.toIntOrNull() ?: -1
    val ts = tail.getOrNull(1)?.toLongOrNull()
    val r = log.firstOrNull { it.id == id && it.tsMs == ts }
    val called = app.petCalled()
    val pageTone = when {
        r?.outcome != PhotoOutcome.pushed -> Ink.TextLow
        st.screenPage == ScreenPage.photo -> Ink.Sat
        System.currentTimeMillis() - (r?.tsMs ?: 0L) < PAGE_WAIT_MS -> Ink.TextLow
        else -> Ink.Wait
    }
    val now = System.currentTimeMillis()
    // C 档：流水实现口径只进 logcat / 工程页只读回执，产品界面只留「发出去 / 没发出去」一句话
    android.util.Log.d(
        "DigivitaPhoto",
        "turnId=${line.turnId} channel=${photoCellChannel(r)} page=${photoCellPage(r, st.screenPage, now, called)}",
    )
    Column(modifier = Modifier.testTag("bubble-photo-status"), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            photoCellChannelUi(r),
            style = Type.Caption,
            color = if (r?.outcome == PhotoOutcome.pushed) Ink.TextMid else Ink.Wait,
            modifier = Modifier.announceChange(),
        )
        val pageUi = photoCellPageUi(r, st.screenPage, now, called)
        if (pageUi.isNotBlank()) {
            Text(
                pageUi,
                style = Type.Caption,
                color = pageTone,
                modifier = Modifier.announceChange(),
            )
        }
    }
}

/** 产品界面的第一格：只给事实与下一步，不写「写进通道 / 帧 / 不 ack」这些实现口径 */
internal fun photoCellChannelUi(r: PhotoReport?): String = when {
    r == null -> "这条没追到"
    r.outcome == PhotoOutcome.pushed -> "已发出去"
    r.outcome == PhotoOutcome.notWritten -> "没发出去：去相册卡「重推最近这几张」"
    r.outcome == PhotoOutcome.notConnected -> "圆屏没连上，没发出去"
    r.outcome == PhotoOutcome.firmwareTooOld -> "圆屏版本太旧，去「我的 · 工程模式」核对"
    r.outcome == PhotoOutcome.tooBig -> "这张太大，换一张本地拍的"
    r.outcome == PhotoOutcome.unreadable -> "这张读不出来，换一张本地的"
    else -> "没发出去：${r.detail ?: "原因未知"}"
}

/** 产品界面的第二格：只说屏上有没有看到，`photoCellPage` 的联调口径留 logcat / 工程回执 */
internal fun photoCellPageUi(r: PhotoReport?, page: ScreenPage?, nowMs: Long, called: String): String = when {
    r == null || r.outcome != PhotoOutcome.pushed -> ""
    page == ScreenPage.photo -> "$called 正在看这张"
    nowMs - r.tsMs < PAGE_WAIT_MS -> "等 $called 切页中"
    else -> "$called 没报相册页"
}

/**
 * 第一格「写进通道」：每支因一句话带下一步，尺子是 [PhotoOutcome] 的注释（同 albumPushLine，
 * 拆成两格念）。r=null = 这条翻出推图台账（8 条封顶）或换过进程：明说不追，不编过期档位。
 */
internal fun photoCellChannel(r: PhotoReport?): String = when {
    r == null -> "写进通道：这条已翻出推图台账，不再追"
    r.outcome == PhotoOutcome.pushed -> "写进通道：${r.writtenTo} 台屏（这层不 ack，写上 ≠ 画上）"
    r.outcome == PhotoOutcome.notWritten -> "写进通道：${r.frames} 帧一块屏都没写进去，去相册卡「重推最近这几张」"
    r.outcome == PhotoOutcome.notConnected -> "写进通道：圆屏没连上，这次没推出去"
    r.outcome == PhotoOutcome.firmwareTooOld -> "写进通道：屏固件只到 v${r.version}，收图要 v3 以上"
    r.outcome == PhotoOutcome.tooBig -> "写进通道：这张压完还是太大，屏一次放不下"
    r.outcome == PhotoOutcome.unreadable -> "写进通道：这张读不出来（可能是云端相册没下载的）"
    else -> "写进通道：推送失败（${r.detail ?: "原因未知"}）"
}

/**
 * 第二格「屏报相册页」：读的是屏**现在**报的页，是活值不是历史 —— 所以刚推完的等待窗内
 * 说"切页中"，过窗仍没报才说"没报"（防忧过提前，albumPushLine 同一条 [PAGE_WAIT_MS] 尺）。
 * 上一格没走成时这一格谈不上，明说不硬凑。
 */
internal fun photoCellPage(r: PhotoReport?, page: ScreenPage?, nowMs: Long, called: String): String = when {
    r == null -> "屏报相册页：账上没这条，不追"
    r.outcome != PhotoOutcome.pushed -> "屏报相册页：还没到这一格（先解决写进通道）"
    page == ScreenPage.photo -> "$called 报了相册页，正在看这张"
    nowMs - r.tsMs < PAGE_WAIT_MS -> "屏报相册页：等 $called 切页中（刚推完这一两秒）"
    else -> "$called 没报相册页：可能固件旧于 11-27，或屏那边没画"
}

/**
 * 来源必须逐条标，不能整块标一次。**"本机规则"和"远端模型"混在一屏里不写清楚，
 * 观众就会把规则模板当成接了大模型** —— 这比承认没接要贵得多。
 *
 * [modelConfigured] 是端点当前是否填齐：`LocalFallback` 两种情况都会出现 ——
 * 没配（真没接）和配了但这次没答上来（密钥/地址/网络）。上一版一律写成「未接模型」，
 * 用户明明填过端点、每次都收到这一句，唯一能得出的结论是"App 没认我填的东西"。
 */
internal fun sourceLabel(line: Turn, modelConfigured: Boolean): String = when {
    // 屏或小智自己答的话，没有经过手机这一关：这句话必须自己站一排，
    // 和 AI 回答混在一起说，就等于替它担保了
    line.source == ReplySource.MuseCloud -> "它自己在屏上答的"
    line.source == ReplySource.XiaozhiCloud -> "它自己在屏上答的"
    line.proactive -> "我主动提醒的"
    // 红线③（域批 0 §8-4「代答必标 AI」）：圆屏起的那句是**分身替车主回的**，
    // 判在 Model/规则两档之前 —— "替谁回的"比"谁生成的"更要紧，模型答的和规则答的都算代答，
    // 一律带 AI 字样，绝不让时间线读起来像车主本人大半夜自己嘟囔了一句。
    // 屏那一侧的身份在 payload 的 source 字段里；固件按它渲染属屏侧第二批，本批不新加 frame/cmd。
    line.via == DialogOrigin.screen && line.from == TurnFrom.Ai ->
        if (line.source == ReplySource.Model) "AI 替车主回的（模型）" else "AI 替车主回的（本机规则）"
    line.source == ReplySource.Model -> "AI 回答"
    line.source == ReplySource.Denied -> "这一步没被允许"
    // 规则答的话一定要和模型答的分开说，否则观众会把模板当成大模型。
    // 「手机自己查的」用户读不懂（12-07 修订版 #4）：这条是本机技能/规则答的，标签照实说
    line.source == ReplySource.LocalFallback ->
        if (modelConfigured) "手机按规则答的（模型没连上）" else "手机按规则答的"
    else -> "本机技能答的"
}

/**
 * 评审 #1 的回答气泡小卡：回答里谈到了**位置/天气**就跟着这张。里面没有新数据 ——
 * 点「在地图里看」开全屏地图页（车辆页地图卡同一个入口，页里才是能拖能点的）；
 * 天气那半句没有独立数据源，卡上只复述回答已说过的那部分，不另编一个温度。
 * 触发词收在这里一处，误触发就只改这张表。
 */
internal object BubbleCard {
    private val triggers = listOf("附近", "哪里能", "门店", "换胎", "加油站", "充电站", "修车", "4S", "天气", "温度", "下雨", "下雪")
    fun isPlaceLike(text: String): Boolean = triggers.any { text.contains(it) }

    // 天气类等误触词与泛称都不算地点名：宁可不显示「导航到这里」，也不瞎猜坐标把人带错地方（12-08 问题 B4b）
    private val weatherWords = listOf("天气", "温度", "气温", "下雨", "下雪", "降雨", "带伞", "预报", "多云", "晴转")
    private val genericWords = listOf("这里", "那里", "车位", "当前位置", "地图", "附近", "哪里能")

    private val quoted = Regex("""[「『《"]([^」』》"，。；！？\n]{2,32})[」』》"]""")
    private val bracketed = Regex("""([^\s，。；！？、：:("「『《]{2,24}?(?:店|站|中心|大厦|广场|医院|超市|市场|公园|停车场|服务区|4S店))[（(]""")
    private val named = Regex("""(?:到|去|在|推荐|最近的是|有一家|有一座|位于)\s*([^\s，。；！？、：:("「『《]{2,24}?(?:店|站|中心|大厦|广场|医院|超市|市场|公园|停车场|服务区|路\d+号|大道\d+号))""")

    /**
     * 地点名抽取纯函数：只从回答已有的文字里取一个可交给 [com.carpet.satdemo.app.AMapInputTips] 的词，
     * 抽不出就返回 null（卡上只剩「去地图」）。不造坐标、不把天气或泛称当 POI。
     */
    fun extractPlace(answer: String): String? {
        if (!isPlaceLike(answer)) return null
        val candidates = quoted.findAll(answer).map { it.groupValues[1] }.toList() +
            bracketed.findAll(answer).map { it.groupValues[1] }.toList() +
            named.findAll(answer).map { it.groupValues[1] }.toList()
        fun clean(raw: String): String {
            var s = raw.trim().substringBefore("（").substringBefore("(").trimEnd('。', '，', '、', '；')
            // 句式正则可能把「推荐去/去/到/在」一起圈进来，只留地点名本身
            for (lead in listOf("推荐去", "最近的是", "附近有", "有一家", "有一座", "推荐", "位于", "去", "到", "在")) {
                if (s.startsWith(lead)) s = s.removePrefix(lead).trim()
            }
            return s
        }
        return candidates.map(::clean).firstOrNull { s ->
            s.length in 2..24 && weatherWords.none { s.contains(it) } && genericWords.none { s.contains(it) }
        }
    }
}

/**
 * owner 12-23 拍的「导航到这里」：气泡挂卡由「提示条 + 去地图」升为「地点摘要 + 两颗动作」。
 * 只动这张挂卡，[Bubble] 的状态栏与发送状态一字未碰；拉起高德复用 [AppRuntime.openAmapNav]
 * 的输入提示 + 本市优先，回执走 [AppRuntime.say] / [AppRuntime.amapNav] 的既有口径。
 */
@Composable
internal fun BubblePlaceCard(app: AppRuntime, answer: String) {
    val mapConfigured = app.amapConfigured
    val place = remember(answer) { BubbleCard.extractPlace(answer) }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(Ink.Card, RoundedCornerShape(Round.Card))
            .padding(Grid.x8),
        verticalArrangement = Arrangement.spacedBy(Grid.x4),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(Grid.x8),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(MIcons.position, contentDescription = null, tint = Ink.Sat, modifier = Modifier.size(18.dp))
            Text(
                "和位置有关 · ${place ?: "点开地图查看"}",
                style = Type.Caption,
                color = Ink.TextHigh,
                modifier = Modifier.weight(1f),
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(Grid.x8),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            GhostAction(
                text = if (mapConfigured) "去地图" else "地图没配置",
                onClick = { if (mapConfigured) app.openMapStage() },
            )
            if (place != null) {
                GhostAction(
                    text = "导航到这里",
                    enabled = mapConfigured,
                    onClick = {
                        // 查址先给一行回执；拉起/没找到的最终回执由 openAmapNav → say 落，不说「已到达」
                        app.say("在查「${place.take(16)}」的位置…")
                        app.openAmapNav(place)
                    },
                )
            }
        }
    }
}

/**
 * 屏报上来的那一页 → 该置顶的那张卡。**这是三层架构里"当下上下文"那条的落点**：
 * 圆屏在车辆页，说明车那边此刻有人在看它，车辆域就上浮到首页卡片流最前面；
 * 屏在亲子页同理。屏没报页（null / face / clock 这些不属于任何一个域）就什么都不置顶 ——
 * 硬猜一个"大概在车里"比不猜更糟。
 */
private fun contextKey(page: ScreenPage?): String? = when (page) {
    ScreenPage.vehicle -> "vehicle.status"
    ScreenPage.kids -> "fence"
    ScreenPage.avatar -> "social.avatar"
    else -> null
}

/**
 * 上下文置顶卡：把屏此刻正在看的那一张卡提前画出来。**还是同一张 [RenderCard]**，
 * 不另做实现 —— 置顶是排版的权力，不是另写一遍状态的理由（§5.2 最后一条）。
 * 不再配"它此刻在看…"注脚：上面镜像注脚已经说了这一页是谁在看着，
 * 同一句状态在两张卡之间说两遍就是重复陈述。
 */
@Composable
private fun ContextPin(scope: CardScope, key: String) {
    RenderCard(key, scope)
}

/**
 * 卫星兜底条。**降的是位置，不是能力**：相位、过顶倒计时、SOS 长按三样一个不少。
 * 完整的链路卡与过境卡默认收着，点那行字才展开 —— 展开的是同一张 [RenderCard]，
 * 这里不重复实现，否则手机和圆屏会各自解释一遍同一个状态（§5.2 最后一条）。
 */
@Composable
private fun SatelliteStrip(
    app: AppRuntime,
    st: DemoRuntime.Status,
    open: Boolean,
    onToggle: () -> Unit,
    cancelLine: String?,
) {
    val reduce = LocalReduceMotion.current
    val sat = st.snapshot?.sat
    val phase = sat?.phase?.let { phaseLabel(it) } ?: "—"
    val left = sat?.nextPassInS
    val moduleOff = sat != null && !sat.moduleOk
    val tone = when {
        moduleOff -> Tone.Alert
        left == null -> Tone.Neutral
        left <= 0 -> Tone.Ok
        else -> Tone.Sat
    }
    val big = when {
        moduleOff || sat == null -> null
        left == null -> null
        left <= 0 -> "能发"
        else -> "${left}s"
    }
    InkCard(icon = MIcons.satellite, tone = tone) {
        CardTitle(
            "卫星兜底",
            trailing = when {
                moduleOff -> "终端离线"
                sat == null -> null
                else -> phase
            },
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(Grid.x16),
            // **顶对齐**。居中那一版把右下角那个大数卡在"窗口开着，现在就能发"和
            // "展开卫星详情"两行中间 —— 它到底是这句的尾巴，还是下面那行的注脚，读不出来。
            // 这一格的大数永远是正文那一句的答案（开窗 / 561s），所以它必须和正文同一条带
            verticalAlignment = Alignment.Top,
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Grid.x4)) {
                Text(
                    // **这句里不再抄一遍那个数**。上一版"距下次过顶 561s"和右下角那个 24sp 的
                    // "561s" 同屏各写一次，加上顶部状态栏就是三次 —— 数只留一处，这句退成它的标签
                    when {
                        moduleOff -> "卫星终端离线：要发的先攒在手机里"
                        left == null -> "卫星位置还没拿到，不知道还要等多久"
                        left <= 0 -> "卫星在头顶，能直接发"
                        else -> "卫星还有多久来"
                    },
                    style = Type.Body,
                    // 相位突变（尤其"终端离线"和"开窗"）是这一卡唯一的新闻，得能被读出来
                    modifier = Modifier.announceChange(),
                )
                Box(
                    modifier = Modifier
                        .clickable { onToggle() }
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        if (open) "收起卫星详情" else "展开卫星详情",
                        style = Type.Caption,
                        color = Ink.Sat,
                    )
                }
            }
            // 这一格里不再放第二个图标（卡片左上角已经有卫星了），放的是"还要等多久"那个数：
            // 兜底条要能在扫一眼时回答一个问题，而这个问题是时间。
            // 用 Numeric 而不是 Hero —— 1Hz 跳秒，比例字体会抖行。
            // **没数的时候这一格整个不画**：一个大号灰字"未取"挂在卡角上，
            // 看着像控件坏了，而它想说的只是"还不知道"
            if (big != null) {
                AnimatedContent(targetState = big, transitionSpec = { Motion.slideForward(true, reduce) }, label = "strip") { t ->
                    Text(t, style = Type.Numeric.copy(color = tone.color))
                }
            }
        }
        // 这里不放 SOS：那一颗在底部导航栏正中（[SosDial]），同一页两个入口只会让人按错一个。
        // 撤销那条回显留在原地 —— 它讲的是"刚才按的那下有没有生效"，属于这张卡的账
        cancelLine?.let { Text(it, style = Type.Caption, color = Ink.Wait) }
    }
}
