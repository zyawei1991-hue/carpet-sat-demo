package com.carpet.satdemo.core.ai

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * 残缺转写判别（12-06 问题 ⑤）：中英混说被截断时 SenseVoice 吐「How would you」这种半句，
 * 拿半句生成一个错误回答比「没听清」更误事。判据 = 短音频 + 纯英文 ≤3 词。
 * 保守是故意的：带汉字的正常短指令永远不判，成句英文（一般 >2 秒）也不判。
 */
class AsrFragmentTest {

    @Test
    fun `owner 实录里的半句判成残缺`() {
        assertTrue(SiliconFlowAsr.isFragment("How would you", 900))
        assertTrue(SiliconFlowAsr.isFragment("I would you", 1_100))
        assertTrue(SiliconFlowAsr.isFragment("hi", 500))
    }

    @Test
    fun `带汉字的短指令永远不判`() {
        assertFalse(SiliconFlowAsr.isFragment("导航回家", 600))
        assertFalse(SiliconFlowAsr.isFragment("how are you 你好", 800))
    }

    @Test
    fun `音频够长的英文不判 让模型自己接`() {
        assertFalse(SiliconFlowAsr.isFragment("What is your name", 3_000))
        assertFalse(SiliconFlowAsr.isFragment("I would like to order a coffee please", 1_500))
    }

    @Test
    fun `带问号的短句不判 那是完整的一问`() {
        assertFalse(SiliconFlowAsr.isFragment("how are you?", 800))
    }

    @Test
    fun `空串不判 走它自己的 Empty 分支`() {
        assertFalse(SiliconFlowAsr.isFragment("", 500))
        assertFalse(SiliconFlowAsr.isFragment("   ", 500))
    }
}
