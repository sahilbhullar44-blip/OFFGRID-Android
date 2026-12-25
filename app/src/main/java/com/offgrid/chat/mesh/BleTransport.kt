package com.offgrid.chat.mesh

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattServer
import android.bluetooth.BluetoothGattServerCallback
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothServerSocket
import android.bluetooth.BluetoothSocket
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelUuid
import android.os.SystemClock
import android.util.Log
import com.offgrid.chat.util.Hex
import java.io.ByteArrayOutputStream
import java.util.UUID

/**
 * Bluetooth LE link layer.
 *
 * Every phone is both a GATT server (advertising our service) and a GATT client
 * (scanning for others). To avoid two links per pair, only the phone with the
 * larger 4-byte tag (taken from the advertisement) opens the connection. Once a
 * link is up it is bidirectional: the client writes to the server's
 * characteristic, the server notifies the client.
 *
 * Frames (whole [Packet]s) are split into chunks that fit the negotiated MTU.
 * Chunk = 1 flag byte (bit0 = first, bit1 = last) + data.
 *
 * On Android 10 and later the two phones also open a Bluetooth LE socket (L2CAP) over the same link and send whole
 * packets through it; the server tells its port number in a second characteristic. Older phones, or a socket that
 * will not open or breaks, use the characteristic as above.
 *
 * All state is touched on one handler thread; Bluetooth callbacks only post to it.
 */
@SuppressLint("MissingPermission")
@Suppress("DEPRECATION")
class BleTransport(
    private val context: Context,
    private val myId: ByteArray,
    private val listener: Listener,
) {
    interface Listener {
        fun onPeerUp(peer: String)
        fun onPeerDown(peer: String)
        fun onFrame(peer: String, frame: ByteArray)
    }

    private class Link(val address: String, val serverSide: Boolean) {
        var gatt: BluetoothGatt? = null
        var device: BluetoothDevice? = null
        var remoteChar: BluetoothGattCharacteristic? = null
        var tagHex: String? = null
        var mtu = 23
        var up = false
        /** Last time any data arrived on this link. A phone that vanished without a clean disconnect goes quiet. */
        var lastRx = 0L
        var discovering = false
        var busy = false
        var failures = 0
        var retryPending = false
        var timeout: Runnable? = null
        /** New messages, confirmations and notes: they go before the backlog. */
        val urgent = ArrayDeque<ByteArray>()
        var upSince = 0L
        /** Old mail being passed on. */
        val queue = ArrayDeque<ByteArray>()
        /** The line whose frame is half sent; it must finish before the other line may start. */
        var midFrame: ArrayDeque<ByteArray>? = null
        val reassembly = ByteArrayOutputStream()
        /** The fast socket, when one is open. */
        var pipe: FramePipe? = null
    }

    private var socketServer: BluetoothServerSocket? = null
    @Volatile private var psm = 0

    private val thread = HandlerThread("offgrid-ble").apply { start() }
    private val handler = Handler(thread.looper)
    private val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
    private val myTag: ByteArray = myId.copyOf(TAG_SIZE)

    private var gattServer: BluetoothGattServer? = null
    private var serverChar: BluetoothGattCharacteristic? = null
    private var running = false

    private val links = HashMap<String, Link>()
    private val connecting = HashMap<String, BluetoothGatt?>()
    private val connectingTags = HashSet<String>()
    private val lastAttempt = HashMap<String, Long>()

    @Volatile
    private var upPeers: Set<String> = emptySet()

    /** Addresses of peers with a working link. Safe to call from any thread. */
    fun peers(): Collection<String> = upPeers

    fun isRunning(): Boolean = running

    @Volatile
    private var fast = false

    /**
     * While the app is open on screen, scan and advertise at full speed so people nearby show up in seconds.
     * In the background it goes back to the gentler mode that saves battery.
     */
    fun setFast(on: Boolean) {
        handler.post {
            if (fast == on) return@post
            fast = on
            restartSoon()
        }
    }

    private var scanStartedAt = 0L
    private val restart = Runnable { restartRadio() }

    /** Android stops giving results to an app that starts scanning more than 5 times in 30 s, so restarts are spaced out. */
    private fun restartSoon() {
        handler.removeCallbacks(restart)
        val wait = scanStartedAt + SCAN_GAP_MS - SystemClock.elapsedRealtime()
        handler.postDelayed(restart, wait.coerceAtLeast(0L))
    }

    private fun restartRadio() {
            if (!running) return
            val adapter = manager.adapter ?: return
            try {
                adapter.bluetoothLeScanner?.stopScan(scanCallback)
            } catch (e: Exception) {
                Log.w(TAG, "stopScan", e)
            }
            try {
                adapter.bluetoothLeAdvertiser?.stopAdvertising(advertiseCallback)
            } catch (e: Exception) {
                Log.w(TAG, "stopAdvertising", e)
            }
            try {
                startScan(adapter)
                startAdvertising()
            } catch (e: Exception) {
                Log.w(TAG, "restart for speed", e)
            }
    }

    fun start() {
        handler.post { startInternal() }
    }

    fun stop() {
        handler.post { stopInternal() }
    }

    fun shutdown() {
        handler.post {
            stopInternal()
            thread.quitSafely()
        }
    }

    fun send(peer: String, frame: ByteArray, backlog: Boolean = false) {
        handler.post {
            val link = links[peer]
            if (link != null && link.up && link.pipe?.send(frame, backlog) != true) enqueue(link, frame, backlog)
        }
    }

    // ---------------------------------------------------------------- lifecycle

    private fun startInternal() {
        if (running) return
        val adapter = manager.adapter ?: return
        if (!adapter.isEnabled) {
            com.offgrid.chat.data.FileLog.add("ble", null, "Bluetooth is off, cannot start")
            return
        }
        com.offgrid.chat.data.FileLog.add("ble", null, "Bluetooth mesh starting (scan + advertise + server)")
        running = true
        handler.removeCallbacks(watchdog)
        handler.postDelayed(watchdog, WATCHDOG_MS)
        openSocketServer(adapter)
        try {
            openServer()
            startScan(adapter)
        } catch (e: Exception) {
            Log.e(TAG, "failed to start Bluetooth", e)
            com.offgrid.chat.data.FileLog.add("ble", null, "FAILED to start Bluetooth mesh: $e")
            running = false
        }
    }

    private fun stopInternal() {
        if (!running) return
        running = false
        handler.removeCallbacks(watchdog)
        try {
            manager.adapter?.bluetoothLeScanner?.stopScan(scanCallback)
        } catch (e: Exception) {
            Log.w(TAG, "stopScan", e)
        }
        try {
            manager.adapter?.bluetoothLeAdvertiser?.stopAdvertising(advertiseCallback)
        } catch (e: Exception) {
            Log.w(TAG, "stopAdvertising", e)
        }
        for (link in links.values.toList()) closeLink(link)
        try {
            socketServer?.close()
        } catch (_: Exception) {
        }
        socketServer = null
        psm = 0
        for (gatt in connecting.values) {
            try {
                gatt?.close()
            } catch (_: Exception) {
            }
        }
        connecting.clear()
        connectingTags.clear()
        try {
            gattServer?.close()
        } catch (_: Exception) {
        }
        gattServer = null
        serverChar = null
        updatePeers()
    }

    // ---------------------------------------------------------------- server + advertising

    private fun openServer() {
        val server = manager.openGattServer(context, serverCallback) ?: return
        val ch = BluetoothGattCharacteristic(
            CHAR_UUID,
            BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE or BluetoothGattCharacteristic.PROPERTY_NOTIFY,
            BluetoothGattCharacteristic.PERMISSION_WRITE,
        )
        ch.addDescriptor(
            BluetoothGattDescriptor(
                CCCD_UUID,
                BluetoothGattDescriptor.PERMISSION_READ or BluetoothGattDescriptor.PERMISSION_WRITE,
            ),
        )
        val service = BluetoothGattService(SERVICE_UUID, BluetoothGattService.SERVICE_TYPE_PRIMARY)
        service.addCharacteristic(ch)
        if (psm != 0) {
            service.addCharacteristic(
                BluetoothGattCharacteristic(PSM_UUID, BluetoothGattCharacteristic.PROPERTY_READ, BluetoothGattCharacteristic.PERMISSION_READ),
            )
        }
        gattServer = server
        serverChar = ch
        server.addService(service)
    }

    private fun startAdvertising() {
        val advertiser = manager.adapter?.bluetoothLeAdvertiser
        if (advertiser == null) {
            Log.w(TAG, "BLE advertising is not supported on this phone")
            return
        }
        val settings = AdvertiseSettings.Builder()
            .setAdvertiseMode(if (fast) AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY else AdvertiseSettings.ADVERTISE_MODE_BALANCED)
            .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_MEDIUM)
            .setConnectable(true)
            .setTimeout(0)
            .build()
        // flags(3) + 128-bit uuid(18) + manufacturer data(2+2+4) = 29 bytes, fits in 31.
        val data = AdvertiseData.Builder()
            .setIncludeDeviceName(false)
            .setIncludeTxPowerLevel(false)
            .addServiceUuid(ParcelUuid(SERVICE_UUID))
            .addManufacturerData(MANUFACTURER_ID, myTag)
            .build()
        advertiser.startAdvertising(settings, data, advertiseCallback)
    }

    private val advertiseCallback = object : AdvertiseCallback() {
        override fun onStartFailure(errorCode: Int) {
            Log.w(TAG, "advertise failed: $errorCode")
            com.offgrid.chat.data.FileLog.add("ble", null, "ADVERTISE FAILED, code $errorCode (1 too large, 2 too many advertisers, 3 already started, 4 internal, 5 not supported)")
        }
    }

    private val serverCallback = object : BluetoothGattServerCallback() {
        override fun onServiceAdded(status: Int, service: BluetoothGattService?) {
            handler.post { if (running) startAdvertising() }
        }

        override fun onConnectionStateChange(device: BluetoothDevice, status: Int, newState: Int) {
            val address = device.address
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                handler.post {
                    if (!running) return@post
                    if (links.size >= MAX_LINKS * 2) {
                        gattServer?.cancelConnection(device)
                    } else if (!links.containsKey(address)) {
                        links[address] = Link(address, serverSide = true).also { it.device = device }
                    }
                }
            } else {
                handler.post { dropLink(address) }
            }
        }

        override fun onMtuChanged(device: BluetoothDevice, mtu: Int) {
            handler.post { links[device.address]?.mtu = mtu }
        }

        override fun onCharacteristicReadRequest(
            device: BluetoothDevice,
            requestId: Int,
            offset: Int,
            characteristic: BluetoothGattCharacteristic,
        ) {
            val value = byteArrayOf((psm shr 8).toByte(), psm.toByte())
            val ok = characteristic.uuid == PSM_UUID && offset <= value.size
            gattServer?.sendResponse(
                device, requestId, if (ok) BluetoothGatt.GATT_SUCCESS else BluetoothGatt.GATT_FAILURE, offset,
                if (ok) value.copyOfRange(offset, value.size) else null,
            )
        }

        override fun onDescriptorWriteRequest(
            device: BluetoothDevice,
            requestId: Int,
            descriptor: BluetoothGattDescriptor,
            preparedWrite: Boolean,
            responseNeeded: Boolean,
            offset: Int,
            value: ByteArray?,
        ) {
            if (responseNeeded) {
                gattServer?.sendResponse(device, requestId, android.bluetooth.BluetoothGatt.GATT_SUCCESS, 0, null)
            }
            if (descriptor.uuid == CCCD_UUID && value != null &&
                value.contentEquals(BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
            ) {
                handler.post { links[device.address]?.let { markUp(it) } }
            }
        }

        override fun onCharacteristicWriteRequest(
            device: BluetoothDevice,
            requestId: Int,
            characteristic: BluetoothGattCharacteristic,
            preparedWrite: Boolean,
            responseNeeded: Boolean,
            offset: Int,
            value: ByteArray?,
        ) {
            if (responseNeeded) {
                gattServer?.sendResponse(device, requestId, android.bluetooth.BluetoothGatt.GATT_SUCCESS, 0, null)
            }
            if (characteristic.uuid == CHAR_UUID && value != null) {
                val copy = value.copyOf()
                handler.post { links[device.address]?.let { receiveChunk(it, copy) } }
            }
        }

        override fun onNotificationSent(device: BluetoothDevice, status: Int) {
            handler.post { links[device.address]?.let { sendCompleted(it) } }
        }
    }

    // ---------------------------------------------------------------- scanning + client

    private fun startScan(adapter: BluetoothAdapter) {
        val scanner = adapter.bluetoothLeScanner
        if (scanner == null) {
            Log.w(TAG, "BLE scanner unavailable")
            return
        }
        val filter = ScanFilter.Builder().setServiceUuid(ParcelUuid(SERVICE_UUID)).build()
        val settings = ScanSettings.Builder().setScanMode(if (fast) ScanSettings.SCAN_MODE_LOW_LATENCY else ScanSettings.SCAN_MODE_BALANCED).build()
        scanner.startScan(listOf(filter), settings, scanCallback)
        scanStartedAt = SystemClock.elapsedRealtime()
    }

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            handler.post { handleScanResult(result) }
        }

        override fun onBatchScanResults(results: MutableList<ScanResult>) {
            handler.post { results.forEach { handleScanResult(it) } }
        }

        override fun onScanFailed(errorCode: Int) {
            Log.w(TAG, "scan failed: $errorCode")
            com.offgrid.chat.data.FileLog.add("ble", null, "SCAN FAILED, code $errorCode (1 already started, 2 app registration failed, 3 internal, 4 not supported, 5 out of hardware resources, 6 scanning too frequently)")
        }
    }

    private fun handleScanResult(result: ScanResult) {
        if (!running) return
        val tag = result.scanRecord?.getManufacturerSpecificData(MANUFACTURER_ID) ?: return
        if (tag.size != TAG_SIZE) return
        // Only the phone with the larger tag opens the connection.
        if (Hex.compareUnsigned(myTag, tag) <= 0) return
        val tagHex = Hex.encode(tag)
        val address = result.device.address
        if (links.containsKey(address) || connecting.containsKey(address)) return
        if (connectingTags.contains(tagHex) || links.values.any { it.tagHex == tagHex }) return
        // Android gets unreliable when several connections are being set up at once: one at a time
        if (connecting.isNotEmpty()) return
        val clientLinks = links.values.count { !it.serverSide } + connecting.size
        if (clientLinks >= MAX_LINKS) {
            leftOutAt = SystemClock.elapsedRealtime() // someone is in range that there is no room for
            return
        }
        if (SystemClock.elapsedRealtime() < (restedTags[tagHex] ?: 0L)) return
        val now = SystemClock.elapsedRealtime()
        if (now - (lastAttempt[address] ?: -RETRY_BACKOFF_MS) < RETRY_BACKOFF_MS) return
        lastAttempt[address] = now

        connectingTags.add(tagHex)
        pendingTags[address] = tagHex
        connecting[address] = null
        val gatt = try {
            result.device.connectGatt(context, false, clientCallback, BluetoothDevice.TRANSPORT_LE)
        } catch (e: SecurityException) {
            connecting.remove(address)
            connectingTags.remove(tagHex)
            return
        }
        connecting[address] = gatt
        handler.postDelayed({
            if (connecting[address] !== gatt && links[address]?.gatt !== gatt) return@postDelayed
            val link = links[address]
            if (connecting.containsKey(address) || (link != null && !link.up && !link.serverSide)) {
                Log.w(TAG, "connect timeout for $address")
                com.offgrid.chat.data.FileLog.add("ble", null, "connect to ${address.takeLast(5)} timed out after ${CONNECT_TIMEOUT_MS / 1000}s, giving up this try")
                if (link != null) closeLink(link) else {
                    try {
                        connecting[address]?.close()
                    } catch (_: Exception) {
                    }
                }
                connecting.remove(address)
                connectingTags.remove(tagHex)
            }
        }, CONNECT_TIMEOUT_MS)
    }

    private var leftOutAt = -1_000_000L
    private var rotatedAt = 0L
    private val restedTags = HashMap<String, Long>() // tag -> not to be connected again before this

    /**
     * With more phones around than one can hold, the same few would stay linked for ever and a part of the crowd could
     * end up as an island. So now and then the oldest link makes room for someone else. Nothing is lost: what was not
     * delivered is offered again on the new link.
     */
    private fun makeRoom() {
        val now = SystemClock.elapsedRealtime()
        if (now - leftOutAt > 30_000L || now - rotatedAt < ROTATE_MS) return
        val ours = links.values.filter { !it.serverSide && it.up }
        if (ours.size < MAX_LINKS) return
        val oldest = ours.filter { it.urgent.isEmpty() && it.midFrame == null && (it.pipe?.writingSince ?: 0L) == 0L }
            .minByOrNull { it.upSince } ?: return
        rotatedAt = now
        oldest.tagHex?.let { restedTags[it] = now + ROTATE_MS }
        com.offgrid.chat.data.FileLog.add("ble", null, "crowd: letting go of ${oldest.address.takeLast(5)} to reach a phone there was no room for")
        closeLink(oldest)
    }

    /** address -> tag of the device we are currently connecting to. */
    private val pendingTags = HashMap<String, String>()

    private val clientCallback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            val address = gatt.device.address
            if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                handler.post {
                    if (!running) {
                        gatt.close()
                        return@post
                    }
                    val link = Link(address, serverSide = false)
                    link.gatt = gatt
                    link.device = gatt.device
                    link.tagHex = pendingTags[address]
                    links[address] = link
                    if (!gatt.requestMtu(REQUEST_MTU)) beginDiscovery(link)
                    // some phones never answer the MTU request
                    handler.postDelayed({ if (links[address] === link) beginDiscovery(link) }, 2500)
                }
            } else {
                handler.post {
                    connecting.remove(address)
                    pendingTags.remove(address)?.let { connectingTags.remove(it) }
                    if (links.containsKey(address)) dropLink(address) else {
                        try {
                            gatt.close()
                        } catch (_: Exception) {
                        }
                    }
                }
            }
        }

        override fun onMtuChanged(gatt: BluetoothGatt, mtu: Int, status: Int) {
            handler.post {
                val link = links[gatt.device.address] ?: return@post
                if (status == BluetoothGatt.GATT_SUCCESS) link.mtu = mtu
                beginDiscovery(link)
            }
        }

        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            handler.post {
                val link = links[gatt.device.address] ?: return@post
                val ch = gatt.getService(SERVICE_UUID)?.getCharacteristic(CHAR_UUID)
                val cccd = ch?.getDescriptor(CCCD_UUID)
                if (status != BluetoothGatt.GATT_SUCCESS || ch == null || cccd == null) {
                    closeLink(link)
                    return@post
                }
                link.remoteChar = ch
                gatt.setCharacteristicNotification(ch, true)
                val started = if (Build.VERSION.SDK_INT >= 33) {
                    gatt.writeDescriptor(cccd, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE) ==
                        BluetoothStatusCodes.SUCCESS
                } else {
                    cccd.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                    gatt.writeDescriptor(cccd)
                }
                if (!started) closeLink(link)
            }
        }

        override fun onDescriptorWrite(gatt: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
            handler.post {
                val link = links[gatt.device.address] ?: return@post
                if (status == BluetoothGatt.GATT_SUCCESS) {
                    connecting.remove(link.address)
                    pendingTags.remove(link.address)?.let { connectingTags.remove(it) }
                    askForSocket(link)
                } else {
                    closeLink(link)
                }
            }
        }

        override fun onCharacteristicWrite(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) {
            handler.post { links[gatt.device.address]?.let { sendCompleted(it) } }
        }

        override fun onCharacteristicRead(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray,
            status: Int,
        ) {
            val copy = value.copyOf()
            handler.post { links[gatt.device.address]?.let { gotPort(it, copy, status) } }
        }

        @Deprecated("Android 12 and older call this one")
        override fun onCharacteristicRead(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) {
            if (Build.VERSION.SDK_INT >= 33) return
            val copy = characteristic.value?.copyOf() ?: ByteArray(0)
            handler.post { links[gatt.device.address]?.let { gotPort(it, copy, status) } }
        }

        // API 33+ delivers notifications through this overload...
        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray,
        ) {
            val copy = value.copyOf()
            handler.post { links[gatt.device.address]?.let { receiveChunk(it, copy) } }
        }

        // ...older versions use this one.
        override fun onCharacteristicChanged(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
            val copy = characteristic.value?.copyOf() ?: return
            handler.post { links[gatt.device.address]?.let { receiveChunk(it, copy) } }
        }
    }

    private fun beginDiscovery(link: Link) {
        if (link.discovering) return
        link.discovering = true
        val gatt = link.gatt ?: return
        if (!gatt.discoverServices()) closeLink(link)
    }

    // ---------------------------------------------------------------- fast socket

    private fun openSocketServer(adapter: BluetoothAdapter) {
        if (Build.VERSION.SDK_INT < 29) return
        val server = try {
            adapter.listenUsingInsecureL2capChannel() // packets are already end-to-end encrypted, as over GATT
        } catch (e: Exception) {
            com.offgrid.chat.data.FileLog.add("ble", null, "no fast socket on this phone: $e")
            return
        }
        socketServer = server
        psm = server.psm
        Thread({
            while (true) {
                val socket = try {
                    server.accept()
                } catch (_: Exception) {
                    break
                }
                handler.post {
                    // only from a phone that already has a link with us
                    val link = links[socket.remoteDevice.address]
                    if (link != null && link.serverSide) usePipe(link, socket) else closeQuietly(socket)
                }
            }
        }, "offgrid-l2cap-accept").start()
    }

    /** Client side: before using a new link, ask the other phone whether it has a socket. */
    private fun askForSocket(link: Link) {
        val gatt = link.gatt
        val ch = gatt?.getService(SERVICE_UUID)?.getCharacteristic(PSM_UUID)
        if (Build.VERSION.SDK_INT < 29 || ch == null || !gatt.readCharacteristic(ch)) {
            markUp(link)
            return
        }
        handler.postDelayed({ if (links[link.address] === link) markUp(link) }, 3_000) // no answer: carry on without
    }

    private fun gotPort(link: Link, value: ByteArray, status: Int) {
        markUp(link)
        if (Build.VERSION.SDK_INT < 29 || status != BluetoothGatt.GATT_SUCCESS || value.size != 2) return
        val port = ((value[0].toInt() and 0xFF) shl 8) or (value[1].toInt() and 0xFF)
        val device = link.device ?: return
        Thread({
            var socket: BluetoothSocket? = null
            try {
                socket = device.createInsecureL2capChannel(port)
                socket.connect()
                val ready = socket
                handler.post { if (links[link.address] === link) usePipe(link, ready) else closeQuietly(ready) }
            } catch (e: Exception) {
                socket?.let { closeQuietly(it) }
                com.offgrid.chat.data.FileLog.add("ble", null, "fast socket to ${link.address.takeLast(5)} did not open, using the slow way: $e")
            }
        }, "offgrid-l2cap-connect").start()
    }

    private fun usePipe(link: Link, socket: BluetoothSocket) {
        link.pipe?.close()
        var pipe: FramePipe? = null
        val made = try {
            FramePipe(
                socket.inputStream, socket.outputStream, { socket.close() }, MAX_FRAME, MAX_QUEUE,
                onFrame = { frame ->
                    handler.post {
                        if (links[link.address] === link) {
                            link.lastRx = System.currentTimeMillis()
                            listener.onFrame(link.address, frame)
                        }
                    }
                },
                onClosed = { unsent ->
                    handler.post {
                        if (link.pipe === pipe) link.pipe = null
                        if (links[link.address] === link && link.up) {
                            com.offgrid.chat.data.FileLog.add("ble", null, "fast socket with ${link.address.takeLast(5)} closed, ${unsent.size} packet(s) go the slow way")
                            unsent.forEach { (frame, backlog) -> enqueue(link, frame, backlog) }
                        }
                    }
                },
            )
        } catch (e: Exception) {
            closeQuietly(socket)
            return
        }
        pipe = made
        link.pipe = made
        made.start()
        com.offgrid.chat.data.FileLog.add("ble", null, "fast socket open with ${link.address.takeLast(5)}")
    }

    private fun closeQuietly(socket: BluetoothSocket) {
        try {
            socket.close()
        } catch (_: Exception) {
        }
    }

    // ---------------------------------------------------------------- links

    /**
     * Android can keep reporting a link as connected for a long time after the other phone is gone (app removed,
     * phone switched off, out of range). Every phone sends us a HELLO about every 30 seconds, so a link that has been
     * silent for much longer is dead: close it so the "nearby" list stays true.
     */
    private val watchdog = object : Runnable {
        override fun run() {
            if (!running) return
            val now = System.currentTimeMillis()
            // a scan left running for half an hour is slowed to almost nothing by Android: start it afresh before that
            if (SystemClock.elapsedRealtime() - scanStartedAt > SCAN_REFRESH_MS) restartSoon()
            for (link in links.values.toList()) {
                // a write that has not finished for this long means the socket is stuck
                link.pipe?.let { if (it.writingSince != 0L && now - it.writingSince > STUCK_WRITE_MS) it.close() }
                if (link.up && now - link.lastRx > DEAD_LINK_MS) {
                    Log.i(TAG, "link ${link.address} silent, closing")
                    closeLink(link)
                }
            }
            makeRoom()
            handler.postDelayed(this, WATCHDOG_MS)
        }
    }

    private fun markUp(link: Link) {
        if (link.up) return
        link.lastRx = System.currentTimeMillis()
        link.up = true
        link.upSince = SystemClock.elapsedRealtime()
        updatePeers()
        listener.onPeerUp(link.address)
    }

    private fun updatePeers() {
        val now = links.values.filter { it.up }.map { it.address }.toSet()
        if (now.size != upPeers.size) com.offgrid.chat.data.FileLog.add("ble", null, "phones connected over Bluetooth LE: ${upPeers.size} -> ${now.size}")
        upPeers = now
    }

    private fun closeLink(link: Link) {
        com.offgrid.chat.data.FileLog.add("ble", null, "closing link ${link.address.takeLast(5)} (up=${link.up}, queued=${link.urgent.size + link.queue.size}, failures=${link.failures}, silent ${(System.currentTimeMillis() - link.lastRx) / 1000}s)")
        try {
            if (link.serverSide) {
                link.device?.let { gattServer?.cancelConnection(it) }
            } else {
                link.gatt?.disconnect()
            }
        } catch (_: Exception) {
        }
        dropLink(link.address)
    }

    private fun dropLink(address: String) {
        val link = links.remove(address) ?: return
        link.timeout?.let { handler.removeCallbacks(it) }
        connecting.remove(address)
        pendingTags.remove(address)?.let { connectingTags.remove(it) }
        try {
            link.gatt?.close()
        } catch (_: Exception) {
        }
        val wasUp = link.up
        link.up = false
        link.pipe?.close()
        link.pipe = null
        updatePeers()
        if (wasUp) listener.onPeerDown(address)
    }

    // ---------------------------------------------------------------- sending / receiving

    private fun enqueue(link: Link, frame: ByteArray, backlog: Boolean) {
        val line = if (backlog) link.queue else link.urgent
        if (frame.isEmpty() || line.size > MAX_QUEUE) return
        val dataSize = maxOf(1, link.mtu - 3 - 1)
        var offset = 0
        while (offset < frame.size) {
            val end = minOf(frame.size, offset + dataSize)
            var flags = 0
            if (offset == 0) flags = flags or FLAG_FIRST
            if (end == frame.size) flags = flags or FLAG_LAST
            val chunk = ByteArray(1 + end - offset)
            chunk[0] = flags.toByte()
            System.arraycopy(frame, offset, chunk, 1, end - offset)
            line.addLast(chunk)
            offset = end
        }
        pump(link)
    }

    private fun pump(link: Link) {
        if (link.busy || !link.up) return
        val line = link.midFrame ?: if (link.urgent.isNotEmpty()) link.urgent else link.queue
        val chunk = line.firstOrNull() ?: return
        val ok = try {
            if (link.serverSide) serverNotify(link, chunk) else clientWrite(link, chunk)
        } catch (e: Exception) {
            Log.w(TAG, "write failed", e)
            false
        }
        if (ok) {
            line.removeFirst()
            link.midFrame = if (chunk[0].toInt() and FLAG_LAST != 0) null else line
            link.failures = 0
            link.busy = true
            armTimeout(link)
        } else {
            link.failures++
            if (link.failures == 1 || link.failures % 10 == 0) {
                com.offgrid.chat.data.FileLog.add("ble", null, "write to ${link.address.takeLast(5)} failed (try ${link.failures}, ${link.urgent.size + link.queue.size} chunk(s) waiting)")
            }
            if (link.failures > 40) {
                closeLink(link)
            } else {
                if (!link.retryPending) {
                    link.retryPending = true
                    handler.postDelayed({
                        link.retryPending = false
                        if (links[link.address] === link) pump(link)
                    }, 60)
                }
            }
        }
    }

    private var lastSlowLog = 0L

    private fun armTimeout(link: Link) {
        link.timeout?.let { handler.removeCallbacks(it) }
        val r = Runnable {
            val now = System.currentTimeMillis()
            if (now - lastSlowLog > 10_000L) {
                lastSlowLog = now
                com.offgrid.chat.data.FileLog.add("ble", null, "slow link ${link.address.takeLast(5)}: no answer to a write in ${SEND_TIMEOUT_MS} ms, ${link.urgent.size + link.queue.size} chunk(s) waiting")
            }
            link.busy = false
            pump(link)
        }
        link.timeout = r
        handler.postDelayed(r, SEND_TIMEOUT_MS)
    }

    private fun sendCompleted(link: Link) {
        link.timeout?.let { handler.removeCallbacks(it) }
        link.busy = false
        pump(link)
    }

    private fun serverNotify(link: Link, chunk: ByteArray): Boolean {
        val server = gattServer ?: return false
        val ch = serverChar ?: return false
        val device = link.device ?: return false
        return if (Build.VERSION.SDK_INT >= 33) {
            server.notifyCharacteristicChanged(device, ch, false, chunk) == BluetoothStatusCodes.SUCCESS
        } else {
            ch.value = chunk
            server.notifyCharacteristicChanged(device, ch, false)
        }
    }

    private fun clientWrite(link: Link, chunk: ByteArray): Boolean {
        val gatt = link.gatt ?: return false
        val ch = link.remoteChar ?: return false
        return if (Build.VERSION.SDK_INT >= 33) {
            gatt.writeCharacteristic(ch, chunk, BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE) ==
                BluetoothStatusCodes.SUCCESS
        } else {
            ch.writeType = BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
            ch.value = chunk
            gatt.writeCharacteristic(ch)
        }
    }

    private fun receiveChunk(link: Link, chunk: ByteArray) {
        if (chunk.isEmpty()) return
        link.lastRx = System.currentTimeMillis()
        val flags = chunk[0].toInt()
        if ((flags and FLAG_FIRST) != 0) link.reassembly.reset()
        link.reassembly.write(chunk, 1, chunk.size - 1)
        if (link.reassembly.size() > MAX_FRAME) {
            link.reassembly.reset()
            return
        }
        if ((flags and FLAG_LAST) != 0) {
            val frame = link.reassembly.toByteArray()
            link.reassembly.reset()
            if (frame.isNotEmpty()) listener.onFrame(link.address, frame)
        }
    }

    companion object {
        private const val TAG = "OffgridBle"
        val SERVICE_UUID: UUID = UUID.fromString("0f3e9a10-5b7c-4e2d-8a61-9c1d0e6b7a01")
        val CHAR_UUID: UUID = UUID.fromString("0f3e9a11-5b7c-4e2d-8a61-9c1d0e6b7a01")
        val PSM_UUID: UUID = UUID.fromString("0f3e9a12-5b7c-4e2d-8a61-9c1d0e6b7a01")
        val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

        /** 0xFFFF is the Bluetooth SIG "reserved for testing" manufacturer id. */
        const val MANUFACTURER_ID = 0xFFFF
        const val TAG_SIZE = 4
        const val MAX_LINKS = 6
        const val ROTATE_MS = 3 * 60_000L
        const val WATCHDOG_MS = 20_000L
        const val DEAD_LINK_MS = 100_000L
        const val REQUEST_MTU = 247
        const val MAX_FRAME = 1024
        const val MAX_QUEUE = 600
        const val FLAG_FIRST = 1
        const val FLAG_LAST = 2
        const val SCAN_GAP_MS = 7_000L
        const val SCAN_REFRESH_MS = 25 * 60_000L
        const val STUCK_WRITE_MS = 15_000L
        const val SEND_TIMEOUT_MS = 1500L
        const val CONNECT_TIMEOUT_MS = 20_000L
        const val RETRY_BACKOFF_MS = 5_000L
    }
}
