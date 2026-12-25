import Combine
import Foundation

/// Receiver-side bitchat payment session state machine.
///
/// Broadcasts a signed `CASHU_PAYMENT_REQUEST (0x30)` over the live bitchat BLE mesh,
/// completes Noise XX handshakes with interested senders, re-confirms the active request
/// via `CASHU_PAYMENT_OFFER (0x30)`, handles `CASHU_PAYMENT_TOKEN (0x31)` idempotently
/// (caching receipts so sender retries self-heal dropped BLE receipts), and sends
/// `CASHU_PAYMENT_RECEIPT (0x32)` redundantly across active links.
///
/// When a payer that has not remembered this phone shows the emoji check, it
/// sends `CASHU_PAYMENT_VERIFY (0x34)` STARTED and this session shows the same
/// four emojis (`.verifying`) until the payer confirms (MATCHED), either side
/// stops (STOPPED), a TOKEN arrives (counts as matched), or the payer goes
/// quiet for `verifyStaleTimeoutMs`. The receiver remembers nothing.
final class BitchatReceiveSession: MeshRouterCallbacks, @unchecked Sendable {
    private struct ActiveRequest {
        let requestId: String
        let encodedRequest: String
        let unit: String
    }

    private struct SelectedSession {
        let handshakeHash: Data
        let requestId: String
    }

    let identity: BitchatIdentity
    private let transport: MeshTransport
    private let settlementHandler: BitchatTokenSettlementHandler
    private let controlRetryDelayMs: Int64
    private let verifyStaleTimeoutMs: Int64
    private let clockMs: @Sendable () -> Int64

    private let lock = NSLock()
    private let publishLock = NSLock()
    private var _state: BitchatReceiveState
    private let stateSubject: CurrentValueSubject<BitchatReceiveState, Never>

    private var router: MeshPacketRouter!
    private var activeRequest: ActiveRequest?
    private var armed = false
    private var processing = false
    private var inFlightTokens: Set<String> = []
    private var settledReceipts: [String: CashuPaymentReceiptPayload] = [:]
    private var selectedSessions: [String: SelectedSession] = [:]
    private var broadcastTask: Task<Void, Never>?
    private var settlementTask: Task<Void, Never>?
    private var controlSender: RetryingPacketSender?
    /// The payer whose emoji check is on screen, and when it last said STARTED.
    private var verifyingPeerId: String?
    private var lastVerifyStartedMs: Int64 = 0
    private var verifyWatchdogTask: Task<Void, Never>?
    /// Sessions whose check this phone stopped: a STARTED still in flight on
    /// one of them must not bring the emojis back.
    private var stoppedVerifyHashes: [Data] = []

    var statePublisher: AnyPublisher<BitchatReceiveState, Never> {
        stateSubject.eraseToAnyPublisher()
    }

    var currentState: BitchatReceiveState {
        lock.withLock { _state }
    }

    init(
        identity: BitchatIdentity,
        transport: MeshTransport,
        settlementHandler: BitchatTokenSettlementHandler,
        controlRetryDelayMs: Int64 = 350,
        verifyStaleTimeoutMs: Int64 = 10_000,
        clockMs: @escaping @Sendable () -> Int64 = { Int64(Date().timeIntervalSince1970 * 1000) }
    ) {
        self.identity = identity
        self.transport = transport
        self.settlementHandler = settlementHandler
        self.controlRetryDelayMs = controlRetryDelayMs
        self.verifyStaleTimeoutMs = verifyStaleTimeoutMs
        self.clockMs = clockMs
        let initialState = BitchatReceiveState(
            phase: .inactive,
            localNickname: identity.defaultNickname,
            shortFingerprint: identity.shortFingerprint
        )
        self._state = initialState
        self.stateSubject = CurrentValueSubject(initialState)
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
            if let prev, prev.requestId != requestId {
                selectedSessions.removeAll()
            }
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

        let keepsCheck = lock.withLock {
            previous?.requestId == requestId && verifyingPeerId != nil && _state.phase == .verifying
        }
        if !isCurrentlyProcessing && !keepsCheck {
            clearVerification()
            setState(
                BitchatReceiveState(
                    phase: .broadcasting,
                    message: "Visible nearby",
                    localNickname: cleanNick,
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
        clearVerification()
        setState(
            BitchatReceiveState(
                phase: .broadcasting,
                message: "Visible nearby",
                localNickname: router.currentNickname(),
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
            selectedSessions.removeAll()
            return (cancelReq, t, s, processing)
        }
        clearVerification()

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
                        shortFingerprint: identity.shortFingerprint
                )
            )
        }
    }

    // MARK: - MeshRouterCallbacks

    func onLinkReady(linkId: String) {
        let shouldBroadcast = lock.withLock { armed && activeRequest != nil }
        guard shouldBroadcast else { return }
        Task.detached(priority: .utility) { [weak self] in
            try? await Task.sleep(nanoseconds: 60_000_000)
            guard let self else { return }
            self.broadcastActiveRequest(targetLinkId: linkId)
            self.updateConnectedCount()
        }
    }

    func onNoiseEstablished(peerId: String, remoteStaticPublicKey: Data) {
        // Do not mark .connected or leak an offer on bare Noise mesh establishment:
        // non-Cashu Bitchat chat peers routinely complete Noise XX handshakes
        // over BLE without ever intending to pay this request. Wait for an
        // explicit .cashuPaymentSelect targeting our active requestId.
    }

    func onPeerAnnounced(_ peer: VerifiedPeerInfo) {
        // The sender's announcement can land after the handshake: name
        // the connected sender then, but only for the key it proved.
        if let authSigning = router.authenticatedSigningKey(peer.peerId),
           authSigning != peer.signingPublicKey {
            return
        }
        let trimmed = peer.nickname.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return }
        updateState { current in
            guard current.phase == .connected || current.phase == .verifying,
                  current.senderPeerId == peer.peerId,
                  current.senderNoisePublicKeyHex?.caseInsensitiveCompare(peer.noisePublicKeyHex) == .orderedSame
            else { return }
            current.senderNickname = trimmed
        }
    }

    func onPeerLeft(peerId: String) {
        let shouldDrop = lock.withLock { () -> Bool in
            selectedSessions.removeValue(forKey: peerId.lowercased())
            guard !processing else { return false }
            if let current = verifyingPeerId,
               current.caseInsensitiveCompare(peerId) == .orderedSame {
                verifyingPeerId = nil
                return true
            }
            return _state.phase == .connected &&
                _state.senderPeerId?.caseInsensitiveCompare(peerId) == .orderedSame
        }
        if shouldDrop {
            returnToBroadcastingAfterCheck()
        }
    }

    func onNoisePayloadReceived(peerId: String, remoteStaticPublicKey: Data, payload: BitchatNoisePayload) {
        let reqOpt = lock.withLock { activeRequest }
        guard let req = reqOpt else { return }

        switch payload.type {
        case .cashuPaymentSelect:
            guard let select = CashuPaymentSelectPayload.decode(payload.body) else { return }
            let canAccept = lock.withLock { armed && !processing }
            if select.requestId == req.requestId && canAccept {
                guard let handshakeHash = router.handshakeHash(peerId) else { return }
                lock.withLock {
                    selectedSessions[peerId.lowercased()] = SelectedSession(
                        handshakeHash: handshakeHash,
                        requestId: req.requestId
                    )
                }
                sendAuthenticatedOffer(peerId: peerId, req: req)
                let senderHex = BitchatHex.encode(remoteStaticPublicKey)
                let senderNick = announcedNickname(peerId: peerId, noiseStaticPublicKey: remoteStaticPublicKey)
                updateState { current in
                    guard current.phase == .broadcasting || current.phase == .connected else { return }
                    if current.senderPeerId?.caseInsensitiveCompare(peerId) != .orderedSame {
                        current.verificationMatched = false
                    }
                    current.phase = .connected
                    current.message = "Sender connected"
                    current.senderPeerId = peerId
                    current.senderNoisePublicKeyHex = senderHex
                    current.senderNickname = senderNick
                }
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
        case .cashuPaymentVerify:
            guard let verify = CashuPaymentVerifyPayload.decode(payload.body),
                  verify.requestId == req.requestId
            else { return }
            switch verify.status {
            case .started:
                handleVerifyStarted(peerId: peerId, remoteStaticPublicKey: remoteStaticPublicKey)
            case .matched:
                handleVerifyMatched(peerId: peerId)
            case .stopped:
                handlePeerStopped(peerId: peerId)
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
            selectedSessions.removeAll()
            let t = broadcastTask
            broadcastTask = nil
            let s = controlSender
            controlSender = nil
            return (t, s)
        }
        sender?.cancelAll()
        bTask?.cancel()
        clearVerification()

        updateState { current in
            guard current.phase == .broadcasting || current.phase == .connected || current.phase == .verifying else { return }
            current = BitchatReceiveState(
                phase: .bluetoothOff,
                message: "Turn on Bluetooth to be paid nearby.",
                localNickname: current.localNickname,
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

        // Require an active SELECT/OFFER session on this exact Noise handshake before
        // accepting a token or disarming the receiver.
        let currentHash = router.handshakeHash(peerId)
        let hasActiveSelection = lock.withLock { () -> Bool in
            guard let currentHash,
                  let selected = selectedSessions[peerId.lowercased()]
            else { return false }
            return selected.requestId == req.requestId && selected.handshakeHash == currentHash
        }
        if !hasActiveSelection {
            sendReceiptRedundantly(
                peerId: peerId,
                receipt: CashuPaymentReceiptPayload(
                    requestId: req.requestId,
                    status: .rejected,
                    reason: .requestInactive
                )
            )
            return
        }

        // Validate token syntax, request terms, and mint policy BEFORE disarming or
        // taking over the screen so invalid or unsupported tokens leave the receiver armed.
        if let rejectionReason = settlementHandler.prevalidateToken(requestId: req.requestId, token: tokenPayload.token) {
            sendReceiptRedundantly(
                peerId: peerId,
                receipt: CashuPaymentReceiptPayload(
                    requestId: req.requestId,
                    status: .rejected,
                    reason: rejectionReason
                )
            )
            return
        }

        let acquired = lock.withLock { () -> (ok: Bool, wasVerifying: Bool) in
            guard armed, !processing else { return (false, false) }
            guard !inFlightTokens.contains(idempotencyKey) else { return (false, false) }
            processing = true
            armed = false
            inFlightTokens.insert(idempotencyKey)
            // A TOKEN from the payer whose emojis are showing counts as MATCHED.
            let fromVerifyingPeer = verifyingPeerId?.caseInsensitiveCompare(peerId) == .orderedSame
            verifyingPeerId = nil
            return (true, fromVerifyingPeer)
        }
        if !acquired.ok {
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
            if acquired.wasVerifying || current.phase == .verifying {
                current.verificationMatched = acquired.wasVerifying || current.verificationMatched
            }
            current.phase = .receiving
            current.message = "Receiving payment"
            current.senderPeerId = peerId
            current.senderNoisePublicKeyHex = senderNoiseHex
            current.emojiIndexes = []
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
                let rearmWithoutOverlay = reason == .termsNotMet ||
                    reason == .invalidToken ||
                    reason == .requestInactive
                let shouldRearm = self.lock.withLock { () -> Bool in
                    self.settledReceipts[idempotencyKey] = receipt
                    if rearmWithoutOverlay && self.activeRequest?.requestId == req.requestId {
                        self.armed = true
                        return true
                    }
                    return false
                }
                self.sendReceiptRedundantly(peerId: peerId, receipt: receipt)
                if shouldRearm {
                    let links = self.transport.connectedLinkCount()
                    self.updateState { current in
                        current = BitchatReceiveState(
                            phase: .broadcasting,
                            message: "Visible nearby",
                            localNickname: current.localNickname,
                            shortFingerprint: self.identity.shortFingerprint,
                            connectedPeers: links,
                            unit: req.unit
                        )
                    }
                } else {
                    self.updateState { current in
                        current.phase = .failure
                        current.message = message
                    }
                }
            }
        }
        lock.withLock { settlementTask = task }
    }

    // MARK: - Emoji check

    /// "They don't match" on this phone: the payer hears STOPPED, the Noise
    /// session with it is dropped, and the request goes back to being visible.
    /// Returns false when no check is showing.
    @discardableResult
    func stopEmojiCheck() -> Bool {
        let peer = lock.withLock { () -> String? in
            guard let peer = verifyingPeerId, !processing else { return nil }
            verifyingPeerId = nil
            return peer
        }
        guard let peer else { return false }
        let req = lock.withLock { () -> ActiveRequest? in
            if let hash = router.handshakeHash(peer) {
                stoppedVerifyHashes.append(hash)
                if stoppedVerifyHashes.count > 8 { stoppedVerifyHashes.removeFirst() }
            }
            return activeRequest
        }
        if let req {
            sendStoppedThenReset(peerId: peer, requestId: req.requestId)
        } else {
            router.resetNoiseSession(peerId: peer)
        }
        returnToBroadcastingAfterCheck()
        return true
    }

    private func handleVerifyStarted(peerId: String, remoteStaticPublicKey: Data) {
        // The emojis come from the session this STARTED arrived on.
        guard let handshakeHash = router.handshakeHash(peerId) else { return }
        let now = clockMs()
        let accepted = lock.withLock { () -> Bool in
            guard armed, !processing, !stoppedVerifyHashes.contains(handshakeHash) else { return false }
            // Ignore a delayed/relayed STARTED from the peer that already matched.
            if _state.phase == .connected && _state.verificationMatched &&
                _state.senderPeerId?.caseInsensitiveCompare(peerId) == .orderedSame {
                return false
            }
            if let current = verifyingPeerId,
               current.caseInsensitiveCompare(peerId) != .orderedSame,
               now - lastVerifyStartedMs < verifyStaleTimeoutMs {
                // Another payer's check is live; it keeps the screen.
                return false
            }
            verifyingPeerId = peerId
            lastVerifyStartedMs = now
            return true
        }
        guard accepted else { return }

        let indexes = NearbyEmojiCode.indexes(for: handshakeHash)
        let senderHex = BitchatHex.encode(remoteStaticPublicKey)
        let senderNick = announcedNickname(peerId: peerId, noiseStaticPublicKey: remoteStaticPublicKey)
        updateState { current in
            guard current.phase == .broadcasting || current.phase == .connected || current.phase == .verifying else { return }
            let samePeer = current.senderPeerId?.caseInsensitiveCompare(peerId) == .orderedSame
            current.phase = .verifying
            current.message = nil
            current.emojiIndexes = indexes
            current.verificationMatched = false
            current.senderNickname = senderNick ?? (samePeer ? current.senderNickname : nil)
            current.senderPeerId = peerId
            current.senderNoisePublicKeyHex = senderHex
        }
        startVerifyWatchdogIfNeeded()
    }

    private func handleVerifyMatched(peerId: String) {
        let matched = lock.withLock { () -> Bool in
            guard let current = verifyingPeerId,
                  current.caseInsensitiveCompare(peerId) == .orderedSame
            else { return false }
            verifyingPeerId = nil
            return true
        }
        guard matched else { return }
        updateState { current in
            guard current.phase == .verifying else { return }
            // The indexes stay so the screen can gather them into "Matched".
            current.phase = .connected
            current.message = "Sender connected"
            current.verificationMatched = true
        }
    }

    /// The payer said the emojis don't match (or left the check).
    private func handlePeerStopped(peerId: String) {
        let stop = lock.withLock { () -> Bool in
            guard !processing else { return false }
            if let current = verifyingPeerId, current.caseInsensitiveCompare(peerId) == .orderedSame {
                verifyingPeerId = nil
                return true
            }
            return false
        }
        let state = currentState
        let isConnectedPeer = state.senderPeerId?.caseInsensitiveCompare(peerId) == .orderedSame
            && (state.phase == .connected || state.phase == .verifying)
        guard stop || isConnectedPeer else { return }
        router.resetNoiseSession(peerId: peerId)
        returnToBroadcastingAfterCheck()
    }

    private func returnToBroadcastingAfterCheck() {
        let unit = lock.withLock { activeRequest?.unit }
        let nickname = router.currentNickname()
        let links = transport.connectedLinkCount()
        updateState { current in
            guard current.phase == .verifying || current.phase == .connected else { return }
            current = BitchatReceiveState(
                phase: .broadcasting,
                message: "Visible nearby",
                localNickname: nickname,
                shortFingerprint: identity.shortFingerprint,
                connectedPeers: links,
                unit: unit ?? current.unit
            )
        }
    }

    private func clearVerification() {
        let task = lock.withLock { () -> Task<Void, Never>? in
            verifyingPeerId = nil
            let t = verifyWatchdogTask
            verifyWatchdogTask = nil
            return t
        }
        task?.cancel()
    }

    /// A payer that stops re-sending STARTED has gone (closed the sheet,
    /// walked off): after `verifyStaleTimeoutMs` the check is dropped.
    private func startVerifyWatchdogIfNeeded() {
        let stale = max(verifyStaleTimeoutMs, 50)
        let checkNs = UInt64(max(min(stale / 4, 1_000), 10)) * 1_000_000
        lock.withLock {
            guard verifyWatchdogTask == nil else { return }
            verifyWatchdogTask = Task.detached(priority: .utility) { [weak self] in
                while !Task.isCancelled {
                    try? await Task.sleep(nanoseconds: checkNs)
                    guard let self, !Task.isCancelled else { return }
                    let now = self.clockMs()
                    let expired = self.lock.withLock { () -> String?? in
                        guard let peer = self.verifyingPeerId else {
                            self.verifyWatchdogTask = nil
                            return .some(nil)
                        }
                        guard now - self.lastVerifyStartedMs >= stale else { return nil }
                        self.verifyingPeerId = nil
                        self.verifyWatchdogTask = nil
                        return .some(peer)
                    }
                    guard let outcome = expired else { continue }
                    if let peer = outcome {
                        self.router.resetNoiseSession(peerId: peer)
                        self.returnToBroadcastingAfterCheck()
                    }
                    return
                }
            }
        }
    }

    /// STOPPED goes out like a receipt (now, then retried), and the session it
    /// was about is dropped once the retries are done.
    private func sendStoppedThenReset(peerId: String, requestId: String) {
        guard let body = CashuPaymentVerifyPayload(requestId: requestId, status: .stopped).encode() else {
            router.resetNoiseSession(peerId: peerId)
            return
        }
        let payload = BitchatNoisePayload(type: .cashuPaymentVerify, body: body)
        let hash = router.handshakeHash(peerId)
        router.sendNoisePayload(peerId: peerId, payload: payload)
        let delayNs = UInt64(max(controlRetryDelayMs, 1)) * 1_000_000
        Task.detached(priority: .utility) { [weak self] in
            for _ in 0..<2 {
                try? await Task.sleep(nanoseconds: delayNs)
                guard let self else { return }
                guard self.router.handshakeHash(peerId) == hash else { return }
                self.router.sendNoisePayload(peerId: peerId, payload: payload)
            }
            guard let self, self.router.handshakeHash(peerId) == hash else { return }
            self.router.resetNoiseSession(peerId: peerId)
        }
    }

    // MARK: - Helpers

    private func announcedNickname(peerId: String, noiseStaticPublicKey: Data) -> String? {
        let info: VerifiedPeerInfo?
        if let authSigning = router.authenticatedSigningKey(peerId) {
            info = router.peerInfoForSigningKey(peerId: peerId, signingPublicKeyHex: BitchatHex.encode(authSigning))
        } else {
            info = router.peerInfo(peerId)
        }
        guard let info,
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
        lock.withLock { _state = newState }
        publishLock.withLock {
            let snapshot = lock.withLock { _state }
            stateSubject.send(snapshot)
        }
    }

    private func updateState(_ mutate: (inout BitchatReceiveState) -> Void) {
        lock.withLock {
            mutate(&_state)
        }
        publishLock.withLock {
            let snapshot = lock.withLock { _state }
            stateSubject.send(snapshot)
        }
    }
}
