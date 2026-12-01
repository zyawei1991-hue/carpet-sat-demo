package com.carpet.satdemo.core.ai

import com.carpet.satdemo.core.vehicle.Reading
import com.carpet.satdemo.core.vehicle.ReadingKey
import com.carpet.satdemo.core.vehicle.ValueSource
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

/**
 * 12-01 owner 实测「连续对话体验还可以，但模型回复都还是傻傻的」。
 *
 * 这一档钉的是**回复质量链路的形状**，不是文风：模型手里到底有没有车况、有没有钟、带没带够历史、
 * 温度是不是把陪聊压成了说明书、端点没配时日志说不说得出"这句是谁写的"。
 * 生成得好不好看测不了；**它有没有料可说**和**这句话是谁说的**测得了，而这两条才是"傻"的成因。
 */
class ReplyQualityTest {

    private val now = 1_730_000_000_000L

    private val car = SkillContext(
        scene = "车载守护",
        phoneBattery = 60,
        vehicle = listOf(
            Reading(ReadingKey.RangeKm, 412.0, ValueSource.Stub, now),
            Reading(ReadingKey.OdometerKm, 23_417.0, ValueSource.Cloud, now),
            Reading(ReadingKey.TireRr, 2.5, ValueSource.Device, now),
            Reading(ReadingKey.IdleDays, 9.0, ValueSource.Observed, now),
            Reading(ReadingKey.HasChild, 1.0, ValueSource.User, now),
            Reading(ReadingKey.HasFirstAidKit, 0.0, ValueSource.User, now),
            Reading(ReadingKey.QuotaWaiting, 3.0, ValueSource.Device, now),
        ),
    )

    @Test
    fun `车况进事实表 假源读数带着来历说`() {
        val s = AiGateway.summarize(car, Persona.Guardian, now)
        assertContains(s, "剩余续航=412km（示意数字 · 还没接上真车）")
        assertContains(s, "累计里程=23417km")
        assertContains(s, "右后胎压=2.5bar")
        assertContains(s, "连续未行驶=9天（推算的 · 还没接上真车）")
        assertContains(s, "车上有孩子=是（你填的）")
        assertContains(s, "车上有急救包=否（你填的）")
        // 整数量带小数点，模型就照念"412.0 公里"
        assertTrue(!s.contains("412.0"), "整数量带上了小数点：$s")
        // 额度归链路那一组，不在车况里再念一遍：同一屏两个数说不齐就是两只嘴
        assertTrue(!s.contains("待发条数"), "额度混进车况段：$s")
    }

    @Test
    fun `亲子态认得这辆车 但不认得卫星`() {
        val s = AiGateway.summarize(car.copy(phase = "SAT", moduleOnline = true), Persona.Family, now)
        assertContains(s, "剩余续航=412km")
        assertTrue(!s.contains("相位"), "亲子态不该喂卫星字段：$s")
        assertTrue(!s.contains("在线圆屏"), "亲子态不该喂链路字段：$s")
    }

    @Test
    fun `没读数时车况那一段整条不出现`() {
        val s = AiGateway.summarize(SkillContext(scene = "车里"), Persona.Guardian, now)
        assertTrue(!s.contains("车况"), "空表占一行是错的口径（同 ReadingBoard 那条规矩）：$s")
    }

    @Test
    fun `事实表带着本机钟 星期说中文`() {
        val s = AiGateway.summarize(SkillContext(scene = "车里"), Persona.Assistant, now)
        assertTrue(
            Regex("""现在=\d{4}-\d{2}-\d{2} \d{2}:\d{2} 周[一二三四五六日]""").containsMatchIn(s),
            "表里没有钟，问「今天星期几」只能编：$s",
        )
    }

    /** 假流式：只把发出去的那一趟请求留下来看形状，不出网 */
    private fun requestBody(persona: Persona, history: List<ChatTurn>): String {
        var sent = ""
        val p = OpenAiCompatProvider(
            AiEndpoint("https://gw.example/v1", "k", "m"),
            transportStream = { _, body, _, onLine ->
                sent = body
                onLine("""data: {"choices":[{"delta":{"content":"好。"}}]}""")
                onLine("data: [DONE]")
            },
        )
        runBlocking { p.completeStream("事实一行", history, "问一句", persona) }
        return sent
    }

    @Test
    fun `发给模型那趟带着答法示例和分档温度`() {
        val g = requestBody(Persona.Guardian, emptyList())
        assertContains(g, "你是车宠守护助手，替车主看着这辆车")
        assertContains(g, "先给结论")
        assertContains(g, "求救得你自己在屏幕上按")
        assertContains(g, """"temperature":0.3""")
        assertContains(requestBody(Persona.Family, emptyList()), """"temperature":0.6""")
        val sys = g.substringAfter("""{"role":"system","content":""").substringBefore("\"},")
        // 示例里带数字，模型就把示例当成你的车况念出来 —— 那是「绝不编数字」最省事的破法
        assertTrue(!Regex("[0-9]").containsMatchIn(sys), "系统提示词里出现了数字，示例要改成无数字版：$sys")
    }

    @Test
    fun `历史带满十条 不再第六条就断`() {
        val h = (1..12).map { ChatTurn(if (it % 2 == 0) "assistant" else "user", "第 $it 句") }
        val body = requestBody(Persona.Guardian, h)
        // 两条 system（身份 + 事实表）+ 十条历史 + 这一问 = 13 个 role
        assertEquals(13, Regex("\"role\":\"").findAll(body).count(), body.take(500))
    }

    @Test
    fun `端点没配时日志说得出是没接 不是没答上`() = runBlocking {
        val lines = mutableListOf<String>()
        val reply = AiGateway(provider = LocalRuleProvider(), log = { lines += it }).ask("你好呀", car)
        assertEquals(ReplySource.LocalFallback, reply.source)
        assertTrue(lines.any { it.contains("端点没配齐") }, "日志里没有那条探针：$lines")
    }
}
