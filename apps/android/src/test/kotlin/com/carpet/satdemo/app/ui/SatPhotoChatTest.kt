package com.carpet.satdemo.app.ui

import android.app.Application
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.carpet.satdemo.app.AppRuntime
import com.carpet.satdemo.app.PhotoOutcome
import com.carpet.satdemo.app.PhotoPush
import com.carpet.satdemo.app.PhotoReport
import com.carpet.satdemo.app.photoBubbleText
import com.carpet.satdemo.core.ai.ReplySource
import com.carpet.satdemo.core.ai.Turn
import com.carpet.satdemo.core.ai.TurnFrom
import com.carpet.satdemo.core.protocol.DialogOrigin
import com.carpet.satdemo.core.protocol.ScreenPage
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 消息管理页·会话化第二批（owner 12-13 定稿）：推图进首页对话流，气泡下挂
 * 「写进通道」「屏报相册页」两格。两格各说各话 —— `photo_chunk` 这层不 ack，
 * 写进通道 ≠ 屏画上，**任何口径都不许并成一句「已推」，更不许说「对方已收到」**。
 * 照片不给单条「重发」：重推是相册卡那把批按钮的语义，气泡里只指路。
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w360dp-h780dp-xhdpi")
class SatPhotoChatTest {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private fun runtime() = AppRuntime(
        ApplicationProvider.getApplicationContext<Application>(),
        amapKey = "",
        amapAndroidKey = "",
        mapBytesFetcher = { null },
        embeddedDigitalKey = null,
    )

    private fun awaitUntil(what: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (System.nanoTime() < deadline) {
            compose.runOnIdle { }
            if (what()) return
            Thread.sleep(25)
        }
        throw AssertionError("5 秒没等到")
    }

    private fun report(
        outcome: PhotoOutcome,
        frames: Int = 6,
        writtenTo: Int = 0,
        version: Int = 3,
        detail: String? = null,
        tsMs: Long = 1_700_000_000_000L,
        repush: Boolean = false,
    ) = PhotoReport(outcome, frames = frames, bytes = 300 * 1024, version = version, detail = detail, writtenTo = writtenTo, tsMs = tsMs, id = 1, repush = repush)

    // —— 两格的尺（纯函数，不碰组合） ——

    @Test
    fun `两格各说各话谁也不许并成一句已推`() {
        val r = report(PhotoOutcome.pushed, frames = 6, writtenTo = 1)
        val channel = photoCellChannel(r)
        val page = photoCellPage(r, null, r.tsMs + 1_000, "它")
        assertTrue("第一格必须叫写进通道: $channel", channel.startsWith("写进通道"))
        assertTrue("第二格必须叫屏报相册页: $page", page.startsWith("屏报相册页"))
        // 并句的谎法就这几种：写进通道说成画上了、或者干脆许诺对方看到了
        val banned = listOf("已送达", "对方收到", "对方已读", "已推成功", "推送成功")
        for (line in listOf(channel, page)) {
            assertTrue("越线文案: $line", banned.none { line.contains(it) })
        }
        // 写进通道 ≠ 画上：pushed 那一格必须自带这层免责
        assertTrue(channel.contains("不 ack"))
        assertTrue(channel.contains("≠"))
    }

    @Test
    fun `写进通道每支因各一句话且支支不同`() {
        val now = 1_700_000_000_000L
        val lines = listOf(
            photoCellChannel(null),
            photoCellChannel(report(PhotoOutcome.pushed, writtenTo = 1, tsMs = now)),
            photoCellChannel(report(PhotoOutcome.notWritten, tsMs = now)),
            photoCellChannel(report(PhotoOutcome.notConnected, frames = 0, version = 0, tsMs = now)),
            photoCellChannel(report(PhotoOutcome.firmwareTooOld, version = 2, tsMs = now)),
            photoCellChannel(report(PhotoOutcome.tooBig, frames = 0, tsMs = now)),
            photoCellChannel(report(PhotoOutcome.unreadable, frames = 0, tsMs = now)),
            photoCellChannel(report(PhotoOutcome.failed, frames = 0, detail = "boom", tsMs = now)),
        )
        assertEquals(lines.size, lines.distinct().size)
        // 台账翻出去的那条明说不追，不许拿过期档位冒充现状
        assertTrue(lines[0].contains("不再追"))
        // 没写进去的指路到批重推，而不是假装还有一把单条重发
        assertTrue(lines[2].contains("重推最近这几张"))
    }

    @Test
    fun `屏报相册页读的是屏现在报的页刚推完给等待窗`() {
        val r = report(PhotoOutcome.pushed, writtenTo = 1, tsMs = 1_000_000L)
        val called = "豆豆"
        // 屏报了相册页才算到第二格
        assertTrue(photoCellPage(r, ScreenPage.photo, 1_000_000L + 60_000, called).contains(called))
        // 没报页但在等待窗内：说"切页中"，不许提前喊"没画"
        val waiting = photoCellPage(r, ScreenPage.face, 1_000_000L + PAGE_WAIT_MS / 2, called)
        assertTrue(waiting.contains("切页中"))
        // 过窗仍没报才下结论
        assertTrue(photoCellPage(r, ScreenPage.face, 1_000_000L + PAGE_WAIT_MS + 1, called).contains("没报相册页"))
        // 上一格没走成，这一格不许硬凑
        assertTrue(
            photoCellPage(report(PhotoOutcome.notConnected, frames = 0, version = 0, tsMs = 1_000_000L), ScreenPage.photo, 1_000_000L, called)
                .contains("还没到这一格"),
        )
    }

    // —— 推图台账（PhotoPush 侧）：会话气泡回查的账本 ——

    @Test
    fun `推图台账新的在前每条有id且八条封顶`() {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        val push = PhotoPush(server = { null }, log = {}, recentDir = null)
        // Robolectric 里没有真连接：九次都走当场拒绝的同步分支（notConnected）
        repeat(9) { assertTrue("当场就该判定推不成", !push.push(ctx, Uri.parse("content://none/$it"))) }
        val log = push.entries.value
        assertEquals("台账 8 条封顶", 8, log.size)
        assertEquals(9, log.first().id)
        assertEquals((2..9).reversed().toList(), log.map { it.id })
        assertTrue(log.all { it.outcome == PhotoOutcome.notConnected })
        // last 与台账头一条同一条：相册卡那一格与会话气泡不能各说各话
        assertEquals(log.first().id, push.last.value?.id)
    }

    @Test
    fun `重推批次在账上认得出且气泡措辞分得开`() {
        val r = report(PhotoOutcome.notWritten, tsMs = 2_000_000L, repush = true)
        assertTrue(photoBubbleText(r).contains("重推"))
        // 单条照片没有可复推的 URI，正文只陈述批次，不承诺逐张回放
        assertTrue(!photoBubbleText(r).contains("重发这条"))
    }

    // —— 实拍：气泡进会话流 + 两格渲染 ——

    @Test
    fun `推图落账后对话流有这条气泡且挂着两格`() {
        val app = runtime()
        try {
            compose.runOnIdle { app.pushPhoto(Uri.parse("content://none/one")) }
            awaitUntil { app.photoLog.value.isNotEmpty() }
            compose.waitForIdle()
            val r = app.photoLog.value.first()
            // 会话侧：多了一条 Me 轮次，正文是台账现值，turnId 挂 id+ts 复合键
            val turn = app.chat.value.last { it.turnId.startsWith("satphoto-") }
            assertEquals(TurnFrom.Me, turn.from)
            assertEquals(photoBubbleText(r), turn.text)
            assertEquals("satphoto-${r.id}-${r.tsMs}", turn.turnId)
            // 渲染气泡本体：两格都在，措辞与纯函数同源
            compose.setContent { CarpetTheme { Bubble(app, turn, false) } }
            compose.waitForIdle()
            compose.onNodeWithTag("bubble-photo-status").assertExists()
            // 12-30 C 档：产品界面只留简短事实，流水口径由 photoCellChannel/photoCellPage 进 logcat / 工程回执
            compose.onNodeWithText(photoCellChannelUi(r)).assertExists()
            val pageUi = photoCellPageUi(r, app.status.value.screenPage, System.currentTimeMillis(), app.petCalled())
            if (pageUi.isNotBlank()) compose.onNodeWithText(pageUi).assertExists()
            // 照片气泡没有「重发这条」：单张回放不存在，重推是相册卡的批按钮
            compose.onNodeWithText("重发这条").assertDoesNotExist()
        } finally {
            app.release()
        }
    }

    @Test
    fun `台账翻出去的旧照片气泡说明白不编状态`() {
        val app = runtime()
        try {
            val ghost = Turn(
                from = TurnFrom.Me,
                text = "早就翻出推图台账的一条",
                source = ReplySource.LocalRule,
                via = DialogOrigin.phone,
                turnId = "satphoto-9999-1700000000000",
            )
            compose.setContent { CarpetTheme { Bubble(app, ghost, false) } }
            compose.waitForIdle()
            compose.onNodeWithText(photoCellChannelUi(null)).assertExists()
            compose.onNodeWithText("重发这条").assertDoesNotExist()
        } finally {
            app.release()
        }
    }

    @Test
    fun `普通对话轮不挂照片两格`() {
        val app = runtime()
        try {
            val plain = Turn(
                from = TurnFrom.Me,
                text = "随便一句对话",
                source = ReplySource.LocalRule,
                via = DialogOrigin.phone,
                turnId = "t-plain",
            )
            compose.setContent { CarpetTheme { Bubble(app, plain, false) } }
            compose.waitForIdle()
            compose.onNodeWithTag("bubble-photo-status").assertDoesNotExist()
        } finally {
            app.release()
        }
    }

    @Test
    fun `卫星文字气泡只挂文字状态不挂照片两格`() {
        val app = runtime()
        try {
            // 前缀分流：satmsg 与 satphoto 各挂各的，互不串门
            val sat = Turn(
                from = TurnFrom.Me,
                text = "一切正常",
                source = ReplySource.LocalRule,
                via = DialogOrigin.phone,
                turnId = "satmsg-7777-1",
            )
            compose.setContent { CarpetTheme { Bubble(app, sat, false) } }
            compose.waitForIdle()
            compose.onNodeWithTag("bubble-sat-status").assertExists()
            compose.onNodeWithTag("bubble-photo-status").assertDoesNotExist()
        } finally {
            app.release()
        }
    }
}
