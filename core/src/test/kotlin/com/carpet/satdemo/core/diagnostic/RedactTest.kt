package com.carpet.satdemo.core.diagnostic

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * 日志脱敏的守卫（隐私加固 2026-12-13）。
 * 钉住两件事：原文的任何可辨片段都不出现在脱敏结果里；同文同指纹、异文异指纹。
 */
class RedactTest {
    @Test
    fun `脱敏结果不含原文任何子串`() {
        val raw = "我叫张三住在北京市朝阳区建国路88号"
        val out = Redact.text(raw)
        assertFalse(out.contains("张三"), "脱敏串里不能出现原文片段")
        assertFalse(out.contains("北京"))
        assertFalse(out.contains("建国路"))
        assertFalse(raw.any { out.contains(it.toString()) && it.code > 0x7f }, "连单个汉字都不许漏")
        assertTrue(out.contains("${raw.length} 字"))
    }

    @Test
    fun `空与null不崩且报0字`() {
        assertTrue(Redact.text(null).contains("空"))
        assertTrue(Redact.text("").contains("0 字"))
        assertTrue(Redact.length(null).contains("0 字"))
    }

    @Test
    fun `同文同指纹异文异指纹`() {
        val a = Redact.text("同一句话")
        val b = Redact.text("同一句话")
        val c = Redact.text("另一句话")
        assertTrue(a == b)
        assertTrue(a != c)
        assertTrue(a.matches(Regex("\\(\\d+ 字 #[0-9a-f]{3}\\)")))
    }

    @Test
    fun `URL里key和token被打红其他参数保留`() {
        val out = Redact.url("https://api.x.com/v1?key=SECRET123&model=gpt-4&token=abc&page=1")
        assertTrue(out.contains("<redacted>"))
        assertFalse(out.contains("SECRET123"))
        assertFalse(out.contains("abc"))
        assertTrue(out.contains("model=gpt-4"))
        assertTrue(out.contains("page=1"))
    }

    @Test
    fun `无query的URL原样返回`() {
        assertTrue(Redact.url("https://api.x.com/v1/chat") == "https://api.x.com/v1/chat")
    }
}
