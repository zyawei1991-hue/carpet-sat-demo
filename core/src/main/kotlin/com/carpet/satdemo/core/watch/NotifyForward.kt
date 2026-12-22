package com.carpet.satdemo.core.watch

/**
 * 手机通知上腕（12-22 owner 需求：微信 / 短信 / 来电 三类接通 GTR 表）。
 *
 * 分工照 WatchBridge 的老规矩：**分类、文案、去重、开关判定全在这里量（纯 JVM 单测）**；
 * 抓通知（NotificationListenerService）、抓短信/来电广播、BLE 写都是宿主薄胶水，Robolectric
 * 摸不到的部分靠真表联调。
 *
 * 与「告警上腕」（[WatchBridge.Pusher]）的两点刻意不同：
 * 1. **不过 11 条红线闸**——红线管的是 App 自产救援/星历话术会误导现场；这里是用户自己的
 *    微信/短信/来电原文透传，拦词等于吞消息。红线纪律仍约束告警路径，二者互不稀释。
 * 2. **类型不再走 Other 兜底**——12-21 判别结论：Other(18)=fromEnumType 未识别兜底，表端
 *    大概率没有渲染分支（回 ACK 不显示最可疑点）。这里按通道给真实类型：
 *    微信→Wechat(10)、短信→Sms(2)、来电→Phone(1)（值从 bluetoothsdk-release.aar 的
 *    MessageType 静态构造器逐字节实读，不是猜的）。
 */
object NotifyForward {

    /** 腕上消息的来源通道。enumType = 星迈 SDK MessageType 的同义类型码 */
    enum class Source(val enumType: Int) {
        /** 车况告警（WatchBridge.Pusher 路径，类型仍由判别开关决定） */
        Alert(18),
        Wechat(10),
        Sms(2),
        Phone(1),
    }

    /** 微信包名（企业微信是 com.tencent.wework，不在此列——那是另一条类型 Feishu 的邻居，先不掺和） */
    const val WECHAT_PKG = "com.tencent.mm"

    /** AOSP 短信通知的 category 值（Notification.CATEGORY_SMS_MESSAGES），App 层直接传字符串免依赖 */
    const val CATEGORY_SMS = "sms"

    /** 表盘就一两行，超长截断（按字符数，截不住整条消息的含义，也绝不刷屏） */
    const val MAX_TITLE = 24
    const val MAX_CONTENT = 96

    /**
     * 通知分类：只认微信与短信类通知；其余（含我们自己 App 的通知）一律 null 不上腕。
     * @param category 系统通知的 channel/category 原始串，可空
     */
    fun classify(pkg: String?, category: String?): Source? = when {
        pkg == null -> null
        pkg == WECHAT_PKG -> Source.Wechat
        category == CATEGORY_SMS -> Source.Sms
        else -> null
    }

    /** 截断 + 空串归一。返回 null = 这条通知没内容可上腕，丢弃 */
    fun wechatText(title: String?, text: String?): Pair<String, String>? {
        val t = title?.trim().orEmpty()
        val c = text?.trim().orEmpty()
        if (c.isEmpty() && t.isEmpty()) return null
        val head = if (t.isEmpty()) "微信" else t.take(MAX_TITLE)
        return head to c.take(MAX_CONTENT)
    }

    /** 短信：标题=「短信 · 发件人」，正文=内容。发件人没有就只写「短信」 */
    fun smsText(sender: String?, body: String?): Pair<String, String>? {
        val c = body?.trim().orEmpty()
        if (c.isEmpty()) return null
        val s = sender?.trim().orEmpty()
        val head = if (s.isEmpty()) "短信" else "短信 · ${s.take(MAX_TITLE - 4)}"
        return head.take(MAX_TITLE) to c.take(MAX_CONTENT)
    }

    /** 来电：标题=「来电 · 号码」，正文固定一句（表端只显示两行，不整活） */
    fun phoneText(number: String?): Pair<String, String> {
        val n = number?.trim().orEmpty()
        val head = if (n.isEmpty() || n == "unknown") "来电" else "来电 · ${n.take(MAX_TITLE - 3)}"
        return head.take(MAX_TITLE) to "有人找你，接一下"
    }

    sealed class Dispatch {
        data object LinkOff : Dispatch()        // 表没连上
        data object SwitchOff : Dispatch()      // 该通道开关关了
        data object Dup : Dispatch()            // 窗口内重复（微信横幅更新会反复回调）
        data class Sent(val title: String, val content: String, val source: Source) : Dispatch()
    }

    /**
     * 三类来源共用的去重窗口：同 key 在 windowMs 内只放行一次。
     * 微信一条消息的横幅会因折叠/更新多次回调；来电 RINGING 个别 ROM 会抖第二次。
     */
    class Deduper(private val windowMs: Long = 10_000L, private val capacity: Int = 64) {
        private val seen = LinkedHashMap<String, Long>()
        fun shouldSend(key: String, nowMs: Long): Boolean {
            seen.entries.removeAll { nowMs - it.value > windowMs }
            val last = seen[key]
            if (last != null && nowMs - last <= windowMs) return false
            if (seen.size >= capacity) {
                val oldest = seen.keys.firstOrNull()
                if (oldest != null) seen.remove(oldest)
            }
            seen[key] = nowMs
            return true
        }
    }

    /**
     * 路由：开关判定 + 去重 + 送表。
     * @param linked 表是否已连上（每次现读）
     * @param enabled 通道开关（每次现读，UI 翻牌即时生效）
     * @param send 真正把 (source,title,content) 交给 StarmaxWatch；返回 false=BLE 层拒了
     * @param clock 测试可注入
     */
    class Router(
        private val linked: () -> Boolean,
        private val enabled: (Source) -> Boolean,
        private val send: (Source, String, String) -> Boolean,
        private val clock: () -> Long = System::currentTimeMillis,
    ) {
        private val dedup = Deduper()

        /** 通知监听入口：已分类的 [source] + 文案（wechatText/smsText 产出） */
        fun onNotify(source: Source, key: String, title: String, content: String): Dispatch {
            if (!linked()) return Dispatch.LinkOff
            if (!enabled(source)) return Dispatch.SwitchOff
            if (!dedup.shouldSend("$source|$key", clock())) return Dispatch.Dup
            val ok = send(source, title, content)
            return if (ok) Dispatch.Sent(title, content, source) else Dispatch.LinkOff
        }

        /** 短信广播入口（RECEIVE_SMS 通路，与通知通路共用去重窗：key=发件人|整包时间） */
        fun onSms(sender: String?, body: String?, timestamp: Long?): Dispatch {
            val (t, c) = smsText(sender, body) ?: return Dispatch.Dup
            return onNotify(Source.Sms, "$sender|$timestamp", t, c)
        }

        /** 来电入口（RINGING 且拿到号码才推；去重键=号码，防个别 ROM 抖动） */
        fun onIncomingCall(number: String?): Dispatch {
            val (t, c) = phoneText(number)
            return onNotify(Source.Phone, number ?: "unknown", t, c)
        }
    }
}
