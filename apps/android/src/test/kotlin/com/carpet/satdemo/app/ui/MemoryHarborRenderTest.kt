package com.carpet.satdemo.app.ui

import android.app.Application
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.carpet.satdemo.app.AppRuntime
import com.carpet.satdemo.core.ai.AiGateway
import com.carpet.satdemo.core.ai.DialogBridge
import com.carpet.satdemo.core.ai.Lane
import com.carpet.satdemo.core.ai.ReplySource
import com.carpet.satdemo.core.ai.Turn
import com.carpet.satdemo.core.ai.TurnFrom
import com.carpet.satdemo.core.ai.TurnScene
import com.carpet.satdemo.core.memory.MemoryKind
import com.carpet.satdemo.core.memory.SummaryCompressor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 批 A 的**界面兑现**：家底页那一节 + A-1 的清空级联。
 *
 * 契约里"看得见、删得掉、默认不上行"这三条，光有 core 的单测不算数 ——
 * 用户看到的是这一屏。所以这里全部从**真 AppRuntime + 真 Room + 真 prefs** 走：
 * ① 首帧四类开关都是关（默认 0 上行，owner 12-13 定案 4）；
 * ② 点开一类，prefs 里就有它，再点回来就没了；
 * ③ 「清空所有对话与记忆」要真的把台账、摘要、模型上下文三层一起收掉（A-1）。
 *
 * 纪律（同 `PageAuditRenderTest`）：**不走 [AppRuntime.askAi]**。BuildConfig 把真 token 烧进测试构建，
 * 一句 ask 就是一回真请求（烧积分、挂十几秒），十句就是十分钟；而且 ask 在「思考中」时静默取消，
 * 连着发十句只会留下一轮。所以这里反射取真 [DialogBridge]，把轮次落进**那条真时间线**：
 * 摘要仍由 AppRuntime 的订阅压出来，落的是真 memory.db，界面读的是真 StateFlow —— 换掉的只有网络。
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MemoryHarborRenderTest {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val ctx: Application get() = ApplicationProvider.getApplicationContext()

    private fun bridge(app: AppRuntime): DialogBridge =
        AppRuntime::class.java.getDeclaredField("dialog").apply { isAccessible = true }.get(app) as DialogBridge

    private fun mountPrivacy(app: AppRuntime) {
        compose.setContent { CarpetTheme { PrivacyCard(CardScope(app, app.status.value)) } }
        compose.waitForIdle()
    }

    /**
     * 卡上"有这一串字"。**不用 assertExists** —— 有摘要之后「忌口/口味」这类文案会在
     * 开关标题和要点正文里各出现一次，assertExists 判的是"恰好一个"，会误红。
     */
    private fun shown(text: String) = assertTrue(
        "卡上找不到「$text」（当前命中 ${compose.onAllNodesWithText(text).fetchSemanticsNodes().size} 个）",
        compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty(),
    )

    /** 攒够一轮十问（Me/Ai 同 turnId，去重键是 id+from），然后让主线程把那次的 collect 跑完 */
    private fun chatRounds(app: AppRuntime, texts: List<String>) {
        val b = bridge(app)
        texts.forEachIndexed { i, t ->
            val id = "mh${i + 1}"
            b.log.append(Turn(TurnFrom.Me, t, ReplySource.LocalRule, turnId = id))
            b.log.append(Turn(TurnFrom.Ai, "好的", ReplySource.LocalRule, turnId = id))
        }
        shadowOf(Looper.getMainLooper()).idle()
        compose.waitForIdle()
    }

    private val tenRounds = listOf(
        "嗯嗯", "对呀", "行吧", "好的", "是啊", "知道了", "没问题",
        "叫我王老板", "我常去怀柔农家院吃饭", "我不吃香菜",
    )

    @Test
    @Config(qualifiers = "w411dp-h2600dp-xxhdpi")
    fun `家底页在隐私中心里，四类默认全关`() {
        val app = AppRuntime(ctx)
        try {
            mountPrivacy(app)
            shown("它记得你这些")
            SummaryCompressor.L2_KINDS.forEach {
                shown(SummaryCompressor.label(it))
                assertFalse("批 A 默认档：一类都不上行", app.isMemoryEgressOn(it))
            }
            shown("清空所有对话与记忆")
        } finally {
            app.release()
        }
    }

    @Test
    @Config(qualifiers = "w411dp-h2600dp-xxhdpi")
    fun `压出摘要后逐条列在卡上，点开一类才上行`() {
        val app = AppRuntime(ctx)
        try {
            chatRounds(app, tenRounds)
            assertNotNullish(app.memorySummary.value)
            mountPrivacy(app)
            shown("忌口/口味")
            shown("香菜")
            // 开关点了才进 prompt
            assertEquals("", app.memoryAppendixNow())
            app.setMemoryEgress(MemoryKind.TASTE, true)
            assertTrue(app.memoryAppendixNow(), app.memoryAppendixNow().contains("香菜"))
            assertFalse("没开的那一类不许跟着上去", app.memoryAppendixNow().contains("农家院"))
            // 落 prefs：重启之后还是开的（这一条决定"默认关"是不是只活在内存里）
            val saved = ctx.getSharedPreferences("demo", 0).getString("memory_egress_kinds", null)
            assertEquals("TASTE", saved)
        } finally {
            app.release()
        }
    }

    @Test
    @Config(qualifiers = "w411dp-h2600dp-xxhdpi")
    fun `A-1 清空所有对话把三层一起收掉`() {
        val app = AppRuntime(ctx)
        try {
            chatRounds(app, tenRounds)
            assertTrue("前置条件：台账里得有对话", app.chat.value.isNotEmpty())
            assertNotNullish(app.memorySummary.value)
            mountPrivacy(app)
            compose.onNodeWithText("清空所有对话与记忆").performClick()
            compose.waitForIdle()
            compose.onNodeWithText("确认清空").performClick()
            compose.waitForIdle()
            assertTrue("L1 台账没清干净", app.chat.value.isEmpty())
            assertNull("L2 摘要没清干净", app.memorySummary.value)
            assertEquals("", app.memoryAppendixNow())
        } finally {
            app.release()
        }
    }

    @Test
    @Config(qualifiers = "w411dp-h2600dp-xxhdpi")
    fun `新开话题只废摘要，记录保留（不跨窗）`() {
        val app = AppRuntime(ctx)
        try {
            chatRounds(app, tenRounds)
            val before = app.chat.value.size
            app.newChatTopic()
            compose.waitForIdle()
            assertNull("摘要跨了话题窗", app.memorySummary.value)
            assertTrue("「新开话题」是把记录留住的，别顺手清了台账", app.chat.value.size > before)
        } finally {
            app.release()
        }
    }

    /** 把网关那条**真在用的**滞回道拨到某一档（批 0 的域行与红线①都读它，界面不自己猜） */
    private fun holdLane(app: AppRuntime, scene: TurnScene?) {
        val gw = AppRuntime::class.java.getDeclaredField("ai").apply { isAccessible = true }.get(app) as AiGateway
        AiGateway::class.java.getDeclaredField("heldLane").apply { isAccessible = true }
            .set(gw, scene?.let { Lane(it, 0) })
    }

    /** 唯一 turnId 的一轮。StateFlow 只在**真有新轮次**时发，撞 id 就不触发 chatLane 重算 */
    private fun oneRound(app: AppRuntime, text: String, id: String) {
        val b = bridge(app)
        b.log.append(Turn(TurnFrom.Me, text, ReplySource.LocalRule, turnId = id))
        b.log.append(Turn(TurnFrom.Ai, "好的", ReplySource.LocalRule, turnId = id))
        shadowOf(Looper.getMainLooper()).idle()
        compose.waitForIdle()
    }

    private fun mountAvatar(app: AppRuntime) {
        compose.setContent { CarpetTheme { AvatarCard(CardScope(app, app.status.value)) } }
        compose.waitForIdle()
    }

    /** 动态文案（带域名的那一行）按子串判 */
    private fun shownPart(text: String) = assertTrue(
        "卡上找不到含「$text」的一行（当前命中 ${compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().size} 个）",
        compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty(),
    )

    @Test
    @Config(qualifiers = "w411dp-h2600dp-xxhdpi")
    fun `红线1 滞回到亲子道时四类全开也不上行`() {
        val app = AppRuntime(ctx)
        try {
            chatRounds(app, tenRounds)
            app.setMemoryEgress(MemoryKind.TASTE, true)
            assertTrue("前置条件：生活域里点了开关就该上行 → ${app.memoryAppendixNow()}", app.memoryAppendixNow().contains("香菜"))
            holdLane(app, TurnScene.family)
            oneRound(app, "再讲一个小羊的故事", "kid1")
            assertEquals("分身卡那行读的就是这条滞回道", TurnScene.family, app.chatLane.value)
            assertTrue(app.memoryEgressHeldByKids())
            assertEquals("儿童域在听，一个字都不许上行", "", app.memoryAppendixNow())
            assertNotNullish(app.memorySummary.value)
            mountAvatar(app)
            shownPart("孩子在听这一窗")
            // 道回生活域：开关还开着，上行照旧 —— 红线说的是"那一窗不带"，不是"从此不再带"
            holdLane(app, TurnScene.assistant)
            oneRound(app, "行", "back1")
            assertFalse(app.memoryEgressHeldByKids())
            assertTrue(app.memoryAppendixNow().contains("香菜"))
        } finally {
            app.release()
        }
    }

    private fun assertNotNullish(e: Any?) =
        assertTrue("摘要没压出来（十轮触发没生效）：$e", e != null)
}
