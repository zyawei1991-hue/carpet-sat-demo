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
import java.util.ArrayDeque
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
 * （`[0xFE, idx, total, payload]`，屏重组上限 8KB），入站把 0xFE 帧拼回 UTF-8 文本交给
 * [onMessage]（是明文还是 pairing_encrypted 信封，由 PairingHandshake 判，这里不判）。
 *
 * ## 12-20 联测实锤的两条坑（本版修掉，别再犯）：
 *
 * 1. **Android BLE 栈同一时刻只认一笔 GATT 操作**。旧版在 `onServicesDiscovered` 里发完
 *    CCCD 描述符写就立刻 `ble-ready`，宿主毫秒级跟进 `writeCharacteristic`——撞上还在途的
 *    描述符写，第二笔被栈静默丢弃（返回值还没人看），屏侧零配对帧、App 侧 15s 超时，
 *    两边各自等一个永远不来的对方。现在 **`ble-ready` 后移到 `onDescriptorWrite` 成功之后**。
 * 2. **多帧连发同样是裸奔**：旧版 `forEachIndexed` 不等 `onCharacteristicWrite` 就发下一帧，
 *    还逐帧改同一个 characteristic 对象。现在出站走**一次一帧的队列**，上一帧的回调（或
 *    一次拒绝重试）推进下一帧；`writeCharacteristic`/`writeDescriptor` 返回 false 报
 *    `ble-write-rejected`/`ble-desc-rejected`（宿主能从日志里看见，不再是静默黑洞）。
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

    /** 单帧 payload 上限 = MTU-3（onMtuChanged 落定；未协商兜底 20=默认 ATT MTU 的余量） */
    @Volatile
    private var chunkSize = 20

    /** 0xFE 分片重组缓冲（屏→App 的长回执也走同一分片形） */
    private var pending: MutableMap<Int, ByteArray> = mutableMapOf()
    private var pendingTotal = -1

    /**
     * 出站帧队列：**一次只允许一帧在途**。入队多帧时也由 [onCharacteristicWrite] 逐帧推进，
     * 不再裸连发（裸连发会在栈里被静默丢弃——12-20 联测实锤的坑）。
     */
    private val outbox = ArrayDeque<Pair<ByteArray, Int>>()

    /** 当前在途帧的写类型；null = 队列空闲。由回调推进/清空，主线程与 GATT 回调线程共用 */
    @Volatile
    private var inFlight: Pair<ByteArray, Int>? = null

    /** 拒绝重试只做一次：同帧第二次仍 false/失败就报错弃发，避免死循环 */
    private var retriedCurrent = false

    fun connect(device: BluetoothDevice) {
        onState("ble-connecting")
        gatt = device.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE)
    }

    /** 发一条 JSON（明文或信封）；按协商 MTU 分片（每帧 ≤ 单包上限，永不触发栈截断），排队走 */
    fun send(json: String) {
        val rxc = rxChar ?: run { onState("ble-rx-not-ready"); return }
        val frames = ScreenOtaBleProtocol.chunkFrames(json.toByteArray(Charsets.UTF_8), maxFrame = chunkSize)
        frames.forEachIndexed { i, f ->
            val mode = if (i < frames.size - 1) BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
            else BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
            outbox.addLast(f to mode)
        }
        drainOutbox(rxc)
    }

    /**
     * 取队列下一帧发。返回 false 只代表「这笔没交出去」（栈忙/连接没了），
     * 已对当前帧做过一次 [retriedCurrent] 重试；真正的失败会走 onState 报出来。
     */
    private fun drainOutbox(rxc: BluetoothGattCharacteristic) {
        if (inFlight != null) return
        val next = outbox.pollFirst() ?: return
        writeFrame(next, rxc)
    }

    private fun writeFrame(frame: Pair<ByteArray, Int>, rxc: BluetoothGattCharacteristic) {
        val g = gatt ?: run { onState("ble-gone"); return }
        rxc.value = frame.first
        rxc.writeType = frame.second
        val ok = g.writeCharacteristic(rxc)
        if (ok) {
            inFlight = frame
            retriedCurrent = false
        } else {
            // 栈拒绝（多半是上一笔还在途）。重试一次，仍拒绝就报出来弃发——静默丢弃是 12-20 的病根
            if (!retriedCurrent) {
                retriedCurrent = true
                onState("ble-write-rejected")
                writeFrame(frame, rxc)
            } else {
                onState("ble-write-rejected")
                skipCurrent()
            }
        }
    }

    /** 弃掉当前在途帧（连续拒绝/连接没了），清干净再取下一帧 —— 下一帧仍会被 [drainOutbox] 拉起来 */
    private fun skipCurrent() {
        inFlight = null
        retriedCurrent = false
    }

    fun close() {
        gatt?.close()
        gatt = null
        rxChar = null
        txChar = null
        outbox.clear()
        skipCurrent()
    }

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            when (newState) {
                BluetoothProfile.STATE_CONNECTED -> {
                    onState("ble-connected")
                    // 12-20 联测实锤：不协商 MTU（默认 ATT 23 → 单写上限 20B），244B 帧
                    // 被栈截断成 20B 发出——屏重组出 {"action":"pairinSZhH_Es5WbD69Jw"}。
                    // 先把 MTU 抬到 517（帧 244B 需要 ≥247），落定后才发现服务，
                    // 分块大小在 send() 时按协商结果取。
                    g.requestMtu(517)
                }
                BluetoothProfile.STATE_DISCONNECTED -> {
                    onState("ble-disconnected")
                    close()
                }
            }
        }

        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) {
            // 照 BleBytePipe 的成熟模式：MTU-3 = 单包可载字节数；协商失败兜底 20
            chunkSize = if (status == BluetoothGatt.GATT_SUCCESS && mtu > 3) mtu - 3 else 20
            onState("ble-mtu-$chunkSize")
            g.discoverServices()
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
            val cccd = txChar?.getDescriptor(CCCD)
            if (cccd == null) {
                // 没有 CCCD 就没有 notify 可订阅：TX 回包全断，等下去只会白等 15s
                onState("ble-desc-missing")
                close()
                return
            }
            cccd.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            val ok = g.writeDescriptor(cccd)
            if (!ok) {
                onState("ble-desc-write-failed")
                close()
            }
            // 不在这里宣布 ble-ready —— 撞在途描述符写会把宿主毫秒级跟进的第一帧
            // 挤下栈（12-20 实锤），就绪判定后移到 onDescriptorWrite 成功之后
        }

        override fun onDescriptorWrite(g: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
            if (descriptor.uuid != CCCD) return
            if (status == BluetoothGatt.GATT_SUCCESS) {
                onState("ble-ready")
            } else {
                onState("ble-desc-failed")
                close()
            }
        }

        override fun onCharacteristicWrite(g: BluetoothGatt, ch: BluetoothGattCharacteristic, status: Int) {
            if (ch.uuid != RX) return
            skipCurrent()
            if (status != BluetoothGatt.GATT_SUCCESS) {
                // 上一帧写失败了：报出来再走下一帧（信封靠 counter 纪律，丢了会整会话重握手，
                // 不在这里偷偷重发同帧——重发同一密文会打乱 counter 单调性）
                onState("ble-write-failed")
            }
            rxChar?.let { drainOutbox(it) }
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
