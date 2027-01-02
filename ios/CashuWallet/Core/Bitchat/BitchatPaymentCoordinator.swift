import Cdk
import Combine
import CoreBluetooth
import CryptoKit
import Foundation
import Observation

/// Application-scoped bridge between `BitchatPay` BLE sessions and Cashu Wallet logic.
///
/// Strictly screen-scoped: BLE advertising/scanning starts only while the Cashu Request screen
/// (receiver) or the Nearby sheet (sender) is open, and tears down cleanly on dismiss.
@MainActor
final class BitchatPaymentCoordinator: ObservableObject {
    static let shared = BitchatPaymentCoordinator()

    private struct ReceiveRequestContext {
        let request: CashuRequest
        let settlementMint: String
    }

    private static let nicknameDefaultsKey = "cashu_bitchat_local_nickname"
    private static let rememberedPeersFilename = "bitchat_remembered_peers.json"

    let rememberedPeerStore: RememberedPeerStore

    @Published private(set) var rememberedPeers: [RememberedBitchatPeer] = []
    @Published private(set) var receiveState = BitchatReceiveState()
    @Published private(set) var sendState = BitchatSendState()
    @Published private(set) var isSending = false
    @Published private(set) var localNickname = ""
    @Published private(set) var localShortFingerprint = ""
    @Published private(set) var permissionDenied = false

    private let keychain: KeychainService
    private let userDefaults: UserDefaults
    private let requestStore: CashuRequestStore
    private let btMonitor = BluetoothStateMonitor()

    private weak var walletManager: WalletManager?

    private var cachedMnemonicDigest: Data?
    private var cachedIdentity: BitchatIdentity?

    private var activeReceiveContext: ReceiveRequestContext?
    private var receiveSession: BitchatReceiveSession?
    private var receiveSettlementHandler: CoordinatorSettlementHandler?
    private var receiveStateCancellable: AnyCancellable?
    private var observedMints: WalletMints?

    private var sendSession: BitchatSendSession?
    private var sendStateCancellable: AnyCancellable?
    private var peersCancellable: AnyCancellable?

    private var pendingReceiveActivation: (request: CashuRequest, settlementMint: String?)?
    private var pendingSendActivation = false

    init(
        keychain: KeychainService = KeychainService(),
        userDefaults: UserDefaults = .standard,
        requestStore: CashuRequestStore = .shared,
        persistence: RememberedPeerPersistence? = nil
    ) {
        self.keychain = keychain
        self.userDefaults = userDefaults
        self.requestStore = requestStore

        let resolvedPersistence = persistence ?? FileRememberedPeerPersistence(fileURL: Self.defaultPeersFileURL())
        self.rememberedPeerStore = RememberedPeerStore(persistence: resolvedPersistence)
        self.rememberedPeers = rememberedPeerStore.currentPeers

        self.peersCancellable = rememberedPeerStore.peersPublisher
            .receive(on: DispatchQueue.main)
            .sink { [weak self] peers in
                self?.rememberedPeers = peers
            }

        self.btMonitor.onStateChange = { [weak self] state in
            Task { @MainActor [weak self] in
                self?.handleBluetoothMonitorUpdate(state)
            }
        }
    }

    func attach(walletManager: WalletManager) {
        self.walletManager = walletManager
        let mints = walletManager.mintList
        if observedMints !== mints {
            observedMints = mints
            observe(mints)
        }
        syncPrevalidationSnapshot()
        refreshIdentityMetadata()
    }

    /// Keeps the prevalidation snapshot current while the mint list changes.
    /// Observation tells of one change only, so each one starts the next watch
    /// before the list is read again.
    private func observe(_ mints: WalletMints) {
        withObservationTracking {
            _ = mints.all
        } onChange: { [weak self, weak mints] in
            Task { @MainActor in
                guard let self, let mints, self.observedMints === mints else { return }
                self.observe(mints)
                self.syncPrevalidationSnapshot()
            }
        }
    }

    var hasBleHardware: Bool {
        BitchatBluetoothAvailability.hasBleHardware
    }

    func bleAvailability() -> BitchatBleAvailability {
        BitchatBluetoothAvailability.evaluate(centralState: btMonitor.currentState)
    }

    func requestBluetoothAuthorization() {
        let availability = bleAvailability()
        if case .permissionRequired(let denied) = availability, denied {
            permissionDenied = true
            return
        }
        btMonitor.startIfNeeded()
    }

    func refreshIdentityMetadata() {
        guard let id = resolveIdentity() else { return }
        let nick = resolveNickname(for: id)
        localNickname = nick
        localShortFingerprint = id.shortFingerprint
    }

    func updateLocalNickname(_ nickname: String) {
        let id = resolveIdentity()
        let trimmed = String(nickname.trimmingCharacters(in: .whitespacesAndNewlines).prefix(32))
        if trimmed.isEmpty {
            userDefaults.removeObject(forKey: Self.nicknameDefaultsKey)
            let fallback = id?.defaultNickname ?? ""
            localNickname = fallback
            receiveSession?.updateNickname(fallback)
            sendSession?.updateNickname(fallback)
        } else {
            userDefaults.set(trimmed, forKey: Self.nicknameDefaultsKey)
            localNickname = trimmed
            receiveSession?.updateNickname(trimmed)
            sendSession?.updateNickname(trimmed)
        }
    }

    func renameRememberedPeer(noisePublicKeyHex: String, newLabel: String) {
        rememberedPeerStore.rename(noisePublicKeyHex: noisePublicKeyHex, newLabel: newLabel)
    }

    func forgetRememberedPeer(noisePublicKeyHex: String) {
        rememberedPeerStore.forget(noisePublicKeyHex: noisePublicKeyHex)
    }

    // MARK: - Receiver lifecycle (CashuRequestDetailView)

    func activateReceive(request: CashuRequest, settlementMint: String?) {
        guard let id = resolveIdentity() else {
            receiveState = BitchatReceiveState(
                phase: .unavailable,
                message: NearbyCopy.walletStarting
            )
            return
        }
        let nick = resolveNickname(for: id)
        localNickname = nick
        localShortFingerprint = id.shortFingerprint

        guard request.shouldOfferBitchatReceive else {
            deactivateReceive()
            return
        }

        pendingReceiveActivation = (request, settlementMint)

        switch bleAvailability() {
        case .hardwareUnavailable:
            stopReceiveSessionOnly()
            receiveState = BitchatReceiveState(
                phase: .unavailable,
                message: "Bluetooth LE isn't available on this device.",
                localNickname: nick,
                shortFingerprint: id.shortFingerprint
            )
            return
        case .permissionRequired(let denied):
            permissionDenied = denied
            stopReceiveSessionOnly()
            receiveState = BitchatReceiveState(
                phase: .permissionRequired,
                message: "Allow Bluetooth for Nearby.",
                localNickname: nick,
                shortFingerprint: id.shortFingerprint
            )
            return
        case .bluetoothOff:
            stopReceiveSessionOnly()
            receiveState = BitchatReceiveState(
                phase: .bluetoothOff,
                message: "Turn on Bluetooth for Nearby.",
                localNickname: nick,
                shortFingerprint: id.shortFingerprint
            )
            return
        case .ready:
            permissionDenied = false
            btMonitor.startIfNeeded()
        }

        let targetMint = settlementMint?.trimmingCharacters(in: .whitespacesAndNewlines)
            .trimmingCharacters(in: CharacterSet(charactersIn: "/"))
            .nonEmpty
            ?? request.mints.first?.trimmingCharacters(in: .whitespacesAndNewlines)
                .trimmingCharacters(in: CharacterSet(charactersIn: "/"))
                .nonEmpty

        guard let targetMint else {
            stopReceiveSessionOnly()
            receiveState = BitchatReceiveState(
                phase: .unavailable,
                message: "Add a mint to receive from people nearby.",
                localNickname: nick,
                shortFingerprint: id.shortFingerprint
            )
            return
        }

        activeReceiveContext = ReceiveRequestContext(request: request, settlementMint: targetMint)

        let bitchatCreq = PaymentRequestBuilder.buildBitchat(
            id: request.id,
            amount: request.amount.map { Int64($0) },
            unit: request.unit,
            mints: request.mints,
            description: request.memo,
            noisePublicKeyHex: id.noisePublicKeyHex,
            signingPublicKeyHex: id.signingPublicKeyHex
        )

        let session = ensureReceiveSession(for: id)
        syncPrevalidationSnapshot()
        session.start(
            requestId: request.id,
            encodedRequest: bitchatCreq,
            unit: request.unit,
            nickname: nick
        )
    }

    func deactivateReceive() {
        pendingReceiveActivation = nil
        activeReceiveContext = nil
        receiveSettlementHandler?.clearSnapshot()
        stopReceiveSessionOnly()
        let id = cachedIdentity
        receiveState = BitchatReceiveState(
            phase: .inactive,
            localNickname: id.map(resolveNickname(for:)) ?? "",
            shortFingerprint: id?.shortFingerprint ?? ""
        )
    }

    func clearReceiveResult() {
        receiveSession?.resetToBroadcasting()
    }

    /// The receiver's "They don't match": stops the payer's emoji check.
    func stopReceiveEmojiCheck() {
        receiveSession?.stopEmojiCheck()
    }

    private func ensureReceiveSession(for identity: BitchatIdentity) -> BitchatReceiveSession {
        if let existing = receiveSession, existing.identity.peerId == identity.peerId {
            return existing
        }
        stopReceiveSessionOnly()
        let handler = CoordinatorSettlementHandler(coordinator: self)
        receiveSettlementHandler = handler
        syncPrevalidationSnapshot()
        let session = BitchatReceiveSession(
            identity: identity,
            transport: CoreBluetoothMeshTransport(),
            settlementHandler: handler
        )
        receiveSession = session
        receiveStateCancellable = session.statePublisher
            .receive(on: DispatchQueue.main)
            .sink { [weak self] state in
                self?.receiveState = state
            }
        return session
    }

    private func stopReceiveSessionOnly() {
        receiveStateCancellable?.cancel()
        receiveStateCancellable = nil
        receiveSession?.stop()
        receiveSession = nil
        receiveSettlementHandler = nil
    }

    private func syncPrevalidationSnapshot() {
        guard let handler = receiveSettlementHandler else { return }
        guard let ctx = activeReceiveContext else {
            handler.clearSnapshot()
            return
        }
        let knownMints = Set(
            walletManager?.mints.map { BitchatReceiveTerms.normalizeMint($0.url) } ?? []
        )
        handler.updateSnapshot(
            request: ctx.request,
            settlementMint: ctx.settlementMint,
            knownMintURLs: knownMints
        )
    }

    private func settleInboundToken(
        requestId: String,
        rawToken: String,
        onStage: @escaping @Sendable (BitchatReceivePhase, String) -> Void
    ) async -> TokenSettlementResult {
        guard let ctx = activeReceiveContext else {
            return .rejected(message: "No active payment request.", reason: .requestInactive)
        }
        guard ctx.request.id == requestId else {
            return .rejected(message: "Payment request no longer matches.", reason: .requestInactive)
        }
        guard let walletManager else {
            return .rejected(message: "Wallet is not ready.", reason: .notClaimed)
        }

        onStage(.validating, "Checking payment")
        let tokenString = TokenParser.normalizedToken(from: rawToken) ?? rawToken.trimmingCharacters(in: .whitespacesAndNewlines)

        let decodedToken: Token
        do {
            decodedToken = try Token.decode(encodedToken: tokenString)
        } catch {
            let msg = error.userFacingWalletMessage
            return .rejected(
                message: msg.isEmpty ? "The payment could not be received." : msg,
                reason: .invalidToken
            )
        }

        do {
            let sourceMint = BitchatReceiveTerms.normalizeMint(try decodedToken.mintUrl().url)
            let unit = decodedToken.unit().map(PaymentRequestDecoder.unitDescription) ?? "sat"
            let grossAmount = try decodedToken.value().value

            let route: NearbySettlementRoute
            do {
                route = try BitchatReceiveTerms.validate(
                    request: ctx.request,
                    sourceMint: sourceMint,
                    tokenUnit: unit,
                    grossAmount: grossAmount,
                    settlementMint: ctx.settlementMint,
                    requireKnownForeignMint: true,
                    isMintKnown: { walletManager.isMintKnown(url: $0) }
                )
            } catch {
                return .rejected(
                    message: error.localizedDescription,
                    reason: .termsNotMet
                )
            }

            let amountReceived: UInt64
            let transactionId: String?
            let settledMint: String
            if route == .direct {
                onStage(.redeeming, "Securing ecash")
                let settled = try await walletManager.receiveNearbyDirectToken(tokenString: tokenString)
                amountReceived = settled.amountReceived
                transactionId = settled.transactionId
                settledMint = sourceMint
            } else {
                onStage(.converting, "Moving payment to your default mint")
                let settled = try await walletManager.settleForeignNearbyToken(
                    tokenString: tokenString,
                    settlementMintURL: ctx.settlementMint
                )
                amountReceived = settled.amountReceived
                transactionId = settled.transactionId
                settledMint = settled.settlementMintURL
            }

            guard amountReceived > 0 else {
                return .rejected(message: "The payment was not credited.", reason: .notClaimed)
            }

            if let txId = transactionId {
                requestStore.attachPayment(
                    requestId: ctx.request.id,
                    transactionId: txId,
                    amount: amountReceived,
                    mintUrl: settledMint
                )
            }

            return .accepted(
                amountReceived: Int64(amountReceived),
                unit: unit,
                sourceMint: sourceMint,
                settlementMint: settledMint,
                transactionId: transactionId
            )
        } catch {
            let msg = error.userFacingWalletMessage
            return .rejected(
                message: msg.isEmpty ? "The payment could not be received." : msg,
                reason: .notClaimed
            )
        }
    }

    // MARK: - Sender lifecycle (NearbyPaySheet)

    func startScanning() {
        guard let id = resolveIdentity() else {
            sendState = BitchatSendState(
                phase: .unavailable,
                error: NearbyCopy.walletStarting
            )
            return
        }
        let nick = resolveNickname(for: id)
        localNickname = nick
        localShortFingerprint = id.shortFingerprint

        pendingSendActivation = true

        switch bleAvailability() {
        case .hardwareUnavailable:
            stopSendSessionOnly()
            sendState = BitchatSendState(
                phase: .unavailable,
                localNickname: nick,
                error: "Bluetooth LE isn't available on this device."
            )
            return
        case .permissionRequired(let denied):
            permissionDenied = denied
            stopSendSessionOnly()
            sendState = BitchatSendState(
                phase: .permissionRequired,
                localNickname: nick,
                error: "Allow Bluetooth to find people nearby."
            )
            return
        case .bluetoothOff:
            stopSendSessionOnly()
            sendState = BitchatSendState(
                phase: .bluetoothOff,
                localNickname: nick,
                error: "Turn it on to find people nearby."
            )
            return
        case .ready:
            permissionDenied = false
            btMonitor.startIfNeeded()
        }

        let session = ensureSendSession(for: id)
        session.startScanning(nickname: nick)
    }

    func selectReceiver(requestId: String) {
        sendSession?.selectReceiver(requestId: requestId)
    }

    func returnToNearbyList() {
        sendSession?.returnToNearbyList()
    }

    /// The payer's "They match": remembers the receiver and moves on to paying.
    func confirmEmojiMatch() {
        sendSession?.confirmEmojiMatch()
    }

    /// The payer's "They don't match": nothing is saved or sent.
    func stopEmojiCheck() {
        sendSession?.stopEmojiCheck()
    }

    func stopScanning() {
        pendingSendActivation = false
        stopSendSessionOnly()
        let id = cachedIdentity
        sendState = BitchatSendState(
            phase: .idle,
            localNickname: id.map(resolveNickname(for:)) ?? ""
        )
    }

    func submitSend(amountSats: UInt64, mintUrl: String) {
        guard !isSending else { return }
        isSending = true
        Task { @MainActor [weak self] in
            guard let self else { return }
            defer { self.isSending = false }
            await self.confirmAndSend(
                amountSats: amountSats,
                mintUrl: mintUrl
            )
        }
    }

    private func confirmAndSend(
        amountSats: UInt64,
        mintUrl: String
    ) async {
        guard let session = sendSession else {
            sendState.phase = .failure
            sendState.error = "The connection to the other phone closed."
            return
        }
        guard let offer = session.currentState.confirmedOffer else {
            session.markSendFailed(reason: "No authenticated receiver selected.")
            return
        }
        guard let walletManager else {
            session.markSendFailed(reason: "Wallet is not ready.")
            return
        }
        guard amountSats > 0 else {
            session.markSendFailed(reason: "Enter an amount greater than 0.")
            return
        }
        guard offer.unit.caseInsensitiveCompare("sat") == .orderedSame else {
            session.markSendFailed(reason: "Cashu Wallet can only pay sat-denominated Cashu Requests.")
            return
        }

        defer {
            let finalState = session.currentState
            if finalState.phase == .sending || finalState.phase == .waitingReceipt {
                session.markSendFailed(reason: "The payment could not be sent.")
            }
            if sendSession === session {
                sendState = session.currentState
            }
        }

        var reclaimFinalized = false
        do {
            _ = try await walletManager.sendTokens(
                amount: amountSats,
                mintUrl: mintUrl,
                unit: "sat",
                contactless: ContactlessSendCallbacks(
                    approve: { _ in },
                    deliver: { token in
                        let acceptedOrInFlight = try await session.deliverToken(
                            token: token,
                            amount: Int64(amountSats),
                            unit: offer.unit,
                            mintUrl: mintUrl,
                            deferRejection: true
                        )
                        if !acceptedOrInFlight {
                            throw BitchatSendSessionError.sessionError(
                                session.currentState.error ?? "Receiver rejected the payment."
                            )
                        }
                    },
                    onReclaimOutcome: { outcome in
                        reclaimFinalized = true
                        let mapped: DeliveryReclaimOutcome
                        switch outcome {
                        case .reclaimed: mapped = .reclaimed
                        case .alreadyClaimed: mapped = .alreadyClaimed
                        case .unconfirmed: mapped = .unconfirmed
                        }
                        session.finalizeRejectedDelivery(outcome: mapped)
                    }
                )
            )
        } catch {
            if !reclaimFinalized {
                let msg = error.userFacingWalletMessage.isEmpty
                    ? (error.localizedDescription.isEmpty ? "The payment could not be sent." : error.localizedDescription)
                    : error.userFacingWalletMessage
                session.markSendFailed(reason: msg)
                if sendState.phase != .success && sendState.phase != .failure {
                    sendState.phase = .failure
                    sendState.error = msg
                }
            }
        }
    }

    private func ensureSendSession(for identity: BitchatIdentity) -> BitchatSendSession {
        if let existing = sendSession, existing.identity.peerId == identity.peerId {
            return existing
        }
        stopSendSessionOnly()
        let session = BitchatSendSession(
            identity: identity,
            transport: CoreBluetoothMeshTransport(),
            rememberedPeers: rememberedPeerStore
        )
        sendSession = session
        sendStateCancellable = session.statePublisher
            .receive(on: DispatchQueue.main)
            .sink { [weak self] state in
                self?.sendState = state
            }
        return session
    }

    private func stopSendSessionOnly() {
        sendStateCancellable?.cancel()
        sendStateCancellable = nil
        sendSession?.stop()
        sendSession = nil
    }

    // MARK: - Bluetooth state transitions

    private func handleBluetoothMonitorUpdate(_ state: CBManagerState) {
        switch state {
        case .unauthorized:
            permissionDenied = true
        case .poweredOn:
            permissionDenied = false
            if pendingSendActivation && (sendState.phase == .permissionRequired || sendState.phase == .bluetoothOff) {
                startScanning()
            }
            if let pending = pendingReceiveActivation,
               (receiveState.phase == .permissionRequired || receiveState.phase == .bluetoothOff) {
                activateReceive(request: pending.request, settlementMint: pending.settlementMint)
            }
        case .poweredOff:
            if pendingSendActivation && (sendState.phase == .permissionRequired || sendState.phase == .scanning || sendState.phase == .handshaking || sendState.phase == .verifying) {
                startScanning()
            }
            if let pending = pendingReceiveActivation,
               (receiveState.phase == .permissionRequired || receiveState.phase == .broadcasting || receiveState.phase == .verifying || receiveState.phase == .connected) {
                activateReceive(request: pending.request, settlementMint: pending.settlementMint)
            }
        case .unsupported:
            if pendingSendActivation { startScanning() }
            if let pending = pendingReceiveActivation {
                activateReceive(request: pending.request, settlementMint: pending.settlementMint)
            }
        default:
            break
        }
    }

    // MARK: - Identity & storage

    private func resolveIdentity() -> BitchatIdentity? {
        guard let mnemonic = (try? keychain.loadMnemonic())?.trimmingCharacters(in: .whitespacesAndNewlines),
              !mnemonic.isEmpty
        else {
            cachedMnemonicDigest = nil
            cachedIdentity?.destroy()
            cachedIdentity = nil
            return nil
        }

        let digest = Data(SHA256.hash(data: Data(mnemonic.utf8)))
        if let existingDigest = cachedMnemonicDigest, existingDigest == digest, let existing = cachedIdentity {
            return existing
        }

        guard let derived = try? BitchatIdentity.fromMnemonic(mnemonic) else { return nil }
        cachedIdentity?.destroy()
        cachedMnemonicDigest = digest
        cachedIdentity = derived
        return derived
    }

    private func resolveNickname(for identity: BitchatIdentity) -> String {
        if let saved = userDefaults.string(forKey: Self.nicknameDefaultsKey)?
            .trimmingCharacters(in: .whitespacesAndNewlines),
           !saved.isEmpty {
            return saved
        }
        return identity.defaultNickname
    }

    private static func defaultPeersFileURL() -> URL {
        let base = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask).first
            ?? FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0]
        return base.appendingPathComponent(rememberedPeersFilename)
    }

    // MARK: - Settlement bridge

    private final class CoordinatorSettlementHandler: BitchatTokenSettlementHandler, @unchecked Sendable {
        private struct PrevalidationSnapshot {
            let request: CashuRequest
            let settlementMint: String
            let knownMintURLs: Set<String>
        }

        private weak var coordinator: BitchatPaymentCoordinator?
        private let lock = NSLock()
        private var snapshot: PrevalidationSnapshot?

        init(coordinator: BitchatPaymentCoordinator) {
            self.coordinator = coordinator
        }

        func updateSnapshot(request: CashuRequest, settlementMint: String, knownMintURLs: Set<String>) {
            lock.withLock {
                snapshot = PrevalidationSnapshot(
                    request: request,
                    settlementMint: settlementMint,
                    knownMintURLs: knownMintURLs
                )
            }
        }

        func clearSnapshot() {
            lock.withLock { snapshot = nil }
        }

        func isPlausibleToken(_ token: String) -> Bool {
            let extracted = TokenParser.normalizedToken(from: token) ?? token.trimmingCharacters(in: .whitespacesAndNewlines)
            return (try? Token.decode(encodedToken: extracted)) != nil
        }

        func prevalidateToken(requestId: String, token: String) -> PaymentReceiptReason? {
            guard let snap = lock.withLock({ snapshot }), snap.request.id == requestId else {
                return .requestInactive
            }
            let extracted = TokenParser.normalizedToken(from: token) ?? token.trimmingCharacters(in: .whitespacesAndNewlines)
            guard let decoded = try? Token.decode(encodedToken: extracted) else {
                return .invalidToken
            }
            guard let rawMint = try? decoded.mintUrl().url,
                  let gross = try? decoded.value().value
            else {
                return .invalidToken
            }
            let sourceMint = BitchatReceiveTerms.normalizeMint(rawMint)
            let unit = decoded.unit().map(PaymentRequestDecoder.unitDescription) ?? "sat"
            do {
                _ = try BitchatReceiveTerms.validate(
                    request: snap.request,
                    sourceMint: sourceMint,
                    tokenUnit: unit,
                    grossAmount: gross,
                    settlementMint: snap.settlementMint,
                    requireKnownForeignMint: true,
                    isMintKnown: { snap.knownMintURLs.contains(BitchatReceiveTerms.normalizeMint($0)) }
                )
                return nil
            } catch {
                return .termsNotMet
            }
        }

        func settleToken(
            requestId: String,
            token: String,
            onStage: @escaping @Sendable (BitchatReceivePhase, String) -> Void
        ) async -> TokenSettlementResult {
            guard let coordinator else {
                return .rejected(message: "Wallet is not ready.", reason: .notClaimed)
            }
            return await coordinator.settleInboundToken(requestId: requestId, rawToken: token, onStage: onStage)
        }
    }
}

private extension String {
    var nonEmpty: String? {
        isEmpty ? nil : self
    }
}
