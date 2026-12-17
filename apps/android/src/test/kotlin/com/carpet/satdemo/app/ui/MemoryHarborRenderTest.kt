package com.carpet.satdemo.app.ui

import android.app.Application
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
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
import com.carpet.satdemo.core.memory.MemoryEgress
import com.carpet.satdemo.core.memory.MemoryKind
import com.carpet.satdemo.core.memory.ProfileExtractor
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

    /**
     * 真机里所有卡片都挂在 HomeShell 的 verticalScroll 里；这里同样包一层，
     * 否则全量原文一多，底部的「清空所有对话与记忆」会被挤出定高屏幕、bounds 变成 (0,0,0,0)，
     * performClick 就点了个空 —— 那是测试夹具的错，不是界面的错。
     */
    private fun mountPrivacy(app: AppRuntime) {
        compose.setContent {
            CarpetTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    PrivacyCard(CardScope(app, app.status.value))
                }
            }
        }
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
            compose.onNodeWithText("清空所有对话与记忆").performScrollTo().performClick()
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

    // ── 批 B：家底页上的画像（实拍这一屏，不是把 core 的形状再测一遍）──────────────────
    //
    // 契约说 L3「看得见、删得掉、恒不上行」。看得见的是**这一屏**，所以每条都从真 AppRuntime
    // + 真 Room + 真 prefs 走，再看 semantics 树里到底有没有那行字。

    /**
     * 同一个 Robolectric 沙箱里 [com.carpet.satdemo.app.MemoryDatabase] 是**进程单例**：
     * 上一条用例写进 memory.db 的画像，下一条睁开眼就在。批 B 的断言数的是条数，
     * 所以每条先走一遍真清空（顺带把上行开关拨回默认档），别把上一次的残留当本次的前置条件。
     */
    private fun cleanSlate(app: AppRuntime) {
        SummaryCompressor.L2_KINDS.forEach { app.setMemoryEgress(it, false) }
        app.clearAllChatAndMemory()
        shadowOf(Looper.getMainLooper()).idle()
        compose.waitForIdle()
    }

    /** 九句闲聊 + 三句亲口声明（称呼 / 常去 / 忌口），刚好满十轮，摘要与画像一起长出来 */
    private val profileRounds = listOf(
        "嗯嗯", "对呀", "行吧", "好的", "是啊", "知道了", "没问题", "没问题呀", "好吧",
        "叫我王老板", "我常去怀柔农家院吃饭", "我不吃香菜",
    )

    /** 数这一屏上的开关（Switch 会带 ToggleableState）：画像段若长出开关，这个数就会比 L2 段多 */
    /**
     * 家底页里第 i 行画像是哪条：界面按**域分组**（车→家→生活）排，组内跟库里的写入序。
     * createdAtMs 同毫秒时由 id 决定次序，所以测试不能按内容猜"第一条"，按同一套排序算出下标。
     */
    private fun rowIndex(app: AppRuntime, content: String): Int {
        val shown = listOf(com.carpet.satdemo.core.ai.Domain.CAR, com.carpet.satdemo.core.ai.Domain.HOME, com.carpet.satdemo.core.ai.Domain.LIFE)
            .flatMap { d -> app.memoryProfiles.value.filter { com.carpet.satdemo.core.ai.Domain.ofProfileKind(it.kind) == d } }
        val i = shown.indexOfFirst { it.content == content }
        assertTrue("家底页里没有这条画像「$content」（现有 ${shown.map { it.content }}）", i >= 0)
        return i
    }

    private fun switches() = compose.onAllNodes(
        SemanticsMatcher("带 ToggleableState 的节点") { n ->
            n.config.any { it.key == SemanticsProperties.ToggleableState }
        },
    ).fetchSemanticsNodes().size

    @Test
    @Config(qualifiers = "w411dp-h2600dp-xxhdpi")
    fun `画像按域分组列在家底页，一条一项，车牌只剩掩码`() {
        val app = AppRuntime(ctx)
        try {
            cleanSlate(app)
            chatRounds(app, profileRounds)
            oneRound(app, "我车牌沪A12345，习惯停在万象城", "hp1")
            mountPrivacy(app)
            shown("画像条目 4 条 · 逐条可删可改 · 恒不上行（不离开这台手机）")
            shown("车域")
            shown("生活域")
            shown("王老板")
            shown("怀柔农家院")
            shown("不吃香菜")
            shown("常停在万象城")
            assertTrue(
                "家底页把明文车牌念出来了",
                compose.onAllNodesWithText("沪A12345", substring = true).fetchSemanticsNodes().isEmpty(),
            )
            assertEquals(4, app.memoryProfiles.value.size)
            // 掩码形态留在条目里给人核对（点开「看来源」那一格念），明文一个字符都不落
            val car = app.memoryProfiles.value.first { it.content == "常停在万象城" }
            assertTrue("车牌没按 §5.2 掩码 → ${app.memoryProfileHint(car)}", app.memoryProfileHint(car).contains("沪A·****5"))
        } finally {
            app.release()
        }
    }

    @Test
    @Config(qualifiers = "w411dp-h2600dp-xxhdpi")
    fun `点开一条：来源念车主自己那句话，没定位就说没存位置`() {
        val app = AppRuntime(ctx)
        try {
            cleanSlate(app)
            chatRounds(app, profileRounds)
            mountPrivacy(app)
            compose.onAllNodesWithText("来源")[rowIndex(app, "王老板")].performClick()
            compose.waitForIdle()
            shownPart("说过：「叫我王老板」")
            shownPart("存本机 · 恒不上行")
            val place = app.memoryProfiles.value.first { it.content == "怀柔农家院" }
            assertTrue(
                "没定位时该说「只存名字，没存位置」，不许摆个坐标冒充 GPS → ${app.memoryProfileHint(place)}",
                app.memoryProfileHint(place).contains("只存名字，没存位置"),
            )
        } finally {
            app.release()
        }
    }

    @Test
    @Config(qualifiers = "w411dp-h2600dp-xxhdpi")
    fun `点删当场少一条，同一批旧句子不会把它捞回来`() {
        val app = AppRuntime(ctx)
        try {
            cleanSlate(app)
            chatRounds(app, profileRounds)
            val before = app.memoryProfiles.value.size
            mountPrivacy(app)
            compose.onAllNodesWithText("删").onFirst().performClick()
            compose.waitForIdle()
            assertEquals("删一条就该少一条", before - 1, app.memoryProfiles.value.size)
            assertFalse("库里没真删", app.memoryProfiles.value.any { it.content == "王老板" })
            // 时间线又动一次（App 每次重喂整条窗口）：扫过的轮不许回头重扫
            oneRound(app, "行", "hp2")
            assertEquals("删掉的画像被同一批旧句子重新抽回来了", before - 1, app.memoryProfiles.value.size)
            assertEquals(2, com.carpet.satdemo.app.RoomMemoryStore(ctx).profileCount())
        } finally {
            app.release()
        }
    }

    @Test
    @Config(qualifiers = "w411dp-h2600dp-xxhdpi")
    fun `改值：合法的新值当场换上，粘进密钥就当场拒收原条目不动`() {
        val app = AppRuntime(ctx)
        try {
            cleanSlate(app)
            chatRounds(app, profileRounds)
            mountPrivacy(app)
            compose.onAllNodesWithText("改")[rowIndex(app, "王老板")].performClick()
            compose.waitForIdle()
            shownPart("改这一条")          // 就地编辑：这一行的输入槽摊开在原位，不弹模态
            compose.onNode(hasSetTextAction()).performTextClearance()
            compose.onNode(hasSetTextAction()).performTextInput("王总")
            compose.waitForIdle()
            compose.onNodeWithText("保存").performClick()
            compose.waitForIdle()
            shown("王总")
            assertEquals("改值＝取代旧条目，不该在库里多留一行", 3, app.memoryProfiles.value.size)
            assertTrue(
                "新条目没标取代谁",
                app.memoryProfiles.value.any { it.content == "王总" && it.supersedes != null },
            )

            // 红线：把密钥粘进编辑框 → 当场说"没过红线"，原条目一个字没动
            compose.onAllNodesWithText("改")[rowIndex(app, "王总")].performClick()
            compose.waitForIdle()
            compose.onNode(hasSetTextAction()).performTextClearance()
            compose.onNode(hasSetTextAction()).performTextInput("王总 sk-abcdefghijklmnop1234")
            compose.waitForIdle()
            compose.onNodeWithText("保存").performClick()
            compose.waitForIdle()
            shown("这串内容没过记忆红线（凭据 / 健康数值 / 精确位置），原条目没改")
            assertEquals("红线拒收后库里的行数变了", 3, app.memoryProfiles.value.size)
            assertFalse("被拒收的明文密钥落进了画像", app.memoryProfiles.value.any { it.content.contains("sk-") })
        } finally {
            app.release()
        }
    }

    @Test
    @Config(qualifiers = "w411dp-h2600dp-xxhdpi")
    fun `画像段一枚开关都不给，四类全开时附录里也没有画像`() {
        val app = AppRuntime(ctx)
        try {
            cleanSlate(app)
            // 同一份 composition：先数没画像时的开关，再让画像长出来重数（setContent 只能一次）
            mountPrivacy(app)
            assertEquals("前置条件：这时还没有画像", 0, app.memoryProfiles.value.size)
            val bare = switches()          // 只有 L2 那四枚
            chatRounds(app, profileRounds)
            assertEquals("画像是恒不上行的一层，这一段不该长出开关", bare, switches())
            assertTrue("画像该出现在家底页", app.memoryProfiles.value.isNotEmpty())
            assertEquals("默认档：L2 也不该有一个字上行", "", app.memoryAppendixNow())
            SummaryCompressor.L2_KINDS.forEach { app.setMemoryEgress(it, true) }
            shadowOf(Looper.getMainLooper()).idle()
            compose.waitForIdle()
            val allOn = app.memoryAppendixNow()
            assertTrue("四类全开时摘要该上行，否则这条回归没测到东西：$allOn", allOn.contains("王老板"))
            app.memoryProfiles.value.forEach { e ->
                assertEquals("画像条目 ${e.content} 的出网档位不是 NEVER", MemoryEgress.NEVER, e.egress)
            }
            // 附录的字面只跟着 L2 摘要走：库里再多一条画像，上行的那一段一个字都不变。
            // （不按"内容是否撞词"判 —— 同几句话本来就同时是摘要要点与画像条目，撞词不算泄漏）
            val extra = ProfileExtractor.entry(
                ProfileExtractor.ProfileFact(MemoryKind.REMINDER_PREF, "画像专用串·每天 07:30 带钥匙", "hp9"),
                2_000L,
            ) ?: throw AssertionError("画像专用串没生成信封")
            com.carpet.satdemo.app.RoomMemoryStore(ctx).putProfile(extra)
            assertEquals("多一条画像，上行附录的字面就变了（L3 混进了上行的口子）", allOn, app.memoryAppendixNow())
            assertFalse("上行附录里出现了画像专用串", app.memoryAppendixNow().contains("画像专用串"))
        } finally {
            app.release()
        }
    }

    @Test
    @Config(qualifiers = "w411dp-h2600dp-xxhdpi")
    fun `清空所有对话把画像一起收掉（A-1 级联覆盖三层）`() {
        val app = AppRuntime(ctx)
        try {
            cleanSlate(app)
            chatRounds(app, profileRounds)
            assertTrue("前置条件：家底页得有画像", app.memoryProfiles.value.isNotEmpty())
            mountPrivacy(app)
            compose.onNodeWithText("清空所有对话与记忆").performScrollTo().performClick()
            compose.waitForIdle()
            compose.onNodeWithText("确认清空").performClick()
            compose.waitForIdle()
            assertEquals("「清空所有对话」漏了 L3", 0, app.memoryProfiles.value.size)
            assertNull(app.memorySummary.value)
            assertTrue(app.chat.value.isEmpty())
            assertEquals("", app.memoryAppendixNow())
            assertEquals(0, com.carpet.satdemo.app.RoomMemoryStore(ctx).profileCount())
        } finally {
            app.release()
        }
    }

    // ── owner 12-17 全量原文第一批：家底页可见 / 删得掉 / speaker 只是标注 ──────────────

    @Test
    @Config(qualifiers = "w411dp-h2600dp-xxhdpi")
    fun `每一轮原文落进家底页，可单条删可一键全清，speaker 只是标注`() {
        val app = AppRuntime(ctx)
        try {
            cleanSlate(app)
            // 走真 DialogBridge：每落一轮 onCommit 把原文写进 memory_turn（不是手工塞库）
            chatRounds(app, listOf("今天天气不错", "车牌是沪A12345"))
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue("全量原文没落库（应该 2 轮）", app.memoryFullTurnCount >= 2)
            // 车牌原值不进原文库，只剩掩码或占位
            val raw = com.carpet.satdemo.app.RoomMemoryStore(ctx).fullTurns().joinToString("\n") { it.question }
            assertFalse("车牌原值进了 memory_turn", raw.contains("沪A12345"))

            mountPrivacy(app)
            shownPart("逐轮原文 · 只沉在本机，不自动删")
            shown("删这轮")
            shownPart("一键清空逐轮原文")

            // speaker 手动开关：切到 child，只改标注不动上行
            app.setSpeakerOverride(com.carpet.satdemo.core.memory.Speaker.child)
            shadowOf(Looper.getMainLooper()).idle()
            oneRound(app, "小朋友在说话", "kidspk1")
            shadowOf(Looper.getMainLooper()).idle()
            val tagged = app.memoryFullTurns.value.firstOrNull { it.turnId == "kidspk1" }
            assertEquals("speaker 手动开关没写进标签", com.carpet.satdemo.core.memory.Speaker.child, tagged?.speaker)

            // 单条删
            val before = app.memoryFullTurnCount
            val one = app.memoryFullTurns.value.first().turnId
            app.deleteMemoryFullTurn(one)
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals("单条删没生效", before - 1, app.memoryFullTurnCount)

            // 一键全清（只清原文层）
            app.clearMemoryFullTurns()
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals("一键全清没清干净", 0, app.memoryFullTurnCount)
            app.setSpeakerOverride(null)
        } finally {
            app.release()
        }
    }

    private fun assertNotNullish(e: Any?) =
        assertTrue("摘要没压出来（十轮触发没生效）：$e", e != null)
}
