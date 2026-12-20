package com.carpet.satdemo.core.watch

import com.carpet.satdemo.core.maint.Judgement
import com.carpet.satdemo.core.maint.Severity
import com.carpet.satdemo.core.maint.Suggestion
import com.carpet.satdemo.core.vehicle.Reading
import com.carpet.satdemo.core.vehicle.ReadingKey
import com.carpet.satdemo.core.vehicle.ValueSource
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * 车况告警上腕的判据。
 *
 * 重点不在"映射对不对"（那是一行字符串拼接），而在于**红线闸真的能拦住**：
 * 固件那 11 条话术是现场会出人命的措辞，换了块屏不能松。这里对 11 条逐条扫，
 * 命中就整条拒推、transport 一个字节都不发。
 */
class WatchBridgeTest {

    private class FakeTransport : WatchBridge.WatchTransport {
        val sent = mutableListOf<WatchBridge.WatchMessage>()
        var accept = true
        override fun send(message: WatchBridge.WatchMessage): Boolean {
            sent.add(message)
            return accept
        }
    }

    private fun suggestion(headline: String, detail: String = "左前胎压 2.3 bar，比标定低 0.2"): Suggestion =
        Suggestion(
            rule = "tire.low",
            code = 1,
            headline = headline,
            detail = detail,
            judgement = Judgement("标定 2.5 bar，低 0.2 以上提醒", ValueSource.Nominal),
            evidence = listOf(Reading(ReadingKey.TireFl, 2.3, ValueSource.Device, 1_700_000_000_000L)),
            severity = Severity.Soon,
        )

    @Test
    fun `红线表正好是固件那 11 条`() {
        assertEquals(11, WatchBridge.BANNED.size)
        assertEquals(7, com.carpet.satdemo.core.link.SosCopy.BANNED.size)
        assertEquals(4, com.carpet.satdemo.core.ephemeris.EphemerisCopy.FORBIDDEN.size)
    }

    @Test
    fun `默认关闭时一个字节都不发`() {
        val t = FakeTransport()
        val pusher = WatchBridge.Pusher(transport = t) // enabled 默认 { false }
        val r = pusher.push(suggestion("补气到 2.5 bar"))
        assertTrue(r is WatchBridge.WatchPushResult.Disabled, "关闭时返回 Disabled")
        assertTrue(t.sent.isEmpty(), "关闭时不能碰 transport")
    }

    @Test
    fun `开关翻开后正常告警真被送到手表`() {
        val t = FakeTransport()
        val pusher = WatchBridge.Pusher(enabled = { true }, transport = t)
        val r = pusher.push(suggestion("补气到 2.5 bar"))
        assertTrue(r is WatchBridge.WatchPushResult.Sent && r.accepted)
        assertEquals(1, t.sent.size)
        assertEquals("临期｜补气到 2.5 bar", t.sent[0].title)
        assertEquals("左前胎压 2.3 bar，比标定低 0.2", t.sent[0].content)
    }

    @Test
    fun `开关关掉后下一句立刻停`() {
        val t = FakeTransport()
        var on = true
        val pusher = WatchBridge.Pusher(enabled = { on }, transport = t)
        pusher.push(suggestion("第一条"))
        on = false
        pusher.push(suggestion("第二条"))
        assertEquals(1, t.sent.size)
    }

    @Test
    fun `发送失败如实回报不重试`() {
        val t = FakeTransport().apply { accept = false }
        val pusher = WatchBridge.Pusher(enabled = { true }, transport = t)
        val r = pusher.push(suggestion("补气到 2.5 bar"))
        assertTrue(r is WatchBridge.WatchPushResult.Sent && !r.accepted)
        assertEquals(1, t.sent.size, "失败不重试，只发一次")
    }

    @Test
    fun `11 条红线逐条拦截 命中就整条拒推`() {
        for (word in WatchBridge.BANNED) {
            val t = FakeTransport()
            val pusher = WatchBridge.Pusher(enabled = { true }, transport = t)
            // 红线词分别塞进标题和正文，两条路径都要拦
            val rTitle = pusher.push(suggestion("补气 $word"))
            val rBody = pusher.push(suggestion("补气", detail = "读数 $word"))
            assertTrue(
                rTitle is WatchBridge.WatchPushResult.Blocked && rTitle.word == word,
                "标题里的「$word」必须被拦",
            )
            assertTrue(
                rBody is WatchBridge.WatchPushResult.Blocked && rBody.word == word,
                "正文里的「$word」必须被拦",
            )
            assertTrue(t.sent.isEmpty(), "踩线时 transport 一个字节都不能发（$word）")
        }
    }

    @Test
    fun `映射只带读数事实 不带判据的示意标`() {
        val m = WatchBridge.toMessage(suggestion("补气到 2.5 bar"))
        assertTrue(!m.title.contains("示意") && !m.content.contains("示意"))
        assertTrue(m.title.startsWith("临期｜"))
    }
}
