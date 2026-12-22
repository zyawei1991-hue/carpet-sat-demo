package com.carpet.satdemo.app

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.provider.Telephony
import android.telephony.TelephonyManager
import androidx.core.content.ContextCompat
import com.carpet.satdemo.core.watch.NotifyForward

/**
 * 来电 + 短信两条广播通路（12-22）。与通知监听通路互补：
 *
 * - **来电**：通知监听拿不到稳定及时的拨号界面事件，正路是 ACTION_PHONE_STATE（要
 *   READ_PHONE_STATE，用户在固件卡上点「授权」现场批）。只在 RINGING 且有来电号码时推一次，
 *   去重交给 [NotifyForward.Router]（防个别 ROM 抖动重发）。
 * - **短信**：RECEIVE_SMS 批了就收 NEW_SMS 广播直接推——这是通知使用权没给时的备用路；
 *   两路都通时共用同一去重窗（Router 内部按 发件人|时间戳 键），不会推两遍。
 *
 * 注册时机在 AppRuntime.startMonitors()（幂等）+ 权限批下来后补挂；没授权就跳过注册，不弹脸。
 */
class WatchNotifyFeed(
    private val context: Context,
    private val router: NotifyForward.Router,
    private val note: (String) -> Unit,
) {
    private var callUp = false
    private var smsUp = false

    private val callReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, i: Intent?) {
            if (i?.action != TelephonyManager.ACTION_PHONE_STATE_CHANGED) return
            // 系统这条广播的 extras 就是裸 "state"/"incoming_number"（Telephony 没有公开常量类，
            // 个别 SDK 的 Telephony.ExtraState 拼法不同）——按官方文档的键名直接取
            val state = i.getStringExtra("state")
            val number = i.getStringExtra("incoming_number")?.trim().orEmpty()
            // 12-22 诊断留痕：广播到底到没到、系统给没给号码，页面上当场看（RINGING 才往下走）
            if (state != "IDLE" && state != "OFFHOOK") {
                note("来电广播：state=$state 号码=${number.ifEmpty { "(系统没给)" }}")
            }
            if (state != "RINGING") return
            val d = router.onIncomingCall(number.ifEmpty { null })
            note("来电上腕：$d")
        }
    }

    private val smsReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, i: Intent?) {
            if (i?.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION) return
            val parts = Telephony.Sms.Intents.getMessagesFromIntent(i)
            if (parts == null || parts.isEmpty()) { note("短信广播到了但解析不出消息体"); return }
            val first = parts.first()
            val sender = runCatching { first.originatingAddress }.getOrNull()
            val body = parts.joinToString("") { runCatching { it.messageBody }.getOrNull().orEmpty() }
            val ts = runCatching { first.timestampMillis }.getOrNull()
            note("短信广播：sender=$sender 长度=${body.length}")
            val d = router.onSms(sender, body, ts)
            note("短信上腕：$d")
        }
    }

    /** 有权限才注册；重复调用幂等。API34 起注册系统广播必须显式带导出标志，用 NOT_EXPORTED */
    fun start() {
        if (!callUp && granted(Manifest.permission.READ_PHONE_STATE)) {
            runCatching {
                ContextCompat.registerReceiver(
                    context, callReceiver, IntentFilter(TelephonyManager.ACTION_PHONE_STATE_CHANGED),
                    ContextCompat.RECEIVER_NOT_EXPORTED,
                )
                callUp = true
                note("来电监听已挂上")
            }
        }
        if (!smsUp && granted(Manifest.permission.RECEIVE_SMS)) {
            runCatching {
                ContextCompat.registerReceiver(
                    context, smsReceiver, IntentFilter(Telephony.Sms.Intents.SMS_RECEIVED_ACTION),
                    ContextCompat.RECEIVER_NOT_EXPORTED,
                )
                smsUp = true
                note("短信监听已挂上（RECEIVE_SMS 通路）")
            }
        }
    }

    private fun granted(p: String): Boolean =
        ContextCompat.checkSelfPermission(context, p) == PackageManager.PERMISSION_GRANTED
}
