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
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.Build
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * 真表 BLE 探测器（**只读**，不写任何 characteristic）。
 *
 * 星迈 SDK 是私有 aar，GATT service/characteristic UUID 和 Protobuf 命令帧格式都封在 SDK 里，
 * 文档不给。所以要接真表，第一步必须先用真机把它广播出来——这个探测器就是干这件事：
 * - [scan] 扫所有 BLE 广播（不按 UUID 过滤，因为还不知道手表的 UUID），列设备名/MAC/RSSI；
 * - [connect] 连上选中的设备，枚举全部 service → characteristic → descriptor 的 UUID + 属性，
 *   连同协商出来的 MTU 一起，逐行写进 [report]；
 * - 老板拿真表跑一次，把 [report] 回传，就能拿到接入 SDK 所需的全部 GATT 参数。
 *
 * 和 [BleBytePipe]/[ScreenOtaBle] 一样，GATT 那层 Robolectric 摸不到，正确性靠真机联调。
 * 本类刻意**不碰**那两条链路、不写 CCCD、不发命令——探测阶段只读，零副作用。
 */
@SuppressLint("MissingPermission")
class WatchProbe(private val context: Context) {

    /** idle / scanning / connecting / connected / disconnected / failed:<code> */
    private val _state = MutableStateFlow("idle")
    val state: StateFlow<String> = _state

    /** 扫到的设备，`MAC|名称|RSSI`，供 UI 列表点选 */
    private val _devices = MutableStateFlow<List<String>>(emptyList())
    val devices: StateFlow<List<String>> = _devices

    /** 探测报告：逐行的 UUID/属性/MTU，UI 直接显示，老板可整段复制回传 */
    private val _report = MutableStateFlow("")
    val report: StateFlow<String> = _report

    private var gatt: BluetoothGatt? = null
    private val found = LinkedHashMap<String, BluetoothDevice>()
    private var scanCbRef: ScanCallback? = null

    private fun line(s: String) {
        _report.value = if (_report.value.isEmpty()) s else _report.value + "\n" + s
    }

    fun scan() {
        val adapter: BluetoothAdapter = (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)
            ?.adapter ?: run { _state.value = "failed:no-adapter"; return }
        val scanner = adapter.bluetoothLeScanner ?: run { _state.value = "failed:no-scanner"; return }
        found.clear()
        _devices.value = emptyList()
        _report.value = "开始扫描（只显示 GTR2 系手表，其余 BLE 设备已过滤）…"
        _state.value = "scanning"
        runCatching { scanner.stopScan(scanCb) } // 上一轮若还挂着先停，避免 OUT_OF_HARDWARE_RESOURCES(5)
        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()
        // 12-21 用户实测：不过滤会刷进一屏无关蓝牙设备（BTM0573173 等）。
        // ScanFilter 按广播名前缀过滤比拿到结果再删更省电也更准；GTR2 前缀大小写都收
        val gtr2Filter = ScanFilter.Builder().setDeviceName("GTR2").build()
        val prefixCb = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val name = result.device?.name ?: result.scanRecord?.deviceName ?: ""
                if (name.startsWith("GTR2", ignoreCase = true)) scanCb.onScanResult(callbackType, result)
            }
        }
        scanCbRef = prefixCb
        scanner.startScan(listOf(gtr2Filter), settings, prefixCb)
    }

    private val scanCb = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val dev = result.device
            val name = dev.name ?: result.scanRecord?.deviceName ?: "(无名)"
            val addr = dev.address ?: return
            if (found.containsKey(addr)) return
            found[addr] = dev
            val uuids = result.scanRecord?.serviceUuids?.joinToString(",") { it.uuid.toString() } ?: "-"
            _devices.value = found.map { (a, d) ->
                "$a|${d.name ?: "(无名)"}|${result.rssi}"
            }.toList()
            line("发现 $addr  名称=$name  RSSI=${result.rssi}  广播UUID=[$uuids]")
        }

        override fun onScanFailed(errorCode: Int) {
            _state.value = "failed:$errorCode"
            line("扫描失败，错误码=$errorCode（1=上一轮还在扫 2=没注册 3=系统内部 4=不支持 5=硬件资源用尽）")
        }
    }

    /** 按 MAC 连接。连上后请求 MTU，再枚举全部 GATT。只读，不写任何值。 */
    fun connect(address: String) {
        val dev = found[address] ?: run { line("没有这个设备：$address，先扫一次"); return }
        stopScan()
        _state.value = "connecting"
        line("连接 $address (${dev.name ?: "(无名)"}) …")
        @Suppress("DEPRECATION")
        if (Build.VERSION.SDK_INT >= 26) {
            dev.connectGatt(context, false, gattCb, BluetoothDevice.TRANSPORT_LE, BluetoothDevice.PHY_LE_CODED)
        } else {
            dev.connectGatt(context, false, gattCb, BluetoothDevice.TRANSPORT_LE)
        }
    }

    private fun stopScan() {
        val adapter = (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
        runCatching { adapter?.bluetoothLeScanner?.stopScan(scanCb) }
    }

    private val gattCb = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            when (newState) {
                BluetoothProfile.STATE_CONNECTED -> {
                    gatt = g
                    _state.value = "connected"
                    line("GATT 连上，status=$status；请求 MTU…")
                    if (Build.VERSION.SDK_INT >= 21) g.requestMtu(500) else g.discoverServices()
                }
                BluetoothProfile.STATE_DISCONNECTED -> {
                    _state.value = "disconnected"
                    line("GATT 断开，status=$status")
                    g.close()
                }
            }
        }

        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) {
            line("MTU=$mtu（status=$status），可用负载≈${mtu - 3} 字节；开始枚举服务…")
            g.discoverServices()
        }

        @Suppress("DEPRECATION")
        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            if (status != BluetoothGatt.GATT_SUCCESS) {
                line("服务发现失败 status=$status")
                return
            }
            val services = g.services
            line("枚举到 ${services.size} 个 service：")
            services.forEach { svc ->
                line("  SERVICE ${svc.uuid}")
                svc.characteristics.forEach { c ->
                    line("    CHAR ${c.uuid}  属性=${props(c.properties)}")
                    c.descriptors.forEach { d ->
                        line("      DESC ${d.uuid}")
                    }
                }
            }
            line("—— 探测完成：请把以上全部内容复制回传 ——")
        }
    }

    @Suppress("DEPRECATION")
    private fun props(p: Int): String = buildList {
        if (p and BluetoothGattCharacteristic.PROPERTY_READ != 0) add("READ")
        if (p and BluetoothGattCharacteristic.PROPERTY_WRITE != 0) add("WRITE")
        if (p and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE != 0) add("WRITE_NO_RSP")
        if (p and BluetoothGattCharacteristic.PROPERTY_NOTIFY != 0) add("NOTIFY")
        if (p and BluetoothGattCharacteristic.PROPERTY_INDICATE != 0) add("INDICATE")
        if (p and BluetoothGattCharacteristic.PROPERTY_SIGNED_WRITE != 0) add("SIGNED_WRITE")
    }.joinToString("/").ifEmpty { "-" }

    fun disconnect() {
        gatt?.close()
        gatt = null
        stopScan()
    }
}
