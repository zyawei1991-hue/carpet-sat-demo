package com.carpet.satdemo.app

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.carpet.satdemo.core.ai.Persona
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows
import android.os.Looper

/**
 * 钉住"测试烧积分止损"这道闸（台账 reczz28ltkazICI5）。
 *
 * 这一条不测 UI，只测**接线**：测试构造 [AppRuntime] 时注入的假 provider，
 * 必须真的成了网关那一路的模型后端 —— 这样一句 ask / 一次自检都走 canned 响应，
 * 零真实扣子外呼。若哪天有人把 [AppRuntime.aiProviderOverride] 的装配去掉，
 * 或让 activeProvider 忽略它，这条会立刻红在"backend 不是那只桩"上。
 *
 * 两条证据：
 * ① 反射读 [AppRuntime.activeProvider] —— 直接断言网关拿到的就是那只桩；
 * ② 走一次真 [AppRuntime.probeModel]（YAML 里 HomeScreenRenderTest 那次端点自检的同一条路），
 *    轮询等到假 provider 记到那句自检问句 —— 证明外呼确实没出 JVM。
 */
@RunWith(AndroidJUnit4::class)
class FakeAiProviderInjectionTest {

    @Test
    fun `装配的后端就是注入的假provider`() {
        val fake = FakeAiProvider()
        val app = AppRuntime(
            ApplicationProvider.getApplicationContext<Application>(),
            aiProviderOverride = fake,
        )
        val backend = readPrivate(app, "activeProvider")
        assertSame("网关的 backend 不是注入的假 provider（会走真扣子）", fake, backend)
    }

    @Test
    fun `自检请求只到假provider不出网`() {
        val fake = FakeAiProvider(canned = "在。")
        val app = AppRuntime(
            ApplicationProvider.getApplicationContext<Application>(),
            aiProviderOverride = fake,
        )
        // 这条在注入分支里走 fake.complete，绝不碰 cozeProvider / aiProvider。
        // probeModel 在 AppRuntime 的 Main scope 起协程：Robolectric 下必须显式 idle 主线程，
        // 否则协程只排队不执行（这也是上一版轮询 5 秒仍失败的原因，不是接线错的证据）。
        app.probeModel()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, fake.calls.size)
        assertEquals("只回两个字：在。", fake.calls[0].question)
        assertEquals(Persona.Guardian, fake.calls[0].persona)
        assertEquals(null, fake.lastError)
    }

    private fun readPrivate(target: Any, name: String): Any {
        val f = target.javaClass.getDeclaredField(name)
        f.isAccessible = true
        return f.get(target)!!
    }
}
