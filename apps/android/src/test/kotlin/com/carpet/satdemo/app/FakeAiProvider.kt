package com.carpet.satdemo.app

import com.carpet.satdemo.core.ai.AiProvider
import com.carpet.satdemo.core.ai.ChatTurn
import com.carpet.satdemo.core.ai.Persona

/**
 * 测试专用的**假模型后端**（台账 reczz28ltkazICI5：停止测试烧积分）。
 *
 * 为什么要有它：[AppRuntime] 在构造期就把 `BuildConfig.COZE_TOKEN` 烤进 `CozeProvider`，
 * 只要本机 `local.properties` 配了真 token，`cozeProvider.live` 就是 true —— 于是一句
 * `app.askAi(...)`、一次端点自检，都是**真扣子 HTTP 请求**，烧积分还挂 12 秒。
 * 此前的口径是"靠纪律不在测试里 ask"（见 PageAuditRenderTest / MemoryHarborRenderTest 顶部），
 * 靠自觉挡不住一次手滑。这里把开关从纪律挪到结构：测试构造 [AppRuntime] 时注入本桩，
 * 模型链路就只走 canned 响应，**全程零真实扣子外呼**。
 *
 * 只放 test 源集：生产 APK 里没有这个类，[AppRuntime.aiProviderOverride] 默认 null，
 * 生产装配（BuildConfig 真配置 → CozeProvider / OpenAiCompatProvider）一字未动。
 *
 * 桩本身要能被断言：
 * - [live]=true 让网关真的走进"模型那一趟"（否则会退回本机话术，测的就不是被替换那条路）；
 * - 每次 complete / completeStream 都记账到 [calls]，测试能证明问句确实到了模型层；
 * - [answerFor] 可按人格定制；默认答句避开 SOS 红线词，过得了 [AiGateway.guard]。
 */
class FakeAiProvider(
    /** 固定答句；null 时按问句关键词给一句可预期的 canned 响应 */
    private val canned: String? = null,
) : AiProvider {

    data class Call(val question: String, val persona: Persona, val facts: String)

    /** 模型层被调用的每一轮，测试用它断言 ask 真的打到了 provider（而不是被本机话术截胡） */
    val calls = mutableListOf<Call>()

    override val label: String = "测试假模型"

    /** 故意为真：让 [AppRuntime] 的 activeProvider 选到这只桩，走真实的那条调用路径 */
    override val live: Boolean = true

    override val lastError: String? = null

    override suspend fun complete(
        facts: String,
        history: List<ChatTurn>,
        question: String,
        persona: Persona,
    ): String {
        calls += Call(question, persona, facts)
        return answerFor(question, persona)
    }

    override suspend fun completeStream(
        facts: String,
        history: List<ChatTurn>,
        question: String,
        persona: Persona,
        onSentence: (String) -> Unit,
    ): String {
        val answer = complete(facts, history, question, persona)
        // 逐句交出去，和真 provider 的流式形状一致（测试里的语音/回镜订阅靠它）
        answer.split("。").filter { it.isNotBlank() }.forEach { onSentence("$it。") }
        return answer
    }

    private fun answerFor(question: String, persona: Persona): String = canned ?: when {
        question.contains("在") && question.length <= 8 -> "在。"
        question.contains("车") -> "车现在停在车位上，状态正常。"
        question.contains("放学") || question.contains("下雨") -> "知道了，放学下雨我记得。"
        persona == Persona.EnglishTutor -> "Nice! Tell me more about it."
        else -> "收到，这是测试假模型的回答。"
    }
}
