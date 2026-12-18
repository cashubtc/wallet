import Combine
import Foundation

/// Receiver-side bitchat payment session state machine.
///
/// Broadcasts a signed `CASHU_PAYMENT_REQUEST (0x30)` over the live bitchat BLE mesh,
/// completes Noise XX handshakes with interested senders, re-confirms the active request
/// via `CASHU_PAYMENT_OFFER (0x30)`, handles `CASHU_PAYMENT_TOKEN (0x31)` idempotently
/// (caching receipts so sender retries self-heal dropped BLE receipts), and sends
/// `CASHU_PAYMENT_RECEIPT (0x32)` redundantly across active links.
final class BitchatReceiveSession: MeshRouterCallbacks, @unchecked Sendable {
    private struct ActiveRequest {
        let requestId: String
        let encodedRequest: String
        let unit: String
    }

    let identity: BitchatIdentity
    private let transport: MeshTransport
    private let settlementHandler: BitchatTokenSettlementHandler
    private let controlRetryDelayMs: Int64
    private let clockMs: @Sendable () -> Int64

    private let lock = NSLock()
    private let stateSubject: CurrentValueSubject<BitchatReceiveState, Never>

    private var router: MeshPacketRouter!
    private var activeRequest: ActiveRequest?
    private var armed = false
    private var processing = false
    private var inFlightTokens: Set<String> = []
    private var settledReceipts: [String: CashuPaymentReceiptPayload] = [:]
    private var broadcastTask: Task<Void, Never>?
    private var settlementTask: Task<Void, Never>?
    private var controlSender: RetryingPacketSender?

    var statePublisher: AnyPublisher<BitchatReceiveState, Never> {
        stateSubject.eraseToAnyPublisher()
    }

    var currentState: BitchatReceiveState {
        lock.withLock { stateSubject.value }
    }

    init(
        identity: BitchatIdentity,
        transport: MeshTransport,
        settlementHandler: BitchatTokenSettlementHandler,
        controlRetryDelayMs: Int64 = 350,
        clockMs: @escaping @Sendable () -> Int64 = { Int64(Date().timeIntervalSince1970 * 1000) }
    ) {
        self.identity = identity
        self.transport = transport
        self.settlementHandler = settlementHandler
        self.controlRetryDelayMs = controlRetryDelayMs
        self.clockMs = clockMs
        self.stateSubject = CurrentValueSubject(
            BitchatReceiveState(
                phase: .inactive,
                localNickname: identity.defaultNickname,
                safetyCode: identity.safetyCode,
                shortFingerprint: identity.shortFingerprint
            )
        )
        self.router = MeshPacketRouter(
            identity: identity,
            transport: transport,
            callbacks: self,
            clockMs: clockMs
        )
    }

    @discardableResult
    func start(
        requestId: String,
        encodedRequest: String,
        unit: String = "sat",
        nickname: String? = nil
    ) -> Bool {
        let rawNick = (nickname ?? identity.defaultNickname).trimmingCharacters(in: .whitespacesAndNewlines)
        let cleanNick = rawNick.isEmpty ? identity.defaultNickname : rawNick
        router.setNickname(cleanNick)

        let req = ActiveRequest(requestId: requestId, encodedRequest: encodedRequest, unit: unit)
        let (needsStart, previous, isCurrentlyProcessing) = lock.withLock { () -> (Bool, ActiveRequest?, Bool) in
            let prev = activeRequest
            activeRequest = req
            armed = true
            return (broadcastTask == nil, prev, processing)
        }

        if needsStart {
            if !router.start() {
                lock.withLock {
                    armed = false
                    activeRequest = nil
                }
                setState(
                    BitchatReceiveState(
                        phase: .bluetoothOff,
                        message: "Turn on Bluetooth to be paid nearby.",
                        localNickname: cleanNick,
                        safetyCode: identity.safetyCode,
                        shortFingerprint: identity.shortFingerprint
                    )
                )
                return false
            }

            let sender = RetryingPacketSender(retryCount: 2, retryDelayMs: controlRetryDelayMs)
            let task = Task.detached(priority: .utility) { [weak self] in
                guard let self else { return }
                self.router.broadcastAnnounce()
                try? await Task.sleep(nanoseconds: 60_000_000)
                if Task.isCancelled { return }
                self.broadcastActiveRequest()
                let intervalNs = UInt64(BitchatBleConstants.requestRebroadcastIntervalMs) * 1_000_000
                while !Task.isCancelled {
                    try? await Task.sleep(nanoseconds: intervalNs)
                    if Task.isCancelled { break }
                    let shouldBroadcast = self.lock.withLock { self.armed && !self.processing }
                    if shouldBroadcast {
                        self.router.broadcastAnnounce()
                        try? await Task.sleep(nanoseconds: 60_000_000)
                        if Task.isCancelled { break }
                        self.broadcastActiveRequest()
                        self.updateConnectedCount()
                    }
                }
            }
            lock.withLock {
                controlSender = sender
                broadcastTask = task
            }
        } else {
            if let previous, previous.requestId != requestId {
                broadcastCancel(previous.requestId)
            }
            Task.detached(priority: .utility) { [weak self] in
                guard let self else { return }
                self.router.broadcastAnnounce()
                try? await Task.sleep(nanoseconds: 60_000_000)
                self.broadcastActiveRequest()
            }
        }

        if !isCurrentlyProcessing {
            setState(
                BitchatReceiveState(
                    phase: .broadcasting,
                    message: "Visible nearby",
                    localNickname: cleanNick,
                    safetyCode: identity.safetyCode,
                    shortFingerprint: identity.shortFingerprint,
                    connectedPeers: transport.connectedLinkCount(),
                    unit: unit
                )
            )
        }
        return true
    }

    func updateNickname(_ nickname: String) {
        let trimmed = nickname.trimmingCharacters(in: .whitespacesAndNewlines)
        let cleanNick = trimmed.isEmpty ? identity.defaultNickname : trimmed
        router.setNickname(cleanNick)
        updateState { $0.localNickname = cleanNick }
        let isRunning = lock.withLock { broadcastTask != nil }
        if isRunning {
            Task.detached(priority: .utility) { [weak self] in
                guard let self else { return }
                self.router.broadcastAnnounce()
                try? await Task.sleep(nanoseconds: 50_000_000)
                self.broadcastActiveRequest()
            }
        }
    }

    func resetToBroadcasting() {
        let reqAndActive = lock.withLock { () -> ActiveRequest? in
            guard let req = activeRequest, !processing else { return nil }
            armed = true
            return req
        }
        guard let req = reqAndActive else { return }
        setState(
            BitchatReceiveState(
                phase: .broadcasting,
                message: "Visible nearby",
                localNickname: router.currentNickname(),
                safetyCode: identity.safetyCode,
                shortFingerprint: identity.shortFingerprint,
                connectedPeers: transport.connectedLinkCount(),
                unit: req.unit
            )
        )
        Task.detached(priority: .utility) { [weak self] in
            self?.broadcastActiveRequest()
        }
    }

    func stop() {
        let (reqToCancel, bTask, sender, isProc) = lock.withLock { () -> (ActiveRequest?, Task<Void, Never>?, RetryingPacketSender?, Bool) in
            let cancelReq = armed ? activeRequest : nil
            armed = false
            activeRequest = nil
            let t = broadcastTask
            broadcastTask = nil
            let s = controlSender
            controlSender = nil
            inFlightTokens.removeAll()
            settledReceipts.removeAll()
            return (cancelReq, t, s, processing)
        }

        if let reqToCancel {
            _ = broadcastCancelOnce(reqToCancel.requestId)
        }
        sender?.cancelAll()
        bTask?.cancel()
        router.stop(sendLeave: true)

        if !isProc {
            setState(
                BitchatReceiveState(
                    phase: .inactive,
                    localNickname: router.currentNickname(),
                    safetyCode: identity.safetyCode,
                    shortFingerprint: identity.shortFingerprint
                )
            )
        }
    }

    // MARK: - MeshRouterCallbacks

    func onLinkReady(linkId: String) {
        let isRunning = lock.withLock { broadcastTask != nil }
        guard isRunning else { return }
        Task.detached(priority: .utility) { [weak self] in
            try? await Task.sleep(nanoseconds: 60_000_000)
            guard let self else { return }
            self.broadcastActiveRequest(targetLinkId: linkId)
            self.updateConnectedCount()
        }
    }

    func onNoiseEstablished(peerId: String, remoteStaticPublicKey: Data) {
        let reqOpt = lock.withLock { () -> ActiveRequest? in
            guard armed, !processing else { return nil }
            return activeRequest
        }
        guard let req = reqOpt else { return }

        // Proactively send authenticated offer as soon as Noise XX establishes.
        sendAuthenticatedOffer(peerId: peerId, req: req)

        let senderHex = BitchatHex.encode(remoteStaticPublicKey)
        let senderNick = announcedNickname(peerId: peerId, noiseStaticPublicKey: remoteStaticPublicKey)
        updateState { current in
            guard current.phase == .broadcasting || current.phase == .connected else { return }
            current.phase = .connected
            current.message = "Sender connected"
            current.senderPeerId = peerId
            current.senderNoisePublicKeyHex = senderHex
            current.senderNickname = senderNick
        }
    }

    func onPeerAnnounced(_ peer: VerifiedPeerInfo) {
        // The sender's announcement can land after the handshake: name
        // the connected sender then, but only for the key it proved.
        updateState { current in
            guard current.phase == .connected,
                  current.senderPeerId == peer.peerId,
                  current.senderNoisePublicKeyHex?.caseInsensitiveCompare(peer.noisePublicKeyHex) == .orderedSame
            else { return }
            current.senderNickname = peer.nickname
        }
    }

    func onNoisePayloadReceived(peerId: String, remoteStaticPublicKey: Data, payload: BitchatNoisePayload) {
        let reqOpt = lock.withLock { activeRequest }
        guard let req = reqOpt else { return }

        switch payload.type {
        case .cashuPaymentSelect:
            guard let select = CashuPaymentSelectPayload.decode(payload.body) else { return }
            let isArmed = lock.withLock { armed }
            if select.requestId == req.requestId && isArmed {
                sendAuthenticatedOffer(peerId: peerId, req: req)
            } else {
                sendReceiptRedundantly(
                    peerId: peerId,
                    receipt: CashuPaymentReceiptPayload(
                        requestId: select.requestId,
                        status: .rejected,
                        reason: .requestInactive
                    )
                )
            }
        case .cashuPaymentToken:
            guard let tokenPayload = CashuPaymentTokenPayload.decode(payload.body) else { return }
            handleInboundToken(
                peerId: peerId,
                remoteStaticPublicKey: remoteStaticPublicKey,
                req: req,
                tokenPayload: tokenPayload
            )
        default:
            break
        }
    }

    func onBluetoothDisabled() {
        let (bTask, sender) = lock.withLock { () -> (Task<Void, Never>?, RetryingPacketSender?) in
            armed = false
            let t = broadcastTask
            broadcastTask = nil
            let s = controlSender
            controlSender = nil
            return (t, s)
        }
        sender?.cancelAll()
        bTask?.cancel()

        updateState { current in
            guard current.phase == .broadcasting || current.phase == .connected else { return }
            current = BitchatReceiveState(
                phase: .bluetoothOff,
                message: "Turn on Bluetooth to be paid nearby.",
                localNickname: current.localNickname,
                safetyCode: identity.safetyCode,
                shortFingerprint: identity.shortFingerprint
            )
        }
    }

    // MARK: - Inbound Token Settlement

    private func handleInboundToken(
        peerId: String,
        remoteStaticPublicKey: Data,
        req: ActiveRequest,
        tokenPayload: CashuPaymentTokenPayload
    ) {
        let tokenHash = BitchatHex.encode(BitchatIdentity.sha256(Data(tokenPayload.token.utf8)))
        let idempotencyKey = "\(tokenPayload.requestId):\(tokenHash)"

        // 1. Idempotent cached-receipt replay
        if let cached = lock.withLock({ settledReceipts[idempotencyKey] }) {
            sendReceiptRedundantly(peerId: peerId, receipt: cached)
            return
        }

        // 2. Duplicate while settlement is in flight
        if lock.withLock({ inFlightTokens.contains(idempotencyKey) }) {
            return
        }

        if tokenPayload.requestId != req.requestId {
            sendReceiptRedundantly(
                peerId: peerId,
                receipt: CashuPaymentReceiptPayload(
                    requestId: tokenPayload.requestId,
                    status: .rejected,
                    reason: .requestInactive
                )
            )
            return
        }

        // Reject obviously malformed/junk tokens BEFORE disarming or taking over the screen
        if !settlementHandler.isPlausibleToken(tokenPayload.token) {
            sendReceiptRedundantly(
                peerId: peerId,
                receipt: CashuPaymentReceiptPayload(
                    requestId: req.requestId,
                    status: .rejected,
                    reason: .invalidToken
                )
            )
            return
        }

        let acquired = lock.withLock { () -> Bool in
            guard armed, !processing else { return false }
            guard !inFlightTokens.contains(idempotencyKey) else { return false }
            processing = true
            armed = false
            inFlightTokens.insert(idempotencyKey)
            return true
        }
        if !acquired {
            sendReceiptRedundantly(
                peerId: peerId,
                receipt: CashuPaymentReceiptPayload(
                    requestId: req.requestId,
                    status: .rejected,
                    reason: .receiverBusy
                )
            )
            return
        }

        let senderNoiseHex = BitchatHex.encode(remoteStaticPublicKey)
        updateState { current in
            current.phase = .receiving
            current.message = "Receiving payment"
            current.senderPeerId = peerId
            current.senderNoisePublicKeyHex = senderNoiseHex
        }

        let task = Task.detached(priority: .userInitiated) { [weak self] in
            guard let self else { return }
            defer {
                self.lock.withLock {
                    self.processing = false
                    self.inFlightTokens.remove(idempotencyKey)
                }
            }

            let outcome = await self.settlementHandler.settleToken(
                requestId: req.requestId,
                token: tokenPayload.token,
                onStage: { [weak self] stage, stageMsg in
                    self?.updateState { current in
                        current.phase = stage
                        current.message = stageMsg
                    }
                }
            )

            switch outcome {
            case let .accepted(amountReceived, unit, sourceMint, settlementMint, transactionId):
                let receipt = CashuPaymentReceiptPayload(
                    requestId: req.requestId,
                    status: .accepted,
                    amountReceived: amountReceived
                )
                self.lock.withLock { self.settledReceipts[idempotencyKey] = receipt }
                self.sendReceiptRedundantly(peerId: peerId, receipt: receipt)
                self.broadcastCancel(req.requestId)
                self.updateState { current in
                    current.phase = .success
                    current.message = "Payment received"
                    current.amountReceived = amountReceived
                    current.unit = unit
                    current.sourceMint = sourceMint
                    current.settlementMint = settlementMint
                    current.transactionId = transactionId
                    current.senderPeerId = peerId
                    current.senderNoisePublicKeyHex = senderNoiseHex
                }

            case let .rejected(message, reason):
                let receipt = CashuPaymentReceiptPayload(
                    requestId: req.requestId,
                    status: .rejected,
                    reason: reason
                )
                self.lock.withLock { self.settledReceipts[idempotencyKey] = receipt }
                self.sendReceiptRedundantly(peerId: peerId, receipt: receipt)
                self.updateState { current in
                    current.phase = .failure
                    current.message = message
                }
            }
        }
        lock.withLock { settlementTask = task }
    }

    // MARK: - Helpers

    private func announcedNickname(peerId: String, noiseStaticPublicKey: Data) -> String? {
        guard let info = router.peerInfo(peerId),
              info.noisePublicKey == noiseStaticPublicKey
        else { return nil }
        let trimmed = info.nickname.trimmingCharacters(in: .whitespacesAndNewlines)
        return trimmed.isEmpty ? nil : trimmed
    }

    private func sendAuthenticatedOffer(peerId: String, req: ActiveRequest) {
        guard let body = CashuPaymentOfferPayload(requestId: req.requestId, encodedRequest: req.encodedRequest).encode() else {
            return
        }
        router.sendNoisePayload(
            peerId: peerId,
            payload: BitchatNoisePayload(type: .cashuPaymentOffer, body: body)
        )
    }

    private func sendReceiptRedundantly(peerId: String, receipt: CashuPaymentReceiptPayload) {
        guard let body = receipt.encode() else { return }
        let noisePayload = BitchatNoisePayload(type: .cashuPaymentReceipt, body: body)
        guard router.sendNoisePayload(peerId: peerId, payload: noisePayload) else { return }
        let sender = lock.withLock { controlSender }
        sender?.scheduleRetries(key: "receipt:\(peerId):\(receipt.requestId)") { [weak self] in
            self?.router.sendNoisePayload(peerId: peerId, payload: noisePayload)
        }
    }

    private func broadcastActiveRequest(targetLinkId: String? = nil) {
        let reqOpt = lock.withLock { armed ? activeRequest : nil }
        guard let req = reqOpt,
              let payload = CashuPaymentRequestBroadcast(
                  requestId: req.requestId,
                  encodedRequest: req.encodedRequest
              ).encode()
        else { return }
        router.broadcastSignedCashuPacket(
            type: .cashuPaymentRequest,
            payload: payload,
            targetLinkId: targetLinkId
        )
    }

    @discardableResult
    private func broadcastCancelOnce(_ requestId: String) -> Bool {
        guard let payload = CashuPaymentCancelBroadcast(requestId: requestId).encode() else { return false }
        return router.broadcastSignedCashuPacket(type: .cashuPaymentCancel, payload: payload)
    }

    private func broadcastCancel(_ requestId: String) {
        guard broadcastCancelOnce(requestId) else { return }
        let sender = lock.withLock { controlSender }
        sender?.scheduleRetries(key: "cancel:\(requestId)") { [weak self] in
            _ = self?.broadcastCancelOnce(requestId)
        }
    }

    private func updateConnectedCount() {
        let count = transport.connectedLinkCount()
        updateState { current in
            if current.connectedPeers != count {
                current.connectedPeers = count
            }
        }
    }

    private func setState(_ newState: BitchatReceiveState) {
        let published = lock.withLock { () -> BitchatReceiveState in
            stateSubject.send(newState)
            return newState
        }
        _ = published
    }

    private func updateState(_ mutate: (inout BitchatReceiveState) -> Void) {
        lock.withLock {
            var current = stateSubject.value
            mutate(&current)
            stateSubject.send(current)
        }
    }
}
