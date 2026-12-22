package com.carpet.satdemo.core.watch

import com.carpet.satdemo.core.ephemeris.EphemerisCopy
import com.carpet.satdemo.core.link.SosCopy
import com.carpet.satdemo.core.maint.Suggestion

/**
 * 车况告警上腕的**最小验证**：把一条 [Suggestion] 变成一条可推送到手表的消息。
 *
 * 这一层是纯 JVM 逻辑（映射 + 红线闸），真 BLE 发送由宿主注入 [WatchTransport] —— 和圆屏
 * OTA 同一套分工：协议/文案正确性全在 core 的单测里量，GATT 那层 Robolectric 摸不到，
 * 靠真机联调。星迈/即米 `StarmaxBleClient.sendMessage` 的 GATT UUID 与 AAR 到位前，
 * app 侧不写死任何 UUID，本类不认识蓝牙，只产出"该推什么"。
 *
 * 默认关闭：[enabled] 默认 `{ false }`。开关关时 [push] 返回 [WatchPushResult.Disabled]
 * 且**一个字节都不发**——这条给 owner 的"非手表路径零变化"口径兜底。
 */
object WatchBridge {

    /**
     * 腕上文案的红线，两张表拼起来 = 固件 `screen_link_redline.c` 那 11 条：
     * - [SosCopy.BANNED] 7 条：把"交出去了"说成"救到了"（星上 ACK ≠ 平台受理）；
     * - [EphemerisCopy.FORBIDDEN] 4 条：把"星历没到手"说成"天上没卫星"（该联网，不该举着天线干等）。
     *
     * 推送到腕上的文字和屏上/会话里的是同一条纪律，不能因为换了块屏就松。命中任一条
     * 整条拒推（[WatchPushResult.Blocked]），不把半句踩线的话送去手表。
     */
    val BANNED: List<String> = SosCopy.BANNED + EphemerisCopy.FORBIDDEN

    /** 抽象的手表发送通道。app 层用星迈 SDK 实现，单测用假实现量"真被调到了" */
    interface WatchTransport {
        /** @return true = 手表侧确认收下；false = 发送失败（不重试，交给上层记日志） */
        fun send(message: WatchMessage): Boolean
    }

    /**
     * 推到腕上的一条消息。对应 SDK 的 `sendMessage(messageType, title, content)` 的 title/content。
     * [source] 决定星迈通道的类型档位（12-22）：Alert=告警路径（沿用判别开关 Other/Wechat），
     * Wechat/Sms/Phone=通知上腕按通道用真实类型——表端对不认识的 Other 大概率不渲染。
     */
    data class WatchMessage(
        val title: String,
        val content: String,
        val source: NotifyForward.Source = NotifyForward.Source.Alert,
    )

    sealed class WatchPushResult {
        data object Disabled : WatchPushResult()
        data class Blocked(val word: String) : WatchPushResult()
        data class Sent(val accepted: Boolean) : WatchPushResult()
    }

    /**
     * @param enabled 每次推送现读（默认关）；owner 拍板后宿主翻开即可，core 不用改
     * @param transport 真正把消息送上手表的通道
     */
    class Pusher(
        private val enabled: () -> Boolean = { false },
        private val transport: WatchTransport,
    ) {
        fun push(suggestion: Suggestion): WatchPushResult {
            if (!enabled()) return WatchPushResult.Disabled
            val message = toMessage(suggestion)
            val hit = BANNED.firstOrNull { message.title.contains(it) || message.content.contains(it) }
            if (hit != null) return WatchPushResult.Blocked(hit)
            return WatchPushResult.Sent(transport.send(message))
        }
    }

    /**
     * Suggestion → 腕上消息。标题带严重度（到点/临期/知会）和动作，正文只说读数事实——
     * 判据那句不放上腕：表盘就两行，塞不下，而且判据的"示意"标属于界面，不属于推送。
     *
     * 纯函数，可单测；evidence 的非空约束由 [Suggestion] 的 init 护着，这里不需要再判。
     */
    fun toMessage(suggestion: Suggestion): WatchMessage = WatchMessage(
        title = "${suggestion.severity.label}｜${suggestion.headline}",
        content = suggestion.detail,
    )
}
