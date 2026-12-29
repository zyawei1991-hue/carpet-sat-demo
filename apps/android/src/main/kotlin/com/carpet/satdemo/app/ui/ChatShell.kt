package com.carpet.satdemo.app.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.carpet.satdemo.app.AppRuntime
import com.carpet.satdemo.app.ChatSceneId
import com.carpet.satdemo.app.ChatSceneState
import com.carpet.satdemo.app.ui.viewmodel.HomeUiState
import com.carpet.satdemo.app.ui.viewmodel.homeVm
import com.carpet.satdemo.core.ai.TurnFrom
import com.carpet.satdemo.core.runtime.DemoRuntime
import kotlinx.coroutines.launch

/**
 * 对话页（12-06 任务书 A）：**App 的新首页**。启动直接落在这里，原卡片首页不再作为落地页
 * （卡片流整体在「车辆」「家人」两个 Tab 里；卫星兜底与「它」的镜像在这里留了入口）。
 *
 * 结构自上而下：顶栏（它的脸 + 称呼 + 设置）→ 消息区 → 快捷问句 → 场景条 → 输入框。
 * 切场景**不丢消息**，只插一条分隔线；3 秒 toast 可撤销；流式回复中切场景照常 ——
 * 旧回复用旧场景完成（网关那轮已经发出去了），分隔线之后的新消息走新场景。
 *
 * 路由在 [AppRuntime.askAi]：手动场景锁人格道与提示词，不剥夺通用 skill；
 * 英语 chip 就是英语开关（旧「它」卡上的独立布尔已由它替代，严格同源）；
 * 紧急词硬切安全场景 + 红横幅（[EmergencyWords]，任务书 §6）。
 */
@OptIn(ExperimentalLayoutApi::class, androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun ChatShell(app: AppRuntime, status: DemoRuntime.Status, modifier: Modifier = Modifier) {
    val vm = homeVm(app)
    val ready = (vm.uiState.collectAsState().value as? HomeUiState.Ready) ?: return
    val a = ready.assistant
    val chat by app.chat.collectAsState()
    val scene by app.chatScene.collectAsState()
    val emergencyReturn by app.emergencyReturn.collectAsState()
    val listenState by vm.listenState.collectAsState()

    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    var showAllScenes by rememberSaveable { mutableStateOf(false) }
    var confirmNewTopic by rememberSaveable { mutableStateOf(false) }
    var settingsOpen by rememberSaveable { mutableStateOf(false) }
    var draft by rememberSaveable { mutableStateOf("") }
    // 连续切换 300ms 防抖：以最后一次为准（任务书 §5）
    var lastSwitchMs by rememberSaveable { mutableStateOf(0L) }

    val current = scene.sceneId
    val manual = scene.isManual
    val sceneColor = Color(current.color)
    val online = status.clients > 0 && status.serverError == null
    val called = app.petCalled()
    val hasDialog = chat.any { !it.divider }

    // 新消息/思考气泡出现时贴底：对话页的重力在底部，不随内容增长漂走
    val listScroll = rememberScrollState()
    LaunchedEffect(chat.size, a.thinking) {
        if (listScroll.maxValue > 0) listScroll.animateScrollTo(listScroll.maxValue)
    }

    // 补答合并（12-07 修订版 #4）：技能早答（turnId 带 -e 后缀）在模型整段落地后不再单独占一条气泡，
    // 用户读到的是一条回答而不是"答了两遍"。早答只从展示里收起，记录与日志口径不变。
    val displayTurns = remember(chat) {
        val fullIds = chat.filter { !it.divider && it.from == TurnFrom.Ai }.mapTo(HashSet()) { it.turnId }
        chat.filter { line ->
            !(line.from == TurnFrom.Ai && !line.divider &&
                line.turnId.endsWith("-e") && fullIds.contains(line.turnId.removeSuffix("-e")))
        }
    }

    fun switchTo(id: ChatSceneId) {
        val now = System.currentTimeMillis()
        if (id == current || now - lastSwitchMs < 300) return
        lastSwitchMs = now
        val prev = app.setChatScene(id)
        app.sceneSwitchMarker(id)
        scope.launch {
            val msg = if (id == ChatSceneId.AUTO) "已切换到自动识别" else "已切换到${id.label} · 自动识别暂停"
            val result = snackbar.showSnackbar(msg, actionLabel = "撤销", duration = SnackbarDuration.Short)
            if (result == SnackbarResult.ActionPerformed) app.undoChatScene(prev)
        }
    }

    Box(modifier = modifier.fillMaxSize()) {
        Column(modifier = Modifier.fillMaxSize().padding(horizontal = Grid.Page)) {
            // ── 顶栏：它的脸（镜像圆，形象不变）+ 称呼 + 在场状态 + 设置 ──
            ChatTopBar(app, status, called, online, a.thinking, settingsOpen, onToggleSettings = { settingsOpen = !settingsOpen })
            AnimatedVisibility(visible = settingsOpen, enter = Motion.expandIn(LocalReduceMotion.current), exit = Motion.expandOut(LocalReduceMotion.current)) {
                VoiceSettingsBlock(vm, a)
            }

            // ── 离线/异常提示条（任务书 §8：完全离线 → 顶部提示，云场景灰点那档一并念） ──
            // 12-24 现场反馈 #1（台账 reczz28qzcsxQXg3）：圆屏「待连接」提示降频为每次打开 APP 只提示一次。
            // 顶栏那枚「不在场」状态字照常留着（那是事实，不是弹窗），只把这一行主动提示收成一次性。
            val offlineHintConsumed by app.screenOfflineHintConsumed.collectAsState()
            LaunchedEffect(online, offlineHintConsumed) {
                if (online && !offlineHintConsumed) app.consumeScreenOfflineHint()
            }
            if (!a.endpoint.configured) {
                StripLine("离线 · 仅本地能力可用（模型端点没配齐）", Tone.Wait)
            } else if (!online && !offlineHintConsumed) {
                StripLine(
                    if (status.serverError != null) "圆屏服务没起来：重启 App 再试"
                    else "$called 不在场 · 对话照常，它的话会在连上后补上",
                    Tone.Neutral,
                    onDismiss = { app.consumeScreenOfflineHint() },
                )
            }

            // ── 紧急词硬切的红横幅（任务书 §6：结束回原模式） ──
            AnimatedVisibility(visible = emergencyReturn != null, enter = Motion.expandIn(LocalReduceMotion.current), exit = Motion.expandOut(LocalReduceMotion.current)) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Ink.Alert.copy(alpha = 0.18f), RoundedCornerShape(Round.Chip))
                        .padding(horizontal = Grid.x12, vertical = Grid.x8),
                    horizontalArrangement = Arrangement.spacedBy(Grid.x8),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "已进入安全场景（问句里带了紧急说法）。处理完点这里回原来的场景",
                        style = Type.Caption,
                        color = Ink.Alert,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = { app.exitEmergency() }) { Text("退出", color = Ink.Alert) }
                }
            }

            // ── 消息区 ──
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(listScroll)
                    .padding(vertical = Grid.x8),
                verticalArrangement = Arrangement.spacedBy(Grid.x8),
            ) {
                if (!hasDialog) {
                    // 空态（任务书 §8）：头像 + 场景问候 + 这一场景的 3 条快捷问句
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(top = Grid.x24),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(Grid.x12),
                    ) {
                        ScreenMirror(
                            snap = status.snapshot,
                            online = online,
                            diameter = 148.dp,
                            page = status.screenPage,
                            line = ready.dock.screenLine,
                            thinking = a.thinking,
                        )
                        Text(
                            current.greeting,
                            style = Type.Body,
                            color = sceneColor,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        current.quickPrompts.take(3).forEach { q ->
                            Chip(q, selected = false) { app.askAi(q) }
                        }
                    }
                } else {
                    displayTurns.forEach { line ->
                        if (line.divider) DividerLine(line.text) else Bubble(app, line, a.endpoint.configured)
                    }
                    ThinkingSlot(visible = a.thinking)
                }
                a.error?.let { err ->
                    Text(
                        "它这次没答上来：$err",
                        style = Type.Caption,
                        color = Ink.Alert,
                        modifier = Modifier.announceChange(),
                    )
                }
            }

            // ── 快捷问句：随场景替换；空态只留正中一组（12-07 修订版 #1），有消息后只剩底部行；
            // 输入框有内容时整排隐藏（任务书 §7） ──
            AnimatedVisibility(visible = draft.isBlank() && hasDialog, enter = Motion.expandIn(LocalReduceMotion.current), exit = Motion.expandOut(LocalReduceMotion.current)) {
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(Grid.x8),
                    verticalArrangement = Arrangement.spacedBy(Grid.x4),
                ) {
                    current.quickPrompts.forEach { q -> Chip(q, selected = false) { app.askAi(q) } }
                }
            }

            // ── 场景条：常驻 44dp，chip 32dp；「全部」固定尾部（任务书 §4）。
            // 切场景（含紧急硬切）后把选中 chip 滚进可视区（12-07 修订版 #6/#8），右缘渐隐提示还有更多 ──
            Box(modifier = Modifier.fillMaxWidth()) {
                val sceneList = rememberLazyListState()
                LaunchedEffect(current) {
                    runCatching { sceneList.animateScrollToItem(current.ordinal) }
                }
                LazyRow(
                    state = sceneList,
                    modifier = Modifier.fillMaxWidth().height(44.dp),
                    horizontalArrangement = Arrangement.spacedBy(Grid.x8),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    items(ChatSceneId.entries) { id ->
                        SceneChip(id, id == current, manualTone = id == current && manual) { switchTo(id) }
                    }
                    item { AllChip { showAllScenes = true } }
                }
                // 右缘渐隐：第一次用不知道右边还有更多场景，给一条"被裁掉"的视觉暗示
                Box(
                    modifier = Modifier
                        .align(Alignment.CenterEnd)
                        .width(28.dp)
                        .height(44.dp)
                        .background(Brush.horizontalGradient(listOf(Color.Transparent, Ink.Deep))),
                )
            }
            HairLine(Modifier.padding(vertical = Grid.x4))

            // ── 输入框：placeholder 随场景；手动时上沿一根 2dp 场景色线（任务书 §4） ──
            Column {
                if (manual) {
                    Box(modifier = Modifier.fillMaxWidth().height(2.dp).background(sceneColor, RoundedCornerShape(1.dp)))
                    Spacer(Modifier.height(Grid.x4))
                }
                InkField(
                    value = draft,
                    onValueChange = { draft = it },
                    placeholder = current.placeholder,
                    onSubmit = { if (draft.isNotBlank()) { app.askAi(draft); draft = "" } },
                    trailing = {
                        IconButton(onClick = { if (draft.isNotBlank()) { app.askAi(draft); draft = "" } }) {
                            Icon(MIcons.send, contentDescription = "发送", tint = Ink.Sat)
                        }
                        VoiceMicButton(app, listening = listenState.first, transcribing = listenState.second)
                    },
                )
                Spacer(Modifier.navigationBarsPadding().height(Grid.x8))
            }
        }

        // 切换 toast + 撤销（任务书 §5）
        SnackbarHost(
            hostState = snackbar,
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 120.dp),
        ) { data ->
            Snackbar(
                snackbarData = data,
                shape = RoundedCornerShape(Round.Chip),
                containerColor = Ink.Raise,
                contentColor = Ink.TextHigh,
                actionColor = Ink.Sat,
            )
        }
    }

    // ── 「全部」面板（任务书 §5）：约 62% 高；自动通栏 + 7 场景两列 + 新开话题 ──
    if (showAllScenes) {
        ModalBottomSheet(onDismissRequest = { showAllScenes = false }, containerColor = Ink.Card) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(horizontal = Grid.Page, vertical = Grid.x12),
                verticalArrangement = Arrangement.spacedBy(Grid.x12),
            ) {
                Text("切换场景", style = Type.Title)
                SceneChip(ChatSceneId.AUTO, current == ChatSceneId.AUTO, manualTone = false, modifier = Modifier.fillMaxWidth()) {
                    switchTo(ChatSceneId.AUTO); showAllScenes = false
                }
                ChatSceneId.manual.chunked(2).forEach { row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(Grid.x8)) {
                        row.forEach { id ->
                            SceneChip(id, id == current, manualTone = false, modifier = Modifier.weight(1f)) {
                                switchTo(id); showAllScenes = false
                            }
                        }
                        if (row.size == 1) Spacer(Modifier.weight(1f))
                    }
                }
                HairLine()
                GhostAction("保留当前对话 · 新开话题") { confirmNewTopic = true }
            }
        }
    }
    if (confirmNewTopic) {
        AlertDialog(
            onDismissRequest = { confirmNewTopic = false },
            title = { Text("新开话题？", color = Ink.TextHigh) },
            text = { Text("上面的记录留在手机里，但从下一句起不再带着前面的话回答。", color = Ink.TextMid) },
            confirmButton = {
                TextButton(onClick = {
                    app.newChatTopic()
                    confirmNewTopic = false
                    showAllScenes = false
                }) { Text("新开", color = Ink.Sat) }
            },
            dismissButton = { TextButton(onClick = { confirmNewTopic = false }) { Text("先不了", color = Ink.TextMid) } },
            containerColor = Ink.Card,
        )
    }
}

@Composable
private fun ChatTopBar(
    app: AppRuntime,
    status: DemoRuntime.Status,
    called: String,
    online: Boolean,
    thinking: Boolean,
    settingsOpen: Boolean,
    onToggleSettings: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(top = Grid.x12, bottom = Grid.x4),
        horizontalArrangement = Arrangement.spacedBy(Grid.x12),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // 40dp 档只画形象与状态环、不塞字（12-07 修订版 #2）：这个尺寸塞 GW-01/已锁定 就是不可读的坏仪表，
        // 文字状态交给右边「在场/不在场」小字；等待回答时形象切思考表情（#24）
        ScreenMirror(
            snap = status.snapshot,
            online = online,
            diameter = 40.dp,
            page = status.screenPage,
            compact = true,
            thinking = thinking,
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(called, style = Type.Title, fontWeight = FontWeight.SemiBold)
            Text(
                when {
                    status.serverError != null -> "服务没起来"
                    online -> "在场"
                    else -> "不在场"
                },
                style = Type.Caption,
                color = if (online) Ink.Ok else Ink.TextLow,
            )
        }
        IconButton(onClick = onToggleSettings) {
            Icon(
                MIcons.settings,
                contentDescription = if (settingsOpen) "收起它的设置" else "它的设置",
                tint = if (settingsOpen) Ink.Sat else Ink.TextLow,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

/**
 * 场景 chip（任务书 §4）：选中 = 场景色实底白字；未选 = 深底 1px 描边。
 * [manualTone] 只给手动场景条上的选中 chip 加亮一点描边 —— 自动和手动一眼分得开。
 */
@Composable
private fun SceneChip(id: ChatSceneId, selected: Boolean, manualTone: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val color = Color(id.color)
    val reduce = LocalReduceMotion.current
    val bg by animateColorAsState(if (selected) color else Ink.Sunk, Motion.colorSpec(reduce), label = "sceneBg")
    val edge by animateColorAsState(
        when {
            selected && manualTone -> color
            selected -> color
            else -> Ink.Track
        },
        Motion.colorSpec(reduce), label = "sceneEdge",
    )
    val ink = if (selected) Ink.Deep else Ink.TextMid
    Box(
        modifier = modifier
            .height(32.dp)
            .background(bg, RoundedCornerShape(16.dp))
            .border(1.dp, edge, RoundedCornerShape(16.dp))
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onClick)
            .padding(horizontal = 14.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(id.chip, style = Type.Caption.copy(fontSize = 13.sp, color = ink, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal))
    }
}

@Composable
private fun AllChip(onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .height(32.dp)
            .background(Color.Transparent, RoundedCornerShape(16.dp))
            .border(1.dp, Ink.Sat.copy(alpha = 0.5f), RoundedCornerShape(16.dp))
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onClick)
            .padding(horizontal = 14.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text("全部", style = Type.Caption.copy(fontSize = 13.sp, color = Ink.Sat))
    }
}

/** 分隔线：切场景/新开话题的记号，居中一行小字，两根细线夹着 */
@Composable
internal fun DividerLine(text: String) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = Grid.x4),
        horizontalArrangement = Arrangement.spacedBy(Grid.x8),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(modifier = Modifier.weight(1f).height(1.dp).background(Ink.Track))
        Text(text, style = Type.Caption, color = Ink.TextLow, textAlign = TextAlign.Center)
        Box(modifier = Modifier.weight(1f).height(1.dp).background(Ink.Track))
    }
}

/** 顶部那一条状态说明（离线/不在场）。一条一行，不出卡 —— 对话页不摆卡片阵 */
@Composable
private fun StripLine(text: String, tone: Tone, onDismiss: (() -> Unit)? = null) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(Ink.Sunk, RoundedCornerShape(Round.Chip))
            .padding(horizontal = Grid.x12, vertical = Grid.x4),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text, style = Type.Caption, color = tone.color, modifier = Modifier.weight(1f).announceChange())
        if (onDismiss != null) {
            Text(
                "知道了",
                style = Type.Caption,
                color = Ink.TextLow,
                modifier = Modifier
                    .clickable { onDismiss() }
                    .defaultMinSize(minHeight = 32.dp)
                    .padding(horizontal = Grid.x4),
            )
        }
    }
}
