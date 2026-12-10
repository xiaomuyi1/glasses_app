package com.xalgo.factorytest

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.*
import android.bluetooth.le.*
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.util.UUID

class BleTransport(private val context: Context, private val listener: Listener) {
    interface Listener { fun status(s: String, connected: Boolean); fun devices(list: List<Device>); fun frame(p: FactoryProtocol.Parsed); fun audio(data: ByteArray); fun error(s: String) }
    data class Device(val name: String, val address: String, val rssi: Int)
    private val manager = context.getSystemService(BluetoothManager::class.java)
    private val adapter get() = manager?.adapter
    private val handler = Handler(Looper.getMainLooper())
    private val found = LinkedHashMap<String, ScanResult>()
    private var scanning = false
    private var ready = false
    private var rssiMin = -120
    private var rssiMax = 0
    private var nameFilter = ""
    private var gatt: BluetoothGatt? = null
    private var write: BluetoothGattCharacteristic? = null
    private var fileNotify: BluetoothGattCharacteristic? = null
    private var audioNotify: BluetoothGattCharacteristic? = null
    private var pendingNotifications = 0
    @Volatile private var writeChunkSize = 20
    private var mtuNegotiating = false
    private var servicesConfigured = false
    private val parser = FrameParser({ listener.frame(it) }, { listener.error("CRC校验失败") })
    private val stop = Runnable { stopScan() }
    private data class PendingWrite(
        val bytes: ByteArray,
        val callback: ((Boolean) -> Unit)?,
        val noResponse: Boolean = false,
        var offset: Int = 0
    )
    private val writes = ArrayDeque<PendingWrite>()
    private var writing: PendingWrite? = null
    /** True when 0x5451 advertises Write Without Response. */
    var writeNoResponseSupported = false
        private set
    private var chunkStartedAt = 0L
    private var chunkCount = 0
    private var chunkMaxGapMs = 0L
    private var lastChunkAt = 0L
    private var lastPacketDoneAt = 0L
    private val writeTimeout = Runnable {
        if (writing != null) {
            TranslationTrace.log("BLE write timeout 3000ms, disconnecting (bytes=${writing?.bytes?.size})")
            close()
            listener.status("BLE 写入超时，已断开", false)
        }
    }
    private fun allowed() = Build.VERSION.SDK_INT < 31 || context.checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED
    fun setRssiRange(min: Int, max: Int = 0) {
        require(min in -120..0 && max in min..0)
        rssiMin = min
        rssiMax = max
        listener.devices(filteredDevices())
    }
    fun setNameFilter(value: String) {
        nameFilter = value.trim()
        listener.devices(filteredDevices())
    }
    @SuppressLint("MissingPermission") private fun filteredDevices(): List<Device> = found.values
        .filter { it.rssi in rssiMin..rssiMax }
        .mapNotNull {
            val name = it.scanRecord?.deviceName?.trim().orEmpty().ifBlank { it.device.name?.trim().orEmpty() }
            if (name.isBlank() || (nameFilter.isNotBlank() && !name.contains(nameFilter, ignoreCase = true))) null
            else Device(name, it.device.address, it.rssi)
        }
        .sortedByDescending { it.rssi }
    private fun scanStatus(message: String) {
        listener.status(if (ready) "BLE 已连接；$message" else message, ready)
    }
    @SuppressLint("MissingPermission") fun scan() {
        if (!allowed()) { listener.error("请授予附近设备权限"); return }
        val scanner = adapter?.bluetoothLeScanner ?: run { listener.error("蓝牙不可用或未打开"); return }
        stopScan()
        found.clear(); listener.devices(emptyList()); scanning = true
        scanStatus("正在扫描有名称的 BLE 设备…")
        scanner.startScan(null, ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), callback)
        handler.removeCallbacks(stop); handler.postDelayed(stop, 7000)
    }
    @SuppressLint("MissingPermission") fun stopScan() {
        handler.removeCallbacks(stop)
        if (!scanning) return
        adapter?.bluetoothLeScanner?.stopScan(callback)
        scanning = false
        val visible = filteredDevices()
        listener.devices(visible)
        scanStatus("扫描完成，RSSI 范围内 ${visible.size} 台")
    }
    @SuppressLint("MissingPermission") fun connect(address: String) {
        if (!allowed()) { listener.error("请授予附近设备权限"); return }
        if (found[address]?.rssi?.let { it in rssiMin..rssiMax } != true) {
            listener.error("设备不在当前 RSSI 范围内，请重新扫描或调整范围")
            return
        }
        // A device row can be clicked while scanning is still active. Stop
        // the scanner immediately without publishing a second "scan finished"
        // update, then start the GATT connection in the same event.
        stopScanForConnection()
        close()
        val d=try { adapter?.getRemoteDevice(address) } catch(_:Exception){null} ?: run { listener.error("设备不存在"); return }
        listener.status("正在连接 $address…", false)
        gatt=d.connectGatt(context,false,gattCallback,BluetoothDevice.TRANSPORT_LE)
    }
    @SuppressLint("MissingPermission") private fun stopScanForConnection() {
        handler.removeCallbacks(stop)
        if (!scanning) return
        adapter?.bluetoothLeScanner?.stopScan(callback)
        scanning = false
    }
    @SuppressLint("MissingPermission") fun disconnect() { stopScan(); close(); listener.status("已断开", false) }
    @SuppressLint("MissingPermission") private fun close() {
        ready = false
        writeChunkSize = 20
        writeNoResponseSupported = false
        mtuNegotiating = false
        servicesConfigured = false
        gatt?.close(); gatt=null; write=null; fileNotify=null; audioNotify=null; pendingNotifications=0; parser.reset()
        handler.removeCallbacks(writeTimeout)
        val pending = listOfNotNull(writing) + writes.toList()
        writing = null; writes.clear()
        pending.forEach { it.callback?.invoke(false) }
    }
    fun send(bytes: ByteArray, noResponse: Boolean = false, onSent: ((Boolean) -> Unit)? = null): Boolean {
        if (!ready || gatt == null || write == null) { onSent?.invoke(false); return false }
        writes.addLast(PendingWrite(bytes.copyOf(), onSent, noResponse))
        pumpWrites()
        return true
    }

    /** Maximum value bytes that fit in one ATT characteristic write. */
    fun maxWritePayload(): Int = writeChunkSize

    @SuppressLint("MissingPermission") private fun pumpWrites() {
        if (writing != null || writes.isEmpty()) return
        val next = writes.removeFirst()
        writing = next
        val g = gatt
        val c = write
        val chunkEnd = minOf(next.offset + writeChunkSize, next.bytes.size)
        val chunk = next.bytes.copyOfRange(next.offset, chunkEnd)
        val now = SystemClock.elapsedRealtime()
        if (next.offset == 0) {
            chunkStartedAt = now
            chunkCount = 0
            chunkMaxGapMs = 0L
        }
        if (lastChunkAt != 0L) {
            val gap = now - lastChunkAt
            if (gap > chunkMaxGapMs) chunkMaxGapMs = gap
        }
        lastChunkAt = now
        chunkCount++
        // Audio streaming uses write-without-response: the 0x5452 ACK carries
        // the real flow control, and WRITE_TYPE_DEFAULT occasionally waits
        // ~1 s for an ATT response, which starves the device FIFO.
        val useNoResponse = next.noResponse && writeNoResponseSupported
        val writeType = if (useNoResponse) {
            BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
        } else {
            BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        }
        val accepted = try {
            if (g == null || c == null) false
            else {
                c.writeType = writeType
                if (Build.VERSION.SDK_INT >= 33) g.writeCharacteristic(c, chunk, writeType) == BluetoothStatusCodes.SUCCESS
                else { c.value = chunk; g.writeCharacteristic(c) }
            }
        } catch (_: Exception) { false }
        if (accepted) handler.postDelayed(writeTimeout, 3000)
        else if (useNoResponse) {
            // The controller queue is full; retry the same chunk shortly.
            writing = null
            writes.addFirst(next)
            handler.postDelayed(pumpRetry, 8)
        }
        else completeWrite(false)
    }

    private val pumpRetry = Runnable { pumpWrites() }
    private fun completeWrite(success: Boolean) {
        val sent = writing ?: return
        handler.removeCallbacks(writeTimeout)
        if (success && sent.offset + writeChunkSize < sent.bytes.size) {
            sent.offset = minOf(sent.offset + writeChunkSize, sent.bytes.size)
            writing = null
            writes.addFirst(sent)
            pumpWrites()
            return
        }
        writing = null
        val now = SystemClock.elapsedRealtime()
        val sincePrev = if (lastPacketDoneAt == 0L) 0L else now - lastPacketDoneAt
        TranslationTrace.log(
            "BLE pkt ok=$success bytes=${sent.bytes.size} chunks=$chunkCount " +
                "took=${now - chunkStartedAt}ms maxChunkGap=${chunkMaxGapMs}ms sincePrev=${sincePrev}ms chunkSize=$writeChunkSize"
        )
        lastPacketDoneAt = now
        if (!success && sent.callback == null) listener.error("BLE 写入失败")
        sent.callback?.invoke(success)
        pumpWrites()
    }
    @SuppressLint("MissingPermission") private fun setup(g: BluetoothGatt) {
        if (servicesConfigured) return
        servicesConfigured = true
        val service = g.getService(UUID.fromString(FactoryProtocol.SERVICE_UUID))
        write = service?.getCharacteristic(UUID.fromString(FactoryProtocol.WRITE_UUID))
        val notify = service?.getCharacteristic(UUID.fromString(FactoryProtocol.NOTIFY_UUID))
        fileNotify = service?.getCharacteristic(UUID.fromString(FactoryProtocol.FILE_UUID))
        audioNotify = service?.getCharacteristic(UUID.fromString(FactoryProtocol.DATA_UUID))
        if (write == null || notify == null || fileNotify == null) { connectionFailed("未找到 5450 服务或 5451/5452/5454 特征"); return }
        val props = write?.properties ?: 0
        writeNoResponseSupported = (props and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0
        TranslationTrace.log("WRITE char props=0x${props.toString(16)} noResponseSupported=$writeNoResponseSupported")
        val descriptor = notify.getDescriptor(UUID.fromString(FactoryProtocol.CCCD_UUID))
        val fileDescriptor = fileNotify?.getDescriptor(UUID.fromString(FactoryProtocol.CCCD_UUID))
        val audioDescriptor = audioNotify?.getDescriptor(UUID.fromString(FactoryProtocol.CCCD_UUID))
        if (descriptor == null || fileDescriptor == null || !g.setCharacteristicNotification(notify, true) || !g.setCharacteristicNotification(fileNotify, true) || (audioNotify != null && (audioDescriptor == null || !g.setCharacteristicNotification(audioNotify, true)))) {
            connectionFailed("无法开启 BLE 通知"); return
        }
        val accepted = if (Build.VERSION.SDK_INT >= 33) {
            g.writeDescriptor(descriptor, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE) == BluetoothStatusCodes.SUCCESS
        } else {
            descriptor.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            g.writeDescriptor(descriptor)
        }
        if (!accepted) connectionFailed("BLE 通知设置发送失败") else pendingNotifications = if (audioNotify != null) 3 else 2
    }
    private fun connectionFailed(message: String) {
        close()
        listener.status("$message，已断开", false)
        listener.error(message)
    }
    private val callback=object:ScanCallback(){ @SuppressLint("MissingPermission") override fun onScanResult(t:Int,r:ScanResult){
        if (!scanning) return
        val advertised = r.scanRecord?.deviceName?.trim().orEmpty()
        val deviceName = r.device.name?.trim().orEmpty()
        if (advertised.isNotBlank() || deviceName.isNotBlank()) {
            found[r.device.address]=r
            listener.devices(filteredDevices())
        }
    } override fun onScanFailed(c:Int){
        scanning = false
        handler.removeCallbacks(stop)
        scanStatus("扫描失败: $c")
        listener.error("扫描失败: $c")
    } }
    private val gattCallback = object : BluetoothGattCallback() {
        @SuppressLint("MissingPermission")
        override fun onConnectionStateChange(g: BluetoothGatt, s: Int, new: Int) {
            handler.post {
                if (g !== gatt) return@post
                if (new == BluetoothProfile.STATE_CONNECTED) {
                    TranslationTrace.log("BLE connected $g")
                    listener.status("已连接，正在发现服务…", false)
                    if (!g.discoverServices()) connectionFailed("服务发现启动失败")
                } else if (new == BluetoothProfile.STATE_DISCONNECTED) {
                    TranslationTrace.log("BLE disconnected status=$s")
                    close()
                    listener.status("设备已断开", false)
                }
            }
        }
        override fun onServicesDiscovered(g: BluetoothGatt, s: Int) {
            handler.post {
                if (g !== gatt) return@post
                if (s != BluetoothGatt.GATT_SUCCESS) { connectionFailed("服务发现失败: $s"); return@post }
                // Ask for the Android/BLE maximum. The controller may return
                // a smaller value; writeChunkSize is set from that callback.
                mtuNegotiating = try { g.requestMtu(517) } catch (_: Exception) { false }
                if (!mtuNegotiating) setup(g)
            }
        }
        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) {
            handler.post {
                if (g !== gatt || !mtuNegotiating) return@post
                mtuNegotiating = false
                if (status == BluetoothGatt.GATT_SUCCESS) writeChunkSize = (mtu - 3).coerceAtLeast(20)
                TranslationTrace.log("MTU=$mtu status=$status chunk=$writeChunkSize")
                setup(g)
            }
        }
        override fun onDescriptorWrite(g: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
            handler.post {
                if (g !== gatt || descriptor.uuid != UUID.fromString(FactoryProtocol.CCCD_UUID)) return@post
                if (status != BluetoothGatt.GATT_SUCCESS) { connectionFailed("BLE 通知开启失败: $status"); return@post }
                pendingNotifications--
                if (pendingNotifications > 0) {
                    val next = if (audioNotify == null || pendingNotifications == 2) fileNotify?.getDescriptor(UUID.fromString(FactoryProtocol.CCCD_UUID)) else audioNotify?.getDescriptor(UUID.fromString(FactoryProtocol.CCCD_UUID))
                    val accepted = if (next == null) false else if (Build.VERSION.SDK_INT >= 33) {
                        g.writeDescriptor(next, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE) == BluetoothStatusCodes.SUCCESS
                    } else { next.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE; g.writeDescriptor(next) }
                    if (!accepted) connectionFailed("文件通道通知设置失败")
                } else {
                    ready = true
                    listener.status("BLE 已连接，通知已开启", true)
                }
            }
        }
        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            handler.post { if (g === gatt) completeWrite(status == BluetoothGatt.GATT_SUCCESS) }
        }
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
            val bytes = c.value?.copyOf() ?: return
            handler.post { if (g === gatt) routeNotification(c, bytes) }
        }
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, v: ByteArray) {
            val bytes = v.copyOf()
            handler.post { if (g === gatt) routeNotification(c, bytes) }
        }
    }
    private fun routeNotification(c: BluetoothGattCharacteristic, bytes: ByteArray) {
        if (c.uuid.toString().equals(FactoryProtocol.DATA_UUID, ignoreCase = true)) listener.audio(bytes)
        else parser.feed(bytes)
    }
}
