package com.carpet.satdemo.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.carpet.satdemo.core.watch.NotifyForward
import com.starmax.bluetoothsdk.data.MessageType
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * 通道 → 星迈 SDK 类型映射（12-22 通知上腕的"真能显示"一环）。
 *
 * 12-21 判别结论：Other(18) 是 SDK fromEnumType 的兜底类型，表端大概率没有渲染分支——
 * 微信/短信/来电必须各走自己的真实类型（Wechat=10 / Sms=2 / Phone=1），
 * 告警路径保持判别开关语义不动（默认 Other，切开关后 Wechat）。
 * messageTypeFor 不碰蓝牙栈，Robolectric 只借个 Context 把类实例化。
 */
@RunWith(RobolectricTestRunner::class)
class StarmaxWatchTypeTest {

    private lateinit var watch: StarmaxWatch

    @Before
    fun setUp() {
        watch = StarmaxWatch(ApplicationProvider.getApplicationContext<Context>())
    }

    @Test
    fun `微信通知走 Wechat 类型`() {
        assertEquals(MessageType.Wechat, watch.messageTypeFor(NotifyForward.Source.Wechat, judge = false))
        assertEquals(MessageType.Wechat, watch.messageTypeFor(NotifyForward.Source.Wechat, judge = true))
    }

    @Test
    fun `短信走 Sms 来电走 Phone`() {
        assertEquals(MessageType.Sms, watch.messageTypeFor(NotifyForward.Source.Sms, judge = false))
        assertEquals(MessageType.Phone, watch.messageTypeFor(NotifyForward.Source.Phone, judge = false))
    }

    @Test
    fun `告警路径维持判别开关语义`() {
        assertEquals(MessageType.Other, watch.messageTypeFor(NotifyForward.Source.Alert, judge = false))
        assertEquals(MessageType.Wechat, watch.messageTypeFor(NotifyForward.Source.Alert, judge = true))
    }

    @Test
    fun `判别开关默认关`() {
        // 1.29.91 定的默认值：不切开关时告警仍走 Other（现状），通知路不受影响
        assertEquals(false, watch.judgeWechat.value)
    }
}
