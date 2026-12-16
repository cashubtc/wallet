import Foundation
import SwiftUI
import Cdk

struct NPCPaymentReceipt: Equatable {
    let quoteID: String
    let address: String
    let amount: UInt64
    let paidAt: UInt64?

    @MainActor
    func belongsToReceiveSession(_ session: NPCReceiveSession) -> Bool {
        guard amount > 0, address == session.address, let prior = session.priorPaidQuoteIDs else { return false }
        return !prior.contains(quoteID)
    }
}

/// Capture asynchronously on the first check while the QR is already visible;
/// keep the baseline when the sheet resumes.
@MainActor
final class NPCReceiveSession: ObservableObject {
    let address: String
    @Published private(set) var priorPaidQuoteIDs: Set<String>?

    init(address: String) { self.address = address }

    func prepare(paidQuoteIDs: Set<String>) {
        guard priorPaidQuoteIDs == nil else { return }
        priorPaidQuoteIDs = paidQuoteIDs
    }
}

struct NPCPaymentClaim: Equatable {
    enum Phase { case claiming, failed }
    let receipt: NPCPaymentReceipt
    var phase: Phase
}

/// Service for NPubCash integration using CDK NpubCashClient
/// Provides Lightning address functionality via Nostr identity
@MainActor
class NPCService: ObservableObject {
    static let shared: NPCService = {
        #if DEBUG
        if IntegrationTestConfig.shouldUseDeterministicUIRuntime {
            return NPCService(makeClient: { _, _ in UITestNPCClient() })
        }
        #endif
        return NPCService()
    }()
    
    // MARK: - Settings (persisted)
    
    @Published var isEnabled: Bool {
        didSet {
            guard !suppressSettingsSideEffects, isEnabled != oldValue else { return }
            settingsStore.npcEnabled = isEnabled
            if isEnabled {
                Task { await connect() }
            } else {
                disconnect()
            }
        }
    }
    
    @Published var automaticClaim: Bool {
        didSet { settingsStore.npcAutomaticClaim = automaticClaim }
    }
    
    @Published var selectedMintUrl: String? {
        didSet {
            settingsStore.npcSelectedMint = selectedMintUrl
        }
    }
    
    @Published var lastCheck: Date? {
        didSet {
            settingsStore.npcLastCheck = lastCheck
        }
    }
    
    // MARK: - State
    
    @Published var lightningAddress: String = ""
    @Published var configuredMintUrl: String = ""
    @Published var isLoading: Bool = false
    @Published private(set) var isChangingMint: Bool = false
    @Published var isConnected: Bool = false
    @Published var errorMessage: String?
    @Published private(set) var paymentClaims: [String: NPCPaymentClaim] = [:]
    
    /// Whether the service has been initialized with keys
    var isInitialized: Bool {
        return nostrSecretKey != nil && nostrPubkey != nil
    }
    
    // MARK: - Configuration
    
    let baseURL = "https://npubx.cash"
    var domain: String { 
        URL(string: baseURL)?.host ?? "npub.cash" 
    }
    
    // MARK: - Private
    
    private var client: (any NpubCashClientProtocol)?
    private var suppressSettingsSideEffects = false
    private var connectionTask: Task<[NpubCashQuote]?, Never>?
    private var mintChangeGeneration: UInt64 = 0
    private(set) var sessionID = UUID()
    private let makeClient: (String, String) throws -> any NpubCashClientProtocol
    private var nostrSecretKey: String?
    private var nostrPubkey: String?
    private var refreshTimer: Timer?
    @Published private(set) var paymentCheckInProgress = false
    private let settingsStore: SettingsStore
    private let refreshInterval: TimeInterval
    private let receiveRefreshInterval: TimeInterval
    private var receiveSessions: [UUID: NPCReceiveSession] = [:]
    private var observedPaidQuoteIDs: Set<String> = []
    private var shouldCheckIncomingInvoices: Bool {
        settingsStore.checkIncomingInvoices
    }
    private var shouldPeriodicallyCheckIncomingInvoices: Bool {
        settingsStore.periodicallyCheckIncomingInvoices
    }
    
    // MARK: - Initialization
    
    init(
        settingsStore: SettingsStore = .shared,
        refreshInterval: TimeInterval = 120,
        receiveRefreshInterval: TimeInterval = 2,
        makeClient: @escaping (String, String) throws -> any NpubCashClientProtocol = {
            try NpubCashClient(baseUrl: $0, nostrSecretKey: $1)
        }
    ) {
        self.settingsStore = settingsStore
        self.refreshInterval = refreshInterval
        self.receiveRefreshInterval = receiveRefreshInterval
        self.makeClient = makeClient
        self.isEnabled = settingsStore.npcEnabled
        self.automaticClaim = settingsStore.npcAutomaticClaim
        self.selectedMintUrl = settingsStore.npcSelectedMint
        self.lastCheck = settingsStore.npcLastCheck
    }
    
    /// Initialize connection on app startup if enabled
    /// Should be called after wallet seed is available
    func initializeIfEnabled() async {
        guard isEnabled, isInitialized else {
            stopBackgroundRefresh()
            return
        }
        let connectedWithQuotes = await connectReturningInitialQuotes() != nil
        if !connectedWithQuotes {
            applyPollingPreferences()
        }
    }

    func reloadWalletScopedData() {
        suppressSettingsSideEffects = true
        defer { suppressSettingsSideEffects = false }
        isEnabled = settingsStore.npcEnabled
        automaticClaim = settingsStore.npcAutomaticClaim
        selectedMintUrl = settingsStore.npcSelectedMint
        lastCheck = settingsStore.npcLastCheck
    }

    // MARK: - Key Derivation
    
    /// Initialize with wallet seed
    func initializeWithSeed(_ seed: Data) throws {
        // Derive Nostr secret key from wallet seed using CDK function
        let derivedSecretKey = try npubcashDeriveSecretKeyFromSeed(seed: seed)
        try initializeWithDerivedSecretKey(derivedSecretKey)
    }

    /// Initialize using an already-derived NIP-06 secret key hex to avoid
    /// running `npubcashDeriveSecretKeyFromSeed` twice at launch.
    func initializeWithDerivedSecretKey(_ derivedSecretKey: String) throws {
        let derivedPubkey = try npubcashGetPubkey(nostrSecretKey: derivedSecretKey)
        
        // Convert hex pubkey to bech32 npub format for Lightning address
        let npub = try hexToNpub(derivedPubkey)
        
        if nostrSecretKey != derivedSecretKey {
            disconnect()
            configuredMintUrl = ""
        }
        nostrSecretKey = derivedSecretKey
        nostrPubkey = derivedPubkey
        lightningAddress = "\(npub)@\(domain)"
        
        // Restored settings do not invoke isEnabled.didSet. Start only after
        // keys exist, without blocking local wallet startup on the network.
        if isEnabled {
            Task { await initializeIfEnabled() }
        }
    }
    
    /// Get the npub (bech32 public key) for display
    func getNpub() -> String? {
        guard let hexPubkey = nostrPubkey else { return nil }
        return try? hexToNpub(hexPubkey)
    }

    /// The compressed public key used when minting NPubCash locked quotes.
    var p2pkPublicKey: String? {
        guard let nostrPubkey, nostrPubkey.count == 64 else { return nil }
        return "02\(nostrPubkey)"
    }
    
    /// Convert hex public key to bech32 npub format
    private func hexToNpub(_ hexPubkey: String) throws -> String {
        guard let data = Data(hexString: hexPubkey) else { throw NPCError.invalidResponse }
        return try Bech32.encode(hrp: "npub", data: data)
    }
    
    // MARK: - Connection
    
    /// Share one attempt across startup, foreground, settings, and payment checks.
    func connect() async {
        _ = await connectReturningInitialQuotes()
    }

    private func connectReturningInitialQuotes() async -> [NpubCashQuote]? {
        guard isEnabled, let secretKey = nostrSecretKey else { return nil }
        if isConnected, client != nil { return nil }
        if let connectionTask {
            return await connectionTask.value
        }

        let session = sessionID
        isLoading = true
        errorMessage = nil
        let task = Task { await establishConnection(secretKey: secretKey, session: session) }
        connectionTask = task
        return await task.value
    }

    private func establishConnection(secretKey: String, session: UUID) async -> [NpubCashQuote]? {
        defer {
            if sessionID == session {
                connectionTask = nil
                isLoading = false
            }
        }
        guard isCurrentSession(session), !Task.isCancelled else { return nil }
        do {
            let connectedClient = try makeClient(baseURL, secretKey)
            let quotes = try await connectedClient.getQuotes(since: nil)
            guard isCurrentSession(session), !Task.isCancelled else { return nil }

            var configured = quotes.compactMap(\.mintUrl).first ?? ""
            if let selected = selectedMintUrl {
                do {
                    let response = try await connectedClient.setMintUrl(mintUrl: selected)
                    if !response.error, let confirmed = response.mintUrl {
                        configured = confirmed
                    }
                } catch {
                    // A mint reconciliation failure does not invalidate authentication.
                    print("NPC: mint reconciliation failed: \(error)")
                }
            }
            guard isCurrentSession(session), !Task.isCancelled else { return nil }
            client = connectedClient
            configuredMintUrl = configured
            isConnected = true
            errorMessage = nil
            // Reuse the connection snapshot for startup checks when no check is already awaiting us.
            startBackgroundRefresh(runInitialCheck: !paymentCheckInProgress, initialQuotes: quotes)
            return quotes
        } catch {
            guard isCurrentSession(session), !Task.isCancelled else { return nil }
            client = nil
            isConnected = false
            errorMessage = ActionErrorMessages.message(for: error, context: .lightningConnection)
            // Keep periodic recovery available after a failed initial attempt.
            startBackgroundRefresh(runInitialCheck: false)
            return nil
        }
    }

    private func isCurrentSession(_ session: UUID) -> Bool {
        isEnabled && sessionID == session
    }

    /// Disconnect and stop background refresh
    func disconnect() {
        sessionID = UUID()
        mintChangeGeneration &+= 1
        receiveSessions.removeAll()
        observedPaidQuoteIDs.removeAll()
        paymentClaims.removeAll()
        connectionTask?.cancel()
        connectionTask = nil
        isLoading = false
        isChangingMint = false
        paymentCheckInProgress = false
        stopBackgroundRefresh()
        isConnected = false
        client = nil
        // A stale error must not outlive the session it came from — Android
        // clears it on disable, and the status dot reads it as red forever.
        errorMessage = nil
    }
    
    // MARK: - API Methods
    
    /// Change configured mint on NpubCash server.
    /// Local selection is only persisted once the server confirms the change,
    /// otherwise incoming payments keep landing on the server's default mint.
    func changeMint(to mintUrl: String) async throws {
        let session = sessionID
        mintChangeGeneration &+= 1
        let generation = mintChangeGeneration
        isChangingMint = true
        errorMessage = nil
        defer {
            if sessionID == session, mintChangeGeneration == generation {
                isChangingMint = false
            }
        }
        await connect()
        guard isCurrentSession(session) else { throw CancellationError() }
        guard let client, isConnected else { throw NPCError.notConnected }

        let response = try await client.setMintUrl(mintUrl: mintUrl)
        guard isCurrentSession(session) else { throw CancellationError() }

        if response.error {
            throw NPCError.apiError("Failed to change mint")
        }

        let confirmed = response.mintUrl ?? mintUrl
        configuredMintUrl = confirmed
        selectedMintUrl = confirmed
        errorMessage = nil
    }
    
    /// Get quotes from NpubCash
    func getQuotes(since: UInt64? = nil) async throws -> [NpubCashQuote] {
        guard let client = client else {
            throw NPCError.notConnected
        }
        
        return try await client.getQuotes(since: since)
    }
    
    /// Check for new payments and claim them
    func checkAndClaimPayments() async {
        await checkAndClaimPayments(prefetchedQuotes: nil)
    }

    private func checkAndClaimPayments(prefetchedQuotes: [NpubCashQuote]?) async {
        guard isEnabled, shouldCheckIncomingInvoices else { return }
        guard !paymentCheckInProgress else { return }

        let session = sessionID
        paymentCheckInProgress = true
        defer {
            if sessionID == session { paymentCheckInProgress = false }
        }

        let initialQuotes: [NpubCashQuote]?
        if let prefetchedQuotes {
            initialQuotes = prefetchedQuotes
        } else if !isConnected || client == nil {
            initialQuotes = await connectReturningInitialQuotes()
        } else {
            initialQuotes = nil
        }

        guard isCurrentSession(session), isConnected, client != nil else { return }
        
        do {
            let quotes: [NpubCashQuote]
            if let initialQuotes {
                quotes = initialQuotes
            } else {
                quotes = try await getQuotes(since: nil)
            }
            guard isCurrentSession(session), !Task.isCancelled else { return }
            lastCheck = Date()
            errorMessage = nil
            
            observedPaidQuoteIDs.formUnion(quotes.filter { $0.isPaid || $0.state?.uppercased() == "ISSUED" }.map(\.id))
            // Initialize receivers before starting claims for previously paid invoices.
            for receiver in receiveSessions.values { receiver.prepare(paidQuoteIDs: observedPaidQuoteIDs) }

            // Process paid quotes
            let paidQuotes = quotes
                .filter { $0.isPaid }
                .sorted {
                    ($0.paidAt ?? $0.createdAt) < ($1.paidAt ?? $1.createdAt)
                }
            
            for quote in paidQuotes {
                guard isCurrentSession(session), !Task.isCancelled else { return }
                if automaticClaim {
                    await claimQuote(quote)
                } else {
                    // Notify user about pending payment
                    await notifyPendingPayment(quote)
                }
            }
            
        } catch {
            guard isCurrentSession(session), !Task.isCancelled else { return }
            isConnected = false
            client = nil
            errorMessage = ActionErrorMessages.message(for: error, context: .lightningPayments)
            print("Failed to check NPC payments: \(error)")
        }
    }
    
    /// Claim a specific quote by minting the tokens
    private func claimQuote(_ quote: NpubCashQuote) async {
        // Convert to MintQuote using CDK helper and notify WalletManager
        let mintQuote = npubcashQuoteToMintQuote(quote: quote)

        var userInfo: [String: Any] = [
            "mintQuote": mintQuote,
            "npcQuote": quote,
            "sessionID": sessionID,
            "address": lightningAddress
        ]

        if quote.locked == true, let p2pkPublicKey {
            userInfo["spendingConditions"] = SpendingConditions.p2pk(
                pubkey: p2pkPublicKey,
                conditions: nil
            )
        }
        
        NotificationCenter.default.post(
            name: .npcQuoteReceived,
            object: nil,
            userInfo: userInfo
        )
    }
    
    /// Notify about pending payment (when auto-claim is disabled)
    private func notifyPendingPayment(_ quote: NpubCashQuote) async {
        NotificationCenter.default.post(
            name: .npcPaymentPending,
            object: nil,
            userInfo: [
                "amount": quote.amount,
                "quoteId": quote.id,
                "receipt": NPCPaymentReceipt(quoteID: quote.id, address: lightningAddress,
                                             amount: quote.amount, paidAt: quote.paidAt)
            ]
        )
    }
    
    // MARK: - Background Refresh

    /// Owned by the visible address sheet. Cancellation stops focused checks;
    /// the app-lifetime wallet operation still finishes an already-started claim.
    func monitorPayments(_ receiveSession: NPCReceiveSession) async {
        let address = receiveSession.address
        guard isEnabled, isInitialized, lightningAddress == address else { return }
        let session = sessionID
        let receiver = UUID()
        receiveSessions[receiver] = receiveSession
        defer { receiveSessions.removeValue(forKey: receiver) }
        while !Task.isCancelled, isCurrentSession(session), lightningAddress == address {
            await checkAndClaimPayments()
            do {
                try await Task.sleep(for: .seconds(receiveRefreshInterval))
            } catch { return }
        }
    }

    // Claim outcomes are separate from quote-fetch errors: a successful poll
    // must not clear a failure to credit an already-paid invoice.
    func updatePaymentClaim(_ receipt: NPCPaymentReceipt, phase: NPCPaymentClaim.Phase, session: UUID) {
        guard isCurrentSession(session), receipt.address == lightningAddress else { return }
        // Keep the recovery message stable during automatic background retries.
        if phase == .claiming, paymentClaims[receipt.quoteID]?.phase == .failed { return }
        paymentClaims[receipt.quoteID] = NPCPaymentClaim(receipt: receipt, phase: phase)
    }

    func finishPaymentClaim(quoteID: String, session: UUID) {
        guard isCurrentSession(session) else { return }
        paymentClaims.removeValue(forKey: quoteID)
    }

    func retryPayments() async {
        guard !paymentCheckInProgress else { return }
        paymentClaims = paymentClaims.filter { $0.value.phase != .failed }
        await checkAndClaimPayments()
    }

    /// Publish only after issuance, balance refresh, and history refresh succeed.
    /// Returns whether the address sheet owns the confirmation haptic.
    @discardableResult
    func publishReceivedPayment(_ receipt: NPCPaymentReceipt) -> Bool {
        guard isEnabled, receipt.address == lightningAddress, receipt.amount > 0 else { return false }
        let inFlow = receiveSessions.values.contains {
            receipt.belongsToReceiveSession($0)
        }
        NotificationCenter.default.post(name: .npcPaymentReceived, object: self,
                                        userInfo: ["receipt": receipt])
        return inFlow
    }
    
    func startBackgroundRefresh(runInitialCheck: Bool = true, initialQuotes: [NpubCashQuote]? = nil) {
        stopBackgroundRefresh()

        guard isEnabled, isInitialized, shouldCheckIncomingInvoices else { return }

        // A failed connection waits for the timer; do not immediately recurse.
        if runInitialCheck && isConnected {
            Task { await checkAndClaimPayments(prefetchedQuotes: initialQuotes) }
        }

        guard shouldPeriodicallyCheckIncomingInvoices else { return }

        // Setup timer
        refreshTimer = Timer.scheduledTimer(withTimeInterval: refreshInterval, repeats: true) { [weak self] _ in
            Task { @MainActor [weak self] in
                await self?.checkAndClaimPayments()
            }
        }
    }
    
    func stopBackgroundRefresh() {
        refreshTimer?.invalidate()
        refreshTimer = nil
    }

    func applyPollingPreferences() {
        guard isEnabled, isInitialized else {
            stopBackgroundRefresh()
            return
        }
        startBackgroundRefresh()
    }

    func resetForWalletBoundary() {
        stopBackgroundRefresh()
        disconnect()
        nostrSecretKey = nil
        nostrPubkey = nil
        client = nil
        lightningAddress = ""
        configuredMintUrl = ""
        errorMessage = nil
        isLoading = false
        paymentCheckInProgress = false
        selectedMintUrl = nil
        lastCheck = nil
        automaticClaim = true
        isEnabled = false
    }

    deinit {
        refreshTimer?.invalidate()
    }
}

// MARK: - Error Types

enum NPCError: LocalizedError {
    case invalidResponse
    case apiError(String)
    case notConnected
    
    var errorDescription: String? {
        switch self {
        case .invalidResponse:
            return "Invalid response from server"
        case .apiError(let message):
            return message
        case .notConnected:
            return "Not connected to npub.cash"
        }
    }
}

// MARK: - Notification Names

extension Notification.Name {
    static let npcQuoteReceived = Notification.Name("npcQuoteReceived")
    static let npcPaymentPending = Notification.Name("npcPaymentPending")
    static let npcPaymentReceived = Notification.Name("npcPaymentReceived")
}

private extension NpubCashQuote {
    var isPaid: Bool {
        state?.caseInsensitiveCompare("PAID") == .orderedSame
    }
}

/// Retry orchestration with injectable boundaries; identity derivation stays in NPCService.
@MainActor
enum LightningAddressSetupRecovery {
    static func retry(
        isRuntimeReady: () -> Bool,
        initializeRuntime: () async -> Void,
        isAddressInitialized: () -> Bool,
        loadSeed: () throws -> Data,
        initializeAddress: (Data) throws -> Void
    ) async throws {
        if !isRuntimeReady() { await initializeRuntime() }
        guard isRuntimeReady() else { throw WalletError.notInitialized }
        guard !isAddressInitialized() else { return }
        try initializeAddress(loadSeed())
    }
}
