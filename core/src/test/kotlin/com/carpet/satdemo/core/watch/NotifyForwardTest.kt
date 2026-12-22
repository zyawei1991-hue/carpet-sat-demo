package com.carpet.satdemo.core.watch

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * 通知上腕（12-22）的纯 JVM 判据：分类、文案、去重、开关/连接判定。
 *
 * 抓通知和 BLE 那层 Robolectric 摸不到，靠真表联调；这里量的是"该不该推、推什么字"。
 * 刻意**不过 11 条红线闸**（个人消息透传，见 NotifyForward 文档），所以这里没有红线用例——
 * 红线用例仍归 WatchBridgeTest 管告警路径。
 */
class NotifyForwardTest {

    // ---- classify：只认微信和短信类，其余一律不上腕 ----

    @Test
    fun `classify 微信包名走 Wechat`() {
        assertEquals(NotifyForward.Source.Wechat, NotifyForward.classify(NotifyForward.WECHAT_PKG, "msg"))
    }

    @Test
    fun `classify 短信 category 走 Sms`() {
        assertEquals(NotifyForward.Source.Sms, NotifyForward.classify("com.android.mms", NotifyForward.CATEGORY_SMS))
    }

    @Test
    fun `classify 无关包与空包名都是 null`() {
        assertNull(NotifyForward.classify("com.example.other", "msg"))
        assertNull(NotifyForward.classify(null, NotifyForward.CATEGORY_SMS))
        // 自家 App 的通知不许回流上腕
        assertNull(NotifyForward.classify("com.carpet.satdemo.app", null))
    }

    @Test
    fun `classify 企业微信不算微信`() {
        assertNull(NotifyForward.classify("com.tencent.wework", "msg"))
    }

    // ---- 文案：截断、归一、没内容就丢 ----

    @Test
    fun `wechatText 标题正文都空则丢`() {
        assertNull(NotifyForward.wechatText(null, "  "))
    }

    @Test
    fun `wechatText 没标题时标题兜底微信且正文原样`() {
        val p = NotifyForward.wechatText(null, " 今晚加班 ")
        assertNotNull(p)
        assertEquals("微信", p!!.first)
        assertEquals("今晚加班", p.second)
    }

    @Test
    fun `wechatText 超长截到上限不刷屏`() {
        val p = NotifyForward.wechatText("群".repeat(50), "字".repeat(200))!!
        assertEquals(NotifyForward.MAX_TITLE, p.first.length)
        assertEquals(NotifyForward.MAX_CONTENT, p.second.length)
    }

    @Test
    fun `smsText 带发件人且空正文丢弃`() {
        val p = NotifyForward.smsText("10086", "余额不足")!!
        assertEquals("短信 · 10086", p.first)
        assertEquals("余额不足", p.second)
        assertNull(NotifyForward.smsText("10086", ""))
    }

    @Test
    fun `smsText 没有发件人只写短信`() {
        val p = NotifyForward.smsText(null, "验证码 1234")!!
        assertEquals("短信", p.first)
    }

    @Test
    fun `phoneText unknown 号码归一为来电`() {
        assertEquals("来电 · 13800000000", NotifyForward.phoneText(" 13800000000 ").first)
        assertEquals("来电", NotifyForward.phoneText("unknown").first)
        assertEquals("来电", NotifyForward.phoneText(null).first)
        assertEquals("有人找你，接一下", NotifyForward.phoneText(null).second)
    }

    // ---- Deduper：窗口内同 key 只放行一次 ----

    @Test
    fun `dedup 窗口内拦窗口外放`() {
        val d = NotifyForward.Deduper(windowMs = 10_000)
        assertTrue(d.shouldSend("a", 1_000L))
        assertTrue(!d.shouldSend("a", 5_000L))
        assertTrue(d.shouldSend("a", 12_000L))
        assertTrue(d.shouldSend("b", 12_500L)) // 不同 key 互不影响
    }

    @Test
    fun `dedup 容量满淘汰最旧不崩`() {
        val d = NotifyForward.Deduper(windowMs = 10_000, capacity = 2)
        assertTrue(d.shouldSend("a", 0L))
        assertTrue(d.shouldSend("b", 0L))
        assertTrue(d.shouldSend("c", 0L)) // 挤掉 a
        assertTrue(!d.shouldSend("b", 1L)) // b 还在窗口内
    }

    // ---- Router：连接、开关、去重、发送结果四条路 ----

    private class Harness(linked: Boolean = true, enabled: (NotifyForward.Source) -> Boolean = { true }, accept: Boolean = true) {
        val sent = mutableListOf<Triple<NotifyForward.Source, String, String>>()
        var now = 1_000L
        val router = NotifyForward.Router(
            linked = { linked },
            enabled = enabled,
            send = { s, t, c -> sent.add(Triple(s, t, c)); accept },
            clock = { now },
        )

        fun notify(source: NotifyForward.Source, key: String) =
            router.onNotify(source, key, "T", "C")
    }

    @Test
    fun `router 表没连上一个字节都不发`() {
        val h = Harness(linked = false)
        assertEquals(NotifyForward.Dispatch.LinkOff, h.notify(NotifyForward.Source.Wechat, "k"))
        assertTrue(h.sent.isEmpty())
    }

    @Test
    fun `router 开关关了不发`() {
        val h = Harness(enabled = { it != NotifyForward.Source.Sms })
        assertEquals(NotifyForward.Dispatch.SwitchOff, h.notify(NotifyForward.Source.Sms, "k"))
        assertTrue(h.sent.isEmpty())
    }

    @Test
    fun `router 同键窗口内只推一次`() {
        val h = Harness()
        assertTrue(h.notify(NotifyForward.Source.Wechat, "id1") is NotifyForward.Dispatch.Sent)
        assertEquals(NotifyForward.Dispatch.Dup, h.notify(NotifyForward.Source.Wechat, "id1"))
        assertEquals(1, h.sent.size)
        // 通知更新（新 id）另算
        assertTrue(h.notify(NotifyForward.Source.Wechat, "id2") is NotifyForward.Dispatch.Sent)
        assertEquals(2, h.sent.size)
    }

    @Test
    fun `router BLE 层拒收时报 LinkOff 不谎称已推`() {
        val h = Harness(accept = false)
        assertEquals(NotifyForward.Dispatch.LinkOff, h.notify(NotifyForward.Source.Wechat, "k"))
        assertEquals(1, h.sent.size) // 确实送过，只是没成
    }

    @Test
    fun `router onSms 与通知通路共用去重键`() {
        val h = Harness()
        val d = h.router.onSms("10086", "余额", 77L)
        assertTrue(d is NotifyForward.Dispatch.Sent)
        assertEquals(NotifyForward.Source.Sms, (d as NotifyForward.Dispatch.Sent).source)
        // 同发件人同时间戳的第二次（通知路先到了/广播重投）判重
        assertEquals(NotifyForward.Dispatch.Dup, h.router.onSms("10086", "余额", 77L))
    }

    @Test
    fun `router onSms 空正文不推`() {
        val h = Harness()
        assertEquals(NotifyForward.Dispatch.Dup, h.router.onSms("10086", " ", null))
        assertTrue(h.sent.isEmpty())
    }

    @Test
    fun `router 来电按号码去重且类型是 Phone`() {
        val h = Harness()
        val d = h.router.onIncomingCall("13800000000")
        assertTrue(d is NotifyForward.Dispatch.Sent)
        assertEquals(NotifyForward.Source.Phone, (d as NotifyForward.Dispatch.Sent).source)
        assertEquals(NotifyForward.Dispatch.Dup, h.router.onIncomingCall("13800000000"))
        // 空号也能推（"来电"标题），两次未知号共用 unknown 键去重
        assertTrue(h.router.onIncomingCall(null) is NotifyForward.Dispatch.Sent)
        assertEquals(NotifyForward.Dispatch.Dup, h.router.onIncomingCall(null))
    }

    @Test
    fun `source 类型码与星迈 SDK 实读值一致`() {
        // 12-21 反编译 bluetoothsdk-release.aar MessageType 静态构造器实读：Phone=1 Sms=2 Wechat=10 Other=18
        assertEquals(18, NotifyForward.Source.Alert.enumType)
        assertEquals(10, NotifyForward.Source.Wechat.enumType)
        assertEquals(2, NotifyForward.Source.Sms.enumType)
        assertEquals(1, NotifyForward.Source.Phone.enumType)
    }
}
