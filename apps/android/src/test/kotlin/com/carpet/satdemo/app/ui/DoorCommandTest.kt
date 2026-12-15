package com.carpet.satdemo.app.ui
import com.carpet.satdemo.app.FakeAiProvider

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.material3.Text
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.carpet.satdemo.app.AppRuntime
import com.carpet.satdemo.core.ai.PermissionTier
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
 * 解锁 / 锁门这两颗钮（owner 12-03 Base 评论：「接口文档里面没写开锁解锁的信息吗？我们自己试能试出来吗？
 * 我可以现场实测」）。
 *
 * 文档写了这项能力、没写正式枚举写法，所以这里能自己称的只有四件事：**闸门在不在**（不可逆权限没放开
 * 一次请求都不该出网）、**要按两次**（第一次只是确认，不是发送）、**发出去的是哪串写法**（现场要看的
 * 就是这个）、**回包认不出的话不许替车说"已开锁"**。合作方那边的真实拼写与回执文案要 owner 现场发一次
 * 才知道，这几条测的是"我们这侧不把没确认的说成确认了"。
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w384dp-h836dp-xhdpi")
class DoorCommandTest {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val configFile: File
        get() = File(ApplicationProvider.getApplicationContext<Application>().noBackupFilesDir, "digital-key-partner.properties")

    private val outDir = File("build/screenshots").apply { mkdirs() }

    @After
    fun clearConfig() {
        configFile.delete()
    }

    /** 假合作方：记录每一次 send 的正文，回包按 [sendReply]/[relayReply] 给 */
    private class Partner(
        var sendReply: String = """{"code":0,"details":[{"code":0,"historyId":"900","uuid":"u-9","status":0}]}""",
        var relayReply: String = """{"code":0,"details":[{"code":0,"uuid":"u-9","status":1,"response":"UNLOCK Success"}]}""",
    ) {
        val sent = mutableListOf<String>()
        var relays = 0

        fun client(credentials: com.carpet.satdemo.core.vehicle.XinyeCredentials) = XinyeDigitalKeyClient(
            credentials,
            transport = { request ->
                when {
                    request.url.encodedPath.endsWith("/auth") -> stubResponse(
                        request,
                        """{"code":0,"expiresIn":7200000,"accessToken":"token-1"}""",
                    )
                    request.url.encodedPath.endsWith("/xinye/instruction/send") -> {
                        val buf = Buffer()
                        request.body?.writeTo(buf)
                        // 去掉空白再比，免得被 JSON 排版牵着走
                        sent.add(buf.readUtf8().replace(Regex("\\s+"), ""))
                        stubResponse(request, sendReply)
                    }
                    request.url.encodedPath.endsWith("/instruction/relay") -> {
                        relays++
                        stubResponse(request, relayReply)
                    }
                    else -> error("unexpected request ${request.url.encodedPath}")
                }
            },
        )
    }

    private fun app(partner: Partner): AppRuntime =
        AppRuntime(ApplicationProvider.getApplicationContext(), embeddedDigitalKey = null, aiProviderOverride = FakeAiProvider()) { partner.client(it) }

    @Test
    fun doorCommandStaysLocalUntilIrreversibleIsGranted() {
        configFile.writeText(validConfig)
        val partner = Partner()
        val app = app(partner)
        try {
            compose.setContent { CarpetTheme { Text("ready") } }
            compose.runOnIdle { app.setAiGranted(PermissionTier.ReadLocal) }
            compose.runOnIdle { app.doorCommand(AppRuntime.DoorAction.Unlock) }
            compose.runOnIdle {
                assertTrue(app.snack.value.orEmpty(), app.snack.value.orEmpty().contains("不可逆"))
            }
            assertEquals("权限没放开就不该出网", 0, partner.sent.size)
        } finally {
            app.release()
        }
    }

    @Test
    fun firstTapOnlyAsksSecondTapSendsTheDocumentedWire() {
        configFile.writeText(validConfig)
        val partner = Partner()
        val app = app(partner)
        try {
            compose.setContent { CarpetTheme { Text("ready") } }
            compose.runOnIdle {
                app.setAiGranted(PermissionTier.Irreversible)
                app.doorCommand(AppRuntime.DoorAction.Unlock)
            }
            compose.runOnIdle {
                assertTrue(app.snack.value.orEmpty(), app.snack.value.orEmpty().contains("再点一次「解锁」才发送"))
            }
            assertEquals("第一次点击只是确认，不该发指令", 0, partner.sent.size)

            compose.runOnIdle { app.doorCommand(AppRuntime.DoorAction.Unlock) }
            awaitSnack(app, "车辆已回复解锁指令", "结果=成功")
            assertEquals(1, partner.sent.size)
            // 12-07 owner 复核后解锁默认按 UNLOCK DOOR 发（UNLOCK 留作备选）
            assertTrue(partner.sent[0], partner.sent[0].contains("\"instruction\":\"UNLOCKDOOR\""))
        } finally {
            app.release()
        }
    }

    @Test
    fun lockDoorWireSwitchesBetweenTheTwoDocumentedSpellingsAndSurvivesRestart() {
        configFile.writeText(validConfig)
        val partner = Partner(
            relayReply = """{"code":0,"details":[{"code":0,"uuid":"u-9","status":1,"response":"LOCK DOOR Success"}]}""",
        )
        var runtime = app(partner)
        try {
            compose.setContent { CarpetTheme { Text("ready") } }
            compose.runOnIdle {
                assertEquals("LOCK DOOR", runtime.lockDoorWire.value.wire)
                runtime.setAiGranted(PermissionTier.Irreversible)
                runtime.toggleLockDoorWire()
                assertEquals("LOCK", runtime.lockDoorWire.value.wire)
                assertTrue(runtime.snack.value.orEmpty(), runtime.snack.value.orEmpty().contains("锁门改按「LOCK」"))
            }
            runtime.release()

            // 现场试到一半手机重启，写法不能被抹回第一套
            runtime = app(partner)
            compose.runOnIdle { assertEquals("LOCK", runtime.lockDoorWire.value.wire) }

            compose.runOnIdle {
                runtime.doorCommand(AppRuntime.DoorAction.Lock)
                runtime.doorCommand(AppRuntime.DoorAction.Lock)
            }
            awaitSnack(runtime, "车辆已回复锁门指令")
            assertEquals(1, partner.sent.size)
            assertTrue(partner.sent[0], partner.sent[0].contains("\"instruction\":\"LOCK\""))
        } finally {
            runtime.release()
        }
    }

    @Test
    fun unrecognizedDoorReplyIsNotReportedAsExecutedAndOnlyPollsAfterwards() {
        configFile.writeText(validConfig)
        val partner = Partner(relayReply = """{"code":0,"details":[{"code":0,"uuid":"u-9","status":1,"response":"ACK 7"}]}""")
        val app = app(partner)
        try {
            compose.setContent { CarpetTheme { Text("ready") } }
            compose.runOnIdle {
                app.setAiGranted(PermissionTier.Irreversible)
                app.doorCommand(AppRuntime.DoorAction.Unlock)
                app.doorCommand(AppRuntime.DoorAction.Unlock)
            }
            awaitSnack(app, "结果=结果未识别")
            compose.runOnIdle {
                assertTrue(app.snack.value.orEmpty(), app.snack.value.orEmpty().contains("回包原文"))
            }
            // 12-07 拍板：没拿到成功回执自动换另一套再发一次 —— 两套写法都会出一次网
            assertEquals(2, partner.sent.size)

            compose.runOnIdle { app.doorCommand(AppRuntime.DoorAction.Unlock) }
            // 这一记要么去查回执、要么被"还在等回包"挡住，两种都不许再发一次指令
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3)
            while (System.nanoTime() < deadline && app.snack.value.orEmpty().let {
                    !it.contains("正在查上次解锁的回执") && !it.contains("先别重复发")
                }
            ) {
                compose.runOnIdle { }
                Thread.sleep(25)
            }
            val line = app.snack.value.orEmpty()
            assertTrue(line, line.contains("正在查上次解锁的回执") || line.contains("先别重复发"))
            assertEquals("闸门没解就不许再发一次（两套写法已各试一次）", 2, partner.sent.size)
        } finally {
            app.release()
        }
    }

    /** 未接入时不该摆出可点的车辆动作（配置从哪来才是这张卡当时要回答的问题） */
    @Test
    fun cardHidesDoorButtonsWhenUnconfigured() {
        configFile.delete()
        val bare = AppRuntime(ApplicationProvider.getApplicationContext(), embeddedDigitalKey = null, aiProviderOverride = FakeAiProvider())
        try {
            compose.setContent { CarpetTheme { DigitalKeyCard(CardScope(bare, bare.status.value)) } }
            compose.waitForIdle()
            compose.onNodeWithText("锁门 · LOCK DOOR").assertDoesNotExist()
            compose.onNodeWithText("解锁 · UNLOCK DOOR").assertDoesNotExist()
            compose.onNodeWithText("换锁门写法").assertDoesNotExist()
        } finally {
            bare.release()
        }
    }

    /** 接入后这两颗真动作按钮必须在卡上看得见 —— 顺手把它画成 png，owner 问的那句「APP长啥样你不能自己看到吗」，答案就是这张图 */
    @Test
    fun cardShowsDoorButtonsWhenConfigured() {
        configFile.writeText(validConfig)
        val app = AppRuntime(ApplicationProvider.getApplicationContext(), embeddedDigitalKey = null, aiProviderOverride = FakeAiProvider())
        try {
            compose.setContent { CarpetTheme { DigitalKeyCard(CardScope(app, app.status.value)) } }
            compose.waitForIdle()
            // 评审 #4（1.29.55）：按钮简化成 解锁/锁门 两颗（带图标），写法原文挪到下方一行
            compose.onNodeWithText("解锁").assertExists()
            compose.onNodeWithText("锁门").assertExists()
            compose.onNodeWithText("解锁写法：UNLOCK DOOR").assertExists()
            compose.onNodeWithText("锁门写法：LOCK DOOR").assertExists()
            shoot("door-buttons-384")
        } finally {
            app.release()
        }
    }

    /**
     * owner 12-07 复核：现场只确认「按钮显示的是 UNLOCK DOOR」，哪套通记不清 —— 默认翻成 UNLOCK DOOR、
     * UNLOCK 留作备选；发送不通自动换另一套。这里钉：默认值、切换与落盘（v2 键）、切完再发的通路。
     */
    @Test
    fun unlockDoorWireSwitchesBetweenTheTwoSpellingsAndSurvivesRestart() {
        configFile.writeText(validConfig)
        val partner = Partner(
            relayReply = """{"code":0,"details":[{"code":0,"uuid":"u-9","status":1,"response":"UNLOCK Success"}]}""",
        )
        var runtime = app(partner)
        try {
            compose.setContent { CarpetTheme { Text("ready") } }
            compose.runOnIdle {
                assertEquals("默认就是 UNLOCK DOOR", "UNLOCK DOOR", runtime.unlockDoorWire.value.wire)
                runtime.setAiGranted(PermissionTier.Irreversible)
                runtime.toggleUnlockDoorWire()
                assertEquals("UNLOCK", runtime.unlockDoorWire.value.wire)
                assertTrue(runtime.snack.value.orEmpty(), runtime.snack.value.orEmpty().contains("解锁改按「UNLOCK」"))
            }
            runtime.release()

            // 现场试到一半手机重启，写法不能被抹回默认
            runtime = app(partner)
            compose.runOnIdle { assertEquals("UNLOCK", runtime.unlockDoorWire.value.wire) }

            compose.runOnIdle {
                runtime.doorCommand(AppRuntime.DoorAction.Unlock)
                runtime.doorCommand(AppRuntime.DoorAction.Unlock)
            }
            awaitSnack(runtime, "车辆已回复解锁指令", "结果=成功")
            assertEquals("这套直接拿到成功回执，不触发自动换写法", 1, partner.sent.size)
            // 桩记录时把正文所有空白削掉了（含写法里那个空格），所以这里比的是削过空格的串
            assertTrue(partner.sent[0], partner.sent[0].contains("\"instruction\":\"UNLOCK\""))
        } finally {
            runtime.release()
        }
    }

    /**
     * 12-07 拍板的自动换写法：默认 UNLOCK DOOR 没拿到成功回执 → 自动按 UNLOCK 重发一次，
     * 哪套通了当场锁死（落盘 + 「上次成功」行 + 工程日志），重启后仍用锁定的那套。
     */
    @Test
    fun autoRetryTriesBothSpellingsAndLocksInTheWinner() {
        configFile.writeText(validConfig)
        // 第一套（UNLOCK DOOR）回执给未识别文案；第二套（UNLOCK）回成功 —— 靠 uuid 分开两条
        val partner = Partner()
        val app = AppRuntime(ApplicationProvider.getApplicationContext(), embeddedDigitalKey = null, aiProviderOverride = FakeAiProvider()) { credentials ->
            XinyeDigitalKeyClient(credentials, transport = { request ->
                when {
                    request.url.encodedPath.endsWith("/auth") -> stubResponse(
                        request, """{"code":0,"expiresIn":7200000,"accessToken":"token-1"}""",
                    )
                    request.url.encodedPath.endsWith("/xinye/instruction/send") -> {
                        val buf = Buffer()
                        request.body?.writeTo(buf)
                        val body = buf.readUtf8().replace(Regex("\\s+"), "")
                        partner.sent.add(body)
                        val uuid = if (body.contains("\"instruction\":\"UNLOCKDOOR\"")) "u-d" else "u-b"
                        stubResponse(
                            request,
                            """{"code":0,"details":[{"code":0,"historyId":"900","uuid":"$uuid","status":0}]}""",
                        )
                    }
                    request.url.encodedPath.endsWith("/instruction/relay") -> {
                        val payload = if (request.url.queryParameter("uuid") == "u-b") {
                            """{"code":0,"details":[{"code":0,"uuid":"u-b","status":1,"response":"UNLOCK Success"}]}"""
                        } else {
                            """{"code":0,"details":[{"code":0,"uuid":"u-d","status":1,"response":"ACK 7"}]}"""
                        }
                        stubResponse(request, payload)
                    }
                    else -> error("unexpected request ${request.url.encodedPath}")
                }
            })
        }
        try {
            compose.setContent { CarpetTheme { Text("ready") } }
            compose.runOnIdle { app.setAiGranted(PermissionTier.Irreversible) }
            compose.runOnIdle {
                app.doorCommand(AppRuntime.DoorAction.Unlock)
                app.doorCommand(AppRuntime.DoorAction.Unlock)
            }
            awaitSnack(app, "写法 UNLOCK 有效，已记住", "结果=成功")
            assertEquals("默认那套 + 备选那套，各一次", 2, partner.sent.size)
            assertTrue(partner.sent[0], partner.sent[0].contains("\"instruction\":\"UNLOCKDOOR\""))
            assertTrue(partner.sent[1], partner.sent[1].contains("\"instruction\":\"UNLOCK\""))
            compose.runOnIdle {
                assertTrue(
                    "「上次成功」要亮在卡上",
                    (app.doorLastSuccess.value.orEmpty()).contains("解锁 UNLOCK"),
                )
            }
            app.release()

            // 成功锁死要落盘：重启后直接用赢的那套，不再两套都发
            val reopened = app(partner)
            try {
                compose.runOnIdle { assertEquals("UNLOCK", reopened.unlockDoorWire.value.wire) }
                compose.runOnIdle {
                    reopened.doorCommand(AppRuntime.DoorAction.Unlock)
                    reopened.doorCommand(AppRuntime.DoorAction.Unlock)
                }
                awaitSnack(reopened, "结果=成功")
                assertEquals("锁死后的写法一发即中", 3, partner.sent.size)
            } finally {
                reopened.release()
            }
        } finally {
            app.release()
        }
    }

    private fun awaitSnack(app: AppRuntime, vararg expected: String) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(6)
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
        canvas.drawColor(android.graphics.Color.rgb(16, 18, 22))
        root.draw(canvas)
        val px = IntArray(bmp.width * bmp.height)
        bmp.getPixels(px, 0, bmp.width, 0, 0, bmp.width, bmp.height)
        val f = File(outDir, "$name.png")
        writePng(f, bmp.width, bmp.height, px)
        assertTrue("PNG 没写出来：$f", f.length() > 1000)
        println("[shot] ${f.canonicalPath} ${bmp.width}x${bmp.height} ${f.length()}B")
    }
}

private fun stubResponse(request: Request, body: String) = Response.Builder()
    .request(request)
    .protocol(Protocol.HTTP_1_1)
    .code(200)
    .message("stub")
    .body(body.toResponseBody("application/json".toMediaType()))
    .build()
