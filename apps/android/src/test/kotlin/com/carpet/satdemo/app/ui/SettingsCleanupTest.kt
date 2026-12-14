package com.carpet.satdemo.app.ui

import com.carpet.satdemo.core.ai.ReplySource
import com.carpet.satdemo.core.ai.Turn
import com.carpet.satdemo.core.ai.TurnFrom
import com.carpet.satdemo.core.protocol.DialogOrigin
import com.carpet.satdemo.core.protocol.DialogSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * P2 我的/设置页清理的防回归锁（新机2 12-15，台账行 reczz28kGMyWfepw）。
 *
 * 背景：这四项清理在 1.29.57（c2fa405）已实装，本测试不重复造轮子、不改业务行为，
 * 只把台账口径钉成断言，防止以后谁调分支/文案时悄悄回退。四项逐一：
 *  ① muse 调试文字删除 —— muse_cloud 不再念"未知/外来云"，人机话术落地；
 *  ② 镜像页残留清理 —— GT1005 型号名、3/50 条工程字段不回到圆面；
 *  ③ muse 设置隐藏 —— "我的"页不暴露 muse/工程调试入口（只见于工程模式）；
 *  ④ 卡片合并收敛 —— 卡片分组口径稳定（Family 组已拆，无旧分组残留）。
 * 场景改「分身」、镜像页 GT1005 已分别由 NavAndPhotoLabelsTest / ScreenMirrorRenderTest 锁定，
 * 本类不重复。
 */
class SettingsCleanupTest {

    private fun museTurn() = Turn(
        from = TurnFrom.Ai, text = "答句", source = ReplySource.MuseCloud,
        via = DialogOrigin.screen, turnId = "m1",
    )

    // ---------- ① muse 调试文字删除 ----------

    @Test
    fun `时间线里muse云答的话落到人话标签不再念外来云`() {
        // sourceLabel 是 internal，直接调；MuseCloud 与 XiaozhiCloud 同一句口径
        assertEquals("它自己在屏上答的", sourceLabel(museTurn(), false))
        assertEquals("它自己在屏上答的", sourceLabel(museTurn(), true))
    }

    @Test
    fun `镜像页muse云来源落到屏上答的不念未知或外来云`() {
        // dialogSrcCn 是 ScreenMirror.kt 的 private 函数，反射触发
        val m = Class.forName("com.carpet.satdemo.app.ui.ScreenMirrorKt").getDeclaredMethod("dialogSrcCn", DialogSource::class.java)
        m.isAccessible = true
        val label = m.invoke(null, DialogSource.muse_cloud) as String
        assertEquals("屏上答的", label)
        assertFalse("不许念未知", label.contains("未知"))
        assertFalse("不许念外来云", label.contains("外来云"))
    }

    @Test
    fun `镜像页来源标签全表无muse调试字样`() {
        val m = Class.forName("com.carpet.satdemo.app.ui.ScreenMirrorKt").getDeclaredMethod("dialogSrcCn", DialogSource::class.java)
        m.isAccessible = true
        DialogSource.entries.forEach { src ->
            val label = m.invoke(null, src) as String
            assertTrue("$src 标签为空", label.isNotBlank())
            assertFalse("$src 标签里混进了 muse 字样：$label", label.lowercase().contains("muse"))
            assertFalse("$src 标签里混进了 xiaozhi 字样：$label", label.lowercase().contains("xiaozhi"))
        }
    }

    // ---------- ② 镜像页残留清理（行为入口：来源标签已无人话之外的工程字段） ----------

    @Test
    fun `镜像页来源全表只出人话不出工程字段`() {
        // GT1005 型号名 / "3/50 条"排队数的撤出，ScreenMirrorRenderTest.终端离线圆里不再亮工程字段
        // 已用 Composable 行为断言锁定；这里补的是来源/相位两套文本映射不含工程字面量。
        val facade = Class.forName("com.carpet.satdemo.app.ui.ScreenMirrorKt")
        val srcFn = facade.getDeclaredMethod("dialogSrcCn", DialogSource::class.java).apply { isAccessible = true }
        val phaseFn = facade.getDeclaredMethod("satPhaseCn", com.carpet.satdemo.core.protocol.SatPhase::class.java).apply { isAccessible = true }
        val allText = DialogSource.entries.map { srcFn.invoke(null, it) as String } +
            com.carpet.satdemo.core.protocol.SatPhase.entries.map { phaseFn.invoke(null, it) as String }
        allText.forEach { t ->
            assertFalse("残留工程字段：$t", t.contains("GT1005") || t.contains("3/50"))
            assertTrue("空标签不该出现", t.isNotBlank())
        }
    }

    // ---------- ③ muse 设置隐藏（我的页卡片注册不含 muse 调试入口） ----------

    @Test
    fun `我的页卡片注册里没有muse调试设置卡`() {
        // 设置类入口都收在工程模式；我的页注册只保留设备/订阅/隐私 + 运行守护，无 muse/muse_cloud 卡
        val keys = Cards.registry.all.map { it.key }
        assertFalse("muse 设置卡不该注册", keys.any { it.contains("muse", ignoreCase = true) })
        assertFalse("调试卡不该注册", keys.any { it.contains("debug", ignoreCase = true) })
    }

    // ---------- ④ 卡片合并收敛 ----------

    @Test
    fun `卡片分组口径稳定_我的页卡并入Inline且无大杂烩组`() {
        val labels = CardGroup.entries.map { it.label }
        assertFalse("Family 大杂烩分组不该回来", labels.contains("家人"))
        assertTrue("亲子陪伴组", labels.contains("亲子陪伴"))
        assertTrue("健康组", labels.contains("健康"))
        // 1.29.55 #5/#6：寻车/能耗并进整车状态卡，独立 vehicle.service 卡已撤
        assertFalse(Cards.registry.all.map { it.key }.contains("vehicle.service"))
        // 我的页三张卡（设备/订阅/隐私）都归 Inline，不另起"我的"段
        listOf("device.manager", "subscription", "privacy").forEach { key ->
            assertEquals("我的页卡 $key 应并入 Inline", CardGroup.Inline, Cards.registry.group(key))
        }
        assertEquals("", CardGroup.Inline.label)
    }
}
