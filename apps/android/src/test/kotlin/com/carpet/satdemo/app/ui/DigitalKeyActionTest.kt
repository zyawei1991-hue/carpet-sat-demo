package com.carpet.satdemo.app.ui
import com.carpet.satdemo.app.FakeAiProvider

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.material3.Text
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.carpet.satdemo.app.AppRuntime
import com.carpet.satdemo.core.ai.PermissionTier
import com.carpet.satdemo.core.vehicle.XinyeCredentials
import com.carpet.satdemo.core.vehicle.XinyeDigitalKeyClient
import java.io.File
import java.util.concurrent.TimeUnit
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w384dp-h836dp-xhdpi")
class DigitalKeyActionTest {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val configFile: File
        get() = File(ApplicationProvider.getApplicationContext<Application>().noBackupFilesDir, "digital-key-partner.properties")

    private val outDir = File("build/screenshots").apply { mkdirs() }

    @After
    fun clearConfig() {
        configFile.delete()
        ApplicationProvider.getApplicationContext<Application>()
            .getSharedPreferences("demo", 0)
            .edit()
            .putString("ai_tier", PermissionTier.ReadLocal.name)
            .commit()
    }

    @Test
    fun configuredFileChangesOnlyTheKeyStatus() {
        configFile.writeText(validConfig)
        val app = AppRuntime(ApplicationProvider.getApplicationContext(), embeddedDigitalKey = null, aiProviderOverride = FakeAiProvider())
        try {
            compose.setContent { CarpetTheme { SceneActions(listOf("寻车", "报一下车况"), app) } }
            compose.waitForIdle()
            compose.onNodeWithText("解锁已接合作方").assertExists()
            compose.onNodeWithText("寻车").assertExists()
            compose.onNodeWithText("报一下车况").assertExists()
            compose.onNodeWithText("远程熄火").assertDoesNotExist()
            assertFalse(app.snack.value.orEmpty().contains("test-key"))
            shoot("digital-key-configured-384")
        } finally {
            app.release()
        }
    }

    @Test
    fun configImportRejectsInvalidAndOversizedFilesWithoutReplacingGoodConfig() {
        val app = AppRuntime(ApplicationProvider.getApplicationContext(), embeddedDigitalKey = null, aiProviderOverride = FakeAiProvider())
        try {
            assertTrue(app.importDigitalKeyText(validConfig))
            assertEquals(validConfig, configFile.readText())
            assertFalse(app.importDigitalKeyText("appid=test-app\nkey=test-key\n"))
            assertFalse(app.importDigitalKeyText("x=" + "a".repeat(64 * 1024)))
            assertEquals(validConfig, configFile.readText())
            assertTrue(app.digitalKeyConfigured())
        } finally {
            app.release()
        }
    }

    @Test
    fun configImportSelfCheckIsReadOnlyAndNeverSendsAnInstruction() {
        configFile.writeText(validConfig + "\nimei=863082071686561\n")
        val paths = mutableListOf<String>()
        val app = AppRuntime(ApplicationProvider.getApplicationContext(), embeddedDigitalKey = null, aiProviderOverride = FakeAiProvider()) { credentials ->
            assertEquals("863082071686561", credentials.imei)
            XinyeDigitalKeyClient(credentials, transport = { request ->
                paths += request.url.encodedPath
                when (request.url.encodedPath) {
                    "/api/auth" -> response(
                        request,
                        """{"code":0,"expiresIn":7200000,"accessToken":"token-1"}""",
                    )
                    "/api/device/status" -> response(
                        request,
                        """{"code":0,"data":[{"imei":"863082071686561","accStatus":true,"chargePercentage":88}]}""",
                    )
                    // 线上实测单前缀 code=0（双前缀 404），见评估文档 §6.3；客户端已随 ced1ef8 改对
                    "/api/device/location" -> response(
                        request,
                        """{"code":0,"lng":120.15,"lat":30.25,"address":"测试车位"}""",
                    )
                    else -> error("自检不得请求 ${request.method} ${request.url}")
                }
            })
        }
        try {
            compose.setContent { CarpetTheme { Text("ready") } }
            compose.runOnIdle { app.importDigitalKeyText(validConfig + "\nimei=863082071686561\n") }
            app.probeDigitalKey()
            awaitSnack(app, "自检通过")
            assertEquals(listOf("/api/auth", "/api/device/status", "/api/device/location"), paths)
        } finally {
            app.release()
        }
    }

    private fun response(request: Request, body: String) = Response.Builder()
        .request(request)
        .protocol(Protocol.HTTP_1_1)
        .code(200)
        .message("stub")
        .body(body.toResponseBody("application/json".toMediaType()))
        .build()

    private fun awaitSnack(app: AppRuntime, vararg expected: String) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (System.nanoTime() < deadline) {
            compose.runOnIdle { }
            val actual = app.snack.value.orEmpty()
            if (expected.all { actual.contains(it) }) return
            Thread.sleep(25)
        }
        throw AssertionError("等待提示 ${expected.toList()}，实际=${app.snack.value}")
    }

    private val validConfig = """
        appid=test-app
        key=test-key
        licenseNumber=TEST-001
    """.trimIndent()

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
