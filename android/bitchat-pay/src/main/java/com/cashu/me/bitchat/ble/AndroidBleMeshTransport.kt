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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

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
    @Volatile private var active = false
    @Volatile private var localPeerId: String = ""

    private var gattServer: BluetoothGattServer? = null
    private var serverCharacteristic: BluetoothGattCharacteristic? = null
    private var advertiseCallback: AdvertiseCallback? = null
    private var scanCallback: ScanCallback? = null
    private var bluetoothStateReceiver: BroadcastReceiver? = null

    private data class ClientLink(
        val linkId: String,
        val deviceAddress: String,
        val gatt: BluetoothGatt,
        val characteristic: BluetoothGattCharacteristic,
        val rssi: Int?,
        val sendQueue: Channel<ByteArray>,
        @Volatile var negotiatedMtu: Int? = null,
        @Volatile var pendingWrite: CompletableDeferred<Int>? = null,
        @Volatile var workerJob: Job? = null,
    )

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

    private val clientLinksByAddress = ConcurrentHashMap<String, ClientLink>()
    private val pendingClientAddresses = ConcurrentHashMap.newKeySet<String>()
    private val pendingClientGatts = ConcurrentHashMap<String, BluetoothGatt>()
    private val pendingClientLinks = ConcurrentHashMap<String, ClientLink>()
    private val serverLinksByAddress = ConcurrentHashMap<String, ServerLink>()
    private val linksById = ConcurrentHashMap<String, Any>()
    private val scanRssiByAddress = ConcurrentHashMap<String, Int>()
    private val mtuByAddress = ConcurrentHashMap<String, Int>()
    private val lastConnectAttemptMs = ConcurrentHashMap<String, Long>()

    override fun setListener(listener: MeshTransportListener?) {
        this.listener = listener
    }

    override fun start(localPeerId: String): Boolean = synchronized(lifecycleLock) {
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

    override fun stop() = synchronized(lifecycleLock) {
        stopLocked()
    }

    private fun stopLocked() {
        if (!active && scope == null) return
        active = false
        val adapter = bluetoothManager?.adapter

        stopScanning(adapter)
        stopAdvertising(adapter)
        unregisterBluetoothStateReceiverLocked()

        clientLinksByAddress.values.forEach { link ->
            link.sendQueue.close()
            link.workerJob?.cancel()
            link.pendingWrite?.complete(BluetoothGatt.GATT_FAILURE)
            runCatching { link.gatt.disconnect() }
            runCatching { link.gatt.close() }
        }
        clientLinksByAddress.clear()

        pendingClientLinks.values.forEach { link ->
            link.sendQueue.close()
            link.workerJob?.cancel()
            runCatching { link.gatt.disconnect() }
            runCatching { link.gatt.close() }
        }
        pendingClientLinks.clear()

        pendingClientGatts.values.forEach { gatt ->
            runCatching { gatt.disconnect() }
            runCatching { gatt.close() }
        }
        pendingClientGatts.clear()
        pendingClientAddresses.clear()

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
        lastConnectAttemptMs.clear()

        runCatching { gattServer?.close() }
        gattServer = null
        serverCharacteristic = null

        inboundFrames?.close()
        inboundFrames = null
        scope?.cancel()
        scope = null
        Log.i(TAG, "Stopped bitchat BLE mesh transport")
    }

    override fun sendToAll(data: ByteArray, excludeLinkId: String?): Boolean {
        if (!active) return false
        // Avoid sending duplicate copies to the same BLE MAC if both client & server links exist.
        val sentAddresses = mutableSetOf<String>()
        var queuedAny = false

        clientLinksByAddress.values.forEach { link ->
            if (link.linkId == excludeLinkId) {
                sentAddresses += link.deviceAddress
                return@forEach
            }
            if (sentAddresses.add(link.deviceAddress)) {
                if (link.sendQueue.trySend(data).isSuccess) {
                    queuedAny = true
                }
            }
        }

        serverLinksByAddress.values.forEach { link ->
            if (!link.subscribed) return@forEach
            if (link.linkId == excludeLinkId) {
                sentAddresses += link.device.address
                return@forEach
            }
            if (sentAddresses.add(link.device.address)) {
                if (link.sendQueue.trySend(data).isSuccess) {
                    queuedAny = true
                }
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
            if (mtu != null && mtu > ATT_HEADER_OVERHEAD_BYTES) {
                minPayload = minOf(minPayload, mtu - ATT_HEADER_OVERHEAD_BYTES)
            }
        }
        serverLinksByAddress.values.forEach { link ->
            if (!link.subscribed) return@forEach
            val mtu = link.negotiatedMtu ?: mtuByAddress[link.device.address]
            if (mtu != null && mtu > ATT_HEADER_OVERHEAD_BYTES) {
                minPayload = minOf(minPayload, mtu - ATT_HEADER_OVERHEAD_BYTES)
            }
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

    private fun launchServerSendWorker(link: ServerLink): Job? = scope?.launch {
        for (payload in link.sendQueue) {
            if (!active) break
            if (!link.subscribed) continue
            val server = gattServer ?: break
            val char = serverCharacteristic ?: break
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

        if (clientLinksByAddress.containsKey(address)) return
        if (clientLinksByAddress.size >= MAX_CLIENT_CONNECTIONS) return

        val now = System.currentTimeMillis()
        if (lastConnectAttemptMs.size >= MAX_TRACKED_ADDRESSES && !lastConnectAttemptMs.containsKey(address)) {
            lastConnectAttemptMs.entries.removeIf { now - it.value > CONNECT_RETRY_COOLDOWN_MS * 4 }
        }
        val lastAttempt = lastConnectAttemptMs[address] ?: 0L
        if (now - lastAttempt < CONNECT_RETRY_COOLDOWN_MS) return
        if (!pendingClientAddresses.add(address)) return
        lastConnectAttemptMs[address] = now

        connectClient(device, rssi)
    }

    private fun connectClient(device: BluetoothDevice, initialRssi: Int) {
        val address = device.address
        val linkId = "cli:${UUID.randomUUID()}"
        Log.d(TAG, "Connecting GATT client to $address ($linkId)")

        fun cleanupFailedClient(gatt: BluetoothGatt) {
            pendingClientAddresses.remove(address)
            pendingClientGatts.remove(address)
            pendingClientLinks.remove(address)?.let { pending ->
                pending.sendQueue.close()
                pending.workerJob?.cancel()
            }
            clientLinksByAddress.remove(address)?.let { old ->
                old.sendQueue.close()
                old.workerJob?.cancel()
                old.pendingWrite?.complete(BluetoothGatt.GATT_FAILURE)
                linksById.remove(old.linkId)
                listener?.onLinkClosed(old.linkId)
            }
            runCatching { gatt.disconnect() }
            runCatching { gatt.close() }
        }

        fun activateClientLink(link: ClientLink) {
            pendingClientAddresses.remove(address)
            pendingClientGatts.remove(address)
            pendingClientLinks.remove(address)
            clientLinksByAddress[address] = link
            linksById[link.linkId] = link
            link.workerJob = launchClientSendWorker(link)
            scope?.launch {
                delay(80)
                if (active && clientLinksByAddress[address] === link) {
                    listener?.onLinkReady(link.linkId, scanRssiByAddress[address] ?: initialRssi)
                }
            }
        }

        val callback = object : BluetoothGattCallback() {
            override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
                if (!active) {
                    cleanupFailedClient(gatt)
                    return
                }
                if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                    scope?.launch {
                        delay(150)
                        if (active) {
                            val requested = runCatching {
                                gatt.requestMtu(BitchatBleConstants.REQUESTED_MTU)
                            }.getOrDefault(false)
                            if (!requested) {
                                runCatching { gatt.discoverServices() }
                            }
                        }
                    }
                } else {
                    cleanupFailedClient(gatt)
                    Log.d(TAG, "GATT client disconnected from $address (state=$newState status=$status)")
                }
            }

            override fun onMtuChanged(gatt: BluetoothGatt, mtu: Int, status: Int) {
                if (!active) return
                if (status == BluetoothGatt.GATT_SUCCESS && mtu > ATT_HEADER_OVERHEAD_BYTES) {
                    if (mtuByAddress.size >= MAX_TRACKED_ADDRESSES && !mtuByAddress.containsKey(address)) {
                        mtuByAddress.clear()
                    }
                    mtuByAddress[address] = mtu
                    clientLinksByAddress[address]?.negotiatedMtu = mtu
                    pendingClientLinks[address]?.negotiatedMtu = mtu
                }
                Log.d(TAG, "GATT MTU changed for $address: mtu=$mtu status=$status")
                runCatching { gatt.discoverServices() }
            }

            override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
                if (!active || status != BluetoothGatt.GATT_SUCCESS) {
                    cleanupFailedClient(gatt)
                    return
                }
                val service = gatt.getService(BitchatBleConstants.SERVICE_UUID)
                val char = service?.getCharacteristic(BitchatBleConstants.CHARACTERISTIC_UUID)
                if (char == null) {
                    cleanupFailedClient(gatt)
                    return
                }

                val notifEnabled = runCatching { gatt.setCharacteristicNotification(char, true) }.getOrDefault(false)
                if (!notifEnabled) {
                    cleanupFailedClient(gatt)
                    return
                }
                val cccd = char.getDescriptor(BitchatBleConstants.CCCD_UUID)
                val link = ClientLink(
                    linkId = linkId,
                    deviceAddress = address,
                    gatt = gatt,
                    characteristic = char,
                    rssi = scanRssiByAddress[address] ?: initialRssi,
                    sendQueue = Channel(CHANNEL_CAPACITY),
                    negotiatedMtu = mtuByAddress[address],
                )

                if (cccd != null) {
                    // Wait for onDescriptorWrite before registering the link and launching writes
                    // so we never collide a characteristic write with the in-flight CCCD write.
                    pendingClientLinks[address] = link
                    if (!writeDescriptorCompat(gatt, cccd, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)) {
                        cleanupFailedClient(gatt)
                    }
                } else {
                    activateClientLink(link)
                }
            }

            override fun onDescriptorWrite(
                gatt: BluetoothGatt,
                descriptor: BluetoothGattDescriptor,
                status: Int,
            ) {
                if (!active) return
                if (descriptor.uuid == BitchatBleConstants.CCCD_UUID) {
                    val pending = pendingClientLinks.remove(address)
                    if (status == BluetoothGatt.GATT_SUCCESS && pending != null) {
                        activateClientLink(pending)
                    } else if (status != BluetoothGatt.GATT_SUCCESS) {
                        cleanupFailedClient(gatt)
                    }
                }
            }

            override fun onCharacteristicWrite(
                gatt: BluetoothGatt,
                characteristic: BluetoothGattCharacteristic,
                status: Int,
            ) {
                clientLinksByAddress[address]?.pendingWrite?.complete(status)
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
            pendingClientAddresses.remove(address)
        } else {
            pendingClientGatts[address] = gatt
        }
    }

    private fun handleInboundNotification(
        address: String,
        linkId: String,
        characteristic: BluetoothGattCharacteristic,
        value: ByteArray,
    ) {
        if (!active || characteristic.uuid != BitchatBleConstants.CHARACTERISTIC_UUID) return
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
            val gate = CompletableDeferred<Int>()
            link.pendingWrite = gate
            val dispatched = writeCharacteristicCompat(link.gatt, link.characteristic, payload)
            if (dispatched) {
                withTimeoutOrNull(SEND_OP_TIMEOUT_MS) { gate.await() }
            }
            link.pendingWrite = null
            delay(12)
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
        private const val MAX_CLIENT_CONNECTIONS = 6
        private const val MAX_TRACKED_ADDRESSES = 256
        private const val CHANNEL_CAPACITY = 128
        private const val SEND_OP_TIMEOUT_MS = 1_500L
        private const val CONNECT_RETRY_COOLDOWN_MS = 4_000L
    }
}
