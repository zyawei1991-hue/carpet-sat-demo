package com.carpet.satdemo.app.ui
import com.carpet.satdemo.app.FakeAiProvider

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.carpet.satdemo.app.AppRuntime
import com.carpet.satdemo.core.ai.ReplySource
import com.carpet.satdemo.core.ai.Turn
import com.carpet.satdemo.core.ai.TurnFrom
import com.carpet.satdemo.core.engine.DemoEngine
import com.carpet.satdemo.core.protocol.DialogOrigin
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 消息管理页·会话化第一步（owner 12-12 定稿 B 版）：预设卫星消息发出去后，
 * 首页对话流里要有这条 Me 气泡，气泡下挂发送状态，还压在手机里的给「重发」。
 * 不另起新页形态 —— 这里钉的就是"会话式"这四个字。
 *
 * 口径红线与引擎同一把尺（[DemoEngine.PresetSend.statusLine]）：每一档只说这条走到哪，
 * **任何一档都不许说"对方已收到"** —— 星上 ACK ≠ 送达〔规 §3.1.4 注6〕。
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w360dp-h780dp-xhdpi")
class SatMessageChatTest {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private fun runtime() = AppRuntime(
        ApplicationProvider.getApplicationContext<Application>(),
        amapKey = "",
        amapAndroidKey = "",
        mapBytesFetcher = { null },
        embeddedDigitalKey = null,
    aiProviderOverride = FakeAiProvider())

    /** runtime 的发送在 Default 派发上跑，测试里既有的口径：轮询等落账，不等超时的运气 */
    private fun awaitUntil(what: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (System.nanoTime() < deadline) {
            compose.runOnIdle { }
            if (what()) return
            Thread.sleep(25)
        }
        throw AssertionError("5 秒没等到")
    }

    private fun preset(stage: DemoEngine.PresetStage, frames: Int, text: String = "报平安") =
        DemoEngine.PresetSend(text = text, bytes = 27, frames = frames, stage = stage, atSec = 0, id = 1)

    // —— 状态文案那把尺（纯函数，不碰 SDK 也不碰组合） ——

    @Test
    fun `气泡状态四档各说各话且都不许诺对方收到`() {
        val lines = listOf(
            presetBubbleBadge(null),
            presetBubbleBadge(preset(DemoEngine.PresetStage.InPhoneQueue, frames = 0)),
            presetBubbleBadge(preset(DemoEngine.PresetStage.InPhoneQueue, frames = 2)),
            presetBubbleBadge(preset(DemoEngine.PresetStage.HandedToTerminal, frames = 2)),
            presetBubbleBadge(preset(DemoEngine.PresetStage.SatConfirmed, frames = 2)),
        )
        assertEquals(lines.size, lines.distinct().size)
        val banned = listOf("已送达", "对方收到", "对方已读", "平台已回执")
        for (line in lines) {
            assertTrue("越线文案: $line", banned.none { line.contains(it) })
        }
        // 卫星收下 ≠ 对方收到：最高一档也得把后半句说出来
        assertTrue(lines[4].contains("还不能确认"))
        // 编不出帧和排队等发是两件事，不许混成一句
        assertTrue(lines[1].contains("没发出去"))
        assertTrue(lines[2].contains("等发送窗口"))
    }

    @Test
    fun `只有还没离开手机的才给重发`() {
        assertTrue(presetResendable(preset(DemoEngine.PresetStage.InPhoneQueue, frames = 0)))
        assertTrue(presetResendable(preset(DemoEngine.PresetStage.InPhoneQueue, frames = 2)))
        // 已交模组再按"重发"就是重复上星；台账查不到给重发，但文案明说是新发一条
        assertFalse(presetResendable(preset(DemoEngine.PresetStage.HandedToTerminal, frames = 2)))
        assertFalse(presetResendable(preset(DemoEngine.PresetStage.SatConfirmed, frames = 2)))
        assertTrue(presetResendable(null))
    }

    // —— 发一条真消息：气泡、状态、入口的实拍 ——

    @Test
    fun `发出预设后对话流里有这条且气泡挂着状态`() {
        val app = runtime()
        try {
            compose.runOnIdle { app.sendPreset("一切正常，请放心") }
            awaitUntil { app.status.value.presetLog.isNotEmpty() }
            compose.waitForIdle()
            // 会话侧：多了一条 Me 轮次，turnId 挂着台账 id
            val turn = app.chat.value.last { it.turnId.startsWith("satmsg-") }
            assertEquals("一切正常，请放心", turn.text)
            assertEquals(TurnFrom.Me, turn.from)
            val p = app.status.value.presetLog.first()
            // turnId 是 复合键 satmsg-<id>-<发送秒>：进程重启后序号会重来，光靠 id 会撞上回灌的历史轮次
            assertEquals("satmsg-${p.id}-${p.atSec}", turn.turnId)
            // 渲染气泡本体：状态行在，措辞与台账档位同源
            compose.setContent { CarpetTheme { Bubble(app, turn, false) } }
            compose.waitForIdle()
            compose.onNodeWithTag("bubble-sat-status").assertExists()
            compose.onNodeWithText(presetBubbleBadge(p)).assertExists()
            // 默认模拟模组当场收下 → 已交终端一档，不该出现重发入口
            if (p.stage == DemoEngine.PresetStage.HandedToTerminal) {
                compose.onNodeWithText("重发这条").assertDoesNotExist()
            }
        } finally {
            app.release()
        }
    }

    @Test
    fun `压在手机上等窗口的消息气泡下有重发`() {
        val app = runtime()
        try {
            // 把模组断开再发：整片回手机队列，这才是"重发"该出现的档位
            app.simModem.reachable = false
            compose.runOnIdle { app.sendPreset("遇到危险，请求救援") }
            awaitUntil { app.status.value.presetLog.isNotEmpty() }
            compose.waitForIdle()
            val turn = app.chat.value.last { it.turnId.startsWith("satmsg-") }
            compose.setContent { CarpetTheme { Bubble(app, turn, false) } }
            compose.waitForIdle()
            compose.onNodeWithText(presetBubbleBadge(app.status.value.presetLog.first())).assertExists()
            compose.onNodeWithText("重发这条").assertExists()
            // 点重发 = 走同一条发送门，台账和会话各多一条**新的**，旧的不停着撒谎
            val before = app.chat.value.count { it.turnId.startsWith("satmsg-") }
            compose.onNodeWithTag("bubble-sat-resend").performClick()
            awaitUntil { app.chat.value.count { it.turnId.startsWith("satmsg-") } == before + 1 }
            assertEquals(2, app.status.value.presetLog.size)
            assertTrue(app.status.value.presetLog.map { it.id }.toSet().size == 2)
        } finally {
            app.release()
        }
    }

    @Test
    fun `台账翻出去的旧气泡说明白不编状态`() {
        val app = runtime()
        try {
            // 造一条账上不存在的 satmsg 轮次（重装/台账封顶都会到这个分支）
            val ghost = Turn(
                from = TurnFrom.Me,
                text = "早就翻出台账的一条",
                source = ReplySource.LocalRule,
                via = DialogOrigin.phone,
                turnId = "satmsg-9999",
            )
            compose.setContent { CarpetTheme { Bubble(app, ghost, false) } }
            compose.waitForIdle()
            compose.onNodeWithText(presetBubbleBadge(null)).assertExists()
            compose.onNodeWithText("重发这条").assertExists()
        } finally {
            app.release()
        }
    }

    @Test
    fun `普通对话轮不挂卫星状态行`() {
        val app = runtime()
        try {
            // 会话化只接管 satmsg- 前缀，现有首页对话排版不动
            val plain = Turn(
                from = TurnFrom.Me,
                text = "随便一句对话",
                source = ReplySource.LocalRule,
                via = DialogOrigin.phone,
                turnId = "t-plain",
            )
            compose.setContent { CarpetTheme { Bubble(app, plain, false) } }
            compose.waitForIdle()
            compose.onNodeWithTag("bubble-sat-status").assertDoesNotExist()
        } finally {
            app.release()
        }
    }
}
