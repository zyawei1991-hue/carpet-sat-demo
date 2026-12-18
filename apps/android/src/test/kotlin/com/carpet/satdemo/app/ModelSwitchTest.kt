package com.carpet.satdemo.app

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.carpet.satdemo.app.ui.aiModelListNote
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
        // 这里测的是"换档这条动作"，所以读 [fallbackEndpoint] 那一条；
        // `aiEndpoint` 报的是此刻真正在答的后端 —— 装了扣子的包里它是扣子，不随本机换档动（下面钉住这条）
        val before = app.fallbackEndpoint.value
        app.setAiModel("some-stronger-model")

        val after = app.fallbackEndpoint.value
        assertEquals("模型名没换过来", "some-stronger-model", after.model)
        assertEquals("换模型把基址一起改了", before.baseUrl, after.baseUrl)
        assertEquals("换模型把密钥长度改了", before.apiKey.length, after.apiKey.length)

        // 空串不许把现在那档抹掉 —— 抹掉等于静默回到本机规则，界面上看着像模型变笨了
        app.setAiModel("   ")
        assertEquals("空模型名把当前档抹了", "some-stronger-model", app.fallbackEndpoint.value.model)

        // 「当前模型」格必须念**此刻真正在答的那一路**（1.29.78 起出包烤了 ai.primary=direct，
        // 直连主档 live 时在答的是 dashscope —— 旧断言写死「念扣子」是 1.29.78 前的基线假设）。
        if (app.directConfigured) {
            assertTrue(
                "直连主档在答时「当前模型」格必须念 dashscope：${app.aiEndpoint.value.model}",
                app.aiEndpoint.value.model.contains("qwen") || app.aiEndpoint.value.model.contains("dashscope"),
            )
        } else if (app.cozeConfigured) {
            assertTrue(
                "走扣子时「当前模型」那一格被本机换档改了口：界面念的必须是在答的那一路",
                app.aiEndpoint.value.model.startsWith("扣子"),
            )
        }
    }

    @Test
    fun `端点没配齐时列清单不留假结果`() {
        val app = AppRuntime(ApplicationProvider.getApplicationContext(), embeddedDigitalKey = null)
        app.setAiEndpoint("", "", "")
        app.loadAiModels()
        assertTrue("端点空着却列出了模型", app.aiModels.value.isEmpty())
        // 清单给不出来的每一条路，界面上都得有一句能读的话：走扣子说扣子，端点空说端点空。
        // 原来这里只认 aiError != null，于是装了扣子的那台机器上这颗键按下去就是安静
        val note = aiModelListNote(app.cozeConfigured, app.fallbackEndpoint.value.configured, app.aiError.value)
        assertTrue("列不出清单却没有一句解释：界面上就是点了没反应", note.isNotBlank())
        if (!app.cozeConfigured) {
            assertTrue("没配端点却没留下原因", app.aiError.value != null)
        }
    }
}
