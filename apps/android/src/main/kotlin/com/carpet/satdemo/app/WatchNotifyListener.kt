package com.carpet.satdemo.app

import android.app.Notification
import android.os.Handler
import android.os.Looper
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.carpet.satdemo.core.watch.NotifyForward

/**
 * 通知使用权通路（12-22 微信/短信上腕的主干道）。
 *
 * Android 拿第三方 App 消息的唯一正路就是 NotificationListenerService——用户在
 * 「设置 → 通知 → 设备与应用通知 → 通知使用权」勾选本 App 后系统才会回调这里。
 * 本类只做三件事：认包/认类别、抠 extras 文本、把 (source,title,text) 交给
 * [AppRuntime.watchNotifyRouter] 量分类/去重/开关。抓不到内容（用户关了通知、
 * 或微信开了「详情隐藏」）就干脆不推，绝不编造占位文案。
 *
 * 微信的 EXTRA_TITLE=联系人/群名，EXTRA_TEXT=消息正文；折叠汇总条（大标题形如
 * 「x 条新消息」）没有联系人语义，用 postTime+id 做去重键照推，内容就是系统给的原文。
 *
 * **轮询兜底（12-22 三轮）**：owner 真机（华为 BRA-AL00/鸿蒙）实测——监听绑定成功、
 * 自家通知能回调，但微信真实消息 posted 一条不回；来电广播也疑似只发 IDLE。
 * 华为 ROM 对 posted 回调有省电抑制是已知行为。对策：绑定后每 4 秒主动拉一次
 * activeNotifications 快照对比增量（getActiveNotifications 是独立 IPC，不依赖
 * posted 回调），同一去重键保证不会推两遍——回调路和轮询路哪个通走哪个。
 */
class WatchNotifyListener : NotificationListenerService() {

    private val runtime: AppRuntime? get() = (application as? CarpetApp)?.appRuntime

    /** 非 Composable 上下文取 runtime 的短写法 */
    private fun app(): AppRuntime? = runtime

    /** 诊断行进工程页手表日志（12-22）：监听没被系统绑、通知被哪步拦下，页面上要能看见 */
    private fun diag(s: String) {
        runCatching { runtime?.starmaxWatch?.diagLine(s) }
    }

    // ---- 轮询兜底（12-22 三轮）----

    private val poll = Handler(Looper.getMainLooper())
    private val polledKeys = LinkedHashSet<String>() // 轮询已处理过的通知键，防重复
    private var pollUp = false

    private val pollTask = object : Runnable {
        override fun run() {
            runCatching {
                activeNotifications?.forEach { sbn -> handleSbn(sbn, via = "轮询") }
            }.onFailure { diag("轮询失败：${it.message}") }
            poll.postDelayed(this, 4_000L)
        }
    }

    private fun startPoll() {
        if (pollUp) return
        pollUp = true
        poll.postDelayed(pollTask, 4_000L)
        diag("轮询兜底已开（每 4s 拉一次系统通知，防华为不回调 posted）")
    }

    private fun stopPoll() {
        pollUp = false
        poll.removeCallbacks(pollTask)
    }

    override fun onListenerConnected() {
        app()?.listenerBound?.value = true
        app()?.recordWatchEvent("监听服务：系统已绑定")
        diag("通知使用权：系统已绑定监听服务（onListenerConnected）")
        startPoll()
    }

    override fun onListenerDisconnected() {
        app()?.listenerBound?.value = false
        app()?.recordWatchEvent("监听服务：系统解绑")
        diag("通知使用权：系统解绑了监听（onListenerDisconnected）")
        stopPoll()
    }

    override fun onDestroy() {
        stopPoll()
        super.onDestroy()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        val n = sbn ?: return
        handleSbn(n, via = "回调")
    }

    /** 统一处理一条通知（回调路与轮询路共用；via 记来源便于定位哪条路在工作） */
    private fun handleSbn(n: StatusBarNotification, via: String) {
        val app = runtime ?: return // runtime 未就绪时丢事件——启动极早期才可能
        // 自检回显：自家包 + 自检通知 id = "系统→监听服务"这一环已通，先于分类处理
        if (n.packageName == application.packageName) {
            if (n.id == app.selfTestNotifyId && via == "回调") app.onListenerSelfTestEcho()
            return
        }
        // 轮询路会反复见到同一条通知：先按键去重，微信连发的更新交给路由去重兜底
        val skey = "${n.packageName}#${n.id}#${n.postTime}"
        if (via == "轮询") {
            synchronized(polledKeys) {
                if (!polledKeys.add(skey)) return
                if (polledKeys.size > 128) polledKeys.remove(polledKeys.first())
            }
        }
        // 诊断专版：所有到达的通知都记一条（含将被分类丢弃的）——微信来没来、走哪条路，看缓冲就知道
        app.recordWatchEvent("到达 ${n.packageName} id=${n.id} via=$via")
        val extras = n.notification?.extras ?: return
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()
        val text = firstNonNull(
            extras.getCharSequence(Notification.EXTRA_TEXT)?.toString(),
            extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString(),
        )
        val source = NotifyForward.classify(n.packageName, n.notification.category)
        // 只对关心的包留痕，别的 App 通知不刷屏
        if (source == null) {
            if (n.packageName == NotifyForward.WECHAT_PKG) {
                diag("微信通知缺识别信息：category=${n.notification?.category} title=$title text=$text")
            }
            return
        }
        diag("通知通路收到 $source（$via）：title=${title?.take(12)} 判定中…")
        val pair = when (source) {
            NotifyForward.Source.Wechat -> NotifyForward.wechatText(title, text) ?: run {
                diag("$source 通知无可上腕内容（用户关了通知详情/微信隐藏）"); return
            }
            NotifyForward.Source.Sms -> NotifyForward.smsText(title, text) ?: run {
                diag("$source 通知无可上腕内容"); return
            }
            else -> return // 分类函数今天只会给这两类，兜底写死防以后扩类漏改
        }
        // 同一条通知的 posted 回调会因更新反复来（微信连发尤其明显）：包名+通知id+postTime 当键
        app.onWatchNotify(
            source = source,
            key = skey,
            title = pair.first,
            content = pair.second,
            pkg = n.packageName,
        )
    }

    private fun firstNonNull(a: String?, b: String?): String? = if (!a.isNullOrBlank()) a else b
}
