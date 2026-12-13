package com.carpet.satdemo.app.ui

import com.carpet.satdemo.core.protocol.DialogOrigin
import com.carpet.satdemo.core.ai.ReplySource
import com.carpet.satdemo.core.ai.Turn
import com.carpet.satdemo.core.ai.TurnFrom
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 域批 0 红线③「代答必标 AI」的落点（`docs/TWIN-DOMAIN-IA-2026-12-13.md` §8-4）。
 *
 * 实称出来的落差：分身卡上原来写「每一条代答都会先告诉对方是 AI」，而界面上的来源标签是
 * 按 [ReplySource] 分的 —— 模型答的标「AI 回答」，**本机规则答的走 else 分支标「本机技能答的」**，
 * 字样里没有 AI。承诺比实现多一层，现场一问就露。这一版把两件事对齐：
 * ① 代答那一路（屏起的问题 + 分身出的答句）不论模型还是规则，标签一律带 AI 与"替车主"；
 * ② 卡上文案改成实现真做到的口径（以 AI 身份入账、模型与规则分开标）。
 * 钉在这里是为了以后谁调 [sourceLabel] 的分支顺序，这两条会立刻红。
 */
class ProxyAttributionTest {

    private fun t(from: TurnFrom, source: ReplySource, via: DialogOrigin, proactive: Boolean = false) =
        Turn(from = from, text = "好的", source = source, via = via, turnId = "x1", proactive = proactive)

    @Test
    fun `屏起的那句代答无论模型还是规则都带 AI 字样`() {
        val model = sourceLabel(t(TurnFrom.Ai, ReplySource.Model, DialogOrigin.screen), true)
        val rule = sourceLabel(t(TurnFrom.Ai, ReplySource.LocalRule, DialogOrigin.screen), true)
        assertTrue("$model 里没 AI", model.contains("AI"))
        assertTrue("$rule 里没 AI", rule.contains("AI"))
        // 替谁回的要说出来，否则和车主本人在手机上问的那几条混成一色
        assertTrue(model, model.contains("替车主"))
        assertTrue(rule, rule.contains("替车主"))
        // 两种来源仍要分得开：把模板当成大模型比承认没接更贵（12-07 修订版 #4 那条纪律）
        assertFalse("模型与规则答的必须两种标签：$model / $rule", model == rule)
    }

    @Test
    fun `车主本人那句与屏侧云答的不被这条改动带进去`() {
        // 手机起的问题：分身答的仍按来源标，不多写"替车主"（屏那边没人等着）
        assertTrue(sourceLabel(t(TurnFrom.Ai, ReplySource.Model, DialogOrigin.phone), true) == "AI 回答")
        // 小智/妙思自己在屏上答的：不替它担保，也不冒充成本机的代答
        assertTrue(sourceLabel(t(TurnFrom.Ai, ReplySource.XiaozhiCloud, DialogOrigin.screen), true) == "它自己在屏上答的")
        // 车主自己说的那句，标签里不许出现 AI
        val me = sourceLabel(t(TurnFrom.Me, ReplySource.LocalRule, DialogOrigin.screen), true)
        assertTrue("$me 里冒出了 AI", !me.contains("AI"))
    }
}
