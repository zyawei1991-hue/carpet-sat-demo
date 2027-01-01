package com.carpet.satdemo.app.ui

import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.carpet.satdemo.app.AppRuntime
import com.carpet.satdemo.core.ai.ReplySource
import com.carpet.satdemo.core.ai.Turn
import com.carpet.satdemo.core.ai.TurnFrom
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 「导航到这里」直达按钮（owner 12-23 拍板，台账 reczz28qzcsxRffI）。
 *
 * 钉四件事：
 * ① 地点名抽取纯函数只从回答已有文字取词，天气/泛称不产地点（不猜坐标、不重演 12-08 B4b）；
 * ② 卡上两颗动作，点击「导航到这里」复用 openAmapNav 的输入提示+本市优先，先给查址回执再给落点回执；
 * ③ 无 amap.key 时按钮置灰且不发请求，卡面明说「地图没配置」；
 * ④ 只动 BubblePlaceCard，Bubble 的来源状态栏保持原样。
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w384dp-h836dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class BubblePlaceNavTest {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val story = "附近哪里能换轮胎？推荐去「米其林轮胎店（文一西路 88 号）」，离你大约 1.2 公里。"

    private val tipsOk = """{"status":"1","infocode":"10000","tips":[
        {"name":"米其林轮胎店","district":"杭州市","address":"文一西路88号","location":"120.130000,30.290000","adcode":"330100"}
    ]}"""

    private val tipsEmpty = """{"status":"1","infocode":"10000","tips":[]}"""

    private fun app(fetcher: ((String) -> String)? = null, key: String = "test-key") =
        AppRuntime(ApplicationProvider.getApplicationContext(), amapKey = key, amapAndroidKey = "", routeFetcher = fetcher)

    private fun AppRuntime.settle() {
        repeat(200) {
            shadowOf(Looper.getMainLooper()).runToEndOfTasks()
            if (routePlan.value !is AppRuntime.RoutePlan.Planning) return
            Thread.sleep(10)
        }
        shadowOf(Looper.getMainLooper()).runToEndOfTasks()
    }

    private fun mount(app: AppRuntime, answer: String) {
        compose.setContent { CarpetTheme { BubblePlaceCard(app, answer) } }
        compose.waitForIdle()
    }

    @Test
    fun `地点名抽取纯函数_引号括号与句式各取一处_天气与泛称不产地点`() {
        assertEquals("米其林轮胎店", BubbleCard.extractPlace(story))
        assertEquals("小王修车店", BubbleCard.extractPlace("附近有「小王修车店」可以补胎"))
        assertEquals("城西充电站", BubbleCard.extractPlace("推荐去城西充电站（文一西路 100 号）充电"))
        assertEquals("文一西路88号", BubbleCard.extractPlace("去文一西路88号就能换胎"))
        // 天气类仍进「和位置有关」气泡挂卡（既有 isPlaceLike 口径），但抽不出地点名 → 不显示导航按钮
        assertTrue(BubbleCard.isPlaceLike("今天天气不错，温度 22 度，下午可能下雨"))
        assertEquals(null, BubbleCard.extractPlace("今天天气不错，温度 22 度，下午可能下雨"))
        assertEquals(null, BubbleCard.extractPlace("温度 18 度，附近气温比昨天低"))
        assertEquals(null, BubbleCard.extractPlace("附近哪里能换轮胎？先打开地图自己挑一家"))
    }

    @Test
    fun `两颗动作_点击导航到这里给查址与落点回执_不说已到达`() {
        val urls = mutableListOf<String>()
        val routeOk = """{"status":"1","infocode":"10000","route":{"paths":[{
            "distance":"3000","duration":"480","strategy":"10","restriction":"0","toll_distance":"0",
            "steps":[{"instruction":"沿文一西路行驶","road":"文一西路","distance":"3000",
                      "action":"右转","assistant_action":"到达目的地",
                      "polyline":"120.155100,30.274100;120.130000,30.290000"}]}]}}"""
        val a = app(fetcher = { url ->
            urls += url
            if (url.contains("inputtips")) tipsOk else routeOk
        })
        try {
            a.runtime.onFix(30.2741, 120.1551, com.carpet.satdemo.core.protocol.GnssSource.phone, 1.2, 0.5)
            mount(a, story)
            compose.onNodeWithText("去地图").assertExists()
            compose.onNodeWithText("导航到这里").performClick()
            // 查址回执先行；落点/失败回执由 openAmapNav → say 覆盖，不得冒充「已到达」
            assertTrue(a.snack.value.orEmpty().contains("在查「米其林轮胎店」的位置"))
            a.settle()
            compose.waitForIdle()
            val kwUrl = urls.firstOrNull { it.contains("inputtips") } ?: error("没发出输入提示请求")
            val kw = java.net.URLDecoder.decode(kwUrl.substringAfter("keywords=").substringBefore("&"), "UTF-8")
            assertEquals("米其林轮胎店", kw)
            val amapReceipt = a.amapNav.value.orEmpty()
            assertTrue("高德拉起回执应说明结果：$amapReceipt",
                amapReceipt.contains("已交给") || amapReceipt.contains("没人接导航链接") || amapReceipt.contains("发出去那一下失败了"))
            // 瞬时反馈的最终一行也是事实（例如屏没连上画不了图），不许出现「已到达/对方收到/导航成功」
            val snack = a.snack.value.orEmpty()
            assertFalse(snack.contains("已到达"))
            assertFalse(snack.contains("导航成功"))
            assertFalse(snack.contains("对方收到"))
        } finally {
            a.release()
        }
    }

    @Test
    fun `没找到地点时给可执行的失败回执_不编坐标`() {
        val urls = mutableListOf<String>()
        val a = app(fetcher = { url -> urls += url; tipsEmpty })
        try {
            mount(a, story)
            compose.onNodeWithText("导航到这里").performClick()
            a.settle()
            compose.waitForIdle()
            assertTrue(urls.size == 1)
            // routeFailed 的失败回执走 say()（瞬时 Snackbar）与 RoutePlan.Failed，不冒充「已拉起」
            assertTrue(a.snack.value.orEmpty().contains("没找到叫「米其林轮胎店」的地方"))
            val failed = a.routePlan.value as? AppRuntime.RoutePlan.Failed
            assertNotNull(failed)
            assertTrue(failed!!.line.contains("没找到叫「米其林轮胎店」的地方"))
        } finally {
            a.release()
        }
    }

    @Test
    fun `无amapkey时导航按钮置灰_地图没配置且不发请求`() {
        var called = 0
        val a = app(fetcher = { called++; tipsOk }, key = "")
        try {
            mount(a, story)
            compose.onNodeWithText("地图没配置").assertExists()
            compose.onNodeWithText("导航到这里").assertExists()
            compose.onNodeWithText("导航到这里").performClick()
            compose.waitForIdle()
            assertEquals(0, called)
            assertEquals(null, a.snack.value)
        } finally {
            a.release()
        }
    }

    @Test
    fun `天气类回答只留去地图_Bubble来源状态栏不受影响`() {
        val a = app()
        try {
            val answer = "今天天气不错，温度 22 度，下午可能下雨，出门记得带伞"
            val line = Turn(TurnFrom.Ai, answer, ReplySource.Model, turnId = "t-1")
            compose.setContent { CarpetTheme { Bubble(a, line, modelConfigured = true) } }
            compose.waitForIdle()
            compose.onNodeWithText(answer).assertExists()
            compose.onNodeWithText("去地图").assertExists()
            compose.onNodeWithText("AI 回答").assertExists()
            compose.onNodeWithText("导航到这里").assertDoesNotExist()
        } finally {
            a.release()
        }
    }
}
