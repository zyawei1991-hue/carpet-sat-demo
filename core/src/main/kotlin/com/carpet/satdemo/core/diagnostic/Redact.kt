package com.carpet.satdemo.core.diagnostic

/**
 * 日志脱敏（隐私加固 2026-12-13）。
 *
 * 背景：`runtime.log()` 写进的是内存日志窗，屏上工程模式能翻到。车主对圆屏说的每一句话、
 * 模型的输出，都不该以原文形式出现在这个窗口里 —— 站在屏前的人不需要看到「说了什么」才能排障，
 * 他需要的是「这一拍走了哪条分支、字数对不对、是不是被判成半句」。
 *
 * 这一层只做一件事：把一段可能含隐私的文本压成**长度 + 指纹**，不保留任何可还原的原文字符。
 * 不落盘、不上传的前提下，长度和短哈希足够回答「原文有多长、两次是不是同一句」这类排障问题，
 * 又不会把内容本身留在任何日志面上。
 *
 * 设计纪律：
 * - 既不保留前 N 个字符（前 20 字往往就是「我叫张三住在…」），也不保留正则命中的词；
 * - 指纹只取低 12 位十六进制，够判同异，不足以做字典反推（懒得为日志上一句上熵）。
 * - 空串/空白不特殊处理，照样回报长度 0 —— 让调用方看见「这一拍转写是空的」。
 */
object Redact {
    /** 把原文压成 `(N 字 #abc)`；日志里只出现这个，不出现 raw 的任何子串。 */
    fun text(raw: String?): String {
        if (raw == null) return "(空)"
        val len = raw.length
        if (len == 0) return "(0 字)"
        val fp = fingerprint(raw)
        return "($len 字 #$fp)"
    }

    /**
     * 只用于「日志想说这句话的字数」的场合，比 [text] 少一个指纹，
     * 在连指纹都不想留的日志（如自检）里用。
     */
    fun length(raw: String?): String = "(${raw?.length ?: 0} 字)"

    /**
     * 去掉 URL query 里可能出现的敏感值（key/token/secret/password）。
     * 项目里 `AMapStatic.logLine` / `AMapInputTips.logLine` 已经是「拼一条不带 key 的日志 URL」，
     * 这个函数是给别处临时想打 URL 时用的兜底，避免某次手滑把完整 URL 写进日志。
     */
    fun url(raw: String): String {
        val q = raw.indexOf('?')
        if (q < 0) return raw
        val base = raw.substring(0, q)
        val query = raw.substring(q + 1)
        val safe = query.split('&').joinToString("&") { part ->
            val k = part.substringBefore('=', "").lowercase()
            if (SENSITIVE_KEYS.any { k.contains(it) }) "${k}=<redacted>" else part
        }
        return "$base?$safe"
    }

    private fun fingerprint(raw: String): String {
        var h = 0x811C9DC5L // FNV-1a 32，用 Long 算再掩码，避免 Int 溢出语义差异
        for (c in raw) {
            h = ((h xor c.code.toLong()) * 0x01000193L) and 0xFFFFFFFFL
        }
        return (h and 0xFFFL).toString(16).padStart(3, '0')
    }

    private val SENSITIVE_KEYS = listOf("key", "token", "secret", "password", "passwd", "Authorization".lowercase())
}
