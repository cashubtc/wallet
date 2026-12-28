import CoreBluetooth
import Foundation

/// Reassembles Bitchat binary packet frames from CoreBluetooth notification streams
/// when an underlying GATT link splits a notification across ATT chunks.
struct BitchatNotificationStreamAssembler {
    private static let hardCapBytes = 65_536
    private static let stallResetNs: UInt64 = 2_000_000_000 // 2 seconds

    private var buffer = Data()
    private var pendingStartedNs: UInt64?
    private var pendingExpectedLength = 0

    mutating func reset() {
        buffer.removeAll(keepingCapacity: false)
        pendingStartedNs = nil
        pendingExpectedLength = 0
    }

    private mutating func discardLeadingPaddingIfPresent() -> Bool {
        guard let first = buffer.first, first != 1, first != 2 else { return false }
        let padLen = Int(first)
        guard padLen > 0, padLen <= buffer.count else { return false }
        guard buffer.prefix(padLen).allSatisfy({ $0 == first }) else { return false }
        buffer.removeFirst(padLen)
        pendingStartedNs = nil
        pendingExpectedLength = 0
        return true
    }

    mutating func append(_ chunk: Data) -> [Data] {
        guard !chunk.isEmpty else { return [] }
        buffer.append(chunk)

        if buffer.count > Self.hardCapBytes {
            reset()
            return []
        }

        var frames: [Data] = []
        let nowNs = DispatchTime.now().uptimeNanoseconds
        let minimumPrefix = BitchatBinaryProtocol.headerSizeV1 + BitchatBinaryProtocol.senderIDSize

        while buffer.count >= minimumPrefix {
            guard let version = buffer.first else { break }
            guard version == 1 || version == 2,
                  let headerSize = BitchatBinaryProtocol.headerSize(for: version)
            else {
                if discardLeadingPaddingIfPresent() { continue }
                buffer.removeFirst()
                pendingStartedNs = nil
                pendingExpectedLength = 0
                continue
            }

            let framePrefix = headerSize + BitchatBinaryProtocol.senderIDSize
            guard buffer.count >= framePrefix else { break }

            let flags = buffer[buffer.startIndex + 11]
            let hasRecipient = (flags & BitchatBinaryProtocol.Flags.hasRecipient) != 0
            let hasSignature = (flags & BitchatBinaryProtocol.Flags.hasSignature) != 0
            let isCompressed = (flags & BitchatBinaryProtocol.Flags.isCompressed) != 0
            let hasRoute = (version >= 2) && (flags & BitchatBinaryProtocol.Flags.hasRoute) != 0

            let lengthOffset = 12
            let payloadLength: Int
            if version == 2 {
                let idx = buffer.startIndex + lengthOffset
                let rawLen =
                    (UInt32(buffer[idx]) << 24) |
                    (UInt32(buffer[idx + 1]) << 16) |
                    (UInt32(buffer[idx + 2]) << 8) |
                    UInt32(buffer[idx + 3])
                guard rawLen <= UInt32(Self.hardCapBytes) else { reset(); break }
                payloadLength = Int(rawLen)
            } else {
                let idx = buffer.startIndex + lengthOffset
                payloadLength = (Int(buffer[idx]) << 8) | Int(buffer[idx + 1])
            }

            if isCompressed {
                let sizeFieldBytes = (version == 2) ? 4 : 2
                if payloadLength < sizeFieldBytes {
                    reset()
                    break
                }
            }

            var frameLength = framePrefix + payloadLength
            if hasRecipient { frameLength += BitchatBinaryProtocol.recipientIDSize }
            if hasSignature { frameLength += BitchatBinaryProtocol.signatureSize }

            if hasRoute {
                let routeCountOffset = framePrefix + (hasRecipient ? BitchatBinaryProtocol.recipientIDSize : 0)
                guard buffer.count > routeCountOffset else { break }
                let routeCount = Int(buffer[buffer.startIndex + routeCountOffset])
                frameLength += 1 + routeCount * BitchatBinaryProtocol.senderIDSize
            }

            guard frameLength > 0, frameLength <= Self.hardCapBytes else {
                reset()
                break
            }

            if buffer.count < frameLength {
                if pendingStartedNs == nil || frameLength != pendingExpectedLength {
                    pendingStartedNs = nowNs
                    pendingExpectedLength = frameLength
                } else if let started = pendingStartedNs, nowNs &- started >= Self.stallResetNs {
                    reset()
                }
                break
            }

            pendingStartedNs = nil
            pendingExpectedLength = 0
            frames.append(Data(buffer.prefix(frameLength)))
            buffer.removeFirst(frameLength)
            _ = discardLeadingPaddingIfPresent()
        }

        _ = discardLeadingPaddingIfPresent()
        if !buffer.isEmpty && buffer.allSatisfy({ $0 == 0 }) {
            reset()
        }
        return frames
    }
}

/// Dual-role CoreBluetooth BLE mesh transport (CBCentralManager + CBPeripheralManager)
/// wire-compatible with bitchat iOS and Android.
///
/// Strictly screen-scoped: starts advertising/scanning only while `start` is active
/// and tears down every connection, service, and scan cleanly in `stop`.
final class CoreBluetoothMeshTransport: NSObject, MeshTransport, @unchecked Sendable {
    private static let maxPeripheralLinks = 6
    private static let maxPendingWritesPerLink = 64
    private static let maxPendingNotificationsPerCentral = 32
    private static let maxInboundWriteBuffers = 16
    private static let maxInboundWriteBufferBytes = 65_536
    private static let connectTimeoutSeconds: TimeInterval = 8.0
    /// Upper limit for sending what is queued when the transport stops.
    private static let stopFlushTimeoutSeconds: TimeInterval = 0.8
    private static let stopLingerSeconds: TimeInterval = 0.25
    private static let defaultSafeIOSFrameBytes = 182
    private static let maxSupportedFrameBytes = 509

    private final class PeripheralLink {
        let peripheral: CBPeripheral
        // Another app on the same phone can publish this service too: every copy is part of the link.
        var characteristics: [CBCharacteristic] = []
        var unsettledCopies: Set<ObjectIdentifier> = []
        var isConnected = false
        var isReady = false
        var rssi: Int?
        var assemblers: [ObjectIdentifier: BitchatNotificationStreamAssembler] = [:]
        var pendingWrites: [(data: Data, characteristic: CBCharacteristic)] = []

        init(peripheral: CBPeripheral, rssi: Int?) {
            self.peripheral = peripheral
            self.rssi = rssi
        }

        func resetCopies() {
            characteristics = []
            unsettledCopies = []
            assemblers = [:]
            pendingWrites = []
        }
    }

    private struct PendingNotification {
        let data: Data
        let central: CBCentral
    }

    private static let bleQueueKey = DispatchSpecificKey<Bool>()

    private let bleQueue: DispatchQueue
    private let callbackQueue = DispatchQueue(label: "com.cashu.me.bitchat.ble.callback", qos: .userInitiated)
    private let stateLock = NSLock()

    override init() {
        let queue = DispatchQueue(label: "com.cashu.me.bitchat.ble", qos: .userInitiated)
        queue.setSpecific(key: Self.bleQueueKey, value: true)
        self.bleQueue = queue
        super.init()
    }

    func onBleQueue<T>(_ body: () -> T) -> T {
        if DispatchQueue.getSpecific(key: Self.bleQueueKey) == true {
            return body()
        }
        return bleQueue.sync(execute: body)
    }

    func notifyListener(_ block: @escaping (MeshTransportListener) -> Void) {
        callbackQueue.async { [weak self] in
            guard let self, let cb = self.currentListener() else { return }
            block(cb)
        }
    }

    private weak var listener: MeshTransportListener?
    private var isActive = false
    /// Set while `stop` waits for the last frames to go out.
    private var stopWork: DispatchWorkItem?
    private var stopDeadline = DispatchTime.now()
    private var localPeerId: String = ""

    private var centralManager: CBCentralManager?
    private var peripheralManager: CBPeripheralManager?
    private var localCharacteristic: CBMutableCharacteristic?
    private var serviceAdded = false

    // Central-role links (keyed by peripheral.identifier.uuidString)
    private var peripheralLinks: [String: PeripheralLink] = [:]
    private var connectingIds: Set<String> = []
    private var connectTimeouts: [String: DispatchWorkItem] = [:]
    private var connectFailures: [String: (count: Int, nextAllowed: Date)] = [:]

    // Peripheral-role links (keyed by central.identifier.uuidString)
    private var subscribedCentrals: [String: CBCentral] = [:]
    private var pendingNotificationsByCentral: [String: [Data]] = [:]
    private var inboundWriteBuffers: [String: Data] = [:]

    // Atomic snapshots readable without blocking bleQueue
    private var cachedConnectedCount: Int = 0
    private var cachedMaxFrameBytes: Int = CoreBluetoothMeshTransport.defaultSafeIOSFrameBytes

    func setListener(_ listener: MeshTransportListener?) {
        stateLock.withLock { self.listener = listener }
    }

    func start(localPeerId: String) -> Bool {
        let auth = CBManager.authorization
        if auth == .denied || auth == .restricted {
            return false
        }

        onBleQueue {
            // Started again while the last frames were still going out: finish that stop first.
            if stopWork != nil { finishStopLocked() }
            if isActive { return }
            self.localPeerId = localPeerId
            self.isActive = true
            self.serviceAdded = false
            self.peripheralLinks.removeAll()
            self.connectingIds.removeAll()
            self.connectTimeouts.values.forEach { $0.cancel() }
            self.connectTimeouts.removeAll()
            self.connectFailures.removeAll()
            self.subscribedCentrals.removeAll()
            self.pendingNotificationsByCentral.removeAll()
            self.inboundWriteBuffers.removeAll()
            self.updateCachedMetricsLocked()

            let centralOpts: [String: Any] = [CBCentralManagerOptionShowPowerAlertKey: false]
            let peripheralOpts: [String: Any] = [CBPeripheralManagerOptionShowPowerAlertKey: false]
            self.centralManager = CBCentralManager(delegate: self, queue: bleQueue, options: centralOpts)
            self.peripheralManager = CBPeripheralManager(delegate: self, queue: bleQueue, options: peripheralOpts)
        }
        return true
    }

    /// Stops scanning and advertising now, and closes the links once the frames already queued on
    /// them have gone out. The last frames of a session say goodbye (LEAVE, a cancelled request, a
    /// stopped payment); closing the links under them would leave the other phone waiting.
    func stop() {
        onBleQueue {
            guard isActive || centralManager != nil || peripheralManager != nil else { return }
            guard stopWork == nil else { return }
            if let central = centralManager, central.state == .poweredOn { central.stopScan() }
            if let peripheral = peripheralManager, peripheral.state == .poweredOn { peripheral.stopAdvertising() }
            stopDeadline = .now() + Self.stopFlushTimeoutSeconds
            continueStopLocked()
        }
    }

    /// Core Bluetooth doesn't say when a write or notification is on air, only when it can take
    /// more: once nothing is queued here, the last ones get a moment before the links close.
    private func continueStopLocked() {
        let queued = peripheralLinks.values.contains { $0.isReady && !$0.pendingWrites.isEmpty }
            || !pendingNotificationsByCentral.isEmpty
        let isLast = !queued || DispatchTime.now() >= stopDeadline
        // Holds the transport: its owner lets go of it right after stop().
        let work = DispatchWorkItem { [self] in
            if isLast { finishStopLocked() } else { continueStopLocked() }
        }
        stopWork = work
        bleQueue.asyncAfter(deadline: .now() + (isLast ? Self.stopLingerSeconds : 0.05), execute: work)
    }

    private func finishStopLocked() {
        stopWork?.cancel()
        stopWork = nil
        isActive = false

        if let central = centralManager {
            if central.state == .poweredOn {
                central.stopScan()
                for link in peripheralLinks.values {
                    central.cancelPeripheralConnection(link.peripheral)
                }
            }
            central.delegate = nil
        }
        centralManager = nil

        if let peripheral = peripheralManager {
            if peripheral.state == .poweredOn {
                peripheral.stopAdvertising()
                peripheral.removeAllServices()
            }
            peripheral.delegate = nil
        }
        peripheralManager = nil
        localCharacteristic = nil
        serviceAdded = false

        connectTimeouts.values.forEach { $0.cancel() }
        connectTimeouts.removeAll()
        peripheralLinks.removeAll()
        connectingIds.removeAll()
        connectFailures.removeAll()
        subscribedCentrals.removeAll()
        pendingNotificationsByCentral.removeAll()
        inboundWriteBuffers.removeAll()
        updateCachedMetricsLocked()
    }

    @discardableResult
    func sendToAll(_ data: Data, excludeLinkId: String? = nil) -> Bool {
        onBleQueue {
            guard isActive else { return false }
            var anySent = false

            for (uuid, link) in peripheralLinks {
                let linkId = "p:\(uuid)"
                if linkId == excludeLinkId { continue }
                if sendToPeripheralLinkLocked(link, data: data) {
                    anySent = true
                }
            }

            for (uuid, central) in subscribedCentrals {
                let linkId = "c:\(uuid)"
                if linkId == excludeLinkId { continue }
                if sendToCentralLocked(central, data: data) {
                    anySent = true
                }
            }

            return anySent
        }
    }

    @discardableResult
    func sendToLink(_ linkId: String, data: Data) -> Bool {
        onBleQueue {
            guard isActive else { return false }
            if linkId.hasPrefix("p:") {
                let uuid = String(linkId.dropFirst(2))
                guard let link = peripheralLinks[uuid] else { return false }
                return sendToPeripheralLinkLocked(link, data: data)
            } else if linkId.hasPrefix("c:") {
                let uuid = String(linkId.dropFirst(2))
                guard let central = subscribedCentrals[uuid] else { return false }
                return sendToCentralLocked(central, data: data)
            }
            return false
        }
    }

    func connectedLinkCount() -> Int {
        stateLock.withLock { cachedConnectedCount }
    }

    func maxFrameBytes() -> Int {
        stateLock.withLock { cachedMaxFrameBytes }
    }

    // MARK: - Private helpers (bleQueue)

    private func currentListener() -> MeshTransportListener? {
        stateLock.withLock { listener }
    }

    private func updateCachedMetricsLocked() {
        let readyPeripherals = peripheralLinks.values.filter { $0.isReady && $0.peripheral.state == .connected }
        let count = readyPeripherals.count + subscribedCentrals.count

        var minCap = Self.maxSupportedFrameBytes
        var foundLink = false
        for link in readyPeripherals {
            let cap = link.peripheral.maximumWriteValueLength(for: .withoutResponse)
            if cap > 0 {
                minCap = min(minCap, cap)
                foundLink = true
            }
        }
        for central in subscribedCentrals.values {
            let cap = central.maximumUpdateValueLength
            if cap > 0 {
                minCap = min(minCap, cap)
                foundLink = true
            }
        }
        let resolvedCap: Int
        if foundLink {
            resolvedCap = max(BitchatFragmentReassembler.minFragmentWireBytes, min(minCap, Self.maxSupportedFrameBytes))
        } else {
            resolvedCap = Self.defaultSafeIOSFrameBytes
        }

        stateLock.withLock {
            cachedConnectedCount = count
            cachedMaxFrameBytes = resolvedCap
        }
    }

    private func sendToPeripheralLinkLocked(_ link: PeripheralLink, data: Data) -> Bool {
        guard link.isReady, link.peripheral.state == .connected else { return false }

        let maxNoResp = link.peripheral.maximumWriteValueLength(for: .withoutResponse)
        let maxWithResp = link.peripheral.maximumWriteValueLength(for: .withResponse)
        let fitsNoResp = maxNoResp <= 0 || data.count <= maxNoResp
        let fitsWithResp = maxWithResp <= 0 || data.count <= maxWithResp
        var sent = false
        for characteristic in link.characteristics {
            if characteristic.properties.contains(.writeWithoutResponse), fitsNoResp {
                if link.pendingWrites.isEmpty && link.peripheral.canSendWriteWithoutResponse {
                    link.peripheral.writeValue(data, for: characteristic, type: .withoutResponse)
                } else {
                    if link.pendingWrites.count >= Self.maxPendingWritesPerLink * link.characteristics.count {
                        link.pendingWrites.removeFirst()
                    }
                    link.pendingWrites.append((data, characteristic))
                    drainPeripheralWritesLocked(link)
                }
                sent = true
            } else if characteristic.properties.contains(.write), fitsWithResp {
                link.peripheral.writeValue(data, for: characteristic, type: .withResponse)
                sent = true
            }
        }
        return sent
    }

    private func drainPeripheralWritesLocked(_ link: PeripheralLink) {
        guard link.isReady, link.peripheral.state == .connected else { return }
        let maxNoResp = link.peripheral.maximumWriteValueLength(for: .withoutResponse)
        while let next = link.pendingWrites.first, link.peripheral.canSendWriteWithoutResponse {
            link.pendingWrites.removeFirst()
            if maxNoResp > 0 && next.data.count > maxNoResp {
                if next.characteristic.properties.contains(.write) {
                    let maxWithResp = link.peripheral.maximumWriteValueLength(for: .withResponse)
                    if maxWithResp <= 0 || next.data.count <= maxWithResp {
                        link.peripheral.writeValue(next.data, for: next.characteristic, type: .withResponse)
                    }
                }
                continue
            }
            link.peripheral.writeValue(next.data, for: next.characteristic, type: .withoutResponse)
        }
    }

    private func sendToCentralLocked(_ central: CBCentral, data: Data) -> Bool {
        guard let peripheral = peripheralManager,
              peripheral.state == .poweredOn,
              let characteristic = localCharacteristic
        else { return false }

        let uuid = central.identifier.uuidString
        guard subscribedCentrals[uuid] != nil else { return false }
        let maxUpdateLen = central.maximumUpdateValueLength
        if maxUpdateLen > 0 && data.count > maxUpdateLen {
            return false
        }
        var queue = pendingNotificationsByCentral[uuid] ?? []
        if queue.isEmpty {
            if peripheral.updateValue(data, for: characteristic, onSubscribedCentrals: [central]) {
                return true
            }
        }
        if queue.count >= Self.maxPendingNotificationsPerCentral {
            queue.removeFirst()
        }
        queue.append(data)
        pendingNotificationsByCentral[uuid] = queue
        drainPendingNotificationsLocked()
        return true
    }

    private func drainPendingNotificationsLocked() {
        guard let peripheral = peripheralManager,
              peripheral.state == .poweredOn,
              let characteristic = localCharacteristic
        else { return }

        // Drain per central so one slow/blocked central never head-of-line blocks others.
        let uuids = Array(pendingNotificationsByCentral.keys)
        for uuid in uuids {
            guard let central = subscribedCentrals[uuid] else {
                pendingNotificationsByCentral.removeValue(forKey: uuid)
                continue
            }
            let maxUpdateLen = central.maximumUpdateValueLength
            var queue = pendingNotificationsByCentral[uuid] ?? []
            while !queue.isEmpty {
                if maxUpdateLen > 0 && queue[0].count > maxUpdateLen {
                    queue.removeFirst()
                    continue
                }
                let sent = peripheral.updateValue(
                    queue[0],
                    for: characteristic,
                    onSubscribedCentrals: [central]
                )
                if sent {
                    queue.removeFirst()
                } else {
                    break
                }
            }
            if queue.isEmpty {
                pendingNotificationsByCentral.removeValue(forKey: uuid)
            } else {
                pendingNotificationsByCentral[uuid] = queue
            }
        }
    }

    private func startScanningLocked() {
        guard isActive, stopWork == nil, let central = centralManager, central.state == .poweredOn else { return }
        central.scanForPeripherals(
            withServices: [BitchatBleConstants.serviceUUID],
            options: [CBCentralManagerScanOptionAllowDuplicatesKey: true]
        )
    }

    private func setupPeripheralServiceLocked() {
        guard isActive, let peripheral = peripheralManager, peripheral.state == .poweredOn else { return }
        peripheral.removeAllServices()
        serviceAdded = false

        let char = CBMutableCharacteristic(
            type: BitchatBleConstants.characteristicUUID,
            properties: [.notify, .write, .writeWithoutResponse, .read],
            value: nil,
            permissions: [.readable, .writeable]
        )
        localCharacteristic = char

        let service = CBMutableService(type: BitchatBleConstants.serviceUUID, primary: true)
        service.characteristics = [char]
        peripheral.add(service)
    }

    private func startAdvertisingLocked() {
        guard isActive, stopWork == nil, serviceAdded, let peripheral = peripheralManager, peripheral.state == .poweredOn else { return }
        if !peripheral.isAdvertising {
            peripheral.startAdvertising([
                CBAdvertisementDataServiceUUIDsKey: [BitchatBleConstants.serviceUUID],
            ])
        }
    }

    private func handleBluetoothPoweredOffLocked() {
        guard isActive else { return }
        isActive = false
        centralManager?.delegate = nil
        centralManager = nil
        peripheralManager?.delegate = nil
        peripheralManager = nil
        connectTimeouts.values.forEach { $0.cancel() }
        connectTimeouts.removeAll()
        peripheralLinks.removeAll()
        connectingIds.removeAll()
        connectFailures.removeAll()
        subscribedCentrals.removeAll()
        pendingNotificationsByCentral.removeAll()
        inboundWriteBuffers.removeAll()
        localCharacteristic = nil
        serviceAdded = false
        updateCachedMetricsLocked()

        notifyListener { $0.onBluetoothDisabled() }
    }

    private func recordConnectFailureLocked(uuid: String) {
        let prev = connectFailures[uuid]?.count ?? 0
        let count = prev + 1
        let delay = min(pow(2.0, Double(count - 1)), 15.0)
        connectFailures[uuid] = (count, Date().addingTimeInterval(delay))
    }

    private func deliverFrame(_ raw: Data, linkId: String, rssi: Int?) {
        guard isActive else { return }
        let frame = InboundMeshFrame(rawBytes: raw, linkId: linkId, rssi: rssi)
        notifyListener { $0.onFrameReceived(frame) }
    }
}

// MARK: - CBCentralManagerDelegate

extension CoreBluetoothMeshTransport: CBCentralManagerDelegate {
    func centralManagerDidUpdateState(_ central: CBCentralManager) {
        guard isActive else { return }
        switch central.state {
        case .poweredOn:
            startScanningLocked()
        case .poweredOff:
            handleBluetoothPoweredOffLocked()
        case .unauthorized, .unsupported:
            notifyListener { $0.onTransportError(reason: "Bluetooth unavailable") }
        case .resetting, .unknown:
            break
        @unknown default:
            break
        }
    }

    func centralManager(
        _ central: CBCentralManager,
        didDiscover peripheral: CBPeripheral,
        advertisementData: [String: Any],
        rssi RSSI: NSNumber
    ) {
        guard isActive, stopWork == nil else { return }
        let uuid = peripheral.identifier.uuidString
        let rssiValue = RSSI.intValue != 127 ? RSSI.intValue : nil

        if let existing = peripheralLinks[uuid] {
            if let rssiValue { existing.rssi = rssiValue }
            if existing.isConnected || connectingIds.contains(uuid) {
                return
            }
        }

        if let failure = connectFailures[uuid], Date() < failure.nextAllowed {
            return
        }

        let activeCount = peripheralLinks.values.filter { $0.isConnected }.count + connectingIds.count
        guard activeCount < Self.maxPeripheralLinks else { return }

        let link = peripheralLinks[uuid] ?? PeripheralLink(peripheral: peripheral, rssi: rssiValue)
        if let rssiValue { link.rssi = rssiValue }
        peripheralLinks[uuid] = link
        connectingIds.insert(uuid)
        connectTimeouts.removeValue(forKey: uuid)?.cancel()
        let timeout = DispatchWorkItem { [weak self] in
            guard let self, self.isActive, self.connectingIds.contains(uuid) else { return }
            self.connectingIds.remove(uuid)
            self.connectTimeouts.removeValue(forKey: uuid)
            if let stale = self.peripheralLinks.removeValue(forKey: uuid) {
                self.centralManager?.cancelPeripheralConnection(stale.peripheral)
            }
            self.recordConnectFailureLocked(uuid: uuid)
            self.updateCachedMetricsLocked()
        }
        connectTimeouts[uuid] = timeout
        bleQueue.asyncAfter(deadline: .now() + Self.connectTimeoutSeconds, execute: timeout)
        peripheral.delegate = self
        central.connect(peripheral, options: nil)
    }

    func centralManager(_ central: CBCentralManager, didConnect peripheral: CBPeripheral) {
        guard isActive else {
            central.cancelPeripheralConnection(peripheral)
            return
        }
        let uuid = peripheral.identifier.uuidString
        connectingIds.remove(uuid)
        connectTimeouts.removeValue(forKey: uuid)?.cancel()
        connectFailures.removeValue(forKey: uuid)

        let link = peripheralLinks[uuid] ?? PeripheralLink(peripheral: peripheral, rssi: nil)
        link.isConnected = true
        link.isReady = false
        link.resetCopies()
        peripheralLinks[uuid] = link

        peripheral.delegate = self
        peripheral.discoverServices([BitchatBleConstants.serviceUUID])
    }

    func centralManager(_ central: CBCentralManager, didFailToConnect peripheral: CBPeripheral, error: Error?) {
        let uuid = peripheral.identifier.uuidString
        connectingIds.remove(uuid)
        connectTimeouts.removeValue(forKey: uuid)?.cancel()
        peripheralLinks.removeValue(forKey: uuid)
        recordConnectFailureLocked(uuid: uuid)
        updateCachedMetricsLocked()
    }

    func centralManager(_ central: CBCentralManager, didDisconnectPeripheral peripheral: CBPeripheral, error: Error?) {
        let uuid = peripheral.identifier.uuidString
        connectingIds.remove(uuid)
        connectTimeouts.removeValue(forKey: uuid)?.cancel()
        let wasReady = peripheralLinks.removeValue(forKey: uuid)?.isReady == true
        if error != nil {
            recordConnectFailureLocked(uuid: uuid)
        } else {
            connectFailures[uuid] = (1, Date().addingTimeInterval(0.6))
        }
        updateCachedMetricsLocked()

        if wasReady {
            notifyListener { $0.onLinkClosed(linkId: "p:\(uuid)") }
        }

        if isActive && central.state == .poweredOn {
            bleQueue.asyncAfter(deadline: .now() + 0.3) { [weak self] in
                self?.startScanningLocked()
            }
        }
    }
}

// MARK: - CBPeripheralDelegate

extension CoreBluetoothMeshTransport: CBPeripheralDelegate {
    func peripheral(_ peripheral: CBPeripheral, didDiscoverServices error: Error?) {
        guard isActive else { return }
        if error != nil {
            centralManager?.cancelPeripheralConnection(peripheral)
            return
        }
        let copies = peripheral.services?.filter { $0.uuid == BitchatBleConstants.serviceUUID } ?? []
        guard !copies.isEmpty else {
            centralManager?.cancelPeripheralConnection(peripheral)
            return
        }
        guard let link = peripheralLinks[peripheral.identifier.uuidString] else { return }
        // On a repeated discovery only the copies that are new need setting up.
        let fresh = copies.filter { copy in !link.characteristics.contains { $0.service === copy } }
        link.unsettledCopies.formUnion(fresh.map(ObjectIdentifier.init))
        for service in fresh {
            peripheral.discoverCharacteristics([BitchatBleConstants.characteristicUUID], for: service)
        }
    }

    /// One copy of the service finished setup; `characteristic` is nil if it failed. Only the first
    /// copy can fail the link, as before. The link is ready once every copy has settled, so the
    /// first announce reaches all of them.
    private func copySettledLocked(_ peripheral: CBPeripheral, service: CBService?, characteristic: CBCharacteristic?) {
        let uuid = peripheral.identifier.uuidString
        guard let link = peripheralLinks[uuid], let service else { return }
        if characteristic == nil,
           service === peripheral.services?.first(where: { $0.uuid == BitchatBleConstants.serviceUUID }) {
            centralManager?.cancelPeripheralConnection(peripheral)
            return
        }
        link.unsettledCopies.remove(ObjectIdentifier(service))
        if let characteristic, !link.characteristics.contains(where: { $0 === characteristic }) {
            link.characteristics.append(characteristic)
        }
        guard link.unsettledCopies.isEmpty, !link.isReady, !link.characteristics.isEmpty else { return }
        link.isReady = true
        updateCachedMetricsLocked()
        let rssi = link.rssi
        notifyListener { $0.onLinkReady(linkId: "p:\(uuid)", rssi: rssi) }
    }

    func peripheral(_ peripheral: CBPeripheral, didDiscoverCharacteristicsFor service: CBService, error: Error?) {
        guard isActive else { return }
        guard error == nil,
              let char = service.characteristics?.first(where: { $0.uuid == BitchatBleConstants.characteristicUUID })
        else {
            copySettledLocked(peripheral, service: service, characteristic: nil)
            return
        }
        if char.properties.contains(.notify) {
            peripheral.setNotifyValue(true, for: char)
        } else {
            copySettledLocked(peripheral, service: service, characteristic: char)
        }
    }

    func peripheral(_ peripheral: CBPeripheral, didUpdateNotificationStateFor characteristic: CBCharacteristic, error: Error?) {
        guard isActive else { return }
        let usable = error == nil && characteristic.isNotifying
        copySettledLocked(peripheral, service: characteristic.service, characteristic: usable ? characteristic : nil)
    }

    func peripheral(_ peripheral: CBPeripheral, didUpdateValueFor characteristic: CBCharacteristic, error: Error?) {
        guard isActive, error == nil, let data = characteristic.value, !data.isEmpty else { return }
        let uuid = peripheral.identifier.uuidString
        guard let link = peripheralLinks[uuid] else { return }

        // Each copy is its own stream: partial frames from two apps must not be mixed.
        let copy = ObjectIdentifier(characteristic)
        // Fast path: complete packet in a single notification (most common case on BLE)
        if BitchatBinaryProtocol.decode(data) != nil {
            link.assemblers[copy] = nil
            deliverFrame(data, linkId: "p:\(uuid)", rssi: link.rssi)
            return
        }

        let frames = link.assemblers[copy, default: BitchatNotificationStreamAssembler()].append(data)
        for frame in frames {
            deliverFrame(frame, linkId: "p:\(uuid)", rssi: link.rssi)
        }
    }

    func peripheralIsReady(toSendWriteWithoutResponse peripheral: CBPeripheral) {
        guard isActive else { return }
        let uuid = peripheral.identifier.uuidString
        guard let link = peripheralLinks[uuid] else { return }
        drainPeripheralWritesLocked(link)
    }

    func peripheral(_ peripheral: CBPeripheral, didModifyServices invalidatedServices: [CBService]) {
        guard isActive else { return }
        if invalidatedServices.contains(where: { $0.uuid == BitchatBleConstants.serviceUUID }) {
            let uuid = peripheral.identifier.uuidString
            if let link = peripheralLinks[uuid] {
                link.resetCopies()
                link.isReady = false
            }
            updateCachedMetricsLocked()
            peripheral.discoverServices([BitchatBleConstants.serviceUUID])
        } else if invalidatedServices.isEmpty {
            // A service was added, perhaps another copy of ours: look again and keep the link up.
            peripheral.discoverServices([BitchatBleConstants.serviceUUID])
        }
    }
}

// MARK: - CBPeripheralManagerDelegate

extension CoreBluetoothMeshTransport: CBPeripheralManagerDelegate {
    func peripheralManagerDidUpdateState(_ peripheral: CBPeripheralManager) {
        guard isActive else { return }
        switch peripheral.state {
        case .poweredOn:
            setupPeripheralServiceLocked()
        case .poweredOff:
            handleBluetoothPoweredOffLocked()
        case .unauthorized, .unsupported, .resetting, .unknown:
            break
        @unknown default:
            break
        }
    }

    func peripheralManager(_ peripheral: CBPeripheralManager, didAdd service: CBService, error: Error?) {
        guard isActive, error == nil else { return }
        serviceAdded = true
        startAdvertisingLocked()
    }

    func peripheralManager(_ peripheral: CBPeripheralManager, central: CBCentral, didSubscribeTo characteristic: CBCharacteristic) {
        guard isActive else { return }
        let uuid = central.identifier.uuidString
        subscribedCentrals[uuid] = central
        updateCachedMetricsLocked()
        notifyListener { $0.onLinkReady(linkId: "c:\(uuid)", rssi: nil) }
    }

    func peripheralManager(_ peripheral: CBPeripheralManager, central: CBCentral, didUnsubscribeFrom characteristic: CBCharacteristic) {
        let uuid = central.identifier.uuidString
        subscribedCentrals.removeValue(forKey: uuid)
        inboundWriteBuffers.removeValue(forKey: uuid)
        pendingNotificationsByCentral.removeValue(forKey: uuid)
        updateCachedMetricsLocked()
        notifyListener { $0.onLinkClosed(linkId: "c:\(uuid)") }

        if isActive && peripheral.state == .poweredOn && !peripheral.isAdvertising {
            startAdvertisingLocked()
        }
    }

    func peripheralManagerIsReady(toUpdateSubscribers peripheral: CBPeripheralManager) {
        guard isActive else { return }
        drainPendingNotificationsLocked()
    }

    func peripheralManager(_ peripheral: CBPeripheralManager, didReceiveWrite requests: [CBATTRequest]) {
        // Always respond immediately so the central never times out.
        for request in requests {
            peripheral.respond(to: request, withResult: .success)
        }
        guard isActive else { return }

        let grouped = Dictionary(grouping: requests, by: { $0.central.identifier.uuidString })
        for (centralUUID, group) in grouped {
            let sorted = group.sorted { $0.offset < $1.offset }
            guard let firstReq = sorted.first else { continue }

            if sorted.count == 1 && firstReq.offset == 0, let raw = firstReq.value, !raw.isEmpty {
                if BitchatBinaryProtocol.decode(raw) != nil {
                    inboundWriteBuffers.removeValue(forKey: centralUUID)
                    deliverFrame(raw, linkId: "c:\(centralUUID)", rssi: nil)
                    continue
                }
            }

            var buffer = inboundWriteBuffers[centralUUID] ?? Data()
            for req in sorted {
                guard let chunk = req.value, !chunk.isEmpty else { continue }
                let offset = req.offset
                let end = offset + chunk.count
                guard end <= Self.maxInboundWriteBufferBytes else {
                    buffer.removeAll()
                    break
                }
                if offset == 0 {
                    buffer = chunk
                } else if offset == buffer.count {
                    buffer.append(chunk)
                } else if offset < buffer.count {
                    if end > buffer.count {
                        buffer.append(Data(repeating: 0, count: end - buffer.count))
                    }
                    buffer.replaceSubrange(offset..<end, with: chunk)
                } else {
                    buffer.append(Data(repeating: 0, count: offset - buffer.count))
                    buffer.append(chunk)
                }
            }

            if !buffer.isEmpty && BitchatBinaryProtocol.decode(buffer) != nil {
                inboundWriteBuffers.removeValue(forKey: centralUUID)
                deliverFrame(buffer, linkId: "c:\(centralUUID)", rssi: nil)
            } else if buffer.isEmpty {
                inboundWriteBuffers.removeValue(forKey: centralUUID)
            } else {
                if inboundWriteBuffers[centralUUID] == nil && inboundWriteBuffers.count >= Self.maxInboundWriteBuffers,
                   let evictKey = inboundWriteBuffers.keys.first {
                    inboundWriteBuffers.removeValue(forKey: evictKey)
                }
                inboundWriteBuffers[centralUUID] = buffer
            }
        }
    }
}
