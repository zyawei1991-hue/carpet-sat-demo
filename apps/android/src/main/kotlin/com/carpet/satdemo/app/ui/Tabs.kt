package com.carpet.satdemo.app.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt
import androidx.compose.animation.AnimatedVisibility
import com.carpet.satdemo.app.AppRuntime
import com.carpet.satdemo.app.BuildConfig
import com.carpet.satdemo.app.ChatSceneId
import com.carpet.satdemo.core.ai.PermissionTier
import com.carpet.satdemo.core.protocol.ScreenPage
import com.carpet.satdemo.core.protocol.UiEmotion
import com.carpet.satdemo.core.runtime.DemoRuntime
import com.carpet.satdemo.app.ui.viewmodel.MeAssistantUi
import com.carpet.satdemo.app.ui.viewmodel.MeUiState
import com.carpet.satdemo.app.ui.viewmodel.MeViewModel
import com.carpet.satdemo.app.ui.viewmodel.AskBarUiState
import com.carpet.satdemo.app.ui.viewmodel.FamilyViewModel
import com.carpet.satdemo.app.ui.viewmodel.familyVm
import com.carpet.satdemo.app.ui.viewmodel.meVm
import com.carpet.satdemo.app.ui.viewmodel.vehicleVm

/**
 * Tab2/3/4 三页。它们和 Tab1 用的是同一个注册表、同一个 CardScope，
 * 差别只在"这一页摆哪几串 key"。**没有第二套卡片实现**，
 * 否则同一状态在两个页面上会说出两种话（§5.2 最后一条）。
 */

@Composable
private fun Page(
    title: String,
    subtitle: String,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = Grid.x16, vertical = Grid.x12)
            .padding(bottom = Grid.x24),
        verticalArrangement = Arrangement.spacedBy(Grid.x12),
    ) {
        // 评审 #5（12-11）：这一页看的人是家长，光秃秃的标题没有家的感觉 ——
        // 小羊头像（笑）坐进标题行，全家页第一眼先见到它
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(Grid.x4)) {
                // V2 曜黑页头细则（12-23 第二批）：标题加字距（B 稿曜黑页头的锚点样式），
                // 只改这一处页头，Type.Hero 在别处（数据大字）不受影响
                Text(title, style = Type.Hero.copy(letterSpacing = 2.sp))
                Text(subtitle, style = Type.Caption)
            }
            if (title == "家人") PixelAvatar(UiEmotion.happy, diameter = 56.dp, live = false)
        }
        content()
    }
}

/**
 * Tab2 车辆：车载守护场景的完整卡片流。切到这里**不重新连接任何设备**，只是换一批卡。
 *
 * 三件事是照着真机照片改的：
 *  - **分组**（[CardStream] grouped）：这一页原来是 11 张同权重方块，其中 8 张讲卫星管道，
 *    标题却写着"车辆"。现在按 车况 / 守护 / 卫星兜底 三段走，车主那一问先有答案。
 *  - **动作挪到页尾**：寻车和车况还没有真实接口，解锁/锁门走合作方数字钥匙；
 *    把动作摆在标题下面会让页面第一眼只剩三颗按钮，反而看不见车主真正要看的车况。
 *  - **不再横向滚**：三个词装得下 360dp，横向滚动那条手势是"你以为还有第四个"的错觉来源。
 *
 * 顶上那根 [SceneAsk] 是后来加的：这一页问车的事不该先切回首页。它只吃这一页的对话，
 * 记录仍是那一份（`TurnScene`）。
 */
@Composable
fun VehicleTab(app: AppRuntime, status: DemoRuntime.Status, modifier: Modifier = Modifier) {
    val scope = CardScope(app, status)
    val vm = vehicleVm(app)
    val cards by vm.cards.collectAsState()
    val askState by vm.ask.collectAsState()
    Page("车辆", "用车养车 · 卫星兜底", modifier = modifier) {
        // 问句入口统一走对话页场景体系（12-07 修订版 #14）：**评审 #2 12-11 改**：
        // 原来这里只有一句跳转说明，owner 原话"还得点击跳转到其他页面才能对话，有点麻烦" ——
        // 现在输入框直接放进来，问完当场出答案，对话记录仍是那一份（`TurnScene` 同源）；
        // "到对话页问、按顾问口吻答"这些旁观者视角的说明收进右上角问号浮窗，卡面上不再常驻
        InkCard(icon = MIcons.voice, tone = Tone.Sat) {
            CardTitle(
                "问车的事",
                trailingIcon = {
                    HelpTip(
                        "问车的事",
                        "保养灯、胎压、油耗这些车的事直接在这里问，它按养车顾问的口吻答。" +
                            "想接着往下聊、或看看之前的问答，去对话页的「养车」场景 —— 记录是同一份。",
                    )
                },
            )
            SceneAsk(
                app,
                askState,
                screenOnThisPage = vm.isScreenOnPage(status.screenPage),
                placeholder = "问一句车的事",
                prompts = listOf("该保养了吗", "胎压正常吗", "怎么省油"),
                onAsk = vm::ask,
            )
        }
        // 评审 #7（1.29.55）：车载页改横向标签 —— 车况 / 出行 / 守护 三段不再一路纵排到底，
        // 一段一个标签，默认停在「车况」（车主打开这一页先要看的是车现在怎么样）。
        // 卡片顺序仍来自 orderedCards（用户排的那串），标签只是把既有分组横向切换，不新造顺序。
        VehicleSectionTabs(cards, scope)
        SceneActions(app.scene.value.profile.actions, app)
    }
}

/**
 * 车载页横向标签（评审 #7，1.29.55）。三段映射：
 *  - 车况 = CardGroup.Vehicle（整车状态大卡，含该做的事+能耗+寻车段）
 *  - 出行 = CardGroup.Nav（方案 v1 §三后只剩一张地图入口卡；导航副屏并入全屏地图页抽屉）
 *  - 守护 = Guard + Satellite（sos/link/围栏/过顶/终端/队列/预设 —— 都是"出事了怎么办"那一族）
 * 标签上带各段实际卡数；全 App 只有这里用横向标签，别的页仍是纵排分段（CarStream grouped）。
 */
@Composable
private fun VehicleSectionTabs(cards: List<String>, scope: CardScope) {
    var section by rememberSaveable { mutableStateOf(0) }
    val sections: List<Pair<String, (List<String>) -> List<String>>> = listOf(
        "车况" to { keys -> keys.filter { Cards.registry.resolve(it, scope)?.group == CardGroup.Vehicle } },
        "出行" to { keys -> keys.filter { Cards.registry.resolve(it, scope)?.group == CardGroup.Nav } },
        "守护" to { keys -> keys.filter {
            val g = Cards.registry.resolve(it, scope)?.group
            g == CardGroup.Guard || g == CardGroup.Satellite
        } },
    )
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(Grid.x8),
    ) {
        SectionTabBar(
            items = sections.mapIndexed { i, (label, keysFn) ->
                val n = keysFn(cards).count { Cards.registry.resolve(it, scope) != null }
                if (n > 0) "$label $n" else label
            },
            selectedIndex = section,
            onSelect = { section = it },
        )
    }
    val keys = sections[section].second(cards)
    CardStream(keys, scope, grouped = false)
}

/**
 * Tab3 家人：亲子 + 健康 + 共享对象三个场景的卡合在一页（§5.1 里 Tab3 就是这个口径）。
 *
 * **这一页自己列一张表，不再拿两个场景的 cards 拼**。拼出来的结果是十二张同宽同底同圆角的
 * 方块一路排到底，中间没有一句话告诉用户"这几张是一件事"—— 那是全 App 最乱的一屏，
 * 而看这一页的人是家长，恰恰最不该让他自己找。现在按 守护 / 亲子陪伴 / 健康 / 共享对象 四段走。
 *
 * 拼表还带来两张重复：`queue`（待发队列）和车辆页那张同名，`sos` 和首页那颗钮同屏两次。
 * 卫星管道的事留在车辆页讲，这一页只讲家里的事（§5.2「一页两张同名重卡是最直接的乱」）。
 */
@Composable
fun FamilyTab(app: AppRuntime, status: DemoRuntime.Status, modifier: Modifier = Modifier) {
    val scope = CardScope(app, status)
    val vm = familyVm(app)
    val ask by vm.ask.collectAsState()
    // 评审 #9（1.29.56）：守护/车载的卡（dock/fence/position/sos）从这一页删掉 ——
    // 那些卡在车辆页和首页都有，家长翻到这一页要的是娃的事，不是第二张 SOS。
    // 健康三卡与共享对象并入：看这一页的人是家长，孩子和健康是一件事的两半。
    val keys = listOf(
        "kids.control", "kids.growth", "kids.ai",
        "health.vitals", "health.checkin", "health.agent",
        "share.objects",
    )
    // 悬浮球要钉在这一屏的右下角、**不跟着卡流滚走**（owner 原话"可移动悬浮按钮"）：
    // 卡片流在滚动的 Page 里，球在外层这层 Box 的视口上 —— 页面滚到哪，球都停在拇指够得着的地方
    Box(modifier = modifier.fillMaxWidth()) {
        Page("家人", "亲子陪伴 · 健康助手 · 共享对象") {
            // 亲子互动区（12-07 修订版 #19；评审 #6 重构 12-11）：练英语和讲故事从两张灰字 Ghost
            // 升成两颗带图标的大功能按键 —— 它们是这一页的主要功能，要一眼看得到、好点。
            // 点开切到对话页对应场景（ChatSceneId 同源，提示词/历史分道跟着走），不在这里另搭一套对话
            InkCard(icon = MIcons.voice, tone = Tone.Sat) {
                // 评审 #6 12-11：卡面上那行"点一下就到对应场景"的说明收进问号浮窗，
                // 两颗功能按键才是这张卡的主角
                CardTitle(
                    "亲子互动",
                    trailingIcon = {
                        HelpTip(
                            "亲子互动",
                            "两颗按键直接进对应场景：练英语是轻聊天不纠错，讲故事一次一个完整的小故事。" +
                                "孩子的问答和故事都记在对话页，想回看去那里翻。",
                        )
                    },
                )
                Row(horizontalArrangement = Arrangement.spacedBy(Grid.x12)) {
                    KidFeatureButton("练英语", MIcons.speech, "陪娃开口说") {
                        app.setChatScene(ChatSceneId.ENGLISH)
                        app.setTab(AppRuntime.Tab.Home)
                    }
                    KidFeatureButton("讲故事", MIcons.kid, "睡前来一个") {
                        app.setChatScene(ChatSceneId.STORY)
                        app.setTab(AppRuntime.Tab.Home)
                    }
                }
            }
            CardStream(keys, scope, grouped = true)
        }
        // 评审 #9：原来顶上那一大块「问一句家里」发问卡收成右下角一颗**可拖动的悬浮球** ——
        // 对话输入是这一页的旁路动作，不该把亲子互动和娃的卡压到第二屏才见着。
        // 点开就地弹输入；问答记录仍是那一份（TurnScene.family）。
        FamilyChatFab(
            app,
            vm,
            ask,
            screenOnThisPage = vm.isScreenOnPage(status.screenPage),
            modifier = Modifier.align(Alignment.BottomEnd),
        )
    }
}

/**
 * 家人页右下角的可拖动对话球（评审 #9）。**可移动**：owner 原话"AI 对话收可移动悬浮按钮"，
 * 默认停在右下角（拇指位），拖到哪记到哪（rememberSaveable，本页生命周期内不重置）。
 * 点一下展开就地输入条 —— 问完当场出答案，不再整卡常驻压住卡流。
 * 球钉在视口（外层 Box）上而不是滚动列里，所以它始终悬浮在卡流之上；面板从球上方就地弹出。
 * [modifier] 由调用方（BoxScope）给对齐位 —— 组件自己不该猜自己被摆在哪。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FamilyChatFab(
    app: AppRuntime,
    vm: FamilyViewModel,
    s: AskBarUiState,
    screenOnThisPage: Boolean,
    modifier: Modifier = Modifier,
) {
    val reduce = LocalReduceMotion.current
    var open by rememberSaveable { mutableStateOf(false) }
    // 偏移用 px 存：拖到哪就停在哪，本页生命周期内不重置
    var offsetX by rememberSaveable { mutableFloatStateOf(0f) }
    var offsetY by rememberSaveable { mutableFloatStateOf(0f) }

    Column(
        modifier = modifier
            .padding(Grid.x16)
            .offset { IntOffset(offsetX.roundToInt(), offsetY.roundToInt()) },
        horizontalAlignment = Alignment.End,
        verticalArrangement = Arrangement.spacedBy(Grid.x8),
    ) {
        // 输入面板就地展开在球上方：问完即收，面板不常驻
        AnimatedVisibility(
            visible = open,
            enter = Motion.expandIn(reduce),
            exit = Motion.expandOut(reduce),
        ) {
            InkCard(level = Level.Group, modifier = Modifier.width(300.dp)) {
                s.turns.forEach { Bubble(app, it, s.modelConfigured) }
                ThinkingSlot(visible = s.waiting)
                if (screenOnThisPage) {
                    Text("它正在亲子页 · 它说的话会出现在这里", style = Type.Caption, color = Ink.Ok)
                }
                AskInlineField(
                    placeholder = "问一句家里",
                    onAsk = { q -> vm.ask(q) },
                )
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(Grid.x8),
                    verticalArrangement = Arrangement.spacedBy(Grid.x8),
                ) {
                    listOf("娃在屏上说了啥", "今天娃出门了吗", "娃的健康怎么样").forEach { q ->
                        Chip(q, selected = false) { vm.ask(q) }
                    }
                }
            }
        }

        val fabSrc = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
        Box(
            modifier = Modifier
                .size(56.dp)
                .pressScale(fabSrc, reduce)
                // 拖动：pointerInput 消费拖拽量；点击走同一枚 source（点=没拖的那一下）
                .pointerInput(Unit) {
                    detectDragGestures(
                        onDrag = { change, drag ->
                            change.consume()
                            offsetX += drag.x
                            offsetY += drag.y
                        },
                    )
                }
                .clickable(interactionSource = fabSrc, indication = null) { open = !open }
                .pressRipple(fabSrc)
                .background(if (open) Ink.Sat else Ink.Raise, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                if (open) MIcons.collapse else MIcons.chat,
                contentDescription = if (open) "收起对话" else "问一句家里",
                tint = Ink.TextHigh,
                modifier = Modifier.size(22.dp),
            )
        }
    }
}

/** 悬浮球面板里那根输入框。提交后不收面板：连着问几句是常态，收放由点球那一下管 */
@Composable
private fun AskInlineField(placeholder: String, onAsk: (String) -> Unit) {
    var draft by rememberSaveable { mutableStateOf("") }
    InkField(
        value = draft,
        onValueChange = { draft = it },
        placeholder = placeholder,
        onSubmit = { if (draft.isNotBlank()) { onAsk(draft); draft = "" } },
        trailing = {
            IconButton(onClick = { if (draft.isNotBlank()) { onAsk(draft); draft = "" } }) {
                Icon(MIcons.send, contentDescription = "发送", tint = Ink.Sat)
            }
        },
    )
}

/** 家人页的两颗亲子功能按键（评审 #6）：图标 + 大字 + 一句说明，占半张卡宽，孩子也点得中 */
@Composable
private fun RowScope.KidFeatureButton(title: String, icon: androidx.compose.ui.graphics.vector.ImageVector, hint: String, onClick: () -> Unit) {
    val src = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    Column(
        modifier = Modifier
            .weight(1f)
            .pressScale(src, LocalReduceMotion.current)
            .clickable(interactionSource = src, indication = null, onClick = onClick)
            .pressRipple(src)
            .background(Ink.Track, RoundedCornerShape(Round.Card))
            .padding(Grid.x12),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(Grid.x4),
    ) {
        Icon(icon, contentDescription = title, tint = Ink.Sat, modifier = Modifier.size(28.dp))
        Text(title, style = Type.Body.copy(fontWeight = FontWeight.SemiBold), color = Ink.TextHigh)
        Text(hint, style = Type.Caption, color = Ink.TextLow)
    }
}

/** Tab4 我的：设备与底座、订阅、隐私中心，加上真正的产品级开关和工程模式入口 */
@Composable
fun MeTab(
    app: AppRuntime,
    status: DemoRuntime.Status,
    onEngineer: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scope = CardScope(app, status)
    val vm = meVm(app)
    val s by vm.uiState.collectAsState()
    var showDeviceAdvanced by rememberSaveable { mutableStateOf(false) }
    // 首帧 Loading：这一页没有 Loading 骨架，等状态到了再画
    val ready = s as? MeUiState.Ready ?: return
    Page("我的", "设备 · 订阅 · 隐私", modifier = modifier) {
        // 12-29 批二④ OTA 入口显性化（台账 reczz28lHlsXPJqM）：原来藏在「我的设备」配对表单
        // 下面、还要翻过「配对怎么做」折叠，owner 反馈「APP 上好像还没看到过 OTA 的交互」。
        // 提到「我的」页首屏独立卡：查版本 / 升级 / 重试一眼可见；进度仍只给阶段不编百分比。
        InkCard(icon = MIcons.terminal) {
            CardTitle(
                "圆屏固件升级",
                trailing = "查版本 · 升级 · 重试",
                trailingIcon = {
                    HelpTip(
                        "圆屏固件升级",
                        "查版本、升级都在这；升级时圆屏会重启一次，过程中别断电。进度只给阶段、不编百分比。",
                    )
                },
            )
            ScreenOtaSection(
                store = app.screenOta,
                onCheck = { app.screenOtaCheck() },
                onUpgrade = { app.screenOtaUpgrade() },
                onRetry = { app.screenOtaRetry() },
            )
        }
        // 设备连接页重构卡序（对标方案 §3）：升级 → 我的设备 → 运行与服务 → 手表与手环 → 守护开关
        RenderCard("device.manager", scope)
        InkCard(icon = MIcons.task) {
            CardTitle(
                "运行与服务",
                trailingIcon = {
                    HelpTip(
                        "运行与服务",
                        "守护服务让手机和圆屏一直连着，后台保活；关掉后圆屏会断开，锁屏时也不再报位置。" +
                            "「允许圆屏接入」管的是新圆屏能不能配对，已经配过的不受影响。",
                    )
                },
            )
            val guardHaptic = rememberConfirmHaptic()
            ToggleRow(
                "守护服务",
                ready.guardRunning,
                "关掉后圆屏会断开，锁屏时也不再报位置",
            ) { on ->
                if (on) guardHaptic()
                vm.setGuard(on)
            }
            ToggleRow("允许圆屏接入", ready.flags.acceptScreens, "关掉后，新的圆屏配不上来") {
                vm.setAcceptScreens(it)
            }
            // 设备连接页重构：接入点完整地址 / 白名单 chip / 放回出厂那台圆屏默认不展开，
            // 统一从这一枚入口进二级页 DeviceAdvancedSheet；「允许圆屏接入」全树唯一开关就在这里
            GhostAction("高级 · 接入点与白名单") { showDeviceAdvanced = true }
            // 评审 #10（12-11 00:07）：演示模式是彩排工具，不该占普通用户的「我的」页 ——
            // 收进开发者模式（EngineerScreen 彩排开关组），行为与状态流不变
        }
        // 手表连接/配对拆为「我的」页同级独立卡（原嵌在 DeviceManagerCard 内，台账 reczz28qzcsxRffI）
        InkCard(icon = MIcons.dock) {
            CardTitle(
                "手表与手环",
                trailingIcon = {
                    HelpTip(
                        "手表与手环",
                        "表先用星迈官方 App（Runmefit）配对，再回这里连接；告警上腕走 11 条红线闸。",
                    )
                },
            )
            WatchSection(app = app)
        }
        InkCard(icon = MIcons.guard) {
            CardTitle(
                "守护开关",
                trailingIcon = {
                    HelpTip(
                        "守护开关",
                        "这里管的是卫星什么时候替你发消息：哨兵在车停稳一段时间后报一次平安、车被动过就留轨迹点；" +
                            "围栏在车开出设定范围时通知；断联提醒在手机走远、车上设备没跟上，" +
                            "且断链满 60 秒并已离开 80 米停车圈时报警（不看温度、不测体征）。",
                    )
                },
            )
            // 12-07 修订版 #21：这三枚是"卫星什么时候替你发消息"的权限管理，普通用户一般不碰 ——
            // 默认收起，收起时卡上仍留着当前哪几档开着的摘要，想动的人点开一格就够
            AdvancedFold(
                "权限管理 · 一般不用动",
                listOf(
                    if (ready.sentinel) "哨兵开" else "哨兵关",
                    if (ready.fence) "围栏开" else "围栏关",
                    if (ready.leaveBehind) "断联提醒开" else "断联提醒关",
                ).joinToString(" · "),
            ) {
                // 这三枚开关都会让卫星开始/停止发消息（哨兵平安报、围栏出区报），是有后果的动作：
                // 落下的那一下给触觉确认（UX #27），和 SOS 布防的分段震动同一族
                val confirmHaptic = rememberConfirmHaptic()
                ToggleRow(
                    "哨兵模式",
                    ready.sentinel,
                    "车停稳后报平安，动过留轨迹") {
                    confirmHaptic(); vm.setSentinel(it)
                }
                ToggleRow(
                    "电子围栏：西湖景区",
                    ready.fence,
                    "车开出这个范围就用卫星发一条，不用等手机信号") {
                    confirmHaptic(); vm.setFence(it, "西湖景区")
                }
                // 遗留车内这一版只做断联：高温要车内温度探头、体征要手环硬件，都没有数据源。
                // 说明里就把这条边界写出来，别让用户以为它在看着温度
                ToggleRow(
                    "断联提醒（遗留车内）",
                    ready.leaveBehind,
                    ready.leaveBehindLine.ifBlank {
                        "手机走远、车上设备没跟上时报警"
                    }) {
                    confirmHaptic(); vm.setLeaveBehind(it)
                }
                // #14（12-12）：通知权限被拒时告警发不出声 —— 系统直接丢那条，用户还以为有人在看着。
                // 这个状态必须摆出来（§6.1 红线一同款道理），别让开关画着勾、铃却哑着
                if (ready.leaveBehind && !app.notificationsGranted) {
                    Text(
                        "系统通知权限没批：断联时通知栏弹不出来，App 内红条是唯一的提醒面。" +
                            "去系统设置把本应用的通知打开才能听到响",
                        style = Type.Caption,
                        color = Ink.Wait,
                    )
                }
            }
        }
        AssistantSettings(vm, ready.assistant)
        PetNameCard(vm, ready.assistant.petName)
        AlbumPushCard(app, ready.flags.acceptScreens, ready.assistant.petName)
        RenderCard("usage", scope)
        RenderCard("subscription", scope)
        RenderCard("privacy", scope)
        // 设置-关于：owner 11-25 要的版本号核对页，T5 从这里称，不再麻烦人翻工程模式
        var showAbout by rememberSaveable { mutableStateOf(false) }
        Button(
            onClick = { showAbout = !showAbout },
            colors = ButtonDefaults.buttonColors(containerColor = Ink.Track, contentColor = Ink.TextMid),
            modifier = Modifier.fillMaxWidth(),
        ) { Text(if (showAbout) "收起关于页" else "关于（版本信息）") }
        if (showAbout) AboutBlock()
        Button(
            onClick = onEngineer,
            colors = ButtonDefaults.buttonColors(containerColor = Ink.Track, contentColor = Ink.TextMid),
            modifier = Modifier.fillMaxWidth(),
        ) { Text("开发者模式") }
    }
    if (showDeviceAdvanced) {
        DeviceAdvancedSheet(
            app = app,
            localIp = status.localIp,
            allowed = app.allowedScreens(),
            devices = scope.devices.collectAsState().value,
            onDismiss = { showDeviceAdvanced = false },
        )
    }
}

/** T5 的正式核对处：版本名 / versionCode / 装机时间 / 最近更新，读装机包自身 */
@Composable
private fun AboutBlock() {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val times = remember(ctx) {
        runCatching {
            val pi = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
            pi.firstInstallTime to pi.lastUpdateTime
        }
    }
    val fmt: (Long) -> String = { t ->
        if (t <= 0L) "取不到" else android.text.format.DateFormat.format("yyyy-MM-dd HH:mm", t).toString()
    }
    val (firstInstall, lastUpdate) = times.getOrDefault(0L to 0L)
    InkCard(icon = MIcons.settings) {
        CardTitle("关于（版本信息）")
        listOf(
            "版本名" to BuildConfig.VERSION_NAME,
            "versionCode" to BuildConfig.VERSION_CODE.toString(),
            "装机时间" to fmt(firstInstall),
            "最近更新" to fmt(lastUpdate),
        ).forEach { (k, v) ->
            Row(
                modifier = Modifier.fillMaxWidth().padding(vertical = Grid.x4),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(k, style = Type.Body, color = Ink.TextMid)
                Text(v, style = Type.Mono.copy(color = Ink.TextHigh))
            }
        }
    }
}

@Composable
private fun ToggleRow(title: String, checked: Boolean, hint: String, onChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onChange(!checked) }
            // 触摸下限（Material 44dp / 我们的口径 48dp）：两行文字自身只有 ~38dp 高，
            // 没有这一条，说明文字一短整行就矮下去，指头得瞄准标题那一行
            .defaultMinSize(minHeight = 48.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // weight(1f) 不是好看，是**不压到开关**：没有它，长说明按自身宽度量，
        // 直接盖在右侧 Switch 上（截图 harness 第一次拍出来就看见了这条）
        Column(modifier = Modifier.weight(1f).padding(end = Grid.x12)) {
            Text(title, style = Type.Body)
            Text(hint, style = Type.Caption, color = Ink.TextLow)
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

/**
 * AI 助手的"能碰什么"。首页那张卡只管问与答，这一张管权限：
 * **档位逐条列出每条技能当前准不准** —— 只写一句"已放开"的话，用户不知道放开的是什么，
 * 出事时也读不出是哪一条越了档（§6 第 3 条要的是能核对，不是能开关）。
 *
 * **拆成两张卡**。上一版这是一张七百多 dp 高的方块：端点、密钥、五档芯片、七行准入清单、
 * 一句脚注全在一个圆角里 —— 那是五张卡挤在一个描边里，「我的」整页读下来只有七个同宽方块，
 * 没有一处告诉用户哪儿换了一件事。现在「AI 助手与模型」管配置，「它现在会做什么」管清单，
 * 中间那道缝就是这两件事的分界。
 */
/**
 * 起名卡。产品从"工具"变成"关系"的那一步就落在这一张上：
 * 没起名时它是「我的」页最上面的一张 —— 先有名字，后面所有"它怎么怎么样"的文案才有主语；
 * 起完名这张卡退到助手设置下面，变成改名入口，不再抢第一眼。
 */
@Composable
private fun PetNameCard(vm: MeViewModel, current: String) {
    val named = current.isNotBlank()
    var editing by rememberSaveable { mutableStateOf(!named) }
    var draft by rememberSaveable(current) { mutableStateOf(current) }
    InkCard(icon = MIcons.photo, tone = if (named) Tone.Neutral else Tone.Sat) {
        CardTitle(
            if (named) "它的名字" else "给它起个名字",
            trailing = if (named) current else "还没起名",
        )
        if (editing) {
            InkField(
                value = draft,
                onValueChange = { draft = it.take(12) },
                placeholder = "叫它什么好？最多 12 个字",
                onSubmit = {
                    vm.setPetName(draft)
                    editing = false
                },
                trailing = {
                    IconButton(onClick = {
                        vm.setPetName(draft)
                        editing = false
                    }) {
                        Icon(MIcons.send, contentDescription = "就这样叫它", tint = Ink.Sat)
                    }
                },
            )
            Text(
                "起了名，App 和圆屏上都这样称呼它。",
                style = Type.Caption,
                color = Ink.TextLow,
            )
        } else {
            GhostAction("改个名") { editing = true }
        }
    }
}

/**
 * 相册推图（11-11 清单 §8.3 / B §5）：从手机相册现选一张推给圆屏的相册页。
 * 照片不打包进 APK —— 每一张都是推的那一刻从相册现读现压的。
 * 屏侧 JPEG 解码还在等固件：推过去没反应时先看 App 日志有没有"照片已推给圆屏"，
 * 有 = App 这边通了，屏上不显示是固件还没跟上（老固件静默忽略，不掉线）。
 *
 * 文案走它的视角：给车主的不是"推图成功 N 帧"，是"给它看你拍的照片"。
 * 名字从 [MeAssistantUi.petName] 带进来，起了名就称呼名字，没起名兜"它"。
 */
/**
 * 推图结果 → 卡上那一行。**每支因一句话，且必须给出下一步**（owner 11-29："选取照片发送后没反应"）。
 * 之前所有失败只进 runtime.log（工程模式页才看得到），页面上永远是同一句话。
 * [page] 传 ScreenPage.null 以外的值 = 屏当前所在页；pushed 且屏没翻到相册页，
 * 超过 [PAGE_WAIT_MS] 才说"没跟上" —— 刚推完那一两秒屏自己会切页，别抢着报忧。
 */
internal fun albumPushLine(
    report: com.carpet.satdemo.app.PhotoReport?,
    page: ScreenPage?,
    nowMs: Long,
    called: String,
): String? {
    if (report == null) return null
    return when (report.outcome) {
        com.carpet.satdemo.app.PhotoOutcome.pushed -> when {
            page == ScreenPage.photo -> "$called 正在看这张"
            nowMs - report.tsMs < PAGE_WAIT_MS -> "照片写进了 ${report.writtenTo} 台屏，等 $called 报出相册页才算真到"
            else -> "照片写进了 ${report.writtenTo} 台屏，但 $called 没报相册页：可能固件旧于 11-27，或屏那边没画"
        }
        // 这一支和上面那支必须分开说：连接在、帧也切了，可一块屏都没写进去。
        // 旧版把它算成"已推过去"，于是「发图没反应」在 App 这一侧永远查不下去
        com.carpet.satdemo.app.PhotoOutcome.notWritten -> "${report.frames} 帧一块屏都没写进去：$called 可能刚掉线，连上后点「重推最近这几张」"
        com.carpet.satdemo.app.PhotoOutcome.notConnected -> "圆屏没连上，这次没推出去；连上后再选一次"
        com.carpet.satdemo.app.PhotoOutcome.firmwareTooOld -> "这块屏版本是 v${report.version}，收图需要 v3 以上：照片没推，去刷 11-27 之后的固件"
        com.carpet.satdemo.app.PhotoOutcome.tooBig -> "这张压完还是太大，屏一次放不下：换一张本地拍的照片再试"
        com.carpet.satdemo.app.PhotoOutcome.unreadable -> "这张读不出来（可能是云端相册里还没下载的）：换一张本地的"
        com.carpet.satdemo.app.PhotoOutcome.failed -> "推送失败：${report.detail ?: "原因未知"}。再试一次，还不行就记下这句来反馈"
    }
}

/** 产品界面只报「发出去 / 屏上看到」，帧数与联调口径留 [albumPushLine] → logcat / 工程回执 */
internal fun albumPushLineUi(
    report: com.carpet.satdemo.app.PhotoReport?,
    page: ScreenPage?,
    nowMs: Long,
    called: String,
): String? {
    if (report == null) return null
    return when (report.outcome) {
        com.carpet.satdemo.app.PhotoOutcome.pushed -> when {
            page == ScreenPage.photo -> "$called 正在看这张"
            nowMs - report.tsMs < PAGE_WAIT_MS -> "已发出去，等 $called 切页"
            else -> "$called 没看到这张，可到「我的 · 工程模式」查回执"
        }
        com.carpet.satdemo.app.PhotoOutcome.notWritten -> "没发出去：去相册卡「重推最近这几张」"
        com.carpet.satdemo.app.PhotoOutcome.notConnected -> "圆屏没连上，这次没发出去；连上后再选一次"
        com.carpet.satdemo.app.PhotoOutcome.firmwareTooOld -> "圆屏固件太旧，收不了图；去「我的 · 工程模式」核对版本"
        com.carpet.satdemo.app.PhotoOutcome.tooBig -> "这张太大，换一张本地拍的照片再试"
        com.carpet.satdemo.app.PhotoOutcome.unreadable -> "这张读不出来，换一张本地的"
        com.carpet.satdemo.app.PhotoOutcome.failed -> "没发出去：${report.detail ?: "原因未知"}，再试一次"
    }
}

// 会话化第二批：照片气泡的"屏报相册页"那格用同一把尺（HomeShell 同包），改这里两处一起动
internal const val PAGE_WAIT_MS = 20_000L

@Composable
private fun AlbumPushCard(app: AppRuntime, acceptScreens: Boolean, petName: String) {
    // PickVisualMedia 不申请存储权限（Photo Picker 系统组件）；老系统退回 GetContent
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) app.setAlbumPick(uri)
    }
    val called = petName.ifEmpty { "它" }
    val report by app.photoReport.collectAsState()
    val status = app.runtime.status.value
    val nowMs = System.currentTimeMillis()
    val detail = albumPushLine(report, status.screenPage, nowMs, called)
    // C 档：实现口径只进 logcat / 工程页只读回执，产品界面只留一句话
    detail?.let { android.util.Log.d("DigivitaPhoto", "albumPush=$it") }
    val line = albumPushLineUi(report, status.screenPage, nowMs, called)
    InkCard(icon = MIcons.photo) {
        CardTitle(
            "给它看你拍的照片",
            trailing = if (status.screenPage == ScreenPage.photo) "$called 正在看相册" else null,
        )
        Text(
            "选一张照片，$called 立刻就能看到；它翻到相册页时还会把这张再看一遍。",
            style = Type.Caption,
            color = Ink.TextLow,
        )
        // 推过之后卡上必须有回声：成功说成功、每支失败说清卡在哪一步（不假造的镜像面：不坏说好）
        line?.let {
            Text(it, style = Type.Caption, color = Ink.TextMid)
        }
        val screenOnline = status.clients > 0
        Button(
            onClick = {
                pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
            },
            enabled = acceptScreens && screenOnline,
            colors = ButtonDefaults.buttonColors(containerColor = Ink.Track, contentColor = Ink.TextMid),
            modifier = Modifier.fillMaxWidth(),
        ) { Text(if (screenOnline) "选一张给它看" else "$called 还没连上") }
        // 屏那一侧的图留多久没称过；能确定的是手机此前一张都不留，所以补推这一步只在手机这侧做
        if (app.recentPhotoCount > 0) {
            Button(
                onClick = { app.repushRecentPhotos() },
                colors = ButtonDefaults.buttonColors(containerColor = Ink.Track, contentColor = Ink.TextMid),
                modifier = Modifier.fillMaxWidth(),
            ) { Text("重推最近这几张（${app.recentPhotoCount}）") }
        }
    }
}

/**
 * 它会做什么（权限 + 技能清单合一）。上一版这是两张卡：「它能帮到什么程度」管档位，
 * 「这 N 件事它能做吗」管逐条准入 —— 同一个问题（"它到底能干什么"）被拆到两个圆角里，
 * 用户得在两张卡之间来回对。现在一张卡讲完：先定放手多少，再看每件事准不准，
 * 拦下的那几条直接说清差在哪一档。端点与密钥不摆出来（V1.18）：出包时就配好了。
 */
@Composable
private fun AssistantSettings(vm: MeViewModel, s: MeAssistantUi) {
    InkCard(icon = MIcons.agent, tone = if (s.endpoint.configured) Tone.Sat else Tone.Neutral) {
        CardTitle("它会做什么", trailing = if (s.endpoint.configured) s.endpoint.model else "只用手上的信息回答")
        // 12-07 修订版 #21：档位与逐条准入是权限管理，普通用户一般不碰 —— 默认收起，
        // 收起时 hint 留着当前档位，出问题排查时点开一格就能核对
        AdvancedFold("放手交给它多少 · 逐条准入", "现在停在「${s.granted.label}」") {
            // 五档一行装不下，横向滚的话最后一枚「不可逆动作」只剩半个词 —— 这是权限档，
            // 切掉的那半恰恰是最该看清的一档。折成 3+2，一枚都不缺字
            ChipBand(PermissionTier.entries.map { t ->
                ChipSpec(t.label, selected = t === s.granted) { vm.setGranted(t) }
            })
            s.skills.forEach { r ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(Grid.x8),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(r.title, style = Type.Body, modifier = Modifier.weight(1f))
                    // 放行的那几条不重复标档位：它们要的都≤上面那个当前档，只有拦下的那条需要说清差在哪
                    if (!r.allowed) Text("要「${r.needs.label}」", style = Type.Caption, color = Ink.TextLow)
                    Badge(if (r.allowed) "可以做" else "被拦下", if (r.allowed) Tone.Ok else Tone.Wait)
                }
            }
            Text(
                "「发求救」它不会自己发，只会提醒你长按那颗按钮。",
                style = Type.Caption,
                color = Ink.TextLow,
            )
        }
    }
}

/** 卡内折叠区（12-07 修订版 #21）。和 SceneCards.MaintFold 同一形状：点标题展开，里面装控件 */
@Composable
private fun AdvancedFold(label: String, hint: String, content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit) {
    var open by rememberSaveable(label) { mutableStateOf(false) }
    androidx.compose.foundation.layout.Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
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
            Text(label, style = Type.Caption.copy(color = Ink.Sat), modifier = Modifier.weight(1f))
            Text(hint, style = Type.Caption, color = Ink.TextLow, maxLines = 1)
        }
        androidx.compose.animation.AnimatedVisibility(visible = open) {
            androidx.compose.foundation.layout.Column(content = content)
        }
    }
}
