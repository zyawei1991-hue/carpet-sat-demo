package com.carpet.satdemo.app

import android.app.Application
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.carpet.satdemo.core.ai.AiReply
import com.carpet.satdemo.core.ai.ChatTurn
import com.carpet.satdemo.core.ai.OpenAiCompatProvider
import com.carpet.satdemo.core.ai.PermissionTier
import com.carpet.satdemo.core.ai.Persona
import com.carpet.satdemo.core.ai.ReplySource
import com.carpet.satdemo.core.ai.Skill
import com.carpet.satdemo.core.ai.SkillRegistry
import com.carpet.satdemo.core.ai.SkillResult
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/**
 * AI 对话 B 方案第一批（owner 12-17 拍板 pos 903）的**界面侧兑现 + 装配判据**：
 *
 * ① 配置开关纯函数（[AiPrimaryChain]）：`ai.primary=direct` 才接主档，公开仓库空串落回现行为；
 * ② 假 SSE 注入：把一个真 [OpenAiCompatProvider] 的传输那一跳换成假 SSE 流，注进 [AppRuntime] 的
 *    [AppRuntime] 主档口子 —— 验的是"SSE → 按句切 → 逐句回调"这条**真链路**，core 零改、零真出网；
 * ③ 首句打点：首句超 1500ms（测试里缩短成 40ms 免得等）触发本机先答、首句一到就不抢嘴 —— 这条
 *    本体在 core 的 GatewayLocalFirstTest 称过，这里从**装配好的主档 provider** 再走一遍，确保
 *    装配没把流式能力换丢（注的可是真 provider，不是 canned 假源）。
 */
@RunWith(RobolectricTestRunner::class)
class AiPrimaryChainTest {

    private val ctx: Application get() = ApplicationProvider.getApplicationContext()

    // ── ① 配置开关 ───────────────────────────────────────────────────────────────────

    @Test
    fun `公开仓库空配置落回现行为 direct 这一档不构造`() {
        assertFalse(AiPrimaryChain.directEnabled(""))
        assertFalse(AiPrimaryChain.directEnabled("   "))
        assertFalse(AiPrimaryChain.directEnabled("coze"))
        // 空 / 非 direct → 主档返回 null，AppRuntime 原样走 1.29.76 的扣子→maomao 链
        assertNull(AiPrimaryChain.primaryOrNull("", "", "sk-x"))
        assertNull(AiPrimaryChain.primaryOrNull("coze", "qwen-flash", "sk-x"))
    }

    @Test
    fun `direct 忽略大小写和首尾空白 模型留空退 flash 档`() {
        assertTrue(AiPrimaryChain.directEnabled("direct"))
        assertTrue(AiPrimaryChain.directEnabled("  DiReCt  "))
        val ep = AiPrimaryChain.primaryOrNull("  DiReCt ", "", "sk-test")!!
        assertEquals(AiPrimaryChain.DIRECT_BASE_URL, ep.baseUrl)
        assertEquals("qwen-flash", ep.model)
        assertEquals("sk-test", ep.apiKey)
        assertTrue("三项非空才算配好", ep.configured)
        assertTrue("纯文本问答关思考", ep.disableThinking)
    }

    @Test
    fun `ai_model 显式给值时用给定档 不再默认 flash`() {
        val ep = AiPrimaryChain.primaryOrNull("direct", " qwen-plus ", "sk-test")!!
        assertEquals("qwen-plus", ep.model)
        assertEquals("https://dashscope.aliyuncs.com/compatible-mode/v1/chat/completions", ep.chatUrl)
    }

    // ── ①b 缺口1：界面真源判据（半配置不得虚报 dashscope） ───────────────────────────

    @Test
    fun `半配置端点在但 provider 不 live 界面不虚报直连主档`() {
        // 半配置：ai.primary=direct → 端点对象在；但 dashscope key 空 → configured/live=false
        val half = AiPrimaryChain.primaryOrNull("direct", "", "")!!
        assertFalse("key 空 → 端点未配好", half.configured)
        assertFalse("端点在但 live=false → 不许报 dashscope", AiPrimaryChain.reportDirect(half, false))
        // 真接上：端点在 且 live → 报
        val full = AiPrimaryChain.primaryOrNull("direct", "", "sk-test")!!
        assertTrue("端点在且 live → 才报 dashscope", AiPrimaryChain.reportDirect(full, true))
    }

    @Test
    fun `真源如实回退 端点缺失时即使 live 也不报且用 coze 或 maomao 兜底`() {
        // 注入 live 的 provider 桩但端点为 null（测试/半装配场景）：只判 live 会虚报、取端点会 NPE
        assertFalse("端点为 null 即便 live=true 也不报", AiPrimaryChain.reportDirect(null, true))
        assertFalse("都没接 → 不报", AiPrimaryChain.reportDirect(null, false))
        // 未开 direct：primaryOrNull 返回 null → 界面落回 1.29.76 现行为
        assertNull(AiPrimaryChain.primaryOrNull("coze", "qwen-flash", "sk-x"))
    }

    // ── ② 假 SSE 注入：SSE → 按句切 → 逐句回调 ────────────────────────────────────────

    private fun chunk(content: String) =
        "data: {\"choices\":[{\"delta\":{\"content\":\"$content\"}}]}"

    @Test
    fun `假 SSE 注入直连主档 跨块按句交 请求带 stream 开关 零真出网`() = runBlocking {
        val lines = listOf(
            """data: {"choices":[{"delta":{"role":"assistant","content":null}}]}""",
            chunk("今天天气"),
            chunk("不错。建议"),
            chunk("出行！"),
            "data: [DONE]",
            chunk("DONE 之后不算"),
        )
        val seen = mutableListOf<String>()
        var sentBody = ""
        var sentUrl = ""
        // 真 provider，只换传输那一跳：验的就是 core 现成的 completeStream + SentenceSplitter
        val provider = OpenAiCompatProvider(
            AiPrimaryChain.directEndpoint("", "sk-test"),
            transportStream = { url, body, _, onLine ->
                sentUrl = url
                sentBody = body
                lines.forEach(onLine)
            },
        )
        val out = provider.completeStream("事实", emptyList(), "天气怎么样", onSentence = { seen += it })
        assertEquals("今天天气不错。建议出行！", out)
        assertEquals(listOf("今天天气不错。", "建议出行！"), seen)
        assertTrue(sentBody.contains("\"stream\":true"))
        assertTrue(sentBody.contains("\"model\":\"qwen-flash\""))
        assertTrue(sentUrl.startsWith(AiPrimaryChain.DIRECT_BASE_URL))
    }

    @Test
    fun `直连主档注进 AppRuntime 后装配真的走它 自检也问它`() {
        val fake = CountingDirectProvider()
        val app = AppRuntime(ctx, directProviderOverride = fake)
        try {
            assertTrue("注了直连主档就该报已接上", app.directConfigured)
            app.probeModel(quiet = true)
            // scope 跑在 Dispatchers.Main：普通 Robolectric 用例得手动 drain 主 looper，
            // 光 Thread.sleep 不会把 probeModel 里 scope.launch 的那段协程排进去（Compose 用例靠 waitForIdle）。
            val deadline = System.currentTimeMillis() + 3_000
            while (fake.calls.isEmpty() && System.currentTimeMillis() < deadline) {
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(20)
            }
            assertTrue("自检该问直连主档，实际 ${fake.calls}", fake.calls.contains("只回两个字：在。"))
        } finally {
            app.release()
        }
    }

    /** 带调用记录的直连主档桩：证明 AppRuntime 的 activeProvider 真的选了它 */
    private class CountingDirectProvider : com.carpet.satdemo.core.ai.AiProvider {
        override val label = "直连主档桩"
        override val live = true
        val calls = java.util.Collections.synchronizedList(mutableListOf<String>())
        override suspend fun complete(
            facts: String, history: List<ChatTurn>, question: String, persona: Persona,
        ): String {
            calls += question
            return "在。"
        }
    }

    // ── ③ 首句打点 / 先答：从装配好的直连主档走，不让装配把流式能力换丢 ──────────────────

    /** 一条带本机话术的桩技能：先答那句就靠它，和 core 的 GatewayLocalFirstTest 同一形状 */
    private val firstAnswerSkills = SkillRegistry(
        listOf(
            Skill(
                id = "s",
                title = "桩技能",
                keywords = listOf("链路"),
                needs = PermissionTier.ReadLocal,
            ) { SkillResult(skillId = "s", intent = "i", fields = emptyMap(), line = "本机：终端在线。") },
        ),
    )

    private fun directProvider(firstLineDelayMs: Long, line: String) = OpenAiCompatProvider(
        AiPrimaryChain.directEndpoint("", "sk-test"),
        transportStream = { _, _, _, onLine ->
            // 真实时序：网络往返在 IO 调度上异步到达——用 runBlocking/IO 线程 sleep 模拟，
            // 不能在调用协程内同步吐（同步吐会先于先答闸的挂起点，用例时序失真）。
            Thread { 
                Thread.sleep(firstLineDelayMs)
                onLine(chunk(line))
                onLine("data: [DONE]")
            }.apply { start(); join() }
        },
    )

    @Test
    fun `直连主档首句按时到 本机那句不插嘴 且逐句回调点亮`() = runBlocking {
        val seen = mutableListOf<String>()
        val early = mutableListOf<AiReply>()
        // 首块立刻到 → 先答闸（1000ms，确定性时序：模型 0ms 立即吐句，闸远在后；
        // 闸给足余量防全量高压跑时调度抖动吃掉 300ms 造成误报）到期前主档已经吐句，
        // spokeAny 已置位，本机话术不插嘴
        val gw = com.carpet.satdemo.core.ai.AiGateway(
            skills = firstAnswerSkills, provider = directProvider(0, "模型在线。"), localFirstMs = 1000,
        )
        val reply = gw.ask(
            "链路怎么样", com.carpet.satdemo.core.ai.SkillContext(),
            onSentence = { seen += it }, onLocalFirst = { early += it },
        )
        assertTrue("主档答上了：${reply.text}", reply.text.contains("模型在线"))
        assertTrue("首句到了，本机话术不该插嘴：$early", early.isEmpty())
        assertEquals(listOf("模型在线。"), seen)
    }

    @Test
    fun `直连主档首句磨蹭 超阈值先答 模型回来再补不双嘴`() = runBlocking {
        val early = mutableListOf<AiReply>()
        // 传输那一跳拖过先答闸（真 provider，只是网络上慢）—— 验首句打点这条链
        val gw = com.carpet.satdemo.core.ai.AiGateway(
            skills = firstAnswerSkills, provider = directProvider(120, "模型慢半拍答。"), localFirstMs = 20,
        )
        val reply = gw.ask("链路怎么样", com.carpet.satdemo.core.ai.SkillContext(), onLocalFirst = { early += it })
        assertEquals("到点该先答 1 句：$early", 1, early.size)
        assertEquals("本机：终端在线。", early[0].text)
        assertEquals(ReplySource.LocalRule, early[0].source)
        // 模型后到那句才是正文，不再带早到标
        assertEquals("模型慢半拍答。", reply.text)
        assertEquals(ReplySource.Model, reply.source)
        assertFalse(reply.answeredEarly)
    }
}
