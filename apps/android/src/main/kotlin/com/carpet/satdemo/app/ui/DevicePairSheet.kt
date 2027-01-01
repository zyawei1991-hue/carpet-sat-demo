package com.carpet.satdemo.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.carpet.satdemo.app.AppRuntime
import com.carpet.satdemo.core.screen.ScreenLinkServer

/**
 * 配对新圆屏的二级面板（设备连接页对标重构 · 台账 reczz28qzcsxRffI）。
 *
 * 主 CTA「配对新圆屏」留在「我的设备」卡上，点开才出这张表 —— 日常状态首屏不再被编号输入框占住。
 * 一页只放：编号输入 + 加入 + 配对怎么做（两行短句，长细节进问号）+ 接入点只读行（长按复制）。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DevicePairSheet(
    app: AppRuntime,
    localIp: String?,
    onDismiss: () -> Unit,
) {
    var draft by rememberSaveable { mutableStateOf("") }
    val clipboard = LocalClipboardManager.current
    val endpoint = localIp?.let { "$it:${ScreenLinkServer.PORT}" }
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = Ink.Card) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = Grid.Page, vertical = Grid.x12),
            verticalArrangement = Arrangement.spacedBy(Grid.x12),
        ) {
            // 「配对怎么做」的问号浮窗唯一挂在「我的设备」主 CTA 旁，这里不重复第二枚
            CardTitle("加入新圆屏")
            Text(
                "主路：手机开 2.4GHz 热点，圆屏什么都不用填；退路才抄下面的接入点",
                style = Type.Caption,
                color = Ink.TextMid,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(Grid.x8),
                verticalAlignment = Alignment.Bottom,
            ) {
                OutlinedTextField(
                    value = draft,
                    onValueChange = { draft = it },
                    label = { Text("圆屏编号", style = Type.Caption) },
                    singleLine = true,
                    textStyle = Type.Body,
                    modifier = Modifier.weight(1f),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = Ink.Sat,
                        unfocusedBorderColor = Ink.Track,
                        focusedTextColor = Ink.TextHigh,
                        unfocusedTextColor = Ink.TextHigh,
                    ),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { if (app.pairScreen(draft)) { draft = ""; onDismiss() } }),
                )
                Button(
                    onClick = { if (app.pairScreen(draft)) { draft = ""; onDismiss() } },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Ink.Sat, contentColor = Ink.Deep),
                ) { Text("加入") }
            }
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
        }
    }
}
