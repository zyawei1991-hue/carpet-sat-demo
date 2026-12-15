package com.carpet.satdemo.app.ui
import com.carpet.satdemo.app.FakeAiProvider

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.carpet.satdemo.app.AppRuntime
import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 我自己看得到 App 长什么样（owner 12-03 Base 评论：「APP长啥样你不能自己看到吗？」）。
 *
 * 这台发布机没接手机（`adb devices` 空）、也没装 emulator/system-images，所以真机截图确实拿不到；
 * 但界面上这一层是 Compose，Robolectric 的 NATIVE 图形模式能把整棵树画进 Bitmap 落成 png。
 * 这一支就是那张"我自己看过"的证据：起一轮演示导航之后，地图卡该出现图 + 图例（S/C/D/M），
 * 导航卡顶部该有「起点/终点」两行带坐标和来源。
 *
 * 诚实边界写在这儿：**图里那块底图是假的**（`mapBytesFetcher` 注的是自己画的灰块，
 * 不联网要高德）。所以这张图能证明版式、图例、起终点文案，证明不了高德真回图、也证明不了
 * 折线落在路网上对不对——那两件事仍然只有现场称才算数。
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w384dp-h836dp-xhdpi")
class NavMapRenderTest {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val outDir = File("build/screenshots").apply { mkdirs() }

    /**
     * 一张 480x320 的假底图：中间一条带子，看得出图有没有被拉伸、有没有真画进卡里。
     * 用 `Png.kt` 那个手写编码器（`java.awt` / `javax.imageio` 在 mockable android.jar 里没有），
     * 落临时文件再读回字节 —— 这就是 `AMapStatic` 真到手时同一种东西。
     */
    private fun fakeTile(): ByteArray {
        val w = 480
        val h = 320
        val px = IntArray(w * h) { i ->
            val y = i / w
            val band = y in 140..179
            0xFF000000.toInt() or (if (band) 0x96A596 else 0xE2E7E0)
        }
        val f = File.createTempFile("fake-tile", ".png", outDir)
        writePng(f, w, h, px)
        assertTrue("假底图没写出来：$f", f.length() > 100)
        return f.readBytes().also { f.delete() }
    }

    @Test
    fun mapCardDrawsImageAndLegendAfterADemoNav() {
        val app = AppRuntime(
            ApplicationProvider.getApplicationContext<Application>(),
            amapKey = "test-amap-key",
            mapBytesFetcher = { fakeTile() },
            embeddedDigitalKey = null,
        aiProviderOverride = FakeAiProvider())
        try {
            compose.runOnIdle { app.startDemoNav() }
            compose.waitForIdle()
            compose.setContent { CarpetTheme { MapCard(CardScope(app, app.status.value)) } }
            compose.waitForIdle()
            val note = app.mapNote.value.orEmpty()
            val image = app.mapImage.value
            println("[map-render] image=${image?.width}x${image?.height} note=$note")
            assertTrue("地图卡没出图：$note", image != null)
            // 图例只列这一轮真有的点：演示轮至少该有起点和手机
            assertTrue(note, note.contains("起点") || note.contains("手机"))
            compose.onNodeWithText("地图 · 出行").assertExists()
            shoot("nav-map-384")
        } finally {
            app.release()
        }
    }

    private fun shoot(name: String) {
        val root = compose.activity.findViewById<View>(android.R.id.content)
        assertTrue("根 View 还没布局（0x0）", root.width > 0 && root.height > 0)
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
