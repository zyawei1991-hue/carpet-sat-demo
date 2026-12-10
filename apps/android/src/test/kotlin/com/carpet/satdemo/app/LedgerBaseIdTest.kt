package com.carpet.satdemo.app

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * #11 断音修复的账本轮号归一：早到句轮（`"$id-e"`）与流式整段轮（`"$id"`）必须共用同一本
 * 账——按字面 turn_id 换账本，屏固件 feed() 见 turn_id 变化会 reset_locked 清掉早到句
 * 还没放完的音频，听感就是「只讲一个字就断」。满轮换号后缀（`-c{n}`）同样要剥掉。
 */
class LedgerBaseIdTest {

    @Test
    fun plainTurnUnchanged() {
        assertEquals("t-123", ScreenVoice.ledgerBaseId("t-123"))
    }

    @Test
    fun earlySentenceTurnMerges() {
        assertEquals("t-123", ScreenVoice.ledgerBaseId("t-123-e"))
    }

    @Test
    fun rolloverSuffixStripped() {
        assertEquals("t-123", ScreenVoice.ledgerBaseId("t-123-c1"))
        assertEquals("t-123", ScreenVoice.ledgerBaseId("t-123-c12"))
    }

    @Test
    fun earlyPlusRolloverStripped() {
        assertEquals("t-123", ScreenVoice.ledgerBaseId("t-123-e-c1"))
    }

    @Test
    fun suffixIsSuffixNotInfix() {
        // "-e" 只认结尾：正文里含同样字样的轮号不动
        assertEquals("t-e-key", ScreenVoice.ledgerBaseId("t-e-key"))
        assertEquals("t-123-e2", ScreenVoice.ledgerBaseId("t-123-e2"))
    }
}
