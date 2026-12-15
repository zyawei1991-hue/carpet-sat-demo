package com.carpet.satdemo.app.ui
import com.carpet.satdemo.app.FakeAiProvider

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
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
 * 全屏地图页**降级两格**的实拍（owner 12-04：「你先做一个我看看效果」—— 效果分两半，
 * 能拖的那半这台机器称不了，"没 key 时说什么、摆什么"这半能称）。
 *
 * 两条边界写在这儿，别把这张图读成"地图能用了"：
 *  - **`amapAndroidKey` 一律传空串**，或者只到"待同意"那一格为止。**不点确认** ——
 *    点了就进 Sdk 分支、真去构造 `MapView`，而它是 native 渲染，Robolectric 里必崩。
 *    所以"底图真出图 + 折线落在路网上"这两件事仍然只有现场装真包 + 有 Android 平台 key 才算数。
 *  - 静态位图那块底图同样是**假的**（`mapBytesFetcher` 注的是自画灰块），和 `NavMapRenderTest` 同一个口径。
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w384dp-h836dp-xhdpi")
class MapStageRenderTest {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val outDir = File("build/screenshots").apply { mkdirs() }

    private fun fakeTile(): ByteArray {
        val w = 480
        val h = 320
        val px = IntArray(w * h) { i ->
            val y = i / w
            0xFF000000.toInt() or (if (y in 140..179) 0x96A596 else 0xE2E7E0)
        }
        val f = File.createTempFile("fake-map", ".png", outDir)
        writePng(f, w, h, px)
        return f.readBytes().also { f.delete() }
    }

    private fun runtime(androidKey: String) = AppRuntime(
        ApplicationProvider.getApplicationContext<Application>(),
        amapKey = "test-amap-key",
        amapAndroidKey = androidKey,
        mapBytesFetcher = { fakeTile() },
        embeddedDigitalKey = null,
    aiProviderOverride = FakeAiProvider())

    @Test
    fun mapCardOffersTheFullScreenEntry() {
        val app = runtime("")
        try {
            compose.runOnIdle { app.startDemoNav() }
            compose.waitForIdle()
            compose.setContent { CarpetTheme { MapCard(CardScope(app, app.status.value)) } }
            compose.waitForIdle()
            // 这台没烧 SDK key ⇒ 入口不许承诺"能拖、能缩"（那是点进去才发现的落差）
            compose.onNodeWithText("打开全屏地图（能拖、能缩）").assertDoesNotExist()
            compose.onNodeWithText("打开全屏地图（静态底图）").assertExists()
            shoot("map-entry-384")
        } finally {
            app.release()
        }
    }

    @Test
    fun noKeyStageShowsStaticMapAndSaysWhyItCantDrag() {
        val app = runtime("")
        try {
            compose.runOnIdle { app.startDemoNav() }
            compose.waitForIdle()
            compose.setContent { CarpetTheme { MapStageOverlay(app) } }
            compose.waitForIdle()
            // 没开页时这一层不该占任何东西（它挂在根层，靠 mapStage 自己决定画不画）
            compose.onNodeWithText("地图 · 静态底图").assertDoesNotExist()
            compose.runOnIdle { app.openMapStage() }
            compose.waitForIdle()
            assertTrue(
                "没烧 SDK key 时这一页必须自己说清是静态图",
                mapStageMode(app.amapSdkConfigured, app.mapSdkAgreed.value) === MapStageMode.NoKey,
            )
            // 标题不许再承诺"能拖"：12-04 实拍里这一屏第一句话就是假的
            compose.onNodeWithText("地图 · 可拖动缩放").assertDoesNotExist()
            compose.onNodeWithText("地图 · 静态底图").assertExists()
            compose.onNodeWithText("‹ 返回").assertExists()
            assertTrue("降级那一格没把静态位图铺上去", app.mapImage.value != null)
            // —— v1 §五验收 3：降级路径不回退。抽屉收成把手时先把摘要念出来；
            // 展开后才把"为什么是静态图"讲清 —— 收着就念两段长文案，等于又占一块固定版面
            compose.onNodeWithTag("travel-drawer").assertExists()
            compose.onNodeWithText(MAP_NO_KEY_LINE).assertDoesNotExist()
            compose.onNodeWithTag("travel-drawer-handle").performClick()
            compose.waitForIdle()
            compose.onNodeWithText("为什么是静态图").assertExists()
            compose.onNodeWithText(MAP_NO_KEY_LINE).assertExists()
            // 抽屉两段照在：行程 + 车辆操作（降级时寻车/围栏这些与图无关的动作仍可达）
            compose.onNodeWithTag("travel-drawer-section-行程").assertExists()
            compose.onNodeWithTag("travel-drawer-section-车辆操作").assertExists()
            compose.onNodeWithText("标记当前手机定位").assertExists()
            shoot("map-stage-nokey-384")
        } finally {
            app.release()
        }
    }

    @Test
    fun sdkKeyStillStopsAtConsentBeforeAnyRendering() {
        // 有 SDK key、没同意 → 必须停在同意那一格。这是合规闸，不是一句提示文案
        val app = runtime("fake-android-key")
        try {
            compose.setContent { CarpetTheme { MapStageOverlay(app) } }
            compose.waitForIdle()
            compose.runOnIdle { app.openMapStage() }
            compose.waitForIdle()
            assertTrue(app.amapSdkConfigured)
            assertTrue(
                "有 key 却没同意时不该直接起 SDK",
                mapStageMode(app.amapSdkConfigured, app.mapSdkAgreed.value) === MapStageMode.NeedConsent,
            )
            compose.onNodeWithText("地图 · 待确认").assertExists()
            compose.onNodeWithText("地图 · 可拖动缩放").assertDoesNotExist()
            compose.onNodeWithText("用高德底图之前").assertExists()
            compose.onNodeWithText("确认并加载地图").assertExists()
            // 同意那一格不该同时念"没 key"
            compose.onNodeWithText(MAP_NO_KEY_LINE).assertDoesNotExist()
            // 刻意**不按**这一只：按下去就是真 MapView，Robolectric 里必崩。
            // 所以这里能称的是"闸在"，称不了"闸后面那块底图"。
            shoot("map-stage-consent-384")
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
