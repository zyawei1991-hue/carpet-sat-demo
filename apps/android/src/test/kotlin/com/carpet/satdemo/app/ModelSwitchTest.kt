package com.carpet.satdemo.app

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 「换个模型试试」得能在手机上自己做完，不用等重新出包。
 *
 * 出包时烧进去的那一档是闪速档，而端点/模型自 V1.18 起不在界面露出 ——
 * 于是 owner 那句「你换个模型试试」落地不了，只能算成"这条在我手里"。
 * 这一条钉住换档那一下**只动模型名**：密钥和地址跟着原样留着，
 * 也钉住没配端点时「列清单」不会把一份空清单当成结果糊在界面上。
 */
@RunWith(AndroidJUnit4::class)
class ModelSwitchTest {

    @Test
    fun `换模型名只动模型，端点与密钥原样留着`() {
        val app = AppRuntime(ApplicationProvider.getApplicationContext(), embeddedDigitalKey = null)
        val before = app.aiEndpoint.value
        app.setAiModel("some-stronger-model")

        val after = app.aiEndpoint.value
        assertEquals("模型名没换过来", "some-stronger-model", after.model)
        assertEquals("换模型把基址一起改了", before.baseUrl, after.baseUrl)
        assertEquals("换模型把密钥长度改了", before.apiKey.length, after.apiKey.length)

        // 空串不许把现在那档抹掉 —— 抹掉等于静默回到本机规则，界面上看着像模型变笨了
        app.setAiModel("   ")
        assertEquals("空模型名把当前档抹了", "some-stronger-model", app.aiEndpoint.value.model)
    }

    @Test
    fun `端点没配齐时列清单不留假结果`() {
        val app = AppRuntime(ApplicationProvider.getApplicationContext(), embeddedDigitalKey = null)
        app.setAiEndpoint("", "", "")
        app.loadAiModels()
        assertTrue("端点空着却列出了模型", app.aiModels.value.isEmpty())
        assertTrue("没配端点却没留下原因", app.aiError.value != null)
    }
}
