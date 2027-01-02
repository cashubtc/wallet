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

/// The receiver's Noise-authenticated offer, with the handshake hash and paired
/// SAS nonces of the session it arrived on.
private struct AuthenticatedOffer: Sendable {
    let request: NearbyPaymentRequest
    let handshakeHash: Data
    let payerNonce: Data?
    let receiverNonce: Data?

    var session: ReceiverSession {
        ReceiverSession(peerId: request.peerId, requestId: request.requestId, handshakeHash: handshakeHash)
    }
}

/// A receiver, what it asked for, and the Noise session VERIFY messages about that belong to.
private struct ReceiverSession: Sendable {
    let peerId: String
    let requestId: String
    let handshakeHash: Data
}

/// The receiver turned down a SELECT, so no OFFER will come.
private struct SelectRejectedError: Error {}

/// What `checkReceiverReachable` found out before any ecash is sent.
private enum ReceiverCheck {
    case reachable
    case rejected
    case unreachable
}

private final class PendingSelectContext: @unchecked Sendable {
    let peerId: String
    let requestId: String
    let handshakeHash: Data
    let payerNonce: Data
    let sasCommit: Data

    init(
        peerId: String,
        requestId: String,
        handshakeHash: Data,
        payerNonce: Data,
        sasCommit: Data
    ) {
        self.peerId = peerId
        self.requestId = requestId
        self.handshakeHash = handshakeHash
        self.payerNonce = payerNonce
        self.sasCommit = sasCommit
    }
}

/// Sender-side bitchat payment session state machine.
///
/// Scans the live bitchat BLE mesh for Ed25519-signed `CASHU_PAYMENT_REQUEST (0x30)` broadcasts,
/// binds them against `RememberedPeerStore` (detecting remembered identities and impersonators),
/// establishes a Noise XX session when the user selects a receiver, retries dropped handshake /
/// `SELECT` / `TOKEN` steps cleanly until their response arrives, and updates all state atomically
/// so concurrent trust refreshes can never clobber active or terminal payment phases.
///
/// A receiver this wallet has not remembered goes through the emoji check
/// (docs/product/nearby-pairing.md) between the OFFER and the amount:
/// `handshaking → verifying → readyToConfirm`. The receiver is remembered only
/// when the payer confirms the emojis match (`confirmEmojiMatch()`).
final class BitchatSendSession: MeshRouterCallbacks, @unchecked Sendable {
    private static let maxDiscoveredRequests = 64
    private static let maxRequestsPerPeer = 4
    /// Shorter than the receiver's idle limit for sessions, so a dropped one is always noticed.
    private static let receiverSilenceLimitMs: Int64 = 10_000

    let identity: BitchatIdentity
    private let transport: MeshTransport
    private let rememberedPeers: RememberedPeerStore
    private let handshakeTimeoutMs: Int64
    private let handshakeRetryIntervalMs: Int64
    private let receiptTimeoutMs: Int64
    private let tokenRetryIntervalMs: Int64
    private let verifyRetryIntervalMs: Int64
    private let controlRetryCount: Int
    private let controlRetryDelayMs: Int64
    private let clockMs: @Sendable () -> Int64

    private let lock = NSLock()
    private let publishLock = NSLock()
    private var _state: BitchatSendState
    private let stateSubject: CurrentValueSubject<BitchatSendState, Never>

    private var router: MeshPacketRouter!
    private var discoveredByRequestId: [String: NearbyPaymentRequest] = [:]
    private var running = false
    private var housekeepingTask: Task<Void, Never>?
    private var trustCancellable: AnyCancellable?
    private var handshakeTask: Task<Void, Never>?
    private var stopResetTasks: [String: Task<Void, Never>] = [:]

    private var activeHandshakePeerId: String?
    private var activeExpectedNoiseKeyHex: String?
    private var activeRequestId: String?
    private var pendingOfferGate: AsyncGate<AuthenticatedOffer>?
    /// Kept until the receiver is left: a repeated SELECT must carry the same commitment.
    private var pendingSelectContext: PendingSelectContext?
    /// When the selected receiver last sent anything over its Noise session.
    private var lastHeardFromReceiverMs: Int64 = 0
    private var pendingReceiptGate: AsyncGate<CashuPaymentReceiptPayload>?
    /// Set right before the first token packet, while the phase is still `.sending`: from then on
    /// a receiver that leaves no longer turns the payment down.
    private var ecashOnItsWay = false
    /// The receiver left while the phase was `.sending` and before the ecash was on its way.
    private var withdrawnBeforeSending = false
    private var pendingRejectionReason: PaymentReceiptReason?
    /// The offer whose emojis are on screen, while `.verifying`.
    private var verifyingOffer: AuthenticatedOffer?
    /// The offer matched in this session, until a token is sent for it: a
    /// receiver's STOPPED that crossed our MATCHED still stops the payment.
    private var justMatchedOffer: AuthenticatedOffer?
    /// Remembered peers removed by `forgetOthers` during an impersonation match,
    /// restored if a crossing `STOPPED` cancels the match before payment.
    private var forgottenNamesakesOnMatch: [RememberedBitchatPeer] = []

    var statePublisher: AnyPublisher<BitchatSendState, Never> {
        stateSubject.eraseToAnyPublisher()
    }

    var currentState: BitchatSendState {
        lock.withLock { _state }
    }

    init(
        identity: BitchatIdentity,
        transport: MeshTransport,
        rememberedPeers: RememberedPeerStore,
        handshakeTimeoutMs: Int64 = 12_000,
        handshakeRetryIntervalMs: Int64 = 2_000,
        receiptTimeoutMs: Int64 = 15_000,
        tokenRetryIntervalMs: Int64 = 3_500,
        verifyRetryIntervalMs: Int64 = 2_000,
        controlRetryCount: Int = 2,
        controlRetryDelayMs: Int64 = 350,
        clockMs: @escaping @Sendable () -> Int64 = { Int64(Date().timeIntervalSince1970 * 1000) }
    ) {
        self.identity = identity
        self.transport = transport
        self.rememberedPeers = rememberedPeers
        self.handshakeTimeoutMs = handshakeTimeoutMs
        self.handshakeRetryIntervalMs = handshakeRetryIntervalMs
        self.receiptTimeoutMs = receiptTimeoutMs
        self.tokenRetryIntervalMs = tokenRetryIntervalMs
        self.verifyRetryIntervalMs = verifyRetryIntervalMs
        self.controlRetryCount = controlRetryCount
        self.controlRetryDelayMs = controlRetryDelayMs
        self.clockMs = clockMs
        let initialState = BitchatSendState(
            phase: .idle,
            localNickname: identity.defaultNickname
        )
        self._state = initialState
        self.stateSubject = CurrentValueSubject(initialState)
        self.router = MeshPacketRouter(
            identity: identity,
            transport: transport,
            callbacks: self,
            acceptInboundHandshakes: false,
            trustedSigningKeyProvider: { [weak rememberedPeers] noiseHex in
                rememberedPeers?.findByNoiseKey(noiseHex)?.signingPublicKeyHex
            },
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
        let isKnown = lock.withLock { running && discoveredByRequestId[requestId] != nil }
        guard isKnown else { return }
        let abandoned = takeUnpaidReceiver()
        let (selected, prevTask, prevGate, offerGate, pendingStopReset) = lock.withLock {
            () -> (NearbyPaymentRequest?, Task<Void, Never>?, AsyncGate<AuthenticatedOffer>?, AsyncGate<AuthenticatedOffer>?, Task<Void, Never>?) in
            guard running, let req = discoveredByRequestId[requestId] else {
                return (nil, nil, nil, nil, nil)
            }
            let oldTask = handshakeTask
            let oldGate = pendingOfferGate
            let newGate = AsyncGate<AuthenticatedOffer>()
            pendingRejectionReason = nil
            let pendingReset = stopResetTasks.removeValue(forKey: req.peerId.lowercased())
            activeHandshakePeerId = req.peerId
            activeExpectedNoiseKeyHex = req.noisePublicKeyHex
            activeRequestId = req.requestId
            pendingOfferGate = newGate
            return (req, oldTask, oldGate, newGate, pendingReset)
        }

        guard let selected, let offerGate else { return }
        prevTask?.cancel()
        prevGate?.cancel()
        if let pendingStopReset {
            pendingStopReset.cancel()
            router.resetNoiseSession(peerId: selected.peerId)
        }
        if let abandoned {
            if abandoned.peerId.caseInsensitiveCompare(selected.peerId) == .orderedSame {
                _ = sendVerifyPayload(.stopped, for: abandoned)
                router.resetNoiseSession(peerId: selected.peerId)
            } else {
                sendVerifyStatus(.stopped, for: abandoned, thenReset: true)
            }
        }

        updateState { current in
            current.phase = .handshaking
            current.selectedRequest = selected
            current.confirmedOffer = nil
            current.message = "Securing Noise session…"
            current.error = nil
            current.rejection = nil
            current.fundsReclaimed = false
            current.fundsAlreadyClaimed = false
            current.reclaimUnconfirmed = false
            current.emojiIndexes = []
            current.verificationStop = nil
        }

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
                // Always a new handshake: the receiver accepts one commitment per session, so a
                // second selection on an open session would get no OFFER.
                if self.router.hasEstablishedNoise(selected.peerId) {
                    self.router.resetNoiseSession(peerId: selected.peerId)
                }
                let initialMsg1 = try self.router.initiateNoiseHandshake(peerId: selected.peerId)

                let timeoutTask = Task.detached(priority: .utility) {
                    try? await Task.sleep(nanoseconds: timeoutNs)
                    if !Task.isCancelled {
                        offerGate.fail(TimeoutSentinelError())
                    }
                }
                let retryTask = self.retryUntilOffer(
                    peerId: selected.peerId,
                    requestId: selected.requestId,
                    offerGate: offerGate,
                    initialMsg1: initialMsg1
                )

                defer {
                    timeoutTask.cancel()
                    retryTask.cancel()
                }

                let authenticated = try await offerGate.wait()
                timeoutTask.cancel()
                retryTask.cancel()
                let offer = authenticated.request
                if case .remembered = offer.trustState {
                    self.updateState { current in
                        current.phase = .readyToConfirm
                        current.selectedRequest = offer
                        current.confirmedOffer = offer
                        current.message = nil
                        current.error = nil
                        current.rejection = nil
                    }
                } else if let payerNonce = authenticated.payerNonce,
                          payerNonce.count == NearbyEmojiCode.nonceSizeBytes,
                          let receiverNonce = authenticated.receiverNonce,
                          receiverNonce.count == NearbyEmojiCode.nonceSizeBytes {
                    let indexes = NearbyEmojiCode.indexes(
                        for: authenticated.handshakeHash,
                        requestId: offer.requestId,
                        payerNonce: payerNonce,
                        receiverNonce: receiverNonce
                    )
                    await self.runVerification(
                        authenticated,
                        emojiIndexes: indexes,
                        payerNonce: payerNonce
                    )
                } else {
                    self.lock.withLock { self.pendingSelectContext = nil }
                    self.router.resetNoiseSession(peerId: selected.peerId)
                    self.updateState { current in
                        current.phase = .failure
                        current.error = "Failed to establish Noise session."
                    }
                }
            } catch is CancellationError {
                return
            } catch is TimeoutSentinelError {
                self.lock.withLock { self.pendingSelectContext = nil }
                self.router.resetNoiseSession(peerId: selected.peerId)
                self.updateState { current in
                    guard !(current.phase == .failure && current.verificationStop != nil) else { return }
                    current.phase = .failure
                    current.error = "Timed out establishing a secure session. Make sure the receiver's request screen is open."
                }
            } catch {
                self.lock.withLock { self.pendingSelectContext = nil }
                self.router.resetNoiseSession(peerId: selected.peerId)
                self.updateState { current in
                    guard !(current.phase == .failure && current.verificationStop != nil) else { return }
                    current.phase = .failure
                    current.error = error.localizedDescription.isEmpty
                        ? "Failed to establish Noise session."
                        : error.localizedDescription
                }
            }
        }
        lock.withLock { handshakeTask = task }
    }

    /// Until `offerGate` completes: resends `initialMsg1` while the handshake is open, and once
    /// a session is up alternates between one more SELECT and a new handshake. A session that
    /// gets no OFFER either lost msg3 or was dropped by the receiver.
    private func retryUntilOffer(
        peerId: String,
        requestId: String,
        offerGate: AsyncGate<AuthenticatedOffer>,
        initialMsg1: Data?,
        selectAlreadyRetried: Bool = false
    ) -> Task<Void, Never> {
        let retryNs = UInt64(max(handshakeRetryIntervalMs, 10)) * 1_000_000
        return Task.detached(priority: .utility) { [weak self] in
            var retrySelect = !selectAlreadyRetried
            var msg1 = initialMsg1
            while !Task.isCancelled && !offerGate.isCompleted {
                try? await Task.sleep(nanoseconds: retryNs)
                guard let self, !Task.isCancelled, !offerGate.isCompleted else { break }
                if self.router.hasEstablishedNoise(peerId) {
                    if retrySelect {
                        retrySelect = false
                        self.sendSelectRequest(peerId: peerId, requestId: requestId)
                    } else {
                        retrySelect = true
                        msg1 = try? self.router.initiateNoiseHandshake(peerId: peerId)
                    }
                } else if let msg1 {
                    self.router.resendNoiseHandshake(peerId: peerId, handshakeBytes: msg1)
                } else {
                    msg1 = try? self.router.initiateNoiseHandshake(peerId: peerId)
                }
            }
        }
    }

    /// Makes sure the receiver still holds a session before ecash goes out. A receiver drops
    /// quiet sessions without a word and ignores packets it cannot decrypt, so a TOKEN sent on
    /// a dropped session would be lost while this side reports it as sent.
    ///
    /// Skipped when the receiver was heard from recently. Otherwise SELECT is repeated, then a
    /// new handshake with the same static key is tried, until an OFFER confirms the request.
    private func checkReceiverReachable(_ offer: NearbyPaymentRequest) async throws -> ReceiverCheck {
        let now = clockMs()
        let offerGate = AsyncGate<AuthenticatedOffer>()
        let (recentlyHeard, oldGate) = lock.withLock { () -> (Bool, AsyncGate<AuthenticatedOffer>?) in
            let silence = now - lastHeardFromReceiverMs
            if silence >= 0 && silence <= Self.receiverSilenceLimitMs { return (true, nil) }
            let prev = pendingOfferGate
            pendingOfferGate = offerGate
            return (false, prev)
        }
        if recentlyHeard { return .reachable }
        oldGate?.cancel()

        let timeoutNs = UInt64(max(handshakeTimeoutMs, 50)) * 1_000_000
        let timeoutTask = Task.detached(priority: .utility) {
            try? await Task.sleep(nanoseconds: timeoutNs)
            if !Task.isCancelled {
                offerGate.fail(TimeoutSentinelError())
            }
        }
        sendSelectRequest(peerId: offer.peerId, requestId: offer.requestId)
        let retryTask = retryUntilOffer(
            peerId: offer.peerId,
            requestId: offer.requestId,
            offerGate: offerGate,
            initialMsg1: nil,
            selectAlreadyRetried: true
        )
        defer {
            timeoutTask.cancel()
            retryTask.cancel()
            lock.withLock {
                if pendingOfferGate === offerGate { pendingOfferGate = nil }
            }
        }
        do {
            _ = try await offerGate.wait()
            return .reachable
        } catch is SelectRejectedError {
            return .rejected
        } catch {
            // A gate cancelled without this task means the payer left the screen: nothing has been sent.
            try Task.checkCancellation()
            return .unreachable
        }
    }

    func returnToNearbyList() {
        let abandoned = takeUnpaidReceiver()
        let (hTask, oGate, rGate, nearby) = lock.withLock {
            () -> (Task<Void, Never>?, AsyncGate<AuthenticatedOffer>?, AsyncGate<CashuPaymentReceiptPayload>?, [NearbyPaymentRequest]) in
            let ht = handshakeTask; handshakeTask = nil
            let og = pendingOfferGate; pendingOfferGate = nil
            let rg = pendingReceiptGate; pendingReceiptGate = nil
            pendingRejectionReason = nil
            activeRequestId = nil
            activeHandshakePeerId = nil
            activeExpectedNoiseKeyHex = nil
            return (ht, og, rg, sortedNearbyLocked())
        }
        hTask?.cancel()
        oGate?.cancel()
        rGate?.cancel()
        // Leaving the emojis or the review is not a payment: free the receiver's screen.
        if let abandoned {
            sendVerifyStatus(.stopped, for: abandoned, thenReset: true)
        }

        updateState { current in
            current.phase = .scanning
            current.selectedRequest = nil
            current.confirmedOffer = nil
            current.message = nil
            current.error = nil
            current.rejection = nil
            current.fundsReclaimed = false
            current.fundsAlreadyClaimed = false
            current.reclaimUnconfirmed = false
            current.emojiIndexes = []
            current.verificationStop = nil
            current.nearbyRequests = nearby
        }
    }

    // MARK: - Emoji check

    /// The payer says the four emojis match: the receiver is remembered now
    /// (label = its advertised name), the receiver hears MATCHED, and the
    /// payment moves on to the amount. When the key borrowed a saved
    /// receiver's name, every other saved entry with that name is forgotten so
    /// the warning does not repeat. Returns false when no check is showing.
    @discardableResult
    func confirmEmojiMatch() -> Bool {
        let taken = lock.withLock { () -> AuthenticatedOffer? in
            guard _state.phase == .verifying, let offer = verifyingOffer else { return nil }
            verifyingOffer = nil
            justMatchedOffer = offer
            forgottenNamesakesOnMatch = []
            return offer
        }
        guard let taken else { return false }
        let offer = taken.request

        var removedNamesakes: [RememberedBitchatPeer] = []
        if case .possibleImpersonation = offer.trustState {
            let targetLower = offer.advertisedNickname.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
            let keyLower = offer.noisePublicKeyHex.lowercased()
            removedNamesakes = rememberedPeers.currentPeers.filter { peer in
                peer.noisePublicKeyHex.lowercased() != keyLower &&
                (peer.savedLabel.trimmingCharacters(in: .whitespacesAndNewlines).lowercased() == targetLower ||
                 peer.lastSeenNickname.trimmingCharacters(in: .whitespacesAndNewlines).lowercased() == targetLower)
            }
            rememberedPeers.forgetOthers(
                sharingName: offer.advertisedNickname,
                exceptNoisePublicKeyHex: offer.noisePublicKeyHex
            )
        }
        let saved = rememberedPeers.remember(
            noisePublicKeyHex: offer.noisePublicKeyHex,
            signingPublicKeyHex: offer.signingPublicKeyHex,
            label: offer.advertisedNickname,
            lastSeenNickname: offer.advertisedNickname
        )

        // If a receiver STOPPED arrived while persistence ran, roll back and fail cleanly.
        let stillMatched = lock.withLock { () -> Bool in
            guard justMatchedOffer?.handshakeHash == taken.handshakeHash else { return false }
            forgottenNamesakesOnMatch = removedNamesakes
            return true
        }
        if !stillMatched {
            rememberedPeers.forget(noisePublicKeyHex: offer.noisePublicKeyHex)
            restoreForgottenNamesakes(removedNamesakes)
            return false
        }

        var matched = offer
        matched.trustState = .remembered(saved)

        var moved = false
        updateState { current in
            guard current.phase == .verifying else { return }
            moved = true
            current.phase = .readyToConfirm
            current.selectedRequest = matched
            current.confirmedOffer = matched
            current.emojiIndexes = []
            current.message = nil
            current.error = nil
            current.rejection = nil
            current.verificationStop = nil
        }
        if !moved {
            rememberedPeers.forget(noisePublicKeyHex: offer.noisePublicKeyHex)
            restoreForgottenNamesakes(removedNamesakes)
            return false
        }
        sendVerifyStatus(.matched, for: taken.session, thenReset: false)
        return true
    }

    private func restoreForgottenNamesakes(_ peers: [RememberedBitchatPeer]) {
        for peer in peers {
            rememberedPeers.remember(
                noisePublicKeyHex: peer.noisePublicKeyHex,
                signingPublicKeyHex: peer.signingPublicKeyHex,
                label: peer.savedLabel,
                lastSeenNickname: peer.lastSeenNickname
            )
        }
    }

    /// The payer says the emojis don't match: the receiver hears STOPPED,
    /// the Noise session is dropped, nothing is saved or sent, and the sheet
    /// shows "Stopped". Returns false when no check is showing.
    @discardableResult
    func stopEmojiCheck() -> Bool {
        let taken = lock.withLock { () -> AuthenticatedOffer? in
            guard _state.phase == .verifying, let offer = verifyingOffer else { return nil }
            verifyingOffer = nil
            justMatchedOffer = nil
            forgottenNamesakesOnMatch = []
            return offer
        }
        guard let taken else { return false }
        updateState { current in
            current.phase = .failure
            current.emojiIndexes = []
            current.message = nil
            current.error = nil
            current.rejection = nil
            current.verificationStop = .local
        }
        sendVerifyStatus(.stopped, for: taken.session, thenReset: true)
        return true
    }

    /// Shows the emojis for an offer from a receiver this wallet has not
    /// remembered, reveals `payerNonce` in STARTED immediately, and re-sends
    /// STARTED with the same `payerNonce` every `verifyRetryIntervalMs` as
    /// keepalive until the payer decides (or the check is left).
    private func runVerification(
        _ authenticated: AuthenticatedOffer,
        emojiIndexes: [Int],
        payerNonce: Data
    ) async {
        let offer = authenticated.request
        let began = lock.withLock { () -> Bool in
            guard !Task.isCancelled,
                  _state.phase == .handshaking,
                  activeRequestId == offer.requestId,
                  activeHandshakePeerId?.caseInsensitiveCompare(offer.peerId) == .orderedSame
            else { return false }
            verifyingOffer = authenticated
            justMatchedOffer = nil
            _state.phase = .verifying
            _state.selectedRequest = offer
            _state.confirmedOffer = nil
            _state.emojiIndexes = emojiIndexes
            _state.message = nil
            _state.error = nil
            _state.rejection = nil
            _state.verificationStop = nil
            return true
        }
        guard began else { return }
        publishState()

        sendVerifyPayload(.started, for: authenticated.session, nonce: payerNonce)
        let intervalNs = UInt64(max(verifyRetryIntervalMs, 10)) * 1_000_000
        while !Task.isCancelled && isStillVerifying(authenticated) {
            try? await Task.sleep(nanoseconds: intervalNs)
            guard !Task.isCancelled, isStillVerifying(authenticated) else { break }
            sendVerifyPayload(.started, for: authenticated.session, nonce: payerNonce)
        }
    }

    private func isStillVerifying(_ authenticated: AuthenticatedOffer) -> Bool {
        lock.withLock {
            guard let current = verifyingOffer else { return false }
            return current.handshakeHash == authenticated.handshakeHash
                && current.request.requestId == authenticated.request.requestId
        }
    }

    @discardableResult
    private func sendVerifyPayload(
        _ status: PaymentVerifyStatus,
        for session: ReceiverSession,
        nonce: Data? = nil
    ) -> Bool {
        guard let body = CashuPaymentVerifyPayload(
            requestId: session.requestId,
            status: status,
            nonce: nonce
        ).encode() else { return false }
        // Only on the session it is about: a newer one has its own emojis and its own SELECT.
        guard router.handshakeHash(session.peerId) == session.handshakeHash else { return false }
        return router.sendNoisePayload(
            peerId: session.peerId,
            payload: BitchatNoisePayload(type: .cashuPaymentVerify, body: body)
        )
    }

    /// MATCHED and STOPPED go out like receipts: once now, then
    /// `controlRetryCount` more times. After STOPPED the session is dropped,
    /// unless a newer one has replaced it meanwhile.
    private func sendVerifyStatus(_ status: PaymentVerifyStatus, for session: ReceiverSession, thenReset: Bool) {
        sendVerifyPayload(status, for: session)
        let count = controlRetryCount
        let delayNs = UInt64(max(controlRetryDelayMs, 1)) * 1_000_000
        let peerId = session.peerId
        let peerKey = peerId.lowercased()
        let task = Task.detached(priority: .utility) { [weak self] in
            for _ in 0..<max(count, 0) {
                try? await Task.sleep(nanoseconds: delayNs)
                guard let self, !Task.isCancelled else { return }
                self.sendVerifyPayload(status, for: session)
            }
            guard thenReset, let self, !Task.isCancelled else { return }
            self.lock.withLock {
                _ = self.stopResetTasks.removeValue(forKey: peerKey)
            }
            if self.router.handshakeHash(peerId) == session.handshakeHash {
                self.router.resetNoiseSession(peerId: peerId)
            }
        }
        if thenReset {
            let prev = lock.withLock { () -> Task<Void, Never>? in
                let old = stopResetTasks[peerKey]
                stopResetTasks[peerKey] = task
                return old
            }
            prev?.cancel()
        }
    }

    /// The receiver this phone connected to and has not paid, to be told that no payment is
    /// coming; nil when there is none, or when ecash may already be on its way. Forgets the
    /// emoji check.
    private func takeUnpaidReceiver() -> ReceiverSession? {
        let receiver = lock.withLock { () -> (peerId: String, requestId: String)? in
            verifyingOffer = nil
            pendingSelectContext = nil
            justMatchedOffer = nil
            forgottenNamesakesOnMatch = []
            guard let peerId = activeHandshakePeerId, let requestId = activeRequestId else { return nil }
            switch _state.phase {
            case .sending, .waitingReceipt, .success: return nil
            default: return (peerId, requestId)
            }
        }
        guard let receiver, let handshakeHash = router.handshakeHash(receiver.peerId) else { return nil }
        return ReceiverSession(
            peerId: receiver.peerId,
            requestId: receiver.requestId,
            handshakeHash: handshakeHash
        )
    }

    /// The receiver withdrew `requestId` or left (nil: whatever it was asking for). Before ecash
    /// goes out the payment ends here, and says why. Afterwards only its receipt, or the mint,
    /// can say what became of the ecash, so nothing changes.
    private func handleReceiverGone(peerId: String, requestId: String?) {
        enum Outcome {
            case none
            case answerDelivery(String, AsyncGate<AuthenticatedOffer>?, AsyncGate<CashuPaymentReceiptPayload>?)
            case ended(Task<Void, Never>?, AsyncGate<AuthenticatedOffer>?)
        }
        let outcome = lock.withLock { () -> Outcome in
            guard let activePeer = activeHandshakePeerId,
                  activePeer.caseInsensitiveCompare(peerId) == .orderedSame,
                  let activeId = activeRequestId,
                  requestId == nil || requestId == activeId
            else { return .none }
            switch _state.phase {
            case .sending:
                if ecashOnItsWay { return .none }
                withdrawnBeforeSending = true
                // deliverToken is still making sure the receiver is there: answer in its place.
                return .answerDelivery(activeId, pendingOfferGate, pendingReceiptGate)
            case .handshaking, .verifying, .readyToConfirm:
                _state.phase = .failure
                _state.confirmedOffer = nil
                _state.emojiIndexes = []
                _state.message = nil
                _state.error = nil
                _state.rejection = .requestInactive
                _state.verificationStop = nil
                // For a token the wallet is preparing right now: it is taken back for the same reason.
                pendingRejectionReason = .requestInactive
                verifyingOffer = nil
                justMatchedOffer = nil
                forgottenNamesakesOnMatch = []
                pendingSelectContext = nil
                activeRequestId = nil
                activeHandshakePeerId = nil
                activeExpectedNoiseKeyHex = nil
                let task = handshakeTask
                handshakeTask = nil
                let gate = pendingOfferGate
                pendingOfferGate = nil
                return .ended(task, gate)
            default:
                return .none
            }
        }
        switch outcome {
        case .none:
            return
        case .answerDelivery(let activeId, let offerGate, let receiptGate):
            receiptGate?.complete(
                CashuPaymentReceiptPayload(requestId: activeId, status: .rejected, reason: .requestInactive)
            )
            offerGate?.fail(SelectRejectedError())
        case .ended(let task, let gate):
            task?.cancel()
            gate?.cancel()
            router.resetNoiseSession(peerId: peerId)
            publishState()
        }
    }

    /// The receiver said the emojis don't match.
    private func handlePeerStopped(peerId: String, requestId: String) {
        let taken = lock.withLock { () -> (offer: AuthenticatedOffer, afterMatch: Bool, restorePeers: [RememberedBitchatPeer])? in
            let phase = _state.phase
            if phase == .verifying, let offer = verifyingOffer, offer.request.requestId == requestId {
                verifyingOffer = nil
                return (offer, false, [])
            }
            // A STOPPED that crossed our MATCHED (either mid-remember or once readyToConfirm): nothing has been sent yet.
            if (phase == .verifying || phase == .readyToConfirm),
               let offer = justMatchedOffer,
               offer.request.requestId == requestId {
                justMatchedOffer = nil
                let toRestore = forgottenNamesakesOnMatch
                forgottenNamesakesOnMatch = []
                return (offer, true, toRestore)
            }
            return nil
        }
        guard let taken else { return }
        let stopped = taken.offer
        if taken.afterMatch {
            // Undo the remember this check just made and restore any forgotten namesakes.
            rememberedPeers.forget(noisePublicKeyHex: stopped.request.noisePublicKeyHex)
            restoreForgottenNamesakes(taken.restorePeers)
        }
        updateState { current in
            guard current.phase == .verifying || current.phase == .readyToConfirm else { return }
            current.phase = .failure
            current.selectedRequest = stopped.request
            current.confirmedOffer = nil
            current.emojiIndexes = []
            current.message = nil
            current.error = nil
            current.rejection = nil
            current.verificationStop = .peer
        }
        if router.handshakeHash(peerId) == stopped.handshakeHash {
            router.resetNoiseSession(peerId: peerId)
        }
    }

    /// Delivers a prepared Cashu token over the established Noise session and awaits
    /// the receiver's encrypted settlement receipt.
    ///
    /// When `deferRejection` is true, a peer `REJECTED` receipt is recorded without
    /// finalizing `.failure` until the wallet coordinator verifies whether the sent
    /// proofs were reclaimed or already claimed via `finalizeRejectedDelivery`.
    func deliverToken(
        token: String,
        amount: Int64,
        unit: String,
        mintUrl: String?,
        deferRejection: Bool = false
    ) async throws -> Bool {
        guard let offer = currentState.confirmedOffer else {
            throw BitchatSendSessionError.noAuthenticatedOffer
        }
        // From here a receiver's late STOPPED no longer applies.
        lock.withLock {
            justMatchedOffer = nil
            pendingRejectionReason = nil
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
            ecashOnItsWay = false
            withdrawnBeforeSending = false
            return prev
        }
        oldGate?.cancel()

        var tokenTransmitted = false
        var deferredPeerRejection = false
        defer {
            lock.withLock {
                if pendingReceiptGate === receiptGate { pendingReceiptGate = nil }
            }
            // Invariant: deliverToken must never exit while leaving the UI locked in sending/waitingReceipt,
            // except when deferRejection hands finalization to the coordinator after wallet reclaim.
            if !deferredPeerRejection {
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
        }

        updateState { current in
            current.phase = .sending
            current.message = "Sending encrypted ecash…"
            current.error = nil
            current.rejection = nil
            current.fundsReclaimed = false
            current.fundsAlreadyClaimed = false
            current.reclaimUnconfirmed = false
        }

        let reached = try await checkReceiverReachable(offer)
        // The receiver may have withdrawn its request in the meantime.
        let check = lock.withLock { () -> ReceiverCheck in
            if withdrawnBeforeSending || receiptGate.isCompleted { return .rejected }
            ecashOnItsWay = reached == .reachable
            return reached
        }
        // After a rejected SELECT the receipt is already in: handle it without sending ecash.
        let sent = check == .reachable && router.sendNoisePayload(
            peerId: peerId,
            payload: BitchatNoisePayload(type: .cashuPaymentToken, body: tokenBody)
        )
        if !sent && check != .rejected {
            if !deferRejection {
                updateState { current in
                    current.phase = .failure
                    current.error = "The payment could not be sent."
                }
            } else {
                deferredPeerRejection = true
            }
            return false
        }
        tokenTransmitted = sent

        if sent {
            updateState { current in
                current.phase = .waitingReceipt
                current.message = "Waiting for receiver confirmation…"
            }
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

        let accepted: Bool
        if let receipt {
            if receipt.status == .accepted {
                let updatedNearby = lock.withLock { () -> [NearbyPaymentRequest] in
                    discoveredByRequestId.removeValue(forKey: offer.requestId)
                    return sortedNearbyLocked()
                }
                updateState { current in
                    current.phase = .success
                    current.paidAmount = amount
                    current.paidUnit = unit
                    current.paidMintUrl = mintUrl
                    current.receiptAcknowledged = true
                    current.message = nil
                    current.nearbyRequests = updatedNearby
                }
                accepted = true
            } else {
                let reason = receipt.reason ?? .unspecified
                if deferRejection {
                    lock.withLock { pendingRejectionReason = reason }
                    deferredPeerRejection = true
                } else {
                    updateState { current in
                        current.phase = .failure
                        current.error = nil
                        current.rejection = reason
                    }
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

        if rememberedPeers.findByNoiseKey(offer.noisePublicKeyHex) != nil && receipt?.status != .rejected {
            rememberedPeers.markPaid(noisePublicKeyHex: offer.noisePublicKeyHex, lastSeenNickname: offer.advertisedNickname)
        }

        return accepted
    }

    /// Finalizes a deferred delivery rejection once wallet revocation / proof-state verification
    /// has completed. Only surfaces the peer's rejection reason if proofs were confirmed reclaimed.
    func finalizeRejectedDelivery(
        outcome: DeliveryReclaimOutcome,
        fallbackError: String? = nil
    ) {
        let peerReason = lock.withLock { () -> PaymentReceiptReason? in
            let r = pendingRejectionReason
            pendingRejectionReason = nil
            return r
        }
        updateState { current in
            guard current.phase != .success else { return }
            switch outcome {
            case .reclaimed:
                current.phase = .failure
                current.error = peerReason == nil ? (fallbackError ?? "The payment could not be sent.") : nil
                current.rejection = peerReason
                current.fundsReclaimed = true
                current.fundsAlreadyClaimed = false
                current.reclaimUnconfirmed = false
            case .alreadyClaimed:
                current.phase = .failure
                current.error = nil
                current.rejection = nil
                current.fundsReclaimed = false
                current.fundsAlreadyClaimed = true
                current.reclaimUnconfirmed = false
            case .unconfirmed:
                current.phase = .failure
                current.error = nil
                current.rejection = nil
                current.fundsReclaimed = false
                current.fundsAlreadyClaimed = false
                current.reclaimUnconfirmed = true
            }
        }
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

    func markSendFailed(reason: String, fundsReclaimed: Bool = false) {
        lock.withLock { pendingRejectionReason = nil }
        updateState { current in
            guard current.phase != .success && current.phase != .failure else { return }
            current.phase = .failure
            current.error = reason
            current.rejection = nil
            current.fundsReclaimed = fundsReclaimed
            current.fundsAlreadyClaimed = false
            current.reclaimUnconfirmed = false
        }
    }

    func stop() {
        // Closing the sheet before paying: tell the receiver once.
        let abandoned = takeUnpaidReceiver()
        let (hTask, oGate, rGate, hkTask, trustSub, pendingResets) = lock.withLock {
            () -> (Task<Void, Never>?, AsyncGate<AuthenticatedOffer>?, AsyncGate<CashuPaymentReceiptPayload>?, Task<Void, Never>?, AnyCancellable?, [Task<Void, Never>]) in
            running = false
            pendingRejectionReason = nil
            let resets = Array(stopResetTasks.values)
            stopResetTasks.removeAll()
            let ht = handshakeTask; handshakeTask = nil
            let og = pendingOfferGate; pendingOfferGate = nil
            let rg = pendingReceiptGate; pendingReceiptGate = nil
            let hk = housekeepingTask; housekeepingTask = nil
            let ts = trustCancellable; trustCancellable = nil
            activeRequestId = nil
            activeHandshakePeerId = nil
            activeExpectedNoiseKeyHex = nil
            discoveredByRequestId.removeAll()
            return (ht, og, rg, hk, ts, resets)
        }
        if let abandoned {
            _ = sendVerifyPayload(.stopped, for: abandoned)
        }
        for t in pendingResets { t.cancel() }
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
        handleReceiverGone(peerId: peerId, requestId: nil)
    }

    func onCashuPaymentRequestBroadcast(peer: VerifiedPeerInfo, payload: Data, hops: Int, rssi: Int?) {
        guard let broadcast = CashuPaymentRequestBroadcast.decode(payload) else { return }
        let now = clockMs()
        if let exp = broadcast.expiresAtEpochSec, exp < now / 1000 { return }

        guard let decoded = Nut18BitchatCodec.decodeRequest(broadcast.encodedRequest),
              let transportInfo = decoded.bitchatTransport
        else { return }

        // Strict binding: the request's bitchat transport MUST match the Ed25519-verified announcing peer.
        guard decoded.id == broadcast.requestId else { return }
        guard transportInfo.noisePublicKeyHex.caseInsensitiveCompare(peer.noisePublicKeyHex) == .orderedSame else { return }
        if let reqSigning = transportInfo.signingPublicKeyHex,
           reqSigning.caseInsensitiveCompare(peer.signingPublicKeyHex) != .orderedSame {
            return
        }

        let trust = rememberedPeers.evaluateTrust(
            noisePublicKeyHex: peer.noisePublicKeyHex,
            advertisedNickname: peer.nickname,
            signingPublicKeyHex: peer.signingPublicKeyHex
        )

        let updatedNearby: [NearbyPaymentRequest]? = lock.withLock {
            let existing = discoveredByRequestId[broadcast.requestId]
            // Never let a different peer overwrite or evict an active requestId.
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
        handleReceiverGone(peerId: peer.peerId, requestId: cancel.requestId)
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
        let now = clockMs()
        let context = lock.withLock {
            () -> (String, AsyncGate<AuthenticatedOffer>?, AsyncGate<CashuPaymentReceiptPayload>?)? in
            guard let expectedPeer = activeHandshakePeerId,
                  let expectedNoise = activeExpectedNoiseKeyHex,
                  let reqId = activeRequestId,
                  peerId.caseInsensitiveCompare(expectedPeer) == .orderedSame,
                  remoteNoiseHex.caseInsensitiveCompare(expectedNoise) == .orderedSame
            else { return nil }
            lastHeardFromReceiverMs = now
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
            let authSigningHex = router.authenticatedSigningKey(peerId).map(BitchatHex.encode)
            if let reqSigning = bt.signingPublicKeyHex,
               let authSigningHex,
               reqSigning.caseInsensitiveCompare(authSigningHex) != .orderedSame {
                offerGate?.fail(BitchatSendSessionError.keyMismatch("Receiver's signing key did not match Noise-authenticated identity."))
                return
            }
            let resolvedSigningHex = bt.signingPublicKeyHex ?? authSigningHex
            if let resolvedSigningHex {
                guard let signingBytes = BitchatHex.decode(resolvedSigningHex),
                      router.recordAuthenticatedSigningKey(
                          peerId: peerId,
                          remoteStaticPublicKey: remoteStaticPublicKey,
                          signingPublicKey: signingBytes
                      )
                else {
                    offerGate?.fail(BitchatSendSessionError.keyMismatch("Receiver's signing key did not match Noise-authenticated identity."))
                    return
                }
            }
            guard decoded.id == offer.requestId else { return }
            // The emojis come from the session this OFFER arrived on.
            guard let handshakeHash = router.handshakeHash(peerId) else { return }

            let payerNonce: Data? = lock.withLock {
                guard let ctx = pendingSelectContext,
                      ctx.peerId.caseInsensitiveCompare(peerId) == .orderedSame,
                      ctx.requestId == offer.requestId,
                      ctx.handshakeHash == handshakeHash
                else { return nil }
                return ctx.payerNonce
            }

            let signingHex = resolvedSigningHex ?? ""
            let peer = !signingHex.isEmpty
                ? router.peerInfoForSigningKey(peerId: peerId, signingPublicKeyHex: signingHex)
                : router.peerInfo(peerId)
            let advertisedNick = peer?.nickname ?? BitchatIdentity.defaultNicknameForPeerId(peerId)
            let trust = rememberedPeers.evaluateTrust(
                noisePublicKeyHex: remoteNoiseHex,
                advertisedNickname: advertisedNick,
                signingPublicKeyHex: signingHex.isEmpty ? nil : signingHex
            )
            let authenticated = NearbyPaymentRequest(
                requestId: offer.requestId,
                encodedRequest: offer.encodedRequest,
                peerId: peerId,
                noisePublicKeyHex: remoteNoiseHex,
                signingPublicKeyHex: signingHex,
                advertisedNickname: advertisedNick,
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
            offerGate?.complete(
                AuthenticatedOffer(
                    request: authenticated,
                    handshakeHash: handshakeHash,
                    payerNonce: payerNonce,
                    receiverNonce: offer.receiverNonce
                )
            )

        case .cashuPaymentReceipt:
            guard let receipt = CashuPaymentReceiptPayload.decode(payload.body),
                  receipt.requestId == expectedReqId
            else { return }
            guard let receiptGate else { return }
            receiptGate.complete(receipt)
            // Ends a reachability check: this answered its SELECT, not a TOKEN.
            if receipt.status == .rejected {
                offerGate?.fail(SelectRejectedError())
            }

        case .cashuPaymentVerify:
            guard let verify = CashuPaymentVerifyPayload.decode(payload.body),
                  verify.requestId == expectedReqId
            else { return }
            if verify.status == .stopped {
                handlePeerStopped(peerId: peerId, requestId: verify.requestId)
            }

        default:
            break
        }
    }

    func onNoiseFailed(peerId: String, reason: String) {
        let gates = lock.withLock { () -> (AsyncGate<AuthenticatedOffer>?, AsyncGate<CashuPaymentReceiptPayload>?)? in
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
            () -> (Task<Void, Never>?, AsyncGate<AuthenticatedOffer>?, Task<Void, Never>?, AnyCancellable?) in
            running = false
            verifyingOffer = nil
            pendingSelectContext = nil
            justMatchedOffer = nil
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
        guard let handshakeHash = router.handshakeHash(peerId) else { return }
        let sasCommit: Data = lock.withLock {
            if let existing = pendingSelectContext,
               existing.peerId.caseInsensitiveCompare(peerId) == .orderedSame,
               existing.requestId == requestId,
               existing.handshakeHash == handshakeHash {
                return existing.sasCommit
            }
            let payerNonce = NearbyEmojiCode.generateNonce()
            let commit = NearbyEmojiCode.commitment(
                handshakeHash: handshakeHash,
                requestId: requestId,
                payerNonce: payerNonce
            )
            pendingSelectContext = PendingSelectContext(
                peerId: peerId,
                requestId: requestId,
                handshakeHash: handshakeHash,
                payerNonce: payerNonce,
                sasCommit: commit
            )
            return commit
        }
        guard let body = CashuPaymentSelectPayload(requestId: requestId, sasCommit: sasCommit).encode() else { return }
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
                    advertisedNickname: req.advertisedNickname,
                    signingPublicKeyHex: req.signingPublicKeyHex.isEmpty ? nil : req.signingPublicKeyHex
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
                    advertisedNickname: sel.advertisedNickname,
                    signingPublicKeyHex: sel.signingPublicKeyHex.isEmpty ? nil : sel.signingPublicKeyHex
                )
                updatedSelected = sel
            }
            var updatedOffer = current.confirmedOffer
            if var off = updatedOffer {
                off.trustState = rememberedPeers.evaluateTrust(
                    noisePublicKeyHex: off.noisePublicKeyHex,
                    advertisedNickname: off.advertisedNickname,
                    signingPublicKeyHex: off.signingPublicKeyHex.isEmpty ? nil : off.signingPublicKeyHex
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
        lock.withLock { _state = newState }
        publishState()
    }

    private func updateState(_ mutate: (inout BitchatSendState) -> Void) {
        lock.withLock {
            mutate(&_state)
        }
        publishState()
    }

    private func publishState() {
        publishLock.withLock {
            let snapshot = lock.withLock { _state }
            stateSubject.send(snapshot)
        }
    }
}

private struct TimeoutSentinelError: Error {}
