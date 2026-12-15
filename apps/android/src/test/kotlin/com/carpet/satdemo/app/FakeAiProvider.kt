package com.carpet.satdemo.app

import com.carpet.satdemo.core.ai.AiProvider
import com.carpet.satdemo.core.ai.ChatTurn
import com.carpet.satdemo.core.ai.Persona

/**
 * 假模型源（2026-12-15 扣子积分止损）：注进 [AppRuntime] 的 `modelProvider` 口子，
 * **带真 token 的请求一发不出网**，而 askAi → DialogBridge → AiGateway → provider 这条真链路
 * 照旧走到底。12-14 三轮闸门白烧一天扣子积分的教训：测试构建把真 token 烤进 BuildConfig，
 * 每轮全量跑都真打扣子。
 *
 * [calls] 按到达顺序记每一跳的问句：测试断言它和自己发问的条数/顺序对上，
 * 就证明这些问真走到了 provider（链路没被悄悄改短），同时**零真请求**。
 * 这里还配了 core 的 `assertRealAiNetworkAllowed()` 真 transport 护栏 —— 哪个测试忘了注假源，
 * 真出网那跳会被当场拦下，不会再烧积分。
 */
class FakeAiProvider(
    /** 答句模板：默认带问句回去，截图里一眼分得清哪句是假源答的 */
    private val canned: (String) -> String = { q -> "（测试假源答）$q" },
) : AiProvider {

    val calls: MutableList<String> = java.util.Collections.synchronizedList(mutableListOf())

    override val label: String = "测试假源"

    override val live: Boolean = true

    override suspend fun complete(facts: String, history: List<ChatTurn>, question: String, persona: Persona): String {
        calls += question
        return canned(question)
    }

    /** 模仿真源的流式口径：整段一次交出去（onSentence 每句一交的那条路也被点亮） */
    override suspend fun completeStream(
        facts: String,
        history: List<ChatTurn>,
        question: String,
        persona: Persona,
        onSentence: (String) -> Unit,
    ): String {
        val out = complete(facts, history, question, persona)
        onSentence(out)
        return out
    }
}
