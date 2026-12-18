import Combine
import Foundation

enum BitchatSendSessionError: Error, LocalizedError {
    case noAuthenticatedOffer
    case receiverDisconnected
    case payloadTooLarge
    case keyMismatch(String)
    case sessionError(String)
    case bluetoothDisabled

    var errorDescription: String? {
        switch self {
        case .noAuthenticatedOffer: return "No authenticated receiver offer to pay."
        case .receiverDisconnected: return "Receiver is no longer connected over Bluetooth."
        case .payloadTooLarge: return "This payment is too large to send nearby."
        case .keyMismatch(let msg), .sessionError(let msg): return msg
        case .bluetoothDisabled: return "Bluetooth was turned off."
        }
    }
}

/// Thread-safe one-shot async gate (Swift equivalent of Kotlin's `CompletableDeferred`).
private final class AsyncGate<Value: Sendable>: @unchecked Sendable {
    private enum Outcome {
        case success(Value)
        case failure(Error)
        case cancelled
    }

    private let lock = NSLock()
    private var outcome: Outcome?
    private var waiters: [CheckedContinuation<Value, Error>] = []

    var isCompleted: Bool {
        lock.withLock { outcome != nil }
    }

    func complete(_ value: Value) {
        let toResume = lock.withLock { () -> [CheckedContinuation<Value, Error>] in
            guard outcome == nil else { return [] }
            outcome = .success(value)
            let list = waiters
            waiters.removeAll()
            return list
        }
        toResume.forEach { $0.resume(returning: value) }
    }

    func fail(_ error: Error) {
        let toResume = lock.withLock { () -> [CheckedContinuation<Value, Error>] in
            guard outcome == nil else { return [] }
            outcome = .failure(error)
            let list = waiters
            waiters.removeAll()
            return list
        }
        toResume.forEach { $0.resume(throwing: error) }
    }

    func cancel() {
        let toResume = lock.withLock { () -> [CheckedContinuation<Value, Error>] in
            guard outcome == nil else { return [] }
            outcome = .cancelled
            let list = waiters
            waiters.removeAll()
            return list
        }
        toResume.forEach { $0.resume(throwing: CancellationError()) }
    }

    func wait() async throws -> Value {
        try await withTaskCancellationHandler {
            try await withCheckedThrowingContinuation { continuation in
                let immediate: Outcome? = lock.withLock {
                    if let existing = outcome {
                        return existing
                    }
                    waiters.append(continuation)
                    return nil
                }
                if let immediate {
                    switch immediate {
                    case .success(let v): continuation.resume(returning: v)
                    case .failure(let e): continuation.resume(throwing: e)
                    case .cancelled: continuation.resume(throwing: CancellationError())
                    }
                }
            }
        } onCancel: {
            self.cancel()
        }
    }
}

/// Sender-side bitchat payment session state machine.
///
/// Scans the live bitchat BLE mesh for Ed25519-signed `CASHU_PAYMENT_REQUEST (0x30)` broadcasts,
/// binds them against `RememberedPeerStore` (detecting remembered identities and impersonators),
/// establishes a Noise XX session when the user selects a receiver, retries dropped handshake /
/// `SELECT` / `TOKEN` steps cleanly until their response arrives, and updates all state atomically
/// so concurrent trust refreshes can never clobber active or terminal payment phases.
final class BitchatSendSession: MeshRouterCallbacks, @unchecked Sendable {
    private static let maxDiscoveredRequests = 64
    private static let maxRequestsPerPeer = 4

    let identity: BitchatIdentity
    private let transport: MeshTransport
    private let rememberedPeers: RememberedPeerStore
    private let handshakeTimeoutMs: Int64
    private let handshakeRetryIntervalMs: Int64
    private let receiptTimeoutMs: Int64
    private let tokenRetryIntervalMs: Int64
    private let clockMs: @Sendable () -> Int64

    private let lock = NSLock()
    private let stateSubject: CurrentValueSubject<BitchatSendState, Never>

    private var router: MeshPacketRouter!
    private var discoveredByRequestId: [String: NearbyPaymentRequest] = [:]
    private var running = false
    private var housekeepingTask: Task<Void, Never>?
    private var trustCancellable: AnyCancellable?
    private var handshakeTask: Task<Void, Never>?

    private var activeHandshakePeerId: String?
    private var activeExpectedNoiseKeyHex: String?
    private var activeRequestId: String?
    private var pendingOfferGate: AsyncGate<NearbyPaymentRequest>?
    private var pendingReceiptGate: AsyncGate<CashuPaymentReceiptPayload>?

    var statePublisher: AnyPublisher<BitchatSendState, Never> {
        stateSubject.eraseToAnyPublisher()
    }

    var currentState: BitchatSendState {
        lock.withLock { stateSubject.value }
    }

    init(
        identity: BitchatIdentity,
        transport: MeshTransport,
        rememberedPeers: RememberedPeerStore,
        handshakeTimeoutMs: Int64 = 12_000,
        handshakeRetryIntervalMs: Int64 = 2_000,
        receiptTimeoutMs: Int64 = 15_000,
        tokenRetryIntervalMs: Int64 = 3_500,
        clockMs: @escaping @Sendable () -> Int64 = { Int64(Date().timeIntervalSince1970 * 1000) }
    ) {
        self.identity = identity
        self.transport = transport
        self.rememberedPeers = rememberedPeers
        self.handshakeTimeoutMs = handshakeTimeoutMs
        self.handshakeRetryIntervalMs = handshakeRetryIntervalMs
        self.receiptTimeoutMs = receiptTimeoutMs
        self.tokenRetryIntervalMs = tokenRetryIntervalMs
        self.clockMs = clockMs
        self.stateSubject = CurrentValueSubject(
            BitchatSendState(
                phase: .idle,
                localNickname: identity.defaultNickname
            )
        )
        self.router = MeshPacketRouter(
            identity: identity,
            transport: transport,
            callbacks: self,
            acceptInboundHandshakes: false,
            clockMs: clockMs
        )
    }

    @discardableResult
    func startScanning(nickname: String? = nil) -> Bool {
        let rawNick = (nickname ?? identity.defaultNickname).trimmingCharacters(in: .whitespacesAndNewlines)
        let cleanNick = rawNick.isEmpty ? identity.defaultNickname : rawNick
        router.setNickname(cleanNick)

        let alreadyRunning = lock.withLock { running }
        if alreadyRunning {
            updateState { current in
                if current.phase == .idle {
                    current.phase = .scanning
                    current.localNickname = cleanNick
                    current.error = nil
                    current.rejection = nil
                }
            }
            return true
        }

        if !router.start() {
            setState(
                BitchatSendState(
                    phase: .bluetoothOff,
                    localNickname: cleanNick,
                    error: "Turn on Bluetooth to find people nearby."
                )
            )
            return false
        }

        let initialNearby = lock.withLock { () -> [NearbyPaymentRequest] in
            running = true
            return sortedNearbyLocked()
        }

        setState(
            BitchatSendState(
                phase: .scanning,
                localNickname: cleanNick,
                nearbyRequests: initialNearby
            )
        )

        let trustSub = rememberedPeers.peersPublisher.sink { [weak self] _ in
            self?.refreshTrustStates()
        }

        let announceNs = UInt64(BitchatBleConstants.announceIntervalMs) * 1_000_000
        let hkTask = Task.detached(priority: .utility) { [weak self] in
            guard let self else { return }
            self.router.broadcastAnnounce()
            while !Task.isCancelled {
                try? await Task.sleep(nanoseconds: announceNs)
                if Task.isCancelled { break }
                self.router.broadcastAnnounce()
                self.pruneStaleRequests()
            }
        }

        lock.withLock {
            trustCancellable = trustSub
            housekeepingTask = hkTask
        }
        return true
    }

    func selectReceiver(requestId: String) {
        let (selected, prevTask, prevGate, offerGate) = lock.withLock {
            () -> (NearbyPaymentRequest?, Task<Void, Never>?, AsyncGate<NearbyPaymentRequest>?, AsyncGate<NearbyPaymentRequest>?) in
            guard running, let req = discoveredByRequestId[requestId] else {
                return (nil, nil, nil, nil)
            }
            let oldTask = handshakeTask
            let oldGate = pendingOfferGate
            let newGate = AsyncGate<NearbyPaymentRequest>()
            activeHandshakePeerId = req.peerId
            activeExpectedNoiseKeyHex = req.noisePublicKeyHex
            activeRequestId = req.requestId
            pendingOfferGate = newGate
            return (req, oldTask, oldGate, newGate)
        }

        guard let selected, let offerGate else { return }
        prevTask?.cancel()
        prevGate?.cancel()

        updateState { current in
            current.phase = .handshaking
            current.selectedRequest = selected
            current.confirmedOffer = nil
            current.message = "Securing Noise session…"
            current.error = nil
            current.rejection = nil
        }

        let retryNs = UInt64(max(handshakeRetryIntervalMs, 10)) * 1_000_000
        let timeoutNs = UInt64(max(handshakeTimeoutMs, 50)) * 1_000_000

        let task = Task.detached(priority: .userInitiated) { [weak self] in
            guard let self else { return }
            defer {
                self.lock.withLock {
                    if self.pendingOfferGate === offerGate {
                        self.pendingOfferGate = nil
                    }
                }
            }
            do {
                // Announce first, so the receiver can name who is connecting
                // without waiting for the next periodic announcement.
                self.router.broadcastAnnounce()
                var initialMsg1: Data? = nil
                if self.router.hasEstablishedNoise(selected.peerId) {
                    self.sendSelectRequest(peerId: selected.peerId, requestId: selected.requestId)
                } else {
                    initialMsg1 = try self.router.initiateNoiseHandshake(peerId: selected.peerId)
                }

                let timeoutTask = Task.detached(priority: .utility) {
                    try? await Task.sleep(nanoseconds: timeoutNs)
                    if !Task.isCancelled {
                        offerGate.fail(TimeoutSentinelError())
                    }
                }
                let retryTask = Task.detached(priority: .utility) { [weak self] in
                    var selectRetries = 0
                    var cachedMsg1 = initialMsg1
                    while !Task.isCancelled && !offerGate.isCompleted {
                        try? await Task.sleep(nanoseconds: retryNs)
                        guard let self, !Task.isCancelled, !offerGate.isCompleted else { break }
                        if self.router.hasEstablishedNoise(selected.peerId) {
                            if selectRetries == 0 {
                                selectRetries += 1
                                self.sendSelectRequest(peerId: selected.peerId, requestId: selected.requestId)
                            } else {
                                selectRetries = 0
                                cachedMsg1 = try? self.router.initiateNoiseHandshake(peerId: selected.peerId)
                            }
                        } else if let msg1 = cachedMsg1 {
                            self.router.resendNoiseHandshake(peerId: selected.peerId, handshakeBytes: msg1)
                        } else {
                            cachedMsg1 = try? self.router.initiateNoiseHandshake(peerId: selected.peerId)
                        }
                    }
                }

                defer {
                    timeoutTask.cancel()
                    retryTask.cancel()
                }

                let offer = try await offerGate.wait()
                self.updateState { current in
                    current.phase = .readyToConfirm
                    current.selectedRequest = offer
                    current.confirmedOffer = offer
                    current.message = nil
                    current.error = nil
                    current.rejection = nil
                }
            } catch is CancellationError {
                return
            } catch is TimeoutSentinelError {
                self.router.resetNoiseSession(peerId: selected.peerId)
                self.updateState { current in
                    current.phase = .failure
                    current.error = "Timed out establishing a secure session. Make sure the receiver's request screen is open."
                }
            } catch {
                self.router.resetNoiseSession(peerId: selected.peerId)
                self.updateState { current in
                    current.phase = .failure
                    current.error = error.localizedDescription.isEmpty
                        ? "Failed to establish Noise session."
                        : error.localizedDescription
                }
            }
        }
        lock.withLock { handshakeTask = task }
    }

    func returnToNearbyList() {
        let (hTask, oGate, rGate, nearby) = lock.withLock {
            () -> (Task<Void, Never>?, AsyncGate<NearbyPaymentRequest>?, AsyncGate<CashuPaymentReceiptPayload>?, [NearbyPaymentRequest]) in
            let ht = handshakeTask; handshakeTask = nil
            let og = pendingOfferGate; pendingOfferGate = nil
            let rg = pendingReceiptGate; pendingReceiptGate = nil
            activeRequestId = nil
            activeHandshakePeerId = nil
            activeExpectedNoiseKeyHex = nil
            return (ht, og, rg, sortedNearbyLocked())
        }
        hTask?.cancel()
        oGate?.cancel()
        rGate?.cancel()

        updateState { current in
            current.phase = .scanning
            current.selectedRequest = nil
            current.confirmedOffer = nil
            current.message = nil
            current.error = nil
            current.rejection = nil
            current.nearbyRequests = nearby
        }
    }

    /// Delivers a prepared Cashu token over the established Noise session and awaits
    /// the receiver's encrypted settlement receipt.
    func deliverToken(
        token: String,
        amount: Int64,
        unit: String,
        mintUrl: String?,
        rememberLabel: String?
    ) async throws -> Bool {
        guard let offer = currentState.confirmedOffer else {
            throw BitchatSendSessionError.noAuthenticatedOffer
        }
        let peerId = offer.peerId
        guard router.hasEstablishedNoise(peerId), transport.connectedLinkCount() > 0 else {
            throw BitchatSendSessionError.receiverDisconnected
        }
        guard let tokenBody = CashuPaymentTokenPayload(requestId: offer.requestId, token: token).encode() else {
            throw BitchatSendSessionError.payloadTooLarge
        }

        let receiptGate = AsyncGate<CashuPaymentReceiptPayload>()
        let oldGate = lock.withLock { () -> AsyncGate<CashuPaymentReceiptPayload>? in
            let prev = pendingReceiptGate
            pendingReceiptGate = receiptGate
            return prev
        }
        oldGate?.cancel()

        var tokenTransmitted = false
        defer {
            lock.withLock {
                if pendingReceiptGate === receiptGate { pendingReceiptGate = nil }
            }
            // Invariant: deliverToken must never exit while leaving the UI locked in sending/waitingReceipt.
            updateState { current in
                if current.phase == .sending || current.phase == .waitingReceipt {
                    if tokenTransmitted {
                        current.phase = .success
                        current.paidAmount = amount
                        current.paidUnit = unit
                        current.paidMintUrl = mintUrl
                        current.receiptAcknowledged = false
                        current.message = "Ecash sent. Check History if confirmation didn't return over Bluetooth."
                    } else {
                        current.phase = .failure
                        current.error = current.error ?? "The payment could not be completed."
                    }
                }
            }
        }

        updateState { current in
            current.phase = .sending
            current.message = "Sending encrypted ecash…"
            current.error = nil
            current.rejection = nil
        }

        let sent = router.sendNoisePayload(
            peerId: peerId,
            payload: BitchatNoisePayload(type: .cashuPaymentToken, body: tokenBody)
        )
        if !sent {
            updateState { current in
                current.phase = .failure
                current.error = "The payment could not be sent."
            }
            return false
        }
        tokenTransmitted = true

        updateState { current in
            current.phase = .waitingReceipt
            current.message = "Waiting for receiver confirmation…"
        }

        let retryNs = UInt64(max(tokenRetryIntervalMs, 10)) * 1_000_000
        let timeoutNs = UInt64(max(receiptTimeoutMs, 50)) * 1_000_000

        let timeoutTask = Task.detached(priority: .utility) {
            try? await Task.sleep(nanoseconds: timeoutNs)
            if !Task.isCancelled {
                receiptGate.fail(TimeoutSentinelError())
            }
        }
        let retryTask = Task.detached(priority: .utility) { [weak self] in
            while !Task.isCancelled && !receiptGate.isCompleted {
                try? await Task.sleep(nanoseconds: retryNs)
                guard let self, !Task.isCancelled, !receiptGate.isCompleted else { break }
                guard self.router.hasEstablishedNoise(peerId) else { break }
                self.router.sendNoisePayload(
                    peerId: peerId,
                    payload: BitchatNoisePayload(type: .cashuPaymentToken, body: tokenBody)
                )
            }
        }

        let receipt: CashuPaymentReceiptPayload?
        do {
            receipt = try await receiptGate.wait()
        } catch is CancellationError {
            timeoutTask.cancel()
            retryTask.cancel()
            throw CancellationError()
        } catch {
            receipt = nil
        }
        timeoutTask.cancel()
        retryTask.cancel()

        // Commit terminal UI state FIRST before updating RememberedPeerStore.
        let accepted: Bool
        if let receipt {
            if receipt.status == .accepted {
                let updatedNearby = lock.withLock { () -> [NearbyPaymentRequest] in
                    discoveredByRequestId.removeValue(forKey: offer.requestId)
                    return sortedNearbyLocked()
                }
                updateState { current in
                    current.phase = .success
                    // What left this wallet, matching History. The receiver's
                    // reported net (after its mint fee) is peer-supplied.
                    current.paidAmount = amount
                    current.paidUnit = unit
                    current.paidMintUrl = mintUrl
                    current.receiptAcknowledged = true
                    current.message = nil
                    current.nearbyRequests = updatedNearby
                }
                accepted = true
            } else {
                updateState { current in
                    current.phase = .failure
                    current.error = nil
                    current.rejection = receipt.reason ?? .unspecified
                }
                accepted = false
            }
        } else {
            updateState { current in
                current.phase = .success
                current.paidAmount = amount
                current.paidUnit = unit
                current.paidMintUrl = mintUrl
                current.receiptAcknowledged = false
                current.message = "Ecash sent. Check History if confirmation didn't return over Bluetooth."
            }
            accepted = true
        }

        let trimmedRemember = rememberLabel?.trimmingCharacters(in: .whitespacesAndNewlines)
        if let label = trimmedRemember, !label.isEmpty {
            rememberedPeers.remember(
                noisePublicKeyHex: offer.noisePublicKeyHex,
                signingPublicKeyHex: offer.signingPublicKeyHex,
                label: label,
                lastSeenNickname: offer.advertisedNickname,
                markPaidNow: receipt?.status != .rejected
            )
        } else if rememberedPeers.findByNoiseKey(offer.noisePublicKeyHex) != nil && receipt?.status != .rejected {
            rememberedPeers.markPaid(noisePublicKeyHex: offer.noisePublicKeyHex, lastSeenNickname: offer.advertisedNickname)
        }

        return accepted
    }

    func updateNickname(_ nickname: String) {
        let trimmed = nickname.trimmingCharacters(in: .whitespacesAndNewlines)
        let cleanNick = trimmed.isEmpty ? identity.defaultNickname : trimmed
        router.setNickname(cleanNick)
        updateState { $0.localNickname = cleanNick }
        if lock.withLock({ running }) {
            Task.detached(priority: .utility) { [weak self] in
                self?.router.broadcastAnnounce()
            }
        }
    }

    func markSendFailed(reason: String) {
        updateState { current in
            guard current.phase != .success && current.phase != .failure else { return }
            current.phase = .failure
            current.error = reason
            current.rejection = nil
        }
    }

    func stop() {
        let (hTask, oGate, rGate, hkTask, trustSub) = lock.withLock {
            () -> (Task<Void, Never>?, AsyncGate<NearbyPaymentRequest>?, AsyncGate<CashuPaymentReceiptPayload>?, Task<Void, Never>?, AnyCancellable?) in
            running = false
            let ht = handshakeTask; handshakeTask = nil
            let og = pendingOfferGate; pendingOfferGate = nil
            let rg = pendingReceiptGate; pendingReceiptGate = nil
            let hk = housekeepingTask; housekeepingTask = nil
            let ts = trustCancellable; trustCancellable = nil
            activeRequestId = nil
            activeHandshakePeerId = nil
            activeExpectedNoiseKeyHex = nil
            discoveredByRequestId.removeAll()
            return (ht, og, rg, hk, ts)
        }
        hTask?.cancel()
        oGate?.cancel()
        rGate?.cancel()
        hkTask?.cancel()
        trustSub?.cancel()
        router.stop(sendLeave: true)
        setState(BitchatSendState(phase: .idle, localNickname: router.currentNickname()))
    }

    // MARK: - MeshRouterCallbacks

    func onPeerLeft(peerId: String) {
        let updated: [NearbyPaymentRequest]? = lock.withLock {
            let before = discoveredByRequestId.count
            discoveredByRequestId = discoveredByRequestId.filter {
                $0.value.peerId.caseInsensitiveCompare(peerId) != .orderedSame
            }
            return discoveredByRequestId.count != before ? sortedNearbyLocked() : nil
        }
        if let updated {
            updateState { $0.nearbyRequests = updated }
        }
    }

    func onCashuPaymentRequestBroadcast(peer: VerifiedPeerInfo, payload: Data, hops: Int, rssi: Int?) {
        guard let broadcast = CashuPaymentRequestBroadcast.decode(payload) else { return }
        let now = clockMs()
        if let exp = broadcast.expiresAtEpochSec, exp * 1000 < now { return }

        guard let decoded = Nut18BitchatCodec.decodeRequest(broadcast.encodedRequest),
              let transportInfo = decoded.bitchatTransport
        else { return }

        // Anti-spoofing binding: the request's bitchat transport MUST match the Ed25519-verified announcing peer.
        guard decoded.id == broadcast.requestId else { return }
        guard transportInfo.noisePublicKeyHex.caseInsensitiveCompare(peer.noisePublicKeyHex) == .orderedSame else { return }
        if let reqSigning = transportInfo.signingPublicKeyHex,
           reqSigning.caseInsensitiveCompare(peer.signingPublicKeyHex) != .orderedSame {
            return
        }

        let trust = rememberedPeers.evaluateTrust(
            noisePublicKeyHex: peer.noisePublicKeyHex,
            advertisedNickname: peer.nickname
        )

        let updatedNearby: [NearbyPaymentRequest]? = lock.withLock {
            let existing = discoveredByRequestId[broadcast.requestId]
            // Anti-hijacking: never let a different peer overwrite or evict an active requestId.
            if let existing, existing.peerId.caseInsensitiveCompare(peer.peerId) != .orderedSame {
                let existingStale = now - existing.lastSeenMs > BitchatBleConstants.nearbyStaleTimeoutMs
                if !existingStale { return nil }
            }

            if existing == nil {
                let samePeerEntries = discoveredByRequestId.filter {
                    $0.value.peerId.caseInsensitiveCompare(peer.peerId) == .orderedSame
                }
                if samePeerEntries.count >= Self.maxRequestsPerPeer,
                   let oldest = samePeerEntries.min(by: { $0.value.lastSeenMs < $1.value.lastSeenMs })?.key {
                    discoveredByRequestId.removeValue(forKey: oldest)
                }
                if discoveredByRequestId.count >= Self.maxDiscoveredRequests,
                   let oldest = discoveredByRequestId.min(by: { $0.value.lastSeenMs < $1.value.lastSeenMs })?.key {
                    discoveredByRequestId.removeValue(forKey: oldest)
                }
            }

            let samePeerExisting = existing.flatMap {
                $0.peerId.caseInsensitiveCompare(peer.peerId) == .orderedSame ? $0 : nil
            }
            let bestHops = samePeerExisting.map { min($0.hops, hops) } ?? hops
            let bestRssi = rssi ?? samePeerExisting?.rssi

            let item = NearbyPaymentRequest(
                requestId: broadcast.requestId,
                encodedRequest: broadcast.encodedRequest,
                peerId: peer.peerId,
                noisePublicKeyHex: peer.noisePublicKeyHex,
                signingPublicKeyHex: peer.signingPublicKeyHex,
                advertisedNickname: peer.nickname,
                safetyCode: BitchatIdentity.computeSafetyCode(peer.noisePublicKey),
                shortFingerprint: BitchatIdentity.formatShortFingerprint(peer.noisePublicKeyHex),
                amount: decoded.amount,
                unit: decoded.unit ?? "sat",
                mints: decoded.mints,
                description: decoded.description,
                trustState: trust,
                rssi: bestRssi,
                hops: bestHops,
                lastSeenMs: now
            )
            discoveredByRequestId[broadcast.requestId] = item
            return sortedNearbyLocked()
        }

        if let updatedNearby {
            updateState { $0.nearbyRequests = updatedNearby }
        }
    }

    func onCashuPaymentCancelBroadcast(peer: VerifiedPeerInfo, payload: Data) {
        guard let cancel = CashuPaymentCancelBroadcast.decode(payload) else { return }
        let updated: [NearbyPaymentRequest]? = lock.withLock {
            guard let existing = discoveredByRequestId[cancel.requestId],
                  existing.peerId.caseInsensitiveCompare(peer.peerId) == .orderedSame
            else { return nil }
            discoveredByRequestId.removeValue(forKey: cancel.requestId)
            return sortedNearbyLocked()
        }
        if let updated {
            updateState { $0.nearbyRequests = updated }
        }
    }

    func onNoiseEstablished(peerId: String, remoteStaticPublicKey: Data) {
        let target: String? = lock.withLock {
            guard let expectedPeer = activeHandshakePeerId,
                  peerId.caseInsensitiveCompare(expectedPeer) == .orderedSame
            else { return nil }
            return activeRequestId
        }
        if let reqId = target {
            sendSelectRequest(peerId: peerId, requestId: reqId)
        }
    }

    func onNoisePayloadReceived(peerId: String, remoteStaticPublicKey: Data, payload: BitchatNoisePayload) {
        let remoteNoiseHex = BitchatHex.encode(remoteStaticPublicKey)
        let context = lock.withLock {
            () -> (String, AsyncGate<NearbyPaymentRequest>?, AsyncGate<CashuPaymentReceiptPayload>?)? in
            guard let expectedPeer = activeHandshakePeerId,
                  let expectedNoise = activeExpectedNoiseKeyHex,
                  let reqId = activeRequestId,
                  peerId.caseInsensitiveCompare(expectedPeer) == .orderedSame,
                  remoteNoiseHex.caseInsensitiveCompare(expectedNoise) == .orderedSame
            else { return nil }
            return (reqId, pendingOfferGate, pendingReceiptGate)
        }
        guard let (expectedReqId, offerGate, receiptGate) = context else { return }

        switch payload.type {
        case .cashuPaymentOffer:
            guard let offer = CashuPaymentOfferPayload.decode(payload.body),
                  offer.requestId == expectedReqId,
                  let decoded = Nut18BitchatCodec.decodeRequest(offer.encodedRequest),
                  let bt = decoded.bitchatTransport
            else { return }

            guard bt.noisePublicKeyHex.caseInsensitiveCompare(remoteNoiseHex) == .orderedSame else {
                offerGate?.fail(BitchatSendSessionError.keyMismatch("Receiver's payment request key did not match Noise identity."))
                return
            }
            let peer = router.peerInfo(peerId)
            if let reqSigning = bt.signingPublicKeyHex,
               let peer,
               reqSigning.caseInsensitiveCompare(peer.signingPublicKeyHex) != .orderedSame {
                offerGate?.fail(BitchatSendSessionError.keyMismatch("Receiver's signing key did not match announced identity."))
                return
            }
            guard decoded.id == offer.requestId else { return }

            let advertisedNick = peer?.nickname ?? BitchatIdentity.defaultNicknameForPeerId(peerId)
            let signingHex = peer?.signingPublicKeyHex ?? bt.signingPublicKeyHex ?? ""
            let trust = rememberedPeers.evaluateTrust(noisePublicKeyHex: remoteNoiseHex, advertisedNickname: advertisedNick)
            let authenticated = NearbyPaymentRequest(
                requestId: offer.requestId,
                encodedRequest: offer.encodedRequest,
                peerId: peerId,
                noisePublicKeyHex: remoteNoiseHex,
                signingPublicKeyHex: signingHex,
                advertisedNickname: advertisedNick,
                safetyCode: BitchatIdentity.computeSafetyCode(remoteStaticPublicKey),
                shortFingerprint: BitchatIdentity.formatShortFingerprint(remoteNoiseHex),
                amount: decoded.amount,
                unit: decoded.unit ?? "sat",
                mints: decoded.mints,
                description: decoded.description,
                trustState: trust,
                rssi: peer?.rssi,
                hops: peer?.hops ?? 0,
                lastSeenMs: clockMs()
            )
            offerGate?.complete(authenticated)

        case .cashuPaymentReceipt:
            guard let receipt = CashuPaymentReceiptPayload.decode(payload.body),
                  receipt.requestId == expectedReqId
            else { return }
            receiptGate?.complete(receipt)

        default:
            break
        }
    }

    func onNoiseFailed(peerId: String, reason: String) {
        let gates = lock.withLock { () -> (AsyncGate<NearbyPaymentRequest>?, AsyncGate<CashuPaymentReceiptPayload>?)? in
            guard let expected = activeHandshakePeerId,
                  peerId.caseInsensitiveCompare(expected) == .orderedSame
            else { return nil }
            return (pendingOfferGate, pendingReceiptGate)
        }
        guard let (offerGate, receiptGate) = gates else { return }
        let err = BitchatSendSessionError.sessionError(reason)
        offerGate?.fail(err)
        receiptGate?.fail(err)
    }

    func onBluetoothDisabled() {
        let (hTask, oGate, hkTask, trustSub) = lock.withLock {
            () -> (Task<Void, Never>?, AsyncGate<NearbyPaymentRequest>?, Task<Void, Never>?, AnyCancellable?) in
            running = false
            let ht = handshakeTask; handshakeTask = nil
            let og = pendingOfferGate; pendingOfferGate = nil
            let hk = housekeepingTask; housekeepingTask = nil
            let ts = trustCancellable; trustCancellable = nil
            discoveredByRequestId.removeAll()
            return (ht, og, hk, ts)
        }
        hTask?.cancel()
        oGate?.fail(BitchatSendSessionError.bluetoothDisabled)
        hkTask?.cancel()
        trustSub?.cancel()

        updateState { current in
            switch current.phase {
            case .success, .failure, .sending, .waitingReceipt:
                return
            default:
                current = BitchatSendState(
                    phase: .bluetoothOff,
                    localNickname: current.localNickname,
                    error: "Turn on Bluetooth to find people nearby."
                )
            }
        }
    }

    // MARK: - Helpers

    private func sendSelectRequest(peerId: String, requestId: String) {
        guard let body = CashuPaymentSelectPayload(requestId: requestId).encode() else { return }
        router.sendNoisePayload(
            peerId: peerId,
            payload: BitchatNoisePayload(type: .cashuPaymentSelect, body: body)
        )
    }

    private func refreshTrustStates() {
        let changedNearby: [NearbyPaymentRequest]? = lock.withLock {
            var changed = false
            for (id, var req) in discoveredByRequestId {
                let updated = rememberedPeers.evaluateTrust(
                    noisePublicKeyHex: req.noisePublicKeyHex,
                    advertisedNickname: req.advertisedNickname
                )
                if updated != req.trustState {
                    req.trustState = updated
                    discoveredByRequestId[id] = req
                    changed = true
                }
            }
            return changed ? sortedNearbyLocked() : nil
        }

        updateState { current in
            var updatedSelected = current.selectedRequest
            if var sel = updatedSelected {
                sel.trustState = rememberedPeers.evaluateTrust(
                    noisePublicKeyHex: sel.noisePublicKeyHex,
                    advertisedNickname: sel.advertisedNickname
                )
                updatedSelected = sel
            }
            var updatedOffer = current.confirmedOffer
            if var off = updatedOffer {
                off.trustState = rememberedPeers.evaluateTrust(
                    noisePublicKeyHex: off.noisePublicKeyHex,
                    advertisedNickname: off.advertisedNickname
                )
                updatedOffer = off
            }
            if changedNearby != nil || updatedSelected != current.selectedRequest || updatedOffer != current.confirmedOffer {
                if let changedNearby { current.nearbyRequests = changedNearby }
                current.selectedRequest = updatedSelected
                current.confirmedOffer = updatedOffer
            }
        }
    }

    private func pruneStaleRequests() {
        let now = clockMs()
        let updated: [NearbyPaymentRequest]? = lock.withLock {
            let before = discoveredByRequestId.count
            discoveredByRequestId = discoveredByRequestId.filter {
                now - $0.value.lastSeenMs <= BitchatBleConstants.nearbyStaleTimeoutMs
            }
            return discoveredByRequestId.count != before ? sortedNearbyLocked() : nil
        }
        if let updated {
            updateState { $0.nearbyRequests = updated }
        }
    }

    private func sortedNearbyLocked() -> [NearbyPaymentRequest] {
        discoveredByRequestId.values.sorted { lhs, rhs in
            if lhs.hops != rhs.hops { return lhs.hops < rhs.hops }
            let lRssi = lhs.rssi ?? Int.min
            let rRssi = rhs.rssi ?? Int.min
            if lRssi != rRssi { return lRssi > rRssi }
            return lhs.lastSeenMs > rhs.lastSeenMs
        }
    }

    private func setState(_ newState: BitchatSendState) {
        lock.withLock {
            stateSubject.send(newState)
        }
    }

    private func updateState(_ mutate: (inout BitchatSendState) -> Void) {
        lock.withLock {
            var current = stateSubject.value
            mutate(&current)
            stateSubject.send(current)
        }
    }
}

private struct TimeoutSentinelError: Error {}
