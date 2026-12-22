package com.carpet.satdemo.app

import android.app.Notification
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
 */
class WatchNotifyListener : NotificationListenerService() {

    private val runtime: AppRuntime? get() = (application as? CarpetApp)?.appRuntime

    /** 非 Composable 上下文取 runtime 的短写法 */
    private fun app(): AppRuntime? = runtime

    /** 诊断行进工程页手表日志（12-22）：监听没被系统绑、通知被哪步拦下，页面上要能看见 */
    private fun diag(s: String) {
        runCatching { runtime?.starmaxWatch?.diagLine(s) }
    }

    override fun onListenerConnected() {
        app()?.listenerBound?.value = true
        app()?.recordWatchEvent("监听服务：系统已绑定")
        diag("通知使用权：系统已绑定监听服务（onListenerConnected）")
    }

    override fun onListenerDisconnected() {
        app()?.listenerBound?.value = false
        app()?.recordWatchEvent("监听服务：系统解绑")
        diag("通知使用权：系统解绑了监听（onListenerDisconnected）")
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        val n = sbn ?: return
        val app = runtime ?: run { return } // runtime 未就绪时丢事件但没有诊断可打——启动极早期才可能
        // 诊断专版：所有到达的通知都记一条（含将被分类丢弃的）——微信来没来、系统递没递看缓冲就知道
        if (n.packageName != application.packageName) {
            app.recordWatchEvent("到达 ${n.packageName} id=${n.id}")
        }
        // 自检回显：自家包 + 自检通知 id = "系统→监听服务"这一环已通，先于分类处理
        if (n.packageName == application.packageName && n.id == app.selfTestNotifyId) {
            app.onListenerSelfTestEcho()
            return
        }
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
        diag("通知通路收到 $source：title=${title?.take(12)} 判定中…")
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
        val key = "${n.packageName}#${n.id}#${n.postTime}"
        app.onWatchNotify(
            source = source,
            key = key,
            title = pair.first,
            content = pair.second,
            pkg = n.packageName,
        )
    }

    private fun firstNonNull(a: String?, b: String?): String? = if (!a.isNullOrBlank()) a else b
}
