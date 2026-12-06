package com.carpet.satdemo.core.ai

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * 紧急词硬切（12-06 任务书 A §6）的验收口径 #4 那一刀：**正例全切、反例零触发**。
 * 词表是短语级 —— 单字级词（"死""撞"）会把「笑死」「撞色」拉进来，那是验收里点名的反例。
 */
class EmergencyWordsTest {

    @Test
    fun `正例全部命中`() {
        val positives = listOf(
            "救命啊", "求救", "出事故了", "路上出事了", "出大事了", "撞车了",
            "我撞到护栏了", "刚才追尾了", "车翻车了怎么办", "出了车祸",
            "胳膊流血了", "着火了", "后备箱起火", "发动机冒烟了",
            "我受伤了", "副驾有人受伤", "喘不上气", "有点胸闷",
            "孩子不见了", "帮我打120", "帮我打110", "sos", "SOS", "打开SOS",
        )
        positives.forEach { p ->
            assertNotNull(EmergencyWords.matched(p), "「$p」该被认成紧急说法")
        }
    }

    @Test
    fun `反例一个都不许切`() {
        // 「笑死」「撞色」是任务书验收 #4 点名的反例；其余是日常闲聊里最容易撞字的
        val negatives = listOf(
            "笑死我了", "这个颜色好撞色", "笑不活了", "路上好堵车", "别逗了",
            "开车去兜风", "撞衫了怎么办", "今天真累", "讲个笑话",
        )
        negatives.forEach { n ->
            assertNull(EmergencyWords.matched(n), "「$n」不许触发硬切")
        }
    }

    @Test
    fun `命中返回的是那个短语 日志要用`() {
        assertEquals("救命", EmergencyWords.matched("救命啊车翻沟里了"))
        assertEquals("sos", EmergencyWords.matched("发 SOS 吗"))
    }

    @Test
    fun `空句不切`() {
        assertNull(EmergencyWords.matched(""))
        assertNull(EmergencyWords.matched("   "))
    }
}
