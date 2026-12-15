package com.carpet.satdemo.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.carpet.satdemo.core.ai.AiGateway
import com.carpet.satdemo.core.ai.Persona
import com.carpet.satdemo.core.vehicle.ReadingKey
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 车况进对话的**手机这一半**：`:core` 会渲染不算数，得确认宿主真把读数盖上了事实表。
 *
 * 这条链原先是断在中间的——保养卡、车况卡都读得到里程/续航，
 * 而模型手里只有链路状态，所以车主问车况它只能编或说不知道（owner 12-01「回复傻傻的」六因之一）。
 */
@RunWith(AndroidJUnit4::class)
class VehicleFactsTest {

    @Test
    fun `对话事实表带着车况读数，桩数据带着来历说`() {
        val app = AppRuntime(ApplicationProvider.getApplicationContext(), embeddedDigitalKey = null, aiProviderOverride = FakeAiProvider())
        val ctx = app.aiContext()
        assertTrue("宿主没盖读数，事实表里车况那一段是空的", ctx.vehicle.isNotEmpty())
        assertTrue("里程没进表", ctx.vehicle.any { it.key == ReadingKey.OdometerKm })
        assertTrue("续航没进表", ctx.vehicle.any { it.key == ReadingKey.RangeKm })

        val facts = AiGateway.summarize(ctx, Persona.Guardian)
        assertTrue("事实表里没有累计里程：$facts", facts.contains("累计里程="))
        assertTrue("事实表里没有剩余续航：$facts", facts.contains("剩余续航="))
        // 总线没接，这些数是桩 —— 来历必须跟着进表，不许被念成仪表读数
        assertTrue("假源读数洗成了真源：$facts", facts.contains("示意数字"))
        // 本机钟也在表里：没有它，「今天星期几」这一问只能编
        assertTrue("事实表里没有钟：$facts", facts.contains("现在="))
    }
}
