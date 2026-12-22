package com.carpet.satdemo.app

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.Build
import com.carpet.satdemo.core.watch.NotifyForward
import com.carpet.satdemo.core.watch.WatchBridge
import com.starmax.bluetoothsdk.MapStarmaxNotify
import com.starmax.bluetoothsdk.StarmaxSend
import com.starmax.bluetoothsdk.data.MessageType
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.ArrayDeque
import java.util.UUID

/**
 * 星迈/即米（Starmax）运动健康手表通道 —— 真表打通的 BLE 层。
 *
 * SDK（bluetoothsdk-release.aar）只做 Protobuf 命令帧编解码，BLE 扫描/连接/MTU/NOTIFY
 * 要宿主自己写（官方 demo 用 FastBle，这里沿用本工程 [BleBytePipe] 那套原生 GATT 纪律，
 * 不引入 FastBle）。GATT UUID 来自官方 demo 源码 BleViewModel.kt 逐字抄录，是 Nordic UART
 * 标准服务；sendMessage 的帧由 SDK 的 [StarmaxSend] 纯编码器生成，我们不碰 Protobuf 字节。
 *
 * 实现 [WatchBridge.WatchTransport]，因此 [WatchBridge.Pusher] 的告警上腕链路（含完整 11 条
 * 红线闸）只需把 transport 换成本类即可端到端跑通。默认不连、不推——工程页显式操作才动。
 *
 * 真机纪律：GATT 回调 Robolectric 摸不到，正确性靠真表联调；本类不写任何红线文案，
 * 文案纪律全在 core [WatchBridge] 里量过。
 */
@SuppressLint("MissingPermission")
class StarmaxWatch(private val context: Context) : WatchBridge.WatchTransport {

    companion object {
        // 官方 demo BleViewModel.kt 的 4 个 UUID（Nordic UART / 6e40000x）
        private val SERVICE = UUID.fromString("6e400001-b5a3-f393-e0a9-e50e24dcca9d")
        private val WRITE = UUID.fromString("6e400002-b5a3-f393-e0a9-e50e24dcca9d")
        private val NOTIFY = UUID.fromString("6e400003-b5a3-f393-e0a9-e50e24dcca9d")
        private val CCCD = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
    }

    /** idle / scanning / connecting / linked / disconnected / failed:<code> */
    private val _state = MutableStateFlow("idle")
    val state: StateFlow<String> = _state

    /** 工程页日志：连接步骤、MTU、收包回执逐行写这里 */
    private val _log = MutableStateFlow("")
    val log: StateFlow<String> = _log

    private var gatt: BluetoothGatt? = null
    private var writeChar: BluetoothGattCharacteristic? = null
    private var chunkSize = 20
    private val outQueue = ArrayDeque<ByteArray>()
    private var writing = false
    private val found = LinkedHashMap<String, BluetoothDevice>()

    // 12-22 现场反馈：微信/短信/来电大多在 App 退后台时进来，此时链路常已掉
    // （截图里 LINKED→断开 反复出现），回连原来只挂在"回前台"——后台永远接不回来。
    // 意外断开自动回连（封顶 5 次、2s 起步 15s 封顶）；手动「断开」不触发。
    private val main = Handler(Looper.getMainLooper())
    private var reconnectTries = 0
    private var manualDown = false

    /** 扫到的设备 `MAC|名称|RSSI`，供工程页点选 */
    private val _devices = MutableStateFlow<List<String>>(emptyList())
    val devices: StateFlow<List<String>> = _devices

    /**
     * 判别实验开关（12-21 新机2 反编译结论：Other=18 是 fromEnumType 的兜底/未识别类型，
     * 固件大概率没有渲染分支——「回 ACK 无反应」最可疑点）。false=Other（现状），
     * true=Wechat(10) 专属图标类型；同文案各推一次即可判别是类型问题还是通知开关问题。
     */
    val judgeWechat = MutableStateFlow(false)

    private fun line(s: String) {
        _log.value = if (_log.value.isEmpty()) s else _log.value + "\n" + s
    }

    /** 通知通路的诊断行也进这块日志（12-22）：事件到了哪一环、被谁拦下，页面上直接看 */
    fun diagLine(s: String) = line(s)

    fun scan() {
        val adapter: BluetoothAdapter = (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)
            ?.adapter ?: run { _state.value = "failed:no-adapter"; return }
        val scanner = adapter.bluetoothLeScanner ?: run { _state.value = "failed:no-scanner"; return }
        found.clear()
        _devices.value = emptyList()
        // 12-21 现场实测：无过滤会刷进一屏无关蓝牙设备。只收名称含 GTR 的（GTR2-1BT1 等）——
        // 不用 ScanFilter.setDeviceName（那是精确等值匹配，"GTR2" 匹配不到 "GTR2-1BT1"），回调里判
        line("开始扫描（只显示名称含 GTR 的手表）…")
        _state.value = "scanning"
        runCatching { scanner.stopScan(scanCb) }
        val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
        scanner.startScan(null, settings, scanCb)
    }

    fun stopScan() {
        val scanner = (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)
            ?.adapter?.bluetoothLeScanner
        runCatching { scanner?.stopScan(scanCb) }
    }

    /**
     * App 启动时自动回连上次配对成功的手表（12-21 现场反馈：每次重开 App 都要重新扫表配对）。
     * 没有记录/表不在旁边就静默失败（状态回 idle），不打扰——扫表入口照常可用。
     */
    fun autoReconnect() {
        manualDown = false
        val mac = lastMac() ?: return
        if (_state.value == "linked" || _state.value == "connecting") return
        val adapter = (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter ?: return
        val dev = runCatching { adapter.getRemoteDevice(mac) }.getOrNull() ?: return
        // connect() 只认 found 表里的设备（防误连没见过的 MAC）——回连的 MAC 是我们自己存的，登记进去
        found[mac] = dev
        line("自动回连上次的手表 $mac …")
        connect(mac)
    }

    private fun lastMac(): String? = runCatching {
        context.getSharedPreferences("watch_link", Context.MODE_PRIVATE).getString("last_mac", null)
    }.getOrNull()

    /** 意外断开后的自动回连（12-22）：后台也能接回链路，通知上腕才有"随时在线"的底 */
    private fun scheduleReconnect() {
        val mac = lastMac() ?: return
        if (reconnectTries >= 5) {
            line("回连 5 次没成，停止重试（回到 App 页面会再试）")
            return
        }
        reconnectTries++
        val delay = minOf(2_000L * reconnectTries, 15_000L)
        line("表断了，${delay / 1000}s 后自动回连（第 $reconnectTries/5 次）…")
        main.postDelayed({
            if (_state.value == "linked" || _state.value == "connecting") return@postDelayed
            val adapter = (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter ?: return@postDelayed
            val dev = runCatching { adapter.getRemoteDevice(mac) }.getOrNull() ?: return@postDelayed
            found[mac] = dev
            line("自动回连上次的手表 $mac …")
            connect(mac)
        }, delay)
    }

    private val scanCb = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val dev = result.device
            val nm = dev.name ?: result.scanRecord?.deviceName ?: ""
            // 只收 GTR 系（12-21 现场口径：GTR2-1BT1 能过，无关设备不进列表）
            if (!nm.contains("GTR", ignoreCase = true)) return
            val addr = dev.address ?: return
            if (found.containsKey(addr)) return
            found[addr] = dev
            val uuids = result.scanRecord?.serviceUuids?.joinToString(",") { it.uuid.toString() } ?: "-"
            _devices.value = found.map { (a, d) -> "$a|${d.name ?: "(无名)"}|${result.rssi}" }
            // 广播里带 6e400001 的高亮出来——大概率就是表
            val tag = if (uuids.contains("6e400001", ignoreCase = true)) " ★手表候选" else ""
            line("发现 $addr 名称=${dev.name ?: "(无名)"} RSSI=${result.rssi} UUID=[$uuids]$tag")
        }

        override fun onScanFailed(errorCode: Int) {
            _state.value = "failed:$errorCode"
            line("扫描失败，错误码=$errorCode")
        }
    }

    /** 连 MAC。连上后 MTU→discover→开 notify+CCCD，全程原生 GATT。 */
    fun connect(address: String) {
        val dev = found[address] ?: run { line("没有这个设备：$address，先扫一次"); return }
        stopScan()
        _state.value = "connecting"
        line("连接 $address (${dev.name ?: "(无名)"}) …")
        @Suppress("DEPRECATION")
        if (Build.VERSION.SDK_INT >= 26) {
            // 12-22 现场二修：原用 PHY_LE_CODED（长距编码 PHY），GTR2 这类表只支持 1M PHY，
            // 鸿蒙机上"连上即断"（截图 LINKED→state=0 反复）的头号嫌疑。官方 demo（FastBle）
            // 不指定 phy——跟着官方走，去掉 phy 参数让系统用默认 1M
            dev.connectGatt(context, false, gattCb, BluetoothDevice.TRANSPORT_LE)
        } else {
            dev.connectGatt(context, false, gattCb, BluetoothDevice.TRANSPORT_LE)
        }
    }

    private val gattCb = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            line("gatt state=$newState status=$status")
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                g.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_BALANCED)
                if (Build.VERSION.SDK_INT >= 21) g.requestMtu(500) else g.discoverServices()
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                _state.value = "disconnected"
                line("断开")
                g.close()
                if (!manualDown) scheduleReconnect()
            }
        }

        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) {
            line("MTU=$mtu")
            if (mtu > 3) chunkSize = mtu - 3
            g.discoverServices()
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            if (status != BluetoothGatt.GATT_SUCCESS) { line("discover failed: $status"); return }
            val svc = g.getService(SERVICE) ?: run { line("no 6e400001 service"); return }
            val notifyChar = svc.getCharacteristic(NOTIFY) ?: run { line("no 6e400003 notify"); return }
            writeChar = svc.getCharacteristic(WRITE) ?: run { line("no 6e400002 write"); return }
            if (!g.setCharacteristicNotification(notifyChar, true)) { line("enable notify failed"); return }
            notifyChar.getDescriptor(CCCD)?.let { d ->
                d.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                g.writeDescriptor(d)
                return // 等 CCCT 写回调再宣布 linked
            }
            linked(g)
        }

        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) {
            if (d.uuid == CCCD) {
                if (status == BluetoothGatt.GATT_SUCCESS) linked(g) else line("CCCD write failed: $status")
            } else {
                pumpNext()
            }
        }

        @Suppress("DEPRECATION")
        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            writing = false
            if (status != BluetoothGatt.GATT_SUCCESS) line("write failed: $status")
            pumpNext()
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
            if (c.uuid != NOTIFY) return
            @Suppress("DEPRECATION")
            val data: ByteArray? = if (Build.VERSION.SDK_INT >= 33) c.getValue() else c.value
            if (data == null || data.isEmpty()) return
            val bytes = data // 智能转换后的非空局部
            // 交给 SDK 解析（纯 CPU，不碰 BLE），把收到的回执打出来供真表联调
            val parsed = runCatching { MapStarmaxNotify().notify(bytes) }.getOrNull()
            line("← 收包 ${bytes.size}B type=${parsed?.type} obj=${parsed?.obj}")
        }
    }

    private fun linked(g: BluetoothGatt) {
        gatt = g
        _state.value = "linked"
        reconnectTries = 0
        // 12-21 现场实测：重开 App 要重新扫表配对，很烦（华为表蓝牙开着会自动回连）——
        // 配对成功的 MAC 记到 prefs，下次 App 启动时 autoReconnect 直接连它
        runCatching {
            g.device?.address?.let { mac ->
                context.getSharedPreferences("watch_link", Context.MODE_PRIVATE)
                    .edit().putString("last_mac", mac).apply()
            }
        }
        line("LINKED（已连上手表，MTU 分片=$chunkSize）")
        pumpNext()
    }

    fun disconnect() {
        manualDown = true
        main.removeCallbacksAndMessages(null)
        gatt?.close()
        gatt = null
        writeChar = null
        _state.value = "idle"
        line("已断开")
    }

    /**
     * 通道 → SDK 消息类型（12-22 通知上腕）。类型码从 aar 的 MessageType 静态构造器实读：
     * Phone=1、Sms=2、Wechat=10、Other=18。告警路径维持判别实验语义不动；
     * 通知路径按通道给真实类型，绕开「Other 兜底类型表端不渲染」这个最可疑点。
     */
    internal fun messageTypeFor(source: NotifyForward.Source, judge: Boolean): MessageType = when (source) {
        NotifyForward.Source.Alert -> if (judge) MessageType.Wechat else MessageType.Other
        NotifyForward.Source.Wechat -> MessageType.Wechat
        NotifyForward.Source.Sms -> MessageType.Sms
        NotifyForward.Source.Phone -> MessageType.Phone
    }

    /**
     * 实现 [WatchBridge.WatchTransport]：把一条腕上消息用 SDK 编码成 Protobuf 帧写出。
     * @return true=帧已成功投递到 BLE 写队列（真表是否显示由 onCharacteristicChanged 回执体现）
     */
    override fun send(message: WatchBridge.WatchMessage): Boolean {
        val g = gatt ?: run { line("未连接，拒推"); return false }
        if (_state.value != "linked") { line("未 LINKED，拒推"); return false }
        // 告警走判别开关；微信/短信/来电按通道真实类型（12-22）
        val mt = messageTypeFor(message.source, judgeWechat.value)
        val frame = runCatching {
            StarmaxSend().sendMessage(mt, message.title, message.content)
        }.getOrElse {
            line("SDK 编码失败：${it.message}")
            return false
        }
        line("推送「${message.title}」→ ${message.content}（${frame.size}B 帧，类型=${mt.name}）")
        write(frame)
        return true
    }

    /** 配对握手：连上后先 pair，部分手表不配对不收推送 */
    fun pair() {
        val frame = runCatching { StarmaxSend().pair() }.getOrElse { line("pair 编码失败：${it.message}"); return }
        line("发送配对帧（${frame.size}B）")
        write(frame)
    }

    private fun write(bytes: ByteArray) {
        synchronized(outQueue) {
            var i = 0
            while (i < bytes.size) {
                val end = minOf(i + chunkSize, bytes.size)
                outQueue.add(bytes.copyOfRange(i, end))
                i = end
            }
        }
        pumpNext()
    }

    private fun pumpNext() {
        if (_state.value != "linked" || writing) return
        val chunk = synchronized(outQueue) { outQueue.pollFirst() } ?: return
        val g = gatt ?: return
        val c = writeChar ?: return
        writing = true
        @Suppress("DEPRECATION")
        val ok = if (Build.VERSION.SDK_INT >= 33) {
            g.writeCharacteristic(c, chunk, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT) == BluetoothGatt.GATT_SUCCESS
        } else {
            c.value = chunk
            g.writeCharacteristic(c)
        }
        if (!ok) { writing = false; line("write 发起失败") }
    }
}
