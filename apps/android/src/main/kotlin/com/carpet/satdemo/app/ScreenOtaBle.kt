package com.carpet.satdemo.app

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothProfile
import android.content.Context
import com.carpet.satdemo.core.screen.ble.ScreenOtaBleProtocol
import java.util.UUID

/**
 * 圆屏 OTA 的 BLE 传输（GATT client，协议 v5，屏侧 ble_server.c L59-70/L273-357 对照）。
 *
 * GATT 面：
 * - Service `7fdd3d1c-38ea-46cf-8b46-314ecf5f240c`
 * - RX `4d593029-28a2-4a6e-a1f0-3c2d5e8f9b01`（WRITE + WRITE_NO_RSP，App→屏）
 * - TX `d75dc4ca-7b2b-4e9c-8f0a-1d2e3f4a5b6c`（READ + NOTIFY，屏→App）
 *
 * **加密不在这一层** —— 本类只搬字节：出站按 [ScreenOtaBleProtocol.chunkFrames] 分片
 * （[0xFE, idx, total, payload]，屏重组上限 8KB），入站把 0xFE 帧拼回 UTF-8 文本交给
 * [onMessage]（是明文还是 pairing_encrypted 信封，由 PairingHandshake 判，这里不判）。
 *
 * 没有单测（Robolectric 摸不到真 GATT）—— 协议正确性全在 core 的纯逻辑测试里，
 * 这层的验收是联调现场：连上、发现服务、TX notify 能进来。
 */
@SuppressLint("MissingPermission")
class ScreenOtaBle(
    private val context: Context,
    private val onMessage: (String) -> Unit,
    /** 连接/服务发现/断开的一句话状态，给 UI 与日志用 */
    private val onState: (String) -> Unit = {},
) {
    companion object {
        val SERVICE: UUID = UUID.fromString("7fdd3d1c-38ea-46cf-8b46-314ecf5f240c")
        val RX: UUID = UUID.fromString("4d593029-28a2-4a6e-a1f0-3c2d5e8f9b01")
        val TX: UUID = UUID.fromString("d75dc4ca-7b2b-4e9c-8f0a-1d2e3f4a5b6c")
        val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

        /**
         * 扫圆屏：按 Service UUID 过滤广播，找到第一台就停并回调；窗口内没找到给 [onMiss]。
         * 调用方自己判权限（BLUETOOTH_SCAN/CONNECT）——没权限就别开工，这里不吞 SecurityException。
         */
        @SuppressLint("MissingPermission")
        fun scanForScreen(
            context: Context,
            timeoutMs: Long = 10_000,
            onFound: (BluetoothDevice) -> Unit,
            onMiss: () -> Unit,
        ) {
            val adapter = context.getSystemService(android.bluetooth.BluetoothManager::class.java)?.adapter
            val scanner = adapter?.bluetoothLeScanner
            if (scanner == null) {
                onMiss()
                return
            }
            val filter = android.bluetooth.le.ScanFilter.Builder()
                .setServiceUuid(android.os.ParcelUuid(SERVICE))
                .build()
            val settings = android.bluetooth.le.ScanSettings.Builder()
                .setScanMode(android.bluetooth.le.ScanSettings.SCAN_MODE_LOW_LATENCY)
                .build()
            val handler = android.os.Handler(android.os.Looper.getMainLooper())
            var done = false
            val cb = object : android.bluetooth.le.ScanCallback() {
                override fun onScanResult(callbackType: Int, result: android.bluetooth.le.ScanResult) {
                    if (done) return
                    done = true
                    handler.removeCallbacksAndMessages(null)
                    runCatching { scanner.stopScan(this) }
                    onFound(result.device)
                }
            }
            handler.postDelayed({
                if (!done) {
                    done = true
                    runCatching { scanner.stopScan(cb) }
                    onMiss()
                }
            }, timeoutMs)
            scanner.startScan(listOf(filter), settings, cb)
        }
    }

    private var gatt: BluetoothGatt? = null
    private var rxChar: BluetoothGattCharacteristic? = null
    private var txChar: BluetoothGattCharacteristic? = null

    /** 0xFE 分片重组缓冲（屏→App 的长回执也走同一分片形） */
    private var pending: MutableMap<Int, ByteArray> = mutableMapOf()
    private var pendingTotal = -1

    fun connect(device: BluetoothDevice) {
        onState("ble-connecting")
        gatt = device.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE)
    }

    /** 发一条 JSON（明文或信封）；超过单帧的自动分片 */
    fun send(json: String) {
        val rxc = rxChar ?: run { onState("ble-rx-not-ready"); return }
        val frames = ScreenOtaBleProtocol.chunkFrames(json.toByteArray(Charsets.UTF_8))
        frames.forEachIndexed { i, f ->
            rxc.value = f
            val mode = if (i < frames.size - 1) BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
            else BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
            rxc.writeType = mode
            gatt?.writeCharacteristic(rxc) ?: onState("ble-gone")
        }
    }

    fun close() {
        gatt?.close()
        gatt = null
        rxChar = null
        txChar = null
    }

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            when (newState) {
                BluetoothProfile.STATE_CONNECTED -> {
                    onState("ble-connected")
                    g.discoverServices()
                }
                BluetoothProfile.STATE_DISCONNECTED -> {
                    onState("ble-disconnected")
                    close()
                }
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            val svc = g.getService(SERVICE)
            if (svc == null) {
                onState("ble-service-missing")
                close()
                return
            }
            rxChar = svc.getCharacteristic(RX)
            txChar = svc.getCharacteristic(TX)
            if (rxChar == null || txChar == null) {
                onState("ble-chars-missing")
                close()
                return
            }
            g.setCharacteristicNotification(txChar, true)
            txChar?.getDescriptor(CCCD)?.let {
                it.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                g.writeDescriptor(it)
            }
            onState("ble-ready")
        }

        @Deprecated("Deprecated in Java")
        override fun onCharacteristicChanged(g: BluetoothGatt, ch: BluetoothGattCharacteristic) {
            if (ch.uuid == TX) onFrame(ch.value ?: return)
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, ch: BluetoothGattCharacteristic, value: ByteArray) {
            if (ch.uuid == TX) onFrame(value)
        }
    }

    /** 单帧进来：0xFE 头的拼包，整条的直接交 */
    private fun onFrame(data: ByteArray) {
        if (data.isNotEmpty() && data[0] == 0xFE.toByte() && data.size >= ScreenOtaBleProtocol.FRAME_HEADER) {
            val idx = data[1].toInt() and 0xFF
            val total = data[2].toInt() and 0xFF
            if (pendingTotal != total) {
                pending.clear()
                pendingTotal = total
            }
            pending[idx] = data.copyOfRange(ScreenOtaBleProtocol.FRAME_HEADER, data.size)
            if (pending.size == total) {
                val whole = (0 until total).fold(ByteArray(0)) { acc, i -> acc + (pending[i] ?: ByteArray(0)) }
                pending.clear()
                pendingTotal = -1
                onMessage(whole.toString(Charsets.UTF_8))
            }
            return
        }
        onMessage(data.toString(Charsets.UTF_8))
    }
}
