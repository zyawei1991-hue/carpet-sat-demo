package com.carpet.satdemo.app.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.carpet.satdemo.app.AppRuntime
import com.carpet.satdemo.app.FakeAiProvider
import com.carpet.satdemo.core.ai.TurnScene
import com.carpet.satdemo.core.protocol.CommandType
import com.carpet.satdemo.core.protocol.ScreenPage
import com.carpet.satdemo.core.runtime.DemoRuntime
import java.io.File
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * **两个场景页顶上那根就地发问条，喂了对话之后拍。**
 *
 * 这一张要回答的是上一轮用户那句"又乱"里剩下的一半：首页那块对话主角卡搬到每个场景页各一份，
 * 就是四张一样的大卡。所以这里看的不是"有没有"，而是**它有没有比首页那张小一号**，
 * 以及归页之后这一页只看得见自己那串（另一页那句不许漏进来）。
 *
 * 走的是真链路：`app.askAi(...)` 起的那一轮经由 [com.carpet.satdemo.core.ai.DialogBridge] 入账，
 * scene 由发起那一屏带进来。屏报的页用 [ScreenPage]，家人页那一句归页靠的是 `page_report` 换算，
 * 现场彩排时这两格同时成立才会有那句「圆屏此刻就在这一页」。
 *
 * **模型源注的是 [FakeAiProvider]（12-15 扣子积分止损）**：真链路到 provider 这一跳为止，
 * 带真 token 的请求一发不出网。断言 fake.calls 与发问条数对上 —— 这些问真走到了 provider，
 * 同时零真请求（core 的 assertRealAiNetworkAllowed 护栏兜底，谁忘了注假源也烧不了积分）。
 *
 * 卡片流那边喂的是首帧空快照：那一段的版式归 [VehicleScreenRenderTest] 那几张管，
 * 这一张只盯顶上那根条，两张图各管一件事，出问题能立刻分清是哪一侧。
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SceneAskRenderTest {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val outDir = File("build/screenshots").apply { mkdirs() }

    private fun status(app: AppRuntime, page: ScreenPage): DemoRuntime.Status {
        // 页由真链路那一格报上来（`page_report`）而不是我手搭一个 Status：
        // 这一张要拍的正是"屏报了页 → 手机那串对话归进对应那一页"这条整线，
        // 手搭的 Status 会让画面里的两句互相打不上
        assertTrue("屏报的页没被认下：$page", app.runtime.handleScreenCommand(CommandType.page_report, buildJsonObject { put("page", page.name) }))
        return app.runtime.status.value.copy(
            running = true,
            clients = 1,
            localIp = "192.168.1.9",
        )
    }

    /**
     * 等问句真走到 provider。askAi 是 `scope.launch` 起的异步轮，技能档中间还有一次
     * Dispatchers.IO 取数 —— 光 waitForIdle 不保证那趟回来，所以拿 fake.calls 计数等。
     */
    private fun awaitFakeCalls(fake: FakeAiProvider, n: Int) {
        val deadline = System.currentTimeMillis() + 5_000
        while (fake.calls.size < n && System.currentTimeMillis() < deadline) {
            compose.waitForIdle()
            Thread.sleep(20)
        }
    }

    @Test
    @Config(qualifiers = "w384dp-h836dp-xhdpi")
    fun vehiclePageAskBar() {
        val fake = FakeAiProvider()
        val app = AppRuntime(ApplicationProvider.getApplicationContext(), modelProvider = fake)
        app.pairScreen("desk-01")
        // 夜间静默跟墙钟走，而且 isQuietNow 是拿 epoch 毫秒整点模 24 推的分钟（= UTC 钟面）：
        // 12-15 11:55（UTC 03:55）跑实测亲子问句被顶成晚安话术、不进模型，断言数就跟几点跑测试翻牌。
        // 这张数的是 provider 调用次数，不是静默口径 —— 关掉；静默自身的行为钉子在 core 的 KidsQuietHoursTest。
        app.setKidsQuiet(false)
        // 另一页先问一句：这一页不该看见它
        app.askAi("娃在屏上说了啥", scene = TurnScene.family)
        compose.setContent { CarpetTheme { VehicleTab(app, status(app, ScreenPage.vehicle)) } }
        compose.waitForIdle()
        // 第一轮收账完再发第二句：忙时静默取消（1.29.54）会把还在想的时候插进来的问句整句吞掉
        awaitFakeCalls(fake, 1)
        app.askAi("车在哪", scene = TurnScene.vehicle)
        compose.waitForIdle()
        awaitFakeCalls(fake, 2)
        assertEquals("两轮都该走到 provider（假源），实际：${fake.calls}", 2, fake.calls.size)
        assertTrue("问句原话该出现在 provider 那跳：${fake.calls}", fake.calls.containsAll(listOf("娃在屏上说了啥", "车在哪")))
        shoot("ask-vehicle-384")
        app.release()
    }

    @Test
    @Config(qualifiers = "w384dp-h836dp-xhdpi")
    fun familyPageAskBar() {
        val fake = FakeAiProvider()
        val app = AppRuntime(ApplicationProvider.getApplicationContext(), modelProvider = fake)
        app.pairScreen("desk-01")
        app.setKidsQuiet(false) // 同 vehiclePageAskBar：不让静默闸跟墙钟翻牌
        app.askAi("车在哪", scene = TurnScene.vehicle)
        compose.setContent { CarpetTheme { FamilyTab(app, status(app, ScreenPage.kids)) } }
        compose.waitForIdle()
        // 屏此刻在亲子页，它说的话要落进这一串
        app.simulateScreenQuestion("今天放学下雨了")
        compose.waitForIdle()
        // 「下雨」命中天气技能，而默认权限只到「读本机」：出网技能在进 handle/模型之前就被拦下，
        // 所以 provider 这跳只该见到「车在哪」一句 —— 屏问那句按权限口径不该烧任何请求
        awaitFakeCalls(fake, 1)
        assertEquals("天气那句被权限拦在模型之前，provider 只该见到 1 跳，实际：${fake.calls}", 1, fake.calls.size)
        assertTrue("「车在哪」该走到 provider：${fake.calls}", fake.calls.contains("车在哪"))
        shoot("ask-family-384")
        app.release()
    }

    /**
     * 首页那一张：**两页各问的一句都要在这里出现**。
     * 归页是视图，不是把记录切开 —— 这一张拍的就是这句话。
     * 顺带能核对首页镜像那一格读的是屏自己报的那一页（「屏上现在 · 亲子」）。
     */
    @Test
    @Config(qualifiers = "w384dp-h836dp-xhdpi")
    fun homePageShowsEveryScene() {
        val fake = FakeAiProvider()
        val app = AppRuntime(ApplicationProvider.getApplicationContext(), modelProvider = fake)
        app.pairScreen("desk-01")
        app.setKidsQuiet(false) // 同 vehiclePageAskBar：不让静默闸跟墙钟翻牌
        app.askAi("车在哪", scene = TurnScene.vehicle)
        compose.setContent { CarpetTheme { HomeShell(app, status(app, ScreenPage.kids)) } }
        compose.waitForIdle()
        app.simulateScreenQuestion("今天放学下雨了")
        compose.waitForIdle()
        // 同 familyPageAskBar：屏问那句命中天气技能被权限拦下，不该走到模型
        awaitFakeCalls(fake, 1)
        assertEquals("provider 只该见到「车在哪」一跳，实际：${fake.calls}", 1, fake.calls.size)
        shoot("ask-home-384")
        app.release()
    }

    private fun shoot(name: String) {
        val root = compose.activity.findViewById<View>(android.R.id.content)
        assertTrue("根 View 还没布局（0x0），先让主线程跑一轮", root.width > 0 && root.height > 0)
        val bmp = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(WindowBg)
        root.draw(canvas)
        val px = IntArray(bmp.width * bmp.height)
        bmp.getPixels(px, 0, bmp.width, 0, 0, bmp.width, bmp.height)
        val f = File(outDir, "$name.png")
        writePng(f, bmp.width, bmp.height, px)
        assertTrue("PNG 没写出来：$f", f.length() > 1000)
        println("[shot] ${f.canonicalPath} ${bmp.width}x${bmp.height} ${f.length()}B")
    }
}
