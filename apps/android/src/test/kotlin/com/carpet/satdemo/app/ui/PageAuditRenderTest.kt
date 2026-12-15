package com.carpet.satdemo.app.ui
import com.carpet.satdemo.app.FakeAiProvider

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.carpet.satdemo.app.AppRuntime
import com.carpet.satdemo.app.ChatSceneId
import com.carpet.satdemo.core.ai.DialogBridge
import com.carpet.satdemo.core.ai.ReplySource
import com.carpet.satdemo.core.ai.Turn
import com.carpet.satdemo.core.ai.TurnFrom
import com.carpet.satdemo.core.ai.TurnScene
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * **全页面优化审计的补拍**（12-07）：ShellSweepRenderTest 覆盖四页第一眼/整页，
 * 这一支补**对话页的交互态**——消息进行中、手动场景选中、「全部」面板、顶栏设置展开、
 * 紧急红横幅、新开话题确认框。都是 Compose 测试真点出来的，不是手搭状态。
 *
 * 纪律（本轮不改生产代码）：`dialog` 和 `hardSwitchToSafety` 是 private，
 * 测试里走反射取——**绝不走 `app.askAi()`**：BuildConfig 把真 token 烧进测试构建，
 * ask 一出口就是真扣子请求，烧积分还挂 12 秒。
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PageAuditRenderTest {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val outDir = File("build/screenshots").apply { mkdirs() }

    private fun boot(): AppRuntime {
        val app = AppRuntime(ApplicationProvider.getApplicationContext<Application>(), aiProviderOverride = FakeAiProvider())
        app.allowScreen("desk-01")
        runBlocking { app.runtime.tickOnce() }
        return app
    }

    private fun bridge(app: AppRuntime): DialogBridge =
        AppRuntime::class.java.getDeclaredField("dialog").apply { isAccessible = true }.get(app) as DialogBridge

    /** 生产代码里只有紧急词硬切这一条路，反射调它，横幅和场景切换一次到位 */
    private fun hardSwitch(app: AppRuntime) {
        AppRuntime::class.java.getDeclaredMethod("hardSwitchToSafety").apply { isAccessible = true }.invoke(app)
    }

    private fun setContent(app: AppRuntime) {
        compose.setContent { CarpetTheme { CarpetRoot(app) } }
        compose.waitForIdle()
    }

    private fun shoot(name: String) {
        val root = compose.activity.findViewById<View>(android.R.id.content)
        assertTrue("根 View 还没布局（0x0）", root.width > 0 && root.height > 0)
        val bmp = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(WindowBg)
        root.draw(canvas)
        writeShot(name, bmp)
    }

    private fun writeShot(name: String, bmp: Bitmap) {
        val px = IntArray(bmp.width * bmp.height)
        bmp.getPixels(px, 0, bmp.width, 0, 0, bmp.width, bmp.height)
        val f = File(outDir, "$name.png")
        writePng(f, bmp.width, bmp.height, px)
        assertTrue("PNG 没写出来：$f", f.length() > 1000)
        println("[audit] ${f.canonicalPath} ${bmp.width}x${bmp.height} ${f.length()}B")
    }

    private fun turn(from: TurnFrom, text: String, id: String) = Turn(
        from = from,
        text = text,
        source = ReplySource.LocalRule,
        turnId = id,
        scene = TurnScene.assistant,
    )

    @Test
    @Config(qualifiers = "w384dp-h836dp-xhdpi")
    fun chatDialogInProgress() {
        val app = boot()
        val b = bridge(app)
        b.log.append(turn(TurnFrom.Me, "今天车况怎么样", "audit-1"))
        b.log.append(turn(TurnFrom.Ai, "一切正常：胎压 2.5 / 2.4 bar，电量 76%，今天没有到期保养。", "audit-1"))
        b.marker("── 已切换到聊聊 · 上下文延续 ──")
        b.log.append(turn(TurnFrom.Me, "周末想跑趟长途要注意什么", "audit-2"))
        b.log.append(turn(TurnFrom.Ai, "出发前把胎压和电量补足，路上每两小时歇一次。", "audit-2"))
        setContent(app)
        shoot("audit-chat-dialog")
        app.release()
    }

    @Test
    @Config(qualifiers = "w384dp-h836dp-xhdpi")
    fun chatSceneManualEnglish() {
        val app = boot()
        app.setChatScene(ChatSceneId.ENGLISH)
        setContent(app)
        shoot("audit-chat-scene-english")
        app.release()
    }

    /**
     * 「全部」面板（ModalBottomSheet）与新开话题确认框拍不了：12-07 实测 Robolectric 里
     * sheet 的 dialog window 压根不创建（ShadowDialog.getLatestDialog()=null，
     * WindowManagerGlobal 全局只有 activity 一个 DecorView），语义树里也找不到面板内容。
     * 这两张留待真机补拍 —— 文档里如实标注，不用近似图冒充。
     */

    @Test
    @Config(qualifiers = "w384dp-h836dp-xhdpi")
    fun chatSettingsOpen() {
        val app = boot()
        setContent(app)
        compose.onNodeWithContentDescription("它的设置").performClick()
        compose.waitForIdle()
        shoot("audit-chat-settings")
        app.release()
    }

    /**
     * 圆屏音量控件补拍（12-10 评审文档）：1.29.51 在设置面板里加的「圆屏音量」三步档。
     * 点「100%」档走真实下发路径（broadcast 没连上 written=0，界面如实报"固件不支持"提示），
     * 拍两帧：档位选中态 + 提示文案出现后的面板全貌。
     */
    @Test
    @Config(qualifiers = "w384dp-h836dp-xhdpi")
    fun chatSettingsScreenVolume() {
        val app = boot()
        setContent(app)
        compose.onNodeWithContentDescription("它的设置").performClick()
        compose.waitForIdle()
        shoot("audit-chat-settings-volume-default")
        compose.onNodeWithText("100%").performClick()
        compose.waitForIdle()
        shoot("audit-chat-settings-volume-100")
        app.release()
    }

    @Test
    @Config(qualifiers = "w384dp-h836dp-xhdpi")
    fun chatEmergencyBanner() {
        val app = boot()
        // 紧急词硬切的真实路径：hardSwitchToSafety 同时置横幅 + 切安全场景
        hardSwitch(app)
        setContent(app)
        compose.waitForIdle()
        shoot("audit-chat-emergency")
        app.release()
    }
}
