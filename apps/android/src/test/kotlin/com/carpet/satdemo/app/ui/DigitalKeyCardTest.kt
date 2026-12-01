package com.carpet.satdemo.app.ui

import android.app.Application
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.carpet.satdemo.app.AppRuntime
import com.carpet.satdemo.core.vehicle.XinyeDigitalKeyClient
import java.io.File
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 「数字钥匙」这张整合卡（owner 11-30：「应该把数字钥匙功能整合到一起，现在还是太乱了。
 * 然后说要上传配置文件是啥意思？哪里去搞配置文件？」）。
 *
 * 三件事在这里各测一次：**入口唯一**（导入配置在卡上，不在常用操作那按钮后面偷偷弹选择器）、
 * **答案在屏**（配置从哪来这句话必须看得见，不是等人问）、**未接入也渲染**（藏掉它，用户连"要什么"都看不到）。
 *
 * 每处都传 `embeddedDigitalKey = null`：正式凭据现在编在包里，不掐掉的话"未接入"这几条
 * 只在没配 `local.properties` 的机器上才绿 —— 单测不该看构建机的配置改口。
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w384dp-h836dp-xhdpi")
class DigitalKeyCardTest {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val configFile: File
        get() = File(ApplicationProvider.getApplicationContext<Application>().noBackupFilesDir, "digital-key-partner.properties")

    @After
    fun clearConfig() {
        configFile.delete()
    }

    @Test
    fun unconfiguredCardStatesWhereTheConfigComesFromAndOwnsTheImporter() {
        configFile.delete()
        val app = AppRuntime(ApplicationProvider.getApplicationContext(), embeddedDigitalKey = null)
        try {
            compose.setContent {
                CarpetTheme { DigitalKeyCard(CardScope(app, app.status.value)) }
            }
            compose.waitForIdle()
            compose.onNodeWithText("未接入").assertExists()
            // "哪里去搞配置文件"的答案必须在卡上，而不是等人来问评论区
            compose.onNodeWithText(DK_SOURCE_NOTE).assertExists()
            compose.onNodeWithText("导入配置").performClick()
            val picker = shadowOf(compose.activity).nextStartedActivity
            assertNotNull("「导入配置」没打开文件选择器", picker)
            assertEquals(Intent.ACTION_GET_CONTENT, picker.action)
            assertEquals("*/*", picker.type)
            compose.onNodeWithText("远程熄火（不可逆）").performClick()
            compose.runOnIdle {
                assertTrue(app.snack.value.orEmpty().contains("导入配置"))
            }
            // 未接入时这一记按钮不再自己弹选择器：问清楚"要的是什么"之后再去挑文件
            assertNull(shadowOf(compose.activity).nextStartedActivity)
        } finally {
            app.release()
        }
    }

    /** 配置导入后卡上的措辞必须当场换掉——还写着"未接入"就等于告诉用户刚才那一下没生效 */
    @Test
    fun importedConfigFlipsTheCardWithoutEchoingTheKey() {
        val app = AppRuntime(ApplicationProvider.getApplicationContext(), embeddedDigitalKey = null)
        try {
            configFile.delete()
            compose.setContent {
                CarpetTheme { DigitalKeyCard(CardScope(app, app.status.value)) }
            }
            compose.waitForIdle()
            compose.onNodeWithText("未接入").assertExists()
            compose.runOnIdle {
                assertTrue(app.importDigitalKeyText("appid=test-app\nkey=test-key\nimei=863082071686561\n"))
            }
            compose.waitForIdle()
            compose.onNodeWithText("已接入").assertExists()
            compose.onNodeWithText("换一份配置").assertExists()
            assertTrue(app.snack.value.orEmpty().isEmpty() || !app.snack.value!!.contains("test-key"))
        } finally {
            app.release()
        }
    }

    /** 常用操作那三颗不再私藏入口：只把人指到卡上 */
    @Test
    fun sceneActionsPointsAtTheCardInsteadOfLaunchingAPicker() {
        configFile.delete()
        val app = AppRuntime(ApplicationProvider.getApplicationContext(), embeddedDigitalKey = null)
        try {
            compose.setContent {
                CarpetTheme { SceneActions(listOf("寻车", "远程熄火", "报一下车况"), app) }
            }
            compose.waitForIdle()
            compose.onNodeWithText("熄火待配置").assertExists()
            compose.onNodeWithText("远程熄火").performClick()
            compose.runOnIdle {
                val line = app.snack.value.orEmpty()
                assertTrue(line, line.contains("数字钥匙") && line.contains("导入配置"))
            }
            assertNull(shadowOf(compose.activity).nextStartedActivity)
        } finally {
            app.release()
        }
    }

    /** 寻车优先念合作方定位：那是"车现在在哪"，手机记的车位只是"我上次停在哪" */
    @Test
    fun findCarPrefersThePartnerPositionOverTheManualSpot() {
        val app = AppRuntime(ApplicationProvider.getApplicationContext(), embeddedDigitalKey = null)
        try {
            compose.setContent { CarpetTheme { androidx.compose.material3.Text("ready") } }
            compose.runOnIdle { app.findCar() }
            compose.runOnIdle {
                assertTrue(app.snack.value.orEmpty().contains("还没记过车位"))
            }
        } finally {
            app.release()
        }
        // 走真那条自检路（假 transport，不出网）拿到定位，再问一次寻车
        val wired = AppRuntime(ApplicationProvider.getApplicationContext(), embeddedDigitalKey = null) { credentials ->
            XinyeDigitalKeyClient(credentials, transport = { request ->
                when (request.url.encodedPath) {
                    "/api/auth" -> response(
                        request,
                        """{"code":0,"expiresIn":7200000,"accessToken":"token-1"}""",
                    )
                    "/api/device/status" -> response(
                        request,
                        """{"code":0,"data":[{"imei":"863082071686561","accStatus":false,"chargePercentage":88}]}""",
                    )
                    "/api/device/location" -> response(
                        request,
                        """{"code":0,"lng":120.15,"lat":30.25,"address":"西湖区某停车场"}""",
                    )
                    else -> error("unexpected request ${request.url}")
                }
            })
        }
        try {
            assertTrue(wired.importDigitalKeyText("appid=test-app\nkey=test-key\nimei=863082071686561\n"))
            wired.probeDigitalKey()
            compose.waitUntil(5_000) { wired.digitalKey.value.parkAddress != null }
            compose.runOnIdle { wired.findCar() }
            compose.runOnIdle {
                val line = wired.snack.value.orEmpty()
                assertTrue(line, line.contains("西湖区某停车场") && line.contains("合作方定位"))
            }
        } finally {
            wired.release()
        }
    }

    private fun response(request: Request, body: String) = Response.Builder()
        .request(request)
        .protocol(Protocol.HTTP_1_1)
        .code(200)
        .message("stub")
        .body(body.toResponseBody("application/json".toMediaType()))
        .build()
}
