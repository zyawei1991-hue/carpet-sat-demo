package com.carpet.satdemo.app.ui
import com.carpet.satdemo.app.FakeAiProvider

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.material3.Text
import androidx.compose.ui.test.junit4.createAndroidComposeRule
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
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 回归（新机2 0c02c84 交叉审结论，0ca 合入 1.29.45 时适配）：锁门回执判「结果未识别」后，
 * [AppRuntime] 的单槽 pendingDoor 残留（label=锁门）。旧逻辑里紧接着点「解锁」会命中
 * `pendingDoor?.let { pollDoor(锁门); return }`，解锁指令根本不发 —— 现象就是 owner 报的
 * 「锁车 OK、解锁仍失败」。修复语义：只有同一种指令才走「查回执、不重发」，不同指令先清掉旧悬挂。
 *
 * 本测试只验证「点解锁必须真的发出解锁指令」，不碰合作方真实写法/回执（那是现场才称的事）。
 * 注意 12-07 之后发送路径会自动换写法重试：锁门「ACK 7」未识别会把两套写法各发一次，
 * 解锁默认 UNLOCK DOOR 一发即中。独立文件，不与 DoorCommandTest.kt 互相牵动。
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w384dp-h836dp-xhdpi")
class UnlockAfterUnrecognizedLockTest {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val configFile: File
        get() = File(ApplicationProvider.getApplicationContext<Application>().noBackupFilesDir, "digital-key-partner.properties")

    @After
    fun clearConfig() {
        configFile.delete()
    }

    /** 假合作方：锁门回执故意给未识别文案，解锁回执给可识别文案；靠 uuid 区分两条指令 */
    private class Partner {
        val sent = mutableListOf<String>()

        fun client(credentials: XinyeCredentials) = XinyeDigitalKeyClient(
            credentials,
            transport = { request ->
                when {
                    request.url.encodedPath.endsWith("/auth") -> stub(
                        request, """{"code":0,"expiresIn":7200000,"accessToken":"token-1"}""",
                    )
                    request.url.encodedPath.endsWith("/xinye/instruction/send") -> {
                        val buf = Buffer()
                        request.body?.writeTo(buf)
                        val body = buf.readUtf8().replace(Regex("\\s+"), "")
                        sent.add(body)
                        val uuid = if (body.contains("UNLOCK")) "u-u" else "u-l"
                        stub(
                            request,
                            """{"code":0,"details":[{"code":0,"historyId":"900","uuid":"$uuid","status":0}]}""",
                        )
                    }
                    request.url.encodedPath.endsWith("/instruction/relay") -> {
                        val payload = if (request.url.queryParameter("uuid") == "u-u") {
                            """{"code":0,"details":[{"code":0,"uuid":"u-u","status":1,"response":"UNLOCK Success"}]}"""
                        } else {
                            """{"code":0,"details":[{"code":0,"uuid":"u-l","status":1,"response":"ACK 7"}]}"""
                        }
                        stub(request, payload)
                    }
                    else -> error("unexpected request ${request.url.encodedPath}")
                }
            },
        )
    }

    @Test
    fun unrecognizedLockReceiptDoesNotSwallowUnlock() {
        configFile.writeText(validConfig)
        val partner = Partner()
        val app = AppRuntime(
            ApplicationProvider.getApplicationContext(),
            embeddedDigitalKey = null,
        aiProviderOverride = FakeAiProvider()) { partner.client(it) }
        try {
            compose.setContent { Text("ready") }
            compose.runOnIdle { app.setAiGranted(PermissionTier.Irreversible) }

            // 锁门两次 → 发出锁门写法，回执「ACK 7」判结果未识别 → pendingDoor 残留（label=锁门）。
            // 自动换写法会把 LOCK DOOR / LOCK 各发一次（12-07 拍板），但两套都没拿到成功回执，
            // 悬挂的 pendingDoor 依旧不清空 —— 后面点解锁正是要越过它。
            compose.runOnIdle { app.doorCommand(AppRuntime.DoorAction.Lock) }
            compose.runOnIdle { app.doorCommand(AppRuntime.DoorAction.Lock) }
            awaitSnack(app, "车辆已回复锁门指令", "结果=结果未识别")
            assertEquals("两套锁门写法各发一次", 2, partner.sent.size)
            assertTrue(partner.sent[0], partner.sent[0].contains("\"instruction\":\"LOCKDOOR\""))
            assertTrue(partner.sent[1], partner.sent[1].contains("\"instruction\":\"LOCK\""))

            // 接着解锁两次：修复前会被残留的 pendingDoor 吞掉，partner.sent 仍只有 1 条
            compose.runOnIdle { app.doorCommand(AppRuntime.DoorAction.Unlock) }
            compose.runOnIdle {
                assertTrue(app.snack.value.orEmpty(), app.snack.value.orEmpty().contains("再点一次「解锁」"))
            }
            compose.runOnIdle { app.doorCommand(AppRuntime.DoorAction.Unlock) }
            awaitSnack(app, "车辆已回复解锁指令", "结果=成功")

            assertEquals("修复后解锁指令必须真的发出去（默认 UNLOCK DOOR 一发即中）", 3, partner.sent.size)
            assertTrue(partner.sent[2], partner.sent[2].contains("\"instruction\":\"UNLOCKDOOR\""))
        } finally {
            app.release()
        }
    }

    private fun awaitSnack(app: AppRuntime, vararg expected: String) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8)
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
}

private fun stub(request: Request, body: String) = Response.Builder()
    .request(request)
    .protocol(Protocol.HTTP_1_1)
    .code(200)
    .message("stub")
    .body(body.toResponseBody("application/json".toMediaType()))
    .build()
