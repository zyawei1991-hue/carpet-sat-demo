package com.carpet.satdemo.app

import com.carpet.satdemo.core.screen.OtaEvent
import com.carpet.satdemo.core.screen.OtaFailReason
import com.carpet.satdemo.core.screen.OtaFlow
import com.carpet.satdemo.core.screen.OtaPhase
import com.carpet.satdemo.core.screen.ScreenFwVersion
import com.carpet.satdemo.core.screen.ble.PairingEvent
import com.carpet.satdemo.core.screen.ble.PairingHandshake
import com.carpet.satdemo.core.screen.ble.ScreenOtaBleProtocol
import com.carpet.satdemo.core.screen.ble.ScreenOtaBleReply
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONObject

/**
 * 圆屏固件 OTA 的 App 侧编排（1.29.69 一期）。
 *
 * 职责边界：状态机在 core（[OtaFlow]，纯逻辑）、加密/握手在 core（[PairingHandshake]）、
 * 这里只做三件事 —— 拉 manifest、按用户动作发命令、把回执/hello/时钟翻译成事件喂状态机。
 * **IO 全部走注入**（[fetchManifest] / [onSendBle]），这个类不建线程、不碰网络，
 * 所以能在单测里拿假输入打全链。
 *
 * 配对纪律（屏侧 v5）：device.ota 只在配对确认后 120s 内受理 —— 点「升级」时还没确认就先走
 * 配对（用户短按圆屏 BOOT 键确认），确认后**立即**把命令发出去，不等、不排队。
 */
class ScreenOtaStore(
    /** 拉 stable.json（AppRuntime 好 okhttp 去做，做完把原文交回来） */
    private val fetchManifest: (String) -> ManifestResult,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {

    sealed class ManifestResult {
        data class Ok(val json: String) : ManifestResult()
        data class Err(val reason: OtaFailReason) : ManifestResult()
    }

    /** 配对会话在 UI 上的投影 */
    sealed class PairingUi {
        data object Idle : PairingUi()
        data object Handshaking : PairingUi()
        /** 屏在等用户短按 BOOT 键确认 */
        data object NeedButtonPress : PairingUi()
        /** 已确认，READY 120s 窗口内可发敏感命令 */
        data class Active(val untilMs: Long) : PairingUi()
        data class Failed(val reason: String) : PairingUi()
    }

    private val _phase = MutableStateFlow<OtaPhase>(OtaPhase.Idle)
    val phase: StateFlow<OtaPhase> = _phase

    private val _pairing = MutableStateFlow<PairingUi>(PairingUi.Idle)
    val pairing: StateFlow<PairingUi> = _pairing

    /** 屏当前固件（hello.fw 原文）。null = 还没见过来电，版本门无从谈起 */
    var screenFw: String? = null
        private set

    /** 发一帧到屏（明文或信封 JSON；0xFE 分片在传输层做） */
    var onSendBle: (String) -> Unit = {}

    /**
     * 升级链路各环节的现场提示（12-21 现场实测：点升级"没反应"是因为失败只进工程页日志，
     * 页面上看不见——扫屏中/没扫到/连上了/握手已发 等关键节点写这里，固件卡上直接显示）。
     * null = 没有进行中的升级动作。
     */
    val bleHint = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)

    /** 日志口子（默认不响；AppRuntime 接 runtime.log）。只为联调定位，不参与控制流 */
    var onLog: (String) -> Unit = {}

    /**
     * provision_v2 的凭据数据源（12-21 屏侧 v0.1.5/0.1.6 协议定稿）：
     * 返回 (ssid, password, accessToken, refreshToken)；任一必填项缺失/空白 → 返回 null，
     * 调用方跳过 provision_v2 只走 device.ota（旧轨迹），并如实提示 300s 健康验证回滚风险。
     * 数据来源见 AppRuntime.provisionCredentials：ssid/password=本机热点，token=屏账号体系
     * （App 现无该登录态——数字钥匙 Xinye 的 accessToken 是临时鉴权且非屏账号，不能挪用）。
     */
    var provisionCredentials: (() -> ProvisionCredentials?)? = null

    /** provision_v2 必填四项（屏侧 v0.1.6 定稿）；可选项在 [provisionPayload] 里按来源给 */
    data class ProvisionCredentials(
        val ssid: String,
        val password: String,
        val accessToken: String,
        val refreshToken: String,
    )

    private var handshake: PairingHandshake? = null
    private var handshakeStartedAt: Long = 0
    private var pendingUpgradeUrl: String? = null // 点了升级但要先配对：确认后自动补发
    private var manifestUrl: String = DEFAULT_MANIFEST_URL

    // ---- 用户动作 ----

    /** 查版本。屏没连上（fw 未知）直接如实报 SCREEN_OFFLINE，不查了也比不了 */
    fun check(url: String = manifestUrl) {
        manifestUrl = url
        _phase.value = OtaPhase.Checking
        val fw = screenFw
        if (fw == null) {
            _phase.value = OtaPhase.Failed(OtaFailReason.SCREEN_OFFLINE)
            return
        }
        when (val r = fetchManifest(url)) {
            is ManifestResult.Ok -> {
                val m = parseManifest(r.json)
                if (m == null) {
                    _phase.value = OtaFlow.reduce(OtaPhase.Checking, OtaEvent.ManifestError(OtaFailReason.BAD_MANIFEST))
                } else {
                    _phase.value = OtaFlow.reduce(
                        OtaPhase.Checking,
                        OtaEvent.ManifestOk(fw, m.latest, m.url, m.sha256, m.notes),
                    )
                }
            }
            is ManifestResult.Err -> _phase.value = OtaFlow.reduce(OtaPhase.Checking, OtaEvent.ManifestError(r.reason))
        }
    }

    /** 点「升级」：配对已确认就立刻发；没确认先配对（要短按 BOOT 键确认），确认后自动补发 */
    fun upgradeTapped(url: String? = null) {
        val target = url ?: (_phase.value as? OtaPhase.UpdateAvailable)?.url ?: return
        val hs = handshake
        if (hs != null && hs.isConfirmed()) {
            fireUpgrade(target)
        } else {
            // 3s 受理计时从**真发出去**才起（[fireUpgrade] 里发 UpgradeTapped）——
            // 不然用户在屏上按个键的功夫就被判 NOT_DELIVERED，那是冤案
            pendingUpgradeUrl = target
            startPairing()
        }
    }

    private fun fireUpgrade(target: String) {
        _phase.value = OtaFlow.reduce(_phase.value, OtaEvent.UpgradeTapped(clock()))
        sendOta(target)
    }

    fun retryTapped() {
        _phase.value = OtaFlow.reduce(_phase.value, OtaEvent.RetryTapped(clock()))
        if (_phase.value is OtaPhase.Checking) check()
    }

    /** 走 BLE 配对握手（发明文 hello）；用户要短按圆屏 BOOT 键确认（12-20 屏侧 1.75 屏源码终版口径） */
    fun startPairing() {
        // 12-20 联调实锤（屏侧 error_pairing_invalid_hello）：现屏是 community 模式
        // （EFUSE_AUTH 未开），pairing_auth 只认 "none"；旧默认 fleet_ecdsa_p256_v1 是
        // 设计期的假设——App 侧根本没有 fleet 验签能力（deviceProofVerifier 是恒放行桩、
        // ProofUnverified 只打日志），发 fleet 是自相矛盾。固定 "none"，等 fleet 根公钥
        // 到位、屏侧 EFUSE_AUTH 真开了，再按设备配置注入（构造参数现成）。
        val hs = PairingHandshake(pairingAuth = "none", now = clock)
        handshake = hs
        handshakeStartedAt = clock()
        _pairing.value = PairingUi.Handshaking
        bleHint.value = "配对握手已发给圆屏：请在屏上短按开机键（BOOT）确认"
        onSendBle(hs.clientHello())
    }

    // ---- 外部喂进来的事实 ----

    /** ws hello 到了（含 fw）。hello 隐含"链接回来了"——Rebooting→Verifying 靠它，版本门收口也靠它 */
    fun onScreenHello(fw: String) {
        screenFw = fw
        _phase.value = OtaFlow.reduce(_phase.value, OtaEvent.LinkUp(clock()))
        _phase.value = OtaFlow.reduce(_phase.value, OtaEvent.HelloFw(fw, clock()))
    }

    /** ws 掉线/上线（DemoRuntime 那侧的链接事件） */
    fun onLinkDropped() {
        _phase.value = OtaFlow.reduce(_phase.value, OtaEvent.LinkDropped(clock()))
    }

    fun onLinkUp() {
        _phase.value = OtaFlow.reduce(_phase.value, OtaEvent.LinkUp(clock()))
    }

    /** 1Hz 时钟（AppRuntime 的 tick 圈捎带）—— 超时判定只走这里；没流程在天上时直接回 */
    fun tick() {
        if (!OtaFlow.inFlight(_phase.value) && _pairing.value is PairingUi.Idle) return
        val at = clock()
        _phase.value = OtaFlow.reduce(_phase.value, OtaEvent.Tick(at))
        val ui = _pairing.value
        if (ui is PairingUi.Active && at >= ui.untilMs) {
            handshake?.reset()
            _pairing.value = PairingUi.Idle // 120s 过了：屏会拒命令，重新配对要用户再按一次键
        }
        // 握手阶段（等屏回 pairing_ready / 等用户按键）也要有兜底：屏没回应不能永远停在
        // 「正在与圆屏配对…」——owner 12-18 实测「点了升级文字变配对中、两边都没反应」即此。
        if (ui is PairingUi.Handshaking && at - handshakeStartedAt >= HANDSHAKE_TIMEOUT_MS) {
            handshake?.reset()
            _pairing.value = PairingUi.Failed(OtaCopy.HANDSHAKE_TIMEOUT)
        }
    }

    /** BLE notify 收到一帧（明文 JSON 或 pairing_encrypted 信封） */
    fun onBleMessage(raw: String) {
        val hs = handshake
        if (hs == null) {
            // 没在配对：裸的 ota_* 回执（未加密链路）也认，别摔了
            feedReply(ScreenOtaBleProtocol.parseReply(raw))
            return
        }
        for (ev in hs.onMessage(raw)) {
            when (ev) {
                is PairingEvent.ReadyToSendFinished -> hs.clientFinished()?.let { onSendBle(it) }
                PairingEvent.ConfirmRequired -> _pairing.value = PairingUi.NeedButtonPress
                is PairingEvent.Confirmed -> {
                    _pairing.value = PairingUi.Active(clock() + PairingHandshake.READY_TTL_MS)
                    // 12-21 屏侧 v0.1.5/0.1.6 协议：确认后**先 provision_v2 再 device.ota**
                    //（同一 120s 确认窗、此顺序——ota_starting 后屏主动断 BLE 释放内存，
                    // 再想发就发不进去了）。无凭据则跳过 provision 只走 device.ota 旧轨迹
                    //（屏 300s 健康验证没配网会回滚旧版——如实提示，不冒充）。
                    val creds = provisionCredentials?.invoke()
                    if (creds != null) {
                        onLog("OTA：发 provision_v2（热点 ${creds.ssid}），等 wifi_connecting→connected→auth_ok")
                        hs.sealCommand(provisionPayload(creds))?.let { onSendBle(it) }
                    } else {
                        onLog("OTA：无屏账号凭据，跳过 provision_v2 只发 device.ota——屏重启后 300s 健康验证若无网会回滚旧版")
                    }
                    // 点过升级在等这一刻：确认后立刻发，不等不排队（READY 只有 120s）
                    pendingUpgradeUrl?.let { fireUpgrade(it); pendingUpgradeUrl = null }
                }
                is PairingEvent.DecryptedPlain -> feedReply(ScreenOtaBleProtocol.parseReply(ev.inner))
                is PairingEvent.ScreenError -> feedReply(ScreenOtaBleReply.CommandError(ev.kind))
                PairingEvent.SessionReset -> {
                    _pairing.value = PairingUi.Failed(OtaCopy.SESSION_RESET)
                    pendingUpgradeUrl = null
                }
                is PairingEvent.Failed -> {
                    _pairing.value = PairingUi.Failed(ev.reason)
                    pendingUpgradeUrl = null
                }
                PairingEvent.ProofUnverified -> onLog("OTA 配对：device_proof 未验签（ProofUnverified，fleet 根公钥未配置，放行不冒充已验）")
                is PairingEvent.Unparsed -> feedReply(ScreenOtaBleProtocol.parseReply(ev.raw))
            }
        }
    }

    // ---- 内部 ----

    /**
     * provision_v2 明文 JSON（屏侧 v0.1.6 定稿字段）。必填四项非空；可选 ota_url/ota_force
     * 顺带带上（屏端 start_wifi_join_ota_if_requested 支持内嵌，省一轮）——ota_url 用当前
     * 暂存的升级目标，force 按 999 基线判（与 sendOta 同源，不重复实现）。
     */
    private fun provisionPayload(creds: ProvisionCredentials): String {
        val obj = org.json.JSONObject()
        obj.put("action", "provision_v2")
        obj.put("ssid", creds.ssid)
        obj.put("password", creds.password)
        obj.put("access_token", creds.accessToken)
        obj.put("refresh_token", creds.refreshToken)
        obj.put("token_type", "device")
        pendingUpgradeUrl?.let { obj.put("ota_url", it); obj.put("url", it) }
        return obj.toString()
    }

    private fun sendOta(url: String) {
        val hs = handshake
        // 999.x 老基线：屏侧版本闸（ota.c version_is_newer）会把占位版本判"不更新"而拒升，
        // device.ota 必须带 force 绕过。force 只认 999 系基线，正常版本链路（v0.1.0/v0.1.1→v0.1.2）
        // 恒不带 force，行为逐字不变 —— 判据集中在 ScreenFwVersion.isLegacyForceBaseline，两处同源。
        val force = ScreenFwVersion.isLegacyForceBaseline(screenFw)
        val cmd = ScreenOtaBleProtocol.deviceOta(url, force = force)
        val framed = hs?.sealCommand(cmd) ?: cmd // 没配对会话就发明文（回执多半是 error_pairing_confirm_required，如实进状态机）
        onSendBle(framed)
    }

    private fun feedReply(reply: ScreenOtaBleReply) {
        when (reply) {
            // 12-21 现场实测：屏「无交互、自己重启、版本没变」时 App 这头一片静默——
            // 屏到底回了什么必须可见。认不出的回执不再悄悄吞，原样进日志；
            // 关键节点（开始下载/报错/进度）同步上固件卡提示行。
            is ScreenOtaBleReply.Unparsed -> {
                onLog("OTA 回执（认不出）：${reply.raw.take(160)}")
                bleHint.value = "屏回了一条认不出格式的回执：${reply.raw.take(80)}（截图发我）"
            }
            else -> {}
        }
        // 回执正文同步到固件卡提示行（ota_starting/error_*/进度都能看见）
        onLog("OTA 回执：${reply::class.simpleName} $reply".take(200))
        if (reply is ScreenOtaBleReply.Unparsed) return // 认不出的不改变状态，别猜
        _phase.value = OtaFlow.reduce(_phase.value, OtaEvent.BleReply(reply, clock()))
    }

    data class Manifest(val latest: String, val url: String, val sha256: String?, val size: Long?, val notes: String?)

    companion object {
        /**
         * stable.json 的默认地址（12-21 B 方案定稿，owner 拍板）：换到新机2 服务器
         * go.digivita.fit。旧常量指 qoder.zone 镜像站（12-15 从 raw.githubusercontent 因国内
         * 直连不稳换过来，又因 Sites 写侧持续不可用停在旧内容），latest 仍是 v0.1.4 ≤ 屏已刷
         * v0.1.5，App 判 UpToDate 显示「已是最新版本」挡住 OTA 入口——本次一并修正。
         * jsDelivr 系镜像的 5 分钟边缘缓存口径不再适用：新机2 是自建源，改清单即时生效。
         */
        const val DEFAULT_MANIFEST_URL =
            "https://go.digivita.fit/ota/stable.json"
        /**
         * 握手阶段兜底时长。12-20 与屏侧对齐拉到 120s：屏侧配对卡上屏后起 60s 确认定时器
         * （状态机确认窗 120s），App 原 15s 会在用户还在看卡/找键的功夫就把配对掐了
         * ——App 先超时报错、屏还挂着卡等按键，两边各说各话。现在与 [PairingHandshake]
         * 的 READY 窗（120s）同长，谁先到点谁先收，用户按键落在窗内的概率最大。
         */
        const val HANDSHAKE_TIMEOUT_MS = 120_000L

        /**
         * stable.json 五字段：latest / url / sha256 / size / notes。
         * latest、url 必须在且版本号解析得出来；sha256 是**整包 bin 的文件哈希**（App 缓存/对比用，
         * 屏自己验签名链）—— 缺了照样能升级，只是没法做缓存对账，如实留 null。
         */
        fun parseManifest(json: String): Manifest? {
            return try {
                val o = JSONObject(json)
                val latest = o.getString("latest")
                val url = o.getString("url")
                // 版本解析不了就不当 manifest 用（BAD_MANIFEST 与"已是最新"是两件事）
                com.carpet.satdemo.core.screen.ScreenFwVersion.parse(latest) ?: return null
                if (!url.startsWith("https://")) return null // 屏只认 HTTPS
                Manifest(
                    latest = latest,
                    url = url,
                    sha256 = o.optString("sha256").ifBlank { null },
                    size = if (o.has("size")) o.getLong("size") else null,
                    notes = o.optString("notes").ifBlank { null },
                )
            } catch (_: Exception) {
                null
            }
        }
    }
}
