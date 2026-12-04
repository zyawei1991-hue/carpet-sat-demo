package com.carpet.satdemo.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.carpet.satdemo.app.AppRuntime
import com.carpet.satdemo.core.runtime.DemoRuntime

/**
 * 场景外壳（§5.3）。**换场景就是换一个 [SceneProfile]：不重建导航栈、不重新登录、不重连设备**，
 * 因为连接握在 [AppRuntime] 上，这一屏只是换一批卡片。
 */

@Composable
fun SceneSwitcher(app: AppRuntime, modifier: Modifier = Modifier) {
    val current by app.scene.collectAsState()
    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(Grid.x8)) {
        // **上面不再重复写一遍场景名** —— 选中那枚是实底蓝，它自己就是标题，
        // 标题行再念一次就是同一屏两个重心（截图里"车载守护"出现过两次）。
        //
        // 五枚场景分带排（3+2）：既不是横向滚动（会把第五枚切掉半个"数"字，
        // 没有箭头没有渐隐，第一次看会以为是渲染坏了），也不是让它自己折
        // （384dp 上量出来是 4+1，掉下去那一枚会被读成"另外还有一个别的"）。
        ChipBand(
            Scene.entries.toList().map { sc ->
                ChipSpec(sc.label, selected = sc === current) { app.sceneOn(sc) }
            },
        )
        // 副标题只留场景自己那句话。"默认隐私：只上传必要字段"是我们内部的档位口径，
        // 挂在标题下面，用户读到的是"这行在跟我讲规则"，不是"现在是什么模式"
        Text(current.subtitle, style = Type.Caption, color = Ink.TextLow)
    }
}

/**
 * 卡片流。缺能力的卡在这里直接被跳过，不画占位也不报错（§5.3 硬要求 #3）。
 *
 * `grouped = true` 时按 [CardGroup] 分段，每段一个 [SectionHead]。**分组只重排"段"，
 * 段内仍是传进来的顺序** —— 那串 key 是用户在"排列这些卡"里排出来的，页面不许把它按自己的
 * 表覆盖掉（否则同一个设置在两个页上说法不一样）。段的顺序取每组第一次出现的先后。
 */
@Composable
fun CardStream(keys: List<String>, scope: CardScope, modifier: Modifier = Modifier, grouped: Boolean = false) {
    // 一屏一个重心：流里**第一张**标了 hero 的卡升一档，其余一律 [Level.Plain]。
    // 只有第一张 —— 注册表里两张卡同屏时谁当主角由顺序决定，而顺序是用户排的，不是页面钦定的
    val hero = keys.firstOrNull { Cards.registry.isHero(it) && Cards.registry.resolve(it, scope) != null }
    if (!grouped) {
        Column(
            modifier = modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(Grid.Card),
        ) {
            // 序号按**实际画出来的那张**排：被跳过的卡不占一档，否则第一张要等 90ms 才出现
            var i = 0
            keys.forEach { key ->
                if (Cards.registry.resolve(key, scope) != null) {
                    RenderCard(key, scope, hero = key == hero, enterIndex = i++)
                }
            }
        }
        return
    }
    // 先滤掉没能力的卡：一段里没有一张能画的卡，就不该留一个孤零零的标题
    val live = keys.filter { Cards.registry.resolve(it, scope) != null }
    val order = mutableListOf<CardGroup>()
    live.forEach { if (!order.contains(Cards.registry.group(it))) order += Cards.registry.group(it) }
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(Grid.x16),
    ) {
        var i = 0
        order.forEach { g ->
            Column(verticalArrangement = Arrangement.spacedBy(Grid.Card)) {
                if (g !== CardGroup.Inline) SectionHead(g.label, g.note)
                live.filter { Cards.registry.group(it) === g }.forEach {
                    RenderCard(it, scope, hero = it == hero, enterIndex = i++)
                }
            }
        }
    }
}

/**
 * 场景的可用动作。远程熄火走合作方数字钥匙；另外两项还没有真实车机接口，继续如实说没接。
 * 已发送、车辆已回复、执行成功是三种不同状态，按钮文案不把它们混在一起。
 *
 * **用 Material 的 OutlinedButton，不用自己拼的方块**：自拼的 clickable 方块没有按压态、
 * 没有焦点态、没有涟漪，用户按下去只有字变了颜色，那正是"质感差"的来处。描边（而非实底）
 * 把它标成次要动作：常用操作不该长得像本页的主行动。
 *
 * **不横向滚**：三个词在任何一档视口都装得下，而横向滚动会让人以为后面还有第四个。
 * 最小高度 48dp —— Material 的触摸目标下限，点得着比它长得瘦重要。
 *
 * **装进一张卡，并给它一个标题**：Mate 60 的整页截图上，这三颗裸排在页面底色上，
 * 前后都是卡片，于是它们读起来像上一页掉下来的三块碎片，而不像"这一页能做的事"。
 */
@Composable
fun SceneActions(actions: List<String>, app: AppRuntime) {
    val digitalKeyReady by app.digitalKeyConfiguredFlow.collectAsState()
    val reduce = LocalReduceMotion.current
    // 按钮的去处按场景分：车辆页那三颗现在有真逻辑（寻车读车位、报车况念整车状态）。
    // 别的场景也挂着"寻车"时不发号施令 —— 那页没接车，照实说
    val sceneNow by app.scene.collectAsState()
    val vehicleScene = sceneNow == Scene.Vehicle
    InkCard(icon = MIcons.action) {
        CardTitle("常用操作", trailing = if (digitalKeyReady) "熄火已接合作方" else "熄火待配置")
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(Grid.x8),
            ) {
            actions.forEach { a ->
                // 同一枚 source 既交给 Button（涟漪/焦点读它）也交给 pressScale（缩放读它）。
                // 不自建 source 的话，Material 控件内部那枚是私有的，外面接不上
                val src = remember(a) { MutableInteractionSource() }
                OutlinedButton(
                    onClick = {
                        when {
                            a == "远程熄火" -> if (digitalKeyReady) {
                                app.remoteEngineStop()
                            } else {
                                // 这一记按钮不再直接弹系统文件选择器（owner 11-29：不知道那是在干什么）。
                                // 导入配置这件事现在有明确的地点——同页的「数字钥匙」卡，这里只把人指过去
                                app.say("远程熄火要先接入合作方配置：车辆页「数字钥匙」卡点「导入配置」")
                            }
                            a == "寻车" && vehicleScene -> app.findCar()
                            a == "报一下车况" && vehicleScene -> app.reportVehicleStatus()
                            else -> app.say("「$a」还没连上车，现在做不了")
                        }
                    },
                    interactionSource = src,
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp).pressScale(src, reduce),
                    shape = RoundedCornerShape(Round.Chip),
                    border = BorderStroke(1.dp, Ink.Outline),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = Ink.TextHigh, containerColor = Color.Transparent),
                    contentPadding = PaddingValues(horizontal = Grid.x8, vertical = Grid.x4),
                ) {
                    Text(a, style = Type.Body, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        if (vehicleScene) {
            Text(
                "「寻车」念记过的车位；「报一下车况」念整车状态（示意数据）；「远程熄火」第一次点先导入配置。",
                style = Type.Caption,
                color = Ink.TextLow,
            )
        }
    }
}

/** 卡片流的管理：隐藏 + 上移。§5.1 里"可排序、可隐藏"就落在这两件事上 */
@Composable
fun CardManager(app: AppRuntime, keys: List<String>, hidden: Set<String>) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(Grid.x4),
    ) {
        keys.forEach { key ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(Cards.registry.title(key), style = Type.Body)
                Row(horizontalArrangement = Arrangement.spacedBy(Grid.x8)) {
                    MiniAction("上移") { app.moveCard(key, up = true) }
                    MiniAction(if (hidden.contains(key)) "显示" else "隐藏") {
                        app.toggleCard(key, !hidden.contains(key))
                    }
                }
            }
        }
    }
}

/**
 * 一个文字动作，但**手指区域给到 48dp**。之前这里是一枚 12.5sp 的字直接 clickable，
 * 实际可点面积约 30dp —— Material 的下限是 48dp，够不着的控件比看不见的控件更容易被骂"难用"。
 * clickable 写在 defaultMinSize 外面：这样撑开的空白也在触摸区里，而不是只有那几个字。
 */
@Composable
private fun MiniAction(label: String, onClick: () -> Unit) {
    val src = remember { MutableInteractionSource() }
    val reduce = LocalReduceMotion.current
    Box(
        modifier = Modifier
            .pressScale(src, reduce)
            .clickable(interactionSource = src, indication = null, onClick = onClick)
            .pressRipple(src)
            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
            .padding(horizontal = Grid.x4),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, style = Type.Caption, color = Ink.Sat, maxLines = 1)
    }
}
