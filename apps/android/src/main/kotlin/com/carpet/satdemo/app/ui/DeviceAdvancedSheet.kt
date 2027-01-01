package com.carpet.satdemo.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import com.carpet.satdemo.app.AppRuntime
import com.carpet.satdemo.core.devices.Device
import com.carpet.satdemo.core.devices.DeviceLink
import com.carpet.satdemo.core.screen.ScreenLinkServer

/**
 * 高级 · 接入点与白名单（二级页，默认不展开）。
 *
 * 从「运行与服务」卡尾进入：白名单 chip（点一下移出并立刻断开）、
 * 「放回出厂那台圆屏」、接入点完整地址（长按复制）。不动 ScreenLinkServer 与白名单机制。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DeviceAdvancedSheet(
    app: AppRuntime,
    localIp: String?,
    allowed: Set<String>,
    devices: List<Device>,
    onDismiss: () -> Unit,
) {
    val clipboard = LocalClipboardManager.current
    val endpoint = localIp?.let { "$it:${ScreenLinkServer.PORT}" }
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = Ink.Card) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = Grid.Page, vertical = Grid.x12),
            verticalArrangement = Arrangement.spacedBy(Grid.x12),
        ) {
            CardTitle(
                "高级 · 接入点与白名单",
                trailingIcon = {
                    HelpTip(
                        "接入点与白名单",
                        "接入点只在「同路由器 + AP 隔离」这类退路里抄到屏上「设置→WI-FI→接入点」，长按可复制。" +
                            "白名单出厂自带 ${ScreenLinkServer.DEFAULT_SCREEN_ID}，点一下芯片就移出并立刻断开。",
                    )
                },
            )
            RowLine(
                "接入点",
                endpoint,
                mono = true,
                onLongClick = {
                    if (endpoint != null) {
                        clipboard.setText(AnnotatedString(endpoint))
                        app.say("接入点已复制，填到圆屏「设置→WI-FI→接入点」")
                    }
                },
            )
            if (allowed.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(Grid.x8)) {
                    SectionHead("白名单", "点一下移出，并立刻断开")
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(Grid.x8),
                    ) {
                        allowed.forEach { id ->
                            // 台账里那台的链接状态才是"现在通不通"；只认白名单会把"填过号但从没来过"画成绿的
                            val link = devices.firstOrNull { it.title == id }?.link
                            Box(
                                modifier = Modifier
                                    .clickable { app.revokeScreen(id) }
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
            // 出厂那台一旦被移出白名单，现场就没有第二台屏能顶上来，所以二级页必须能放回去
            if (!allowed.contains(ScreenLinkServer.DEFAULT_SCREEN_ID)) {
                Button(
                    onClick = { app.allowScreen(ScreenLinkServer.DEFAULT_SCREEN_ID) },
                    modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Ink.Track, contentColor = Ink.TextHigh),
                ) { Text("放回出厂那台圆屏", style = Type.Caption) }
            }
        }
    }
}
