package com.cashu.me.bitchat.ble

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
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.BluetoothLeAdvertiser
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.ParcelUuid
import android.util.Log
import androidx.core.content.ContextCompat
import com.cashu.me.bitchat.protocol.BitchatHex
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.delay
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Screen-scoped Android BLE mesh transport speaking the live bitchat GATT profile.
 *
 * Runs both Peripheral (GATT server + advertising) and Central (BLE scan + GATT client)
 * with per-link serialized transmit queues so fragmented Cashu tokens and Noise frames
 * transfer reliably across Android 8–16 devices.
 */
@SuppressLint("MissingPermission")
class AndroidBleMeshTransport(
    context: Context,
) : MeshTransport {

    private val appContext = context.applicationContext
    private val bluetoothManager = appContext.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager

    private val lifecycleLock = Any()
    private var scope: CoroutineScope? = null
    private var inboundFrames: Channel<InboundMeshFrame>? = null
    @Volatile private var listener: MeshTransportListener? = null
    /** Set while [stop] waits for the last frames to go out. */
    @Volatile private var stopJob: Job? = null
    @Volatile private var active = false
    @Volatile private var localPeerId: String = ""

    private var gattServer: BluetoothGattServer? = null
    private var serverCharacteristic: BluetoothGattCharacteristic? = null
    private var advertiseCallback: AdvertiseCallback? = null
    private var scanCallback: ScanCallback? = null
    private var scanRetryJob: Job? = null
    private var bluetoothStateReceiver: BroadcastReceiver? = null

    private data class ClientLink(
        val linkId: String,
        val deviceAddress: String,
        val gatt: BluetoothGatt,
        val characteristic: BluetoothGattCharacteristic,
        val rssi: Int?,
        val sendQueue: Channel<ByteArray>,
        val connectedAtMs: Long,
        // Another app on the same phone can publish this service too: every copy is part of the link.
        val copies: List<BluetoothGattCharacteristic> = listOf(characteristic),
        @Volatile var lastInboundFrameMs: Long? = null,
        @Volatile var negotiatedMtu: Int? = null,
        @Volatile var pendingWrite: CompletableDeferred<Int>? = null,
        @Volatile var workerJob: Job? = null,
    ) {
        fun toSnapshot(latestRssi: Int?): ActiveClientLinkSnapshot = ActiveClientLinkSnapshot(
            address = deviceAddress,
            rssi = latestRssi ?: rssi,
            connectedAtMs = connectedAtMs,
            lastInboundFrameMs = lastInboundFrameMs,
        )
    }

    private data class ServerLink(
        val linkId: String,
        val device: BluetoothDevice,
        val rssi: Int?,
        val sendQueue: Channel<ByteArray>,
        @Volatile var negotiatedMtu: Int? = null,
        @Volatile var subscribed: Boolean = false,
        @Volatile var pendingNotify: CompletableDeferred<Int>? = null,
        @Volatile var workerJob: Job? = null,
    )

    private val budgetPolicy = BleConnectionBudgetPolicy()
    private val clientLinksByAddress = ConcurrentHashMap<String, ClientLink>()
    private val pendingClientAttempts = ConcurrentHashMap<String, String>() // address -> linkId
    private val pendingClientGatts = ConcurrentHashMap<String, BluetoothGatt>()
    private val pendingClientLinks = ConcurrentHashMap<String, ClientLink>()
    private val serverLinksByAddress = ConcurrentHashMap<String, ServerLink>()
    private val linksById = ConcurrentHashMap<String, Any>()
    private val scanRssiByAddress = ConcurrentHashMap<String, Int>()
    private val mtuByAddress = ConcurrentHashMap<String, Int>()

    override fun setListener(listener: MeshTransportListener?) {
        this.listener = listener
    }

    override fun start(localPeerId: String): Boolean = synchronized(lifecycleLock) {
        // Started again while the last frames were still going out: finish that stop first.
        if (stopJob != null) stopLocked()
        if (active) return true
        val adapter = bluetoothManager?.adapter
        if (adapter == null || !adapter.isEnabled) {
            listener?.onTransportError("Bluetooth is off.")
            return false
        }

        this.localPeerId = localPeerId.lowercase()
        val transportScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val inboundChannel = Channel<InboundMeshFrame>(CHANNEL_CAPACITY)
        scope = transportScope
        inboundFrames = inboundChannel
        active = true

        // Process inbound BLE frames sequentially on a single worker to preserve ordering
        // and eliminate cross-thread TOCTOU races in packet routing & session handling.
        transportScope.launch {
            for (frame in inboundChannel) {
                if (!active) break
                runCatching { listener?.onFrameReceived(frame) }
            }
        }

        val serverStarted = startGattServer(adapter)
        val scanStarted = startScanning(adapter)
        if (!serverStarted && !scanStarted) {
            stopLocked()
            listener?.onTransportError("Could not start Bluetooth LE transport.")
            return false
        }
        if (serverStarted) {
            transportScope.launch {
                delay(150)
                synchronized(lifecycleLock) {
                    if (active) startAdvertising(adapter)
                }
            }
        }
        registerBluetoothStateReceiverLocked()
        Log.i(TAG, "Started bitchat BLE mesh transport for peer ${this.localPeerId}")
        true
    }

    /**
     * Stops scanning and advertising now, and closes the links once the frames already queued on
     * them have gone out. The last frames of a session say goodbye (LEAVE, a cancelled request, a
     * stopped payment); closing the links under them would leave the other phone waiting.
     */
    override fun stop() = synchronized(lifecycleLock) {
        val adapter = bluetoothManager?.adapter
        val transportScope = scope
        if (stopJob != null && adapter?.isEnabled == true) return
        if (!active || transportScope == null || adapter?.isEnabled != true) {
            stopLocked()
            return
        }
        scanRetryJob?.cancel()
        scanRetryJob = null
        stopScanning(adapter)
        stopAdvertising(adapter)
        // A closed queue still hands out what it holds, then ends its worker.
        val clients = clientLinksByAddress.values.onEach { it.sendQueue.close() }.mapNotNull { it.workerJob }
        val servers = serverLinksByAddress.values.onEach { it.sendQueue.close() }.mapNotNull { it.workerJob }
        lateinit var job: Job
        job = transportScope.launch(start = CoroutineStart.LAZY) {
            withTimeoutOrNull(STOP_FLUSH_TIMEOUT_MS) {
                (clients + servers).joinAll()
                delay(STOP_LINGER_MS)
            }
            synchronized(lifecycleLock) {
                if (stopJob === job) stopLocked()
            }
        }
        stopJob = job
        job.start()
        Unit
    }

    private fun stopLocked() {
        stopJob = null
        if (!active && scope == null) return
        active = false
        val adapter = bluetoothManager?.adapter

        scanRetryJob?.cancel()
        scanRetryJob = null
        stopScanning(adapter)
        stopAdvertising(adapter)
        unregisterBluetoothStateReceiverLocked()

        val closedGatts = HashSet<BluetoothGatt>()
        clientLinksByAddress.values.forEach { link ->
            link.sendQueue.close()
            link.workerJob?.cancel()
            link.pendingWrite?.complete(BluetoothGatt.GATT_FAILURE)
            if (closedGatts.add(link.gatt)) {
                runCatching { link.gatt.disconnect() }
                runCatching { link.gatt.close() }
            }
        }
        clientLinksByAddress.clear()

        pendingClientLinks.values.forEach { link ->
            link.sendQueue.close()
            link.workerJob?.cancel()
            if (closedGatts.add(link.gatt)) {
                runCatching { link.gatt.disconnect() }
                runCatching { link.gatt.close() }
            }
        }
        pendingClientLinks.clear()

        pendingClientGatts.values.forEach { gatt ->
            if (closedGatts.add(gatt)) {
                runCatching { gatt.disconnect() }
                runCatching { gatt.close() }
            }
        }
        pendingClientGatts.clear()
        pendingClientAttempts.clear()

        serverLinksByAddress.values.forEach { link ->
            link.sendQueue.close()
            link.workerJob?.cancel()
            link.pendingNotify?.complete(BluetoothGatt.GATT_FAILURE)
            runCatching { gattServer?.cancelConnection(link.device) }
        }
        serverLinksByAddress.clear()
        linksById.clear()
        scanRssiByAddress.clear()
        mtuByAddress.clear()
        budgetPolicy.clear()

        runCatching { gattServer?.close() }
        gattServer = null
        serverCharacteristic = null

        inboundFrames?.close()
        inboundFrames = null
        scope?.cancel()
        scope = null
        Log.i(TAG, "Stopped bitchat BLE mesh transport")
    }

    /**
     * Sends on every link. A phone can be reachable over two, one opened from each side, and only
     * one of them may still lead to its app: a phone that closed Nearby and opened it again leaves
     * the link we opened to its old service standing. The router drops the second copy of a frame.
     */
    override fun sendToAll(data: ByteArray, excludeLinkId: String?): Boolean {
        if (!active) return false
        // Never back to the phone a frame came from, whichever side opened the link.
        val excludedAddress = when (val link = excludeLinkId?.let(linksById::get)) {
            is ClientLink -> link.deviceAddress
            is ServerLink -> link.device.address
            else -> null
        }
        var queuedAny = false
        clientLinksByAddress.values.forEach { link ->
            if (link.deviceAddress != excludedAddress && link.sendQueue.trySend(data).isSuccess) queuedAny = true
        }
        serverLinksByAddress.values.forEach { link ->
            if (link.subscribed &&
                link.device.address != excludedAddress &&
                link.sendQueue.trySend(data).isSuccess
            ) {
                queuedAny = true
            }
        }
        return queuedAny
    }

    override fun sendToLink(linkId: String, data: ByteArray): Boolean {
        if (!active) return false
        return when (val link = linksById[linkId]) {
            is ClientLink -> link.sendQueue.trySend(data).isSuccess
            is ServerLink -> link.subscribed && link.sendQueue.trySend(data).isSuccess
            else -> false
        }
    }

    override fun connectedLinkCount(): Int {
        val addresses = mutableSetOf<String>()
        clientLinksByAddress.keys.forEach(addresses::add)
        serverLinksByAddress.values.filter { it.subscribed }.forEach { addresses.add(it.device.address) }
        return addresses.size
    }

    override fun maxFrameBytes(): Int {
        var minPayload = MeshTransport.DEFAULT_MAX_FRAME_BYTES
        clientLinksByAddress.values.forEach { link ->
            val mtu = link.negotiatedMtu ?: mtuByAddress[link.deviceAddress]
            val cap = if (mtu != null && mtu > ATT_HEADER_OVERHEAD_BYTES) {
                mtu - ATT_HEADER_OVERHEAD_BYTES
            } else {
                CONSERVATIVE_UNNEGOTIATED_FRAME_BYTES
            }
            minPayload = minOf(minPayload, cap)
        }
        serverLinksByAddress.values.forEach { link ->
            if (!link.subscribed) return@forEach
            val mtu = link.negotiatedMtu ?: mtuByAddress[link.device.address]
            val cap = if (mtu != null && mtu > ATT_HEADER_OVERHEAD_BYTES) {
                mtu - ATT_HEADER_OVERHEAD_BYTES
            } else {
                CONSERVATIVE_UNNEGOTIATED_FRAME_BYTES
            }
            minPayload = minOf(minPayload, cap)
        }
        return minPayload
    }

    private fun registerBluetoothStateReceiverLocked() {
        if (bluetoothStateReceiver != null) return
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                if (intent?.action != BluetoothAdapter.ACTION_STATE_CHANGED) return
                val state = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)
                if (state == BluetoothAdapter.STATE_OFF || state == BluetoothAdapter.STATE_TURNING_OFF) {
                    val currentListener = listener
                    scope?.launch {
                        stop()
                        currentListener?.onBluetoothDisabled()
                    }
                }
            }
        }
        runCatching {
            ContextCompat.registerReceiver(
                appContext,
                receiver,
                IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED),
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )
            bluetoothStateReceiver = receiver
        }
    }

    private fun unregisterBluetoothStateReceiverLocked() {
        val receiver = bluetoothStateReceiver ?: return
        bluetoothStateReceiver = null
        runCatching { appContext.unregisterReceiver(receiver) }
    }

    // -------------------------------------------------------------------------
    // Peripheral: GATT Server + BLE Advertising
    // -------------------------------------------------------------------------

    private fun startGattServer(adapter: BluetoothAdapter): Boolean {
        val manager = bluetoothManager ?: return false
        return try {
            val callback = object : BluetoothGattServerCallback() {
                override fun onConnectionStateChange(device: BluetoothDevice, status: Int, newState: Int) {
                    if (!active) return
                    val address = device.address
                    when (newState) {
                        BluetoothProfile.STATE_CONNECTED -> {
                            if (stopJob != null) return
                            val linkId = "srv:${UUID.randomUUID()}"
                            val queue = Channel<ByteArray>(CHANNEL_CAPACITY)
                            val link = ServerLink(
                                linkId = linkId,
                                device = device,
                                rssi = scanRssiByAddress[address],
                                sendQueue = queue,
                                negotiatedMtu = mtuByAddress[address],
                            )
                            serverLinksByAddress.put(address, link)?.let { old ->
                                old.sendQueue.close()
                                old.workerJob?.cancel()
                                linksById.remove(old.linkId)
                            }
                            linksById[linkId] = link
                            link.workerJob = launchServerSendWorker(link)
                            Log.d(TAG, "GATT server connected: $address ($linkId)")
                        }
                        BluetoothProfile.STATE_DISCONNECTED -> {
                            serverLinksByAddress.remove(address)?.let { old ->
                                old.subscribed = false
                                old.sendQueue.close()
                                old.workerJob?.cancel()
                                old.pendingNotify?.complete(BluetoothGatt.GATT_FAILURE)
                                linksById.remove(old.linkId)
                                listener?.onLinkClosed(old.linkId)
                            }
                            Log.d(TAG, "GATT server disconnected: $address")
                        }
                    }
                }

                override fun onCharacteristicReadRequest(
                    device: BluetoothDevice,
                    requestId: Int,
                    offset: Int,
                    characteristic: BluetoothGattCharacteristic,
                ) {
                    val status = if (active && characteristic.uuid == BitchatBleConstants.CHARACTERISTIC_UUID) {
                        BluetoothGatt.GATT_SUCCESS
                    } else {
                        BluetoothGatt.GATT_FAILURE
                    }
                    runCatching {
                        gattServer?.sendResponse(device, requestId, status, offset, ByteArray(0))
                    }
                }

                override fun onDescriptorReadRequest(
                    device: BluetoothDevice,
                    requestId: Int,
                    offset: Int,
                    descriptor: BluetoothGattDescriptor,
                ) {
                    val link = serverLinksByAddress[device.address]
                    val value = if (descriptor.uuid == BitchatBleConstants.CCCD_UUID && link?.subscribed == true) {
                        BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                    } else {
                        BluetoothGattDescriptor.DISABLE_NOTIFICATION_VALUE
                    }
                    val status = if (active) BluetoothGatt.GATT_SUCCESS else BluetoothGatt.GATT_FAILURE
                    runCatching {
                        gattServer?.sendResponse(device, requestId, status, offset, value)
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
                    if (!active) {
                        if (responseNeeded) {
                            runCatching { gattServer?.sendResponse(device, requestId, BluetoothGatt.GATT_FAILURE, 0, null) }
                        }
                        return
                    }
                    val link = serverLinksByAddress[device.address]
                    if (characteristic.uuid == BitchatBleConstants.CHARACTERISTIC_UUID && value != null && link != null) {
                        inboundFrames?.trySend(
                            InboundMeshFrame(
                                rawBytes = value.copyOf(),
                                linkId = link.linkId,
                                rssi = scanRssiByAddress[device.address] ?: link.rssi,
                            ),
                        )
                    }
                    if (responseNeeded) {
                        runCatching {
                            gattServer?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, 0, null)
                        }
                    }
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
                    if (!active) {
                        if (responseNeeded) {
                            runCatching { gattServer?.sendResponse(device, requestId, BluetoothGatt.GATT_FAILURE, 0, null) }
                        }
                        return
                    }
                    val link = serverLinksByAddress[device.address]
                    if (descriptor.uuid == BitchatBleConstants.CCCD_UUID && link != null) {
                        val enabled = value != null &&
                            BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE.contentEquals(value)
                        link.subscribed = enabled
                        if (enabled) {
                            scope?.launch {
                                delay(80)
                                if (active && link.subscribed) {
                                    listener?.onLinkReady(link.linkId, scanRssiByAddress[device.address] ?: link.rssi)
                                }
                            }
                        }
                    }
                    if (responseNeeded) {
                        runCatching {
                            gattServer?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, 0, null)
                        }
                    }
                }

                override fun onMtuChanged(device: BluetoothDevice, mtu: Int) {
                    if (!active) return
                    val address = device.address
                    if (mtuByAddress.size >= MAX_TRACKED_ADDRESSES && !mtuByAddress.containsKey(address)) {
                        mtuByAddress.clear()
                    }
                    mtuByAddress[address] = mtu
                    serverLinksByAddress[address]?.negotiatedMtu = mtu
                    Log.d(TAG, "GATT server MTU changed for $address: mtu=$mtu")
                }

                override fun onNotificationSent(device: BluetoothDevice, status: Int) {
                    serverLinksByAddress[device.address]?.pendingNotify?.complete(status)
                }
            }

            val server = manager.openGattServer(appContext, callback) ?: return false
            val char = BluetoothGattCharacteristic(
                BitchatBleConstants.CHARACTERISTIC_UUID,
                BluetoothGattCharacteristic.PROPERTY_READ or
                    BluetoothGattCharacteristic.PROPERTY_WRITE or
                    BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE or
                    BluetoothGattCharacteristic.PROPERTY_NOTIFY,
                BluetoothGattCharacteristic.PERMISSION_READ or
                    BluetoothGattCharacteristic.PERMISSION_WRITE,
            )
            char.addDescriptor(
                BluetoothGattDescriptor(
                    BitchatBleConstants.CCCD_UUID,
                    BluetoothGattDescriptor.PERMISSION_READ or BluetoothGattDescriptor.PERMISSION_WRITE,
                ),
            )
            val service = BluetoothGattService(
                BitchatBleConstants.SERVICE_UUID,
                BluetoothGattService.SERVICE_TYPE_PRIMARY,
            )
            service.addCharacteristic(char)
            server.addService(service)
            gattServer = server
            serverCharacteristic = char
            true
        } catch (e: Exception) {
            Log.w(TAG, "GATT server setup failed: ${e.message}")
            false
        }
    }

    private val serverNotifyMutex = kotlinx.coroutines.sync.Mutex()

    private fun launchServerSendWorker(link: ServerLink): Job? = scope?.launch {
        for (payload in link.sendQueue) {
            if (!active) break
            if (!link.subscribed) continue
            val server = gattServer ?: break
            val char = serverCharacteristic ?: break
            serverNotifyMutex.withLock {
                if (!active || !link.subscribed) return@withLock
                val gate = CompletableDeferred<Int>()
                link.pendingNotify = gate
                val dispatched = notifyCharacteristicCompat(server, link.device, char, payload)
                if (dispatched) {
                    withTimeoutOrNull(SEND_OP_TIMEOUT_MS) { gate.await() }
                }
                link.pendingNotify = null
                delay(12)
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun notifyCharacteristicCompat(
        server: BluetoothGattServer,
        device: BluetoothDevice,
        characteristic: BluetoothGattCharacteristic,
        payload: ByteArray,
    ): Boolean = try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            server.notifyCharacteristicChanged(device, characteristic, false, payload) ==
                BluetoothStatusCodes.SUCCESS
        } else {
            characteristic.value = payload
            server.notifyCharacteristicChanged(device, characteristic, false)
        }
    } catch (e: Exception) {
        Log.w(TAG, "notifyCharacteristicChanged failed: ${e.message}")
        false
    }

    private fun startAdvertising(adapter: BluetoothAdapter) {
        val advertiser: BluetoothLeAdvertiser = adapter.bluetoothLeAdvertiser ?: run {
            Log.w(TAG, "BLE advertiser unavailable on this device")
            return
        }
        val settings = AdvertiseSettings.Builder()
            .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)
            .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_HIGH)
            .setConnectable(true)
            .setTimeout(0)
            .build()

        val data = AdvertiseData.Builder()
            .addServiceUuid(ParcelUuid(BitchatBleConstants.SERVICE_UUID))
            .setIncludeDeviceName(false)
            .setIncludeTxPowerLevel(false)
            .build()

        val peerBytes = BitchatHex.peerIdToBytes(localPeerId)
        val scanResponse = AdvertiseData.Builder()
            .addServiceData(ParcelUuid(BitchatBleConstants.SERVICE_UUID), peerBytes)
            .setIncludeDeviceName(false)
            .setIncludeTxPowerLevel(false)
            .build()

        val cb = object : AdvertiseCallback() {
            override fun onStartSuccess(settingsInEffect: AdvertiseSettings) {
                Log.i(TAG, "BLE advertising active for bitchat service")
            }

            override fun onStartFailure(errorCode: Int) {
                Log.w(TAG, "BLE advertise failed with code $errorCode")
            }
        }
        advertiseCallback = cb
        runCatching {
            advertiser.startAdvertising(settings, data, scanResponse, cb)
        }.onFailure {
            Log.w(TAG, "startAdvertising exception: ${it.message}")
        }
    }

    private fun stopAdvertising(adapter: BluetoothAdapter?) {
        val cb = advertiseCallback ?: return
        advertiseCallback = null
        runCatching { adapter?.bluetoothLeAdvertiser?.stopAdvertising(cb) }
    }

    // -------------------------------------------------------------------------
    // Central: BLE Scanner + GATT Client
    // -------------------------------------------------------------------------

    private fun startScanning(adapter: BluetoothAdapter): Boolean {
        val scanner: BluetoothLeScanner = adapter.bluetoothLeScanner ?: run {
            Log.w(TAG, "BLE scanner unavailable on this device")
            return false
        }
        val filter = ScanFilter.Builder()
            .setServiceUuid(ParcelUuid(BitchatBleConstants.SERVICE_UUID))
            .build()
        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()

        val cb = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                if (!active) return
                handleScanResult(result)
            }

            override fun onBatchScanResults(results: MutableList<ScanResult>) {
                if (!active) return
                results.forEach(::handleScanResult)
            }

            override fun onScanFailed(errorCode: Int) {
                Log.w(TAG, "BLE scan failed with code $errorCode")
                synchronized(lifecycleLock) {
                    if (!active) return
                    stopScanning(adapter)
                    val retryDelay = budgetPolicy.nextScanRetryDelayMs() ?: return
                    scanRetryJob?.cancel()
                    scanRetryJob = scope?.launch {
                        delay(retryDelay)
                        synchronized(lifecycleLock) {
                            if (active && scanCallback == null) {
                                startScanning(adapter)
                            }
                        }
                    }
                }
            }
        }
        scanCallback = cb
        return runCatching {
            scanner.startScan(listOf(filter), settings, cb)
            Log.i(TAG, "BLE scanning active for bitchat service")
            true
        }.getOrElse {
            scanCallback = null
            Log.w(TAG, "startScan exception: ${it.message}")
            false
        }
    }

    private fun stopScanning(adapter: BluetoothAdapter?) {
        val cb = scanCallback ?: return
        scanCallback = null
        runCatching { adapter?.bluetoothLeScanner?.stopScan(cb) }
    }

    private fun handleScanResult(result: ScanResult) {
        val device = result.device ?: return
        val address = device.address ?: return
        val rssi = result.rssi
        budgetPolicy.recordScanHealthy()
        if (scanRssiByAddress.size >= MAX_TRACKED_ADDRESSES && !scanRssiByAddress.containsKey(address)) {
            scanRssiByAddress.clear()
        }
        scanRssiByAddress[address] = rssi

        // Ignore our own scan response if echoed
        val serviceData = result.scanRecord?.getServiceData(ParcelUuid(BitchatBleConstants.SERVICE_UUID))
        if (serviceData != null && serviceData.size >= 8) {
            val scannedPeerId = BitchatHex.bytesToPeerId(serviceData)
            if (scannedPeerId.equals(localPeerId, ignoreCase = true)) return
        }

        val linkId: String = synchronized(lifecycleLock) {
            if (!active || stopJob != null) return
            val activeSnapshots = clientLinksByAddress.values.map { link ->
                link.toSnapshot(scanRssiByAddress[link.deviceAddress])
            }
            val subscribedServers = serverLinksByAddress.values
                .filter { it.subscribed }
                .mapTo(HashSet()) { it.device.address }
            val decision = budgetPolicy.evaluateCandidate(
                candidateAddress = address,
                candidateRssi = rssi,
                activeClients = activeSnapshots,
                pendingClientAddresses = pendingClientAttempts.keys.toSet(),
                subscribedServerAddresses = subscribedServers,
            )
            when (decision) {
                ConnectDecision.Skip -> return
                is ConnectDecision.EvictAndConnect -> {
                    evictClientLinkLocked(decision.victimAddress)
                }
                ConnectDecision.Connect -> Unit
            }
            val newLinkId = "cli:${UUID.randomUUID()}"
            pendingClientAttempts[address] = newLinkId
            budgetPolicy.recordAttemptStarted(address)
            newLinkId
        }

        connectClient(device, rssi, linkId)
    }

    private fun evictClientLinkLocked(address: String) {
        val victim = clientLinksByAddress.remove(address) ?: return
        victim.sendQueue.close()
        victim.workerJob?.cancel()
        victim.pendingWrite?.complete(BluetoothGatt.GATT_FAILURE)
        linksById.remove(victim.linkId)
        runCatching { victim.gatt.disconnect() }
        runCatching { victim.gatt.close() }
        listener?.onLinkClosed(victim.linkId)
        Log.d(TAG, "Evicted stale/weaker GATT client link $address (${victim.linkId}) to free TCB slot")
    }

    private fun connectClient(device: BluetoothDevice, initialRssi: Int, linkId: String) {
        val address = device.address
        Log.d(TAG, "Connecting GATT client to $address ($linkId)")

        val closed = AtomicBoolean(false)
        val activated = AtomicBoolean(false)
        val discovery = GattDiscoveryGate()
        val attemptGatt = AtomicReference<BluetoothGatt?>(null)
        val setupTimeoutJob = AtomicReference<Job?>(null)
        val mtuFallbackJob = AtomicReference<Job?>(null)

        fun cleanupAttempt(gatt: BluetoothGatt?, isFailure: Boolean, reason: String) {
            if (!closed.compareAndSet(false, true)) return
            setupTimeoutJob.getAndSet(null)?.cancel()
            mtuFallbackJob.getAndSet(null)?.cancel()

            val targetGatt = gatt ?: attemptGatt.get()
            var closedActiveLink: ClientLink? = null
            synchronized(lifecycleLock) {
                pendingClientAttempts.remove(address, linkId)
                if (targetGatt != null) {
                    pendingClientGatts.remove(address, targetGatt)
                }
                val pendingLink = pendingClientLinks[address]
                if (pendingLink != null && pendingLink.linkId == linkId) {
                    pendingClientLinks.remove(address, pendingLink)
                    pendingLink.sendQueue.close()
                    pendingLink.workerJob?.cancel()
                }
                val currentActive = clientLinksByAddress[address]
                if (currentActive != null && currentActive.linkId == linkId) {
                    clientLinksByAddress.remove(address, currentActive)
                    currentActive.sendQueue.close()
                    currentActive.workerJob?.cancel()
                    currentActive.pendingWrite?.complete(BluetoothGatt.GATT_FAILURE)
                    linksById.remove(currentActive.linkId)
                    closedActiveLink = currentActive
                }
            }

            if (isFailure) {
                val earlyDisconnectWithNoTraffic = closedActiveLink?.let { link ->
                    !link.toSnapshot(null).hasInboundTraffic &&
                        (System.currentTimeMillis() - link.connectedAtMs) < EARLY_DISCONNECT_PENALTY_MS
                } == true
                if (!activated.get() || earlyDisconnectWithNoTraffic) {
                    budgetPolicy.recordPreActivationFailure(address)
                }
            }

            if (targetGatt != null) {
                runCatching { targetGatt.disconnect() }
                runCatching { targetGatt.close() }
            }
            closedActiveLink?.let { listener?.onLinkClosed(it.linkId) }
            Log.d(TAG, "Cleaned up GATT client $address ($linkId): $reason")
        }

        fun startServiceDiscovery(gatt: BluetoothGatt) {
            mtuFallbackJob.getAndSet(null)?.cancel()
            if (!active || closed.get()) {
                cleanupAttempt(gatt, isFailure = false, reason = "inactive before discoverServices")
                return
            }
            val started = runCatching { gatt.discoverServices() }.getOrDefault(false)
            if (!started) {
                cleanupAttempt(gatt, isFailure = true, reason = "discoverServices returned false")
            }
        }

        fun activateClientLink(link: ClientLink) {
            setupTimeoutJob.getAndSet(null)?.cancel()
            mtuFallbackJob.getAndSet(null)?.cancel()

            val registered = synchronized(lifecycleLock) {
                if (!active || stopJob != null || closed.get() || pendingClientAttempts[address] != linkId) {
                    false
                } else {
                    pendingClientAttempts.remove(address, linkId)
                    pendingClientGatts.remove(address, link.gatt)
                    pendingClientLinks.remove(address, link)
                    activated.set(true)
                    clientLinksByAddress[address] = link
                    linksById[link.linkId] = link
                    budgetPolicy.recordConnected(address)
                    link.workerJob = launchClientSendWorker(link)
                    true
                }
            }
            if (!registered) {
                link.sendQueue.close()
                cleanupAttempt(link.gatt, isFailure = false, reason = "transport stopped before activation")
                return
            }
            scope?.launch {
                delay(80)
                if (active && clientLinksByAddress[address] === link) {
                    listener?.onLinkReady(link.linkId, scanRssiByAddress[address] ?: initialRssi)
                }
            }
        }

        val callback = object : BluetoothGattCallback() {
            override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
                if (!active || closed.get()) {
                    cleanupAttempt(gatt, isFailure = false, reason = "inactive onConnectionStateChange")
                    return
                }
                if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                    scope?.launch {
                        delay(150)
                        if (!active || closed.get()) return@launch
                        val requested = runCatching {
                            gatt.requestMtu(BitchatBleConstants.REQUESTED_MTU)
                        }.getOrDefault(false)
                        if (!requested) {
                            if (discovery.onMtuUnavailable()) startServiceDiscovery(gatt)
                        } else {
                            mtuFallbackJob.getAndSet(
                                scope?.launch {
                                    delay(MTU_FALLBACK_TIMEOUT_MS)
                                    if (active && !closed.get() && discovery.onMtuUnavailable()) {
                                        Log.d(TAG, "MTU timeout for $address ($linkId), falling back to discoverServices")
                                        startServiceDiscovery(gatt)
                                    }
                                },
                            )?.cancel()
                        }
                    }
                } else {
                    cleanupAttempt(
                        gatt = gatt,
                        isFailure = true,
                        reason = "disconnected state=$newState status=$status",
                    )
                }
            }

            override fun onMtuChanged(gatt: BluetoothGatt, mtu: Int, status: Int) {
                if (!active || closed.get()) {
                    cleanupAttempt(gatt, isFailure = false, reason = "inactive onMtuChanged")
                    return
                }
                if (status == BluetoothGatt.GATT_SUCCESS && mtu > ATT_HEADER_OVERHEAD_BYTES) {
                    if (mtuByAddress.size >= MAX_TRACKED_ADDRESSES && !mtuByAddress.containsKey(address)) {
                        mtuByAddress.clear()
                    }
                    mtuByAddress[address] = mtu
                    clientLinksByAddress[address]?.takeIf { it.linkId == linkId }?.negotiatedMtu = mtu
                    pendingClientLinks[address]?.takeIf { it.linkId == linkId }?.negotiatedMtu = mtu
                }
                Log.d(TAG, "GATT MTU changed for $address: mtu=$mtu status=$status")
                if (discovery.onMtuAnswered()) startServiceDiscovery(gatt)
            }

            override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
                if (!active || closed.get()) {
                    cleanupAttempt(gatt, isFailure = false, reason = "inactive onServicesDiscovered")
                    return
                }
                if (status != BluetoothGatt.GATT_SUCCESS) {
                    cleanupAttempt(gatt, isFailure = true, reason = "onServicesDiscovered status=$status")
                    return
                }
                discovery.onDiscovered()
                val copies = gatt.services.filter { it.uuid == BitchatBleConstants.SERVICE_UUID }
                    .mapNotNull { it.getCharacteristic(BitchatBleConstants.CHARACTERISTIC_UUID) }
                val live = clientLinksByAddress[address]?.takeIf { it.linkId == linkId }
                if (live != null) {
                    // Rediscovery on a live link: reconnect only if the copies changed, so an
                    // unrelated change on the peer does not interrupt a payment.
                    if (live.copies.map { it.instanceId } != copies.map { it.instanceId }) {
                        cleanupAttempt(gatt, isFailure = false, reason = "service copies changed")
                    } else {
                        // The stack drops its notification registrations with the changed services.
                        copies.forEach { runCatching { gatt.setCharacteristicNotification(it, true) } }
                    }
                    return
                }
                // The answer to a repeated discovery: this link's subscriptions are already going out.
                if (pendingClientLinks[address]?.linkId == linkId) return
                val char = copies.firstOrNull()
                if (char == null) {
                    cleanupAttempt(gatt, isFailure = true, reason = "bitchat characteristic missing")
                    return
                }

                val notifEnabled = runCatching { gatt.setCharacteristicNotification(char, true) }.getOrDefault(false)
                if (!notifEnabled) {
                    cleanupAttempt(gatt, isFailure = true, reason = "setCharacteristicNotification failed")
                    return
                }
                copies.drop(1).forEach { runCatching { gatt.setCharacteristicNotification(it, true) } }
                val cccd = char.getDescriptor(BitchatBleConstants.CCCD_UUID)
                val link = ClientLink(
                    linkId = linkId,
                    deviceAddress = address,
                    gatt = gatt,
                    characteristic = char,
                    rssi = scanRssiByAddress[address] ?: initialRssi,
                    sendQueue = Channel(CHANNEL_CAPACITY),
                    connectedAtMs = System.currentTimeMillis(),
                    negotiatedMtu = mtuByAddress[address],
                    copies = copies,
                )

                if (cccd != null) {
                    // Wait for onDescriptorWrite before registering the link and launching writes
                    // so we never collide a characteristic write with the in-flight CCCD write.
                    val stored = synchronized(lifecycleLock) {
                        if (!active || closed.get() || pendingClientAttempts[address] != linkId) {
                            false
                        } else {
                            pendingClientLinks[address] = link
                            true
                        }
                    }
                    if (!stored) {
                        link.sendQueue.close()
                        cleanupAttempt(gatt, isFailure = false, reason = "transport stopped before CCCD write")
                        return
                    }
                    if (!writeDescriptorCompat(gatt, cccd, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)) {
                        cleanupAttempt(gatt, isFailure = true, reason = "writeDescriptor returned false")
                    }
                } else {
                    activateClientLink(link)
                }
            }

            // The peer's services changed, for example another app on it started publishing: look again.
            override fun onServiceChanged(gatt: BluetoothGatt) {
                Log.d(TAG, "GATT services changed for $address ($linkId)")
                if (!active || closed.get()) return
                if (clientLinksByAddress[address]?.linkId == linkId) {
                    runCatching { gatt.discoverServices() }
                } else {
                    cleanupAttempt(gatt, isFailure = false, reason = "services changed during setup")
                }
            }

            override fun onDescriptorWrite(
                gatt: BluetoothGatt,
                descriptor: BluetoothGattDescriptor,
                status: Int,
            ) {
                if (!active || closed.get()) {
                    cleanupAttempt(gatt, isFailure = false, reason = "inactive onDescriptorWrite")
                    return
                }
                if (descriptor.uuid == BitchatBleConstants.CCCD_UUID) {
                    val pending = pendingClientLinks[address]?.takeIf { it.linkId == linkId }
                    // Subscriptions go out one at a time. Only the first copy's can fail the link:
                    // an extra copy that cannot be subscribed must not cost the link we had without it.
                    val isCopy = descriptor.characteristic.uuid == BitchatBleConstants.CHARACTERISTIC_UUID
                    val nextCopy = pending?.copies?.takeIf { isCopy }
                        ?.drop(pending.copies.indexOf(descriptor.characteristic) + 1)
                        ?.firstNotNullOfOrNull { it.getDescriptor(BitchatBleConstants.CCCD_UUID) }
                    // Last, ask the peer to report service changes, so a copy added later is found:
                    // Android asks by itself only on bonded links.
                    // shortcut: Android 11 and older cannot pass the report on (no onServiceChanged),
                    // so there a copy added after connecting is missed; upgrade if those phones matter.
                    val next = nextCopy ?: gatt.takeIf { isCopy && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S }
                        ?.getService(GATT_SERVICE_UUID)
                        ?.getCharacteristic(SERVICE_CHANGED_UUID)
                        ?.getDescriptor(BitchatBleConstants.CCCD_UUID)
                    val value = if (nextCopy != null) {
                        BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                    } else {
                        BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
                    }
                    val firstFailed = status != BluetoothGatt.GATT_SUCCESS &&
                        descriptor.characteristic === pending?.characteristic
                    if (pending == null || firstFailed) {
                        cleanupAttempt(gatt, isFailure = true, reason = "onDescriptorWrite status=$status")
                    } else if (next == null || !writeDescriptorCompat(gatt, next, value)) {
                        activateClientLink(pending)
                    }
                }
            }

            override fun onCharacteristicWrite(
                gatt: BluetoothGatt,
                characteristic: BluetoothGattCharacteristic,
                status: Int,
            ) {
                clientLinksByAddress[address]?.takeIf { it.linkId == linkId }?.pendingWrite?.complete(status)
            }

            // API 33+ callback
            override fun onCharacteristicChanged(
                gatt: BluetoothGatt,
                characteristic: BluetoothGattCharacteristic,
                value: ByteArray,
            ) {
                handleInboundNotification(address, linkId, characteristic, value)
            }

            // API 26-32 callback
            @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
            override fun onCharacteristicChanged(
                gatt: BluetoothGatt,
                characteristic: BluetoothGattCharacteristic,
            ) {
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                    val value = characteristic.value ?: return
                    handleInboundNotification(address, linkId, characteristic, value)
                }
            }
        }

        val gatt = runCatching {
            device.connectGatt(appContext, false, callback, BluetoothDevice.TRANSPORT_LE)
        }.onFailure {
            Log.w(TAG, "connectGatt failed for $address: ${it.message}")
        }.getOrNull()

        if (gatt == null) {
            cleanupAttempt(null, isFailure = true, reason = "connectGatt returned null")
            return
        }

        attemptGatt.set(gatt)
        val registered = synchronized(lifecycleLock) {
            if (!active || closed.get() || pendingClientAttempts[address] != linkId) {
                false
            } else {
                pendingClientGatts.put(address, gatt)?.let { stale ->
                    if (stale !== gatt) {
                        runCatching { stale.disconnect() }
                        runCatching { stale.close() }
                    }
                }
                setupTimeoutJob.getAndSet(
                    scope?.launch {
                        delay(SETUP_TIMEOUT_MS)
                        if (!activated.get()) {
                            cleanupAttempt(gatt, isFailure = true, reason = "setup watchdog timeout (${SETUP_TIMEOUT_MS}ms)")
                        }
                    },
                )?.cancel()
                true
            }
        }
        if (!registered) {
            // Transport stopped concurrently while connectGatt() was executing: close immediately
            // so this BluetoothGatt handle and its controller TCB slot can never leak.
            runCatching { gatt.disconnect() }
            runCatching { gatt.close() }
        }
    }

    private fun handleInboundNotification(
        address: String,
        linkId: String,
        characteristic: BluetoothGattCharacteristic,
        value: ByteArray,
    ) {
        if (!active || characteristic.uuid != BitchatBleConstants.CHARACTERISTIC_UUID) return
        clientLinksByAddress[address]?.takeIf { it.linkId == linkId }?.lastInboundFrameMs =
            System.currentTimeMillis()
        inboundFrames?.trySend(
            InboundMeshFrame(
                rawBytes = value.copyOf(),
                linkId = linkId,
                rssi = scanRssiByAddress[address],
            ),
        )
    }

    private fun launchClientSendWorker(link: ClientLink): Job? = scope?.launch {
        for (payload in link.sendQueue) {
            if (!active) break
            for (copy in link.copies) {
                val gate = CompletableDeferred<Int>()
                link.pendingWrite = gate
                val dispatched = writeCharacteristicCompat(link.gatt, copy, payload)
                if (dispatched) {
                    withTimeoutOrNull(SEND_OP_TIMEOUT_MS) { gate.await() }
                }
                link.pendingWrite = null
                delay(12)
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun writeCharacteristicCompat(
        gatt: BluetoothGatt,
        characteristic: BluetoothGattCharacteristic,
        payload: ByteArray,
    ): Boolean = try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            gatt.writeCharacteristic(
                characteristic,
                payload,
                BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE,
            ) == BluetoothStatusCodes.SUCCESS
        } else {
            characteristic.writeType = BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
            characteristic.value = payload
            gatt.writeCharacteristic(characteristic)
        }
    } catch (e: Exception) {
        Log.w(TAG, "writeCharacteristic failed: ${e.message}")
        false
    }

    @Suppress("DEPRECATION")
    private fun writeDescriptorCompat(
        gatt: BluetoothGatt,
        descriptor: BluetoothGattDescriptor,
        value: ByteArray,
    ): Boolean = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            gatt.writeDescriptor(descriptor, value) == BluetoothStatusCodes.SUCCESS
        } else {
            descriptor.value = value
            gatt.writeDescriptor(descriptor)
        }
    }.getOrDefault(false)

    companion object {
        private const val TAG = "BitchatBleTransport"
        private const val ATT_HEADER_OVERHEAD_BYTES = 3
        private const val CONSERVATIVE_UNNEGOTIATED_FRAME_BYTES = 182
        private const val MAX_TRACKED_ADDRESSES = 256
        private const val CHANNEL_CAPACITY = 128
        private const val SEND_OP_TIMEOUT_MS = 1_500L
        private const val SETUP_TIMEOUT_MS = 8_000L
        private const val MTU_FALLBACK_TIMEOUT_MS = 2_500L
        private const val EARLY_DISCONNECT_PENALTY_MS = 1_500L
        /** Upper limit for sending what is queued when the transport stops. */
        private const val STOP_FLUSH_TIMEOUT_MS = 800L
        /** The stack reports a frame as written when it takes it, a little before it is on air. */
        private const val STOP_LINGER_MS = 120L
        private val GATT_SERVICE_UUID = UUID.fromString("00001801-0000-1000-8000-00805f9b34fb")
        private val SERVICE_CHANGED_UUID = UUID.fromString("00002a05-0000-1000-8000-00805f9b34fb")
    }
}
