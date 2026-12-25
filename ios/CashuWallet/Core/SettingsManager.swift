import SwiftUI

// MARK: - Settings Manager

@MainActor
class SettingsManager: ObservableObject {
    static let shared = SettingsManager()
    private let settingsStore: SettingsStore
    private var suppressPaymentRequestSideEffects = false
    
    /// USD and EUR first, then alphabetical. Every code here must be one the
    /// price source (Coinbase's spot price endpoint) answers.
    static let supportedFiatCurrencies: [String] = [
        "USD", "EUR", "AED", "ARS", "AUD", "BRL", "CAD", "CHF", "CLP", "CNY",
        "COP", "CZK", "DKK", "EGP", "GBP", "HKD", "HUF", "IDR", "ILS", "INR",
        "JPY", "KES", "KRW", "MXN", "MYR", "NGN", "NZD", "NOK", "PEN", "PHP",
        "PKR", "PLN", "RON", "RUB", "SAR", "SEK", "SGD", "THB", "TRY", "TWD",
        "UAH", "VND", "ZAR"
    ]

    static let defaultNostrRelays: [String] = [
        "wss://relay.damus.io",
        "wss://nos.lol",
        "wss://relay.primal.net"
    ]

    // MARK: - Published Settings
    
    @Published var useBitcoinSymbol: Bool {
        didSet { settingsStore.useBitcoinSymbol = useBitcoinSymbol }
    }
    
    @Published var showFiatBalance: Bool {
        didSet { 
            settingsStore.showFiatBalance = showFiatBalance
            guard showFiatBalance != oldValue else { return }
            // Enable/disable price service based on this setting
            PriceService.shared.isEnabled = showFiatBalance
        }
    }

    @Published var bitcoinPriceCurrency: String {
        didSet {
            settingsStore.bitcoinPriceCurrency = bitcoinPriceCurrency
            guard bitcoinPriceCurrency != oldValue else { return }
            PriceService.shared.currencyCode = bitcoinPriceCurrency
        }
    }

    @Published var checkSentTokens: Bool {
        didSet {
            settingsStore.checkSentTokens = checkSentTokens
        }
    }

    @Published var useWebsockets: Bool {
        didSet {
            settingsStore.useWebsockets = useWebsockets
        }
    }

    @Published var showP2PKButtonInDrawer: Bool {
        didSet {
            settingsStore.showP2PKButtonInDrawer = showP2PKButtonInDrawer
        }
    }

    @Published var checkIncomingInvoices: Bool {
        didSet {
            settingsStore.checkIncomingInvoices = checkIncomingInvoices
            NPCService.shared.applyPollingPreferences()
        }
    }

    @Published var periodicallyCheckIncomingInvoices: Bool {
        didSet {
            settingsStore.periodicallyCheckIncomingInvoices = periodicallyCheckIncomingInvoices
            NPCService.shared.applyPollingPreferences()
        }
    }

    /// Master switch for the NUT-18 Cashu Request listener (incoming ecash over
    /// Nostr). Off tears the relay subscription down entirely.
    @Published var enablePaymentRequests: Bool {
        didSet {
            settingsStore.enablePaymentRequests = enablePaymentRequests
            guard !suppressPaymentRequestSideEffects else { return }
            guard enablePaymentRequests != oldValue else { return }
            if enablePaymentRequests {
                CashuRequestListener.shared.requestStart()
            } else {
                CashuRequestListener.shared.requestStop()
            }
        }
    }

    /// Whether incoming Cashu Request payments are redeemed without asking.
    /// Off routes each payment through the approval queue (receive screen)
    /// instead — nothing is dropped, every payment just needs a tap.
    @Published var receivePaymentRequestsAutomatically: Bool {
        didSet {
            settingsStore.receivePaymentRequestsAutomatically = receivePaymentRequestsAutomatically
            guard !suppressPaymentRequestSideEffects else { return }
            guard receivePaymentRequestsAutomatically, !oldValue else { return }
            // Payments held while auto-claim was off can claim silently now
            // (known mints only — unknown mints always need approval).
            Task { @MainActor in
                await CashuRequestListener.shared.claimEligibleHeldPayments()
            }
        }
    }

    @Published var nostrRelays: [String] {
        didSet {
            settingsStore.nostrRelays = nostrRelays
        }
    }

    @Published var nostrMintBackupEnabled: Bool {
        didSet {
            settingsStore.nostrMintBackupEnabled = nostrMintBackupEnabled
        }
    }

    @Published var amountDisplayPrimary: AmountDisplayPrimary {
        didSet {
            settingsStore.amountDisplayPrimary = amountDisplayPrimary.rawValue
        }
    }

    /// Home and history-row amount ordering. Payment entry keeps [amountDisplayPrimary].
    @Published var homeBalancePrimary: AmountDisplayPrimary {
        didSet {
            settingsStore.homeBalancePrimary = homeBalancePrimary.rawValue
        }
    }

    /// The private step of the home balance cycle: masks the home balance and
    /// the Recent and History row amounts. Detail screens and pay flows still
    /// show amounts.
    @Published var hideBalances: Bool {
        didSet {
            settingsStore.hideBalances = hideBalances
        }
    }

    @Published var appLockEnabled: Bool {
        didSet {
            settingsStore.appLockEnabled = appLockEnabled
            guard appLockEnabled != oldValue else { return }
            AppLockManager.shared.setEnabled(appLockEnabled)
        }
    }

    @Published var sentryEnabled: Bool {
        didSet {
            settingsStore.sentryEnabled = sentryEnabled
            guard sentryEnabled != oldValue else { return }
            if sentryEnabled {
                SentryService.initialize()
            } else {
                SentryService.shutdown()
            }
        }
    }

    // MARK: - Initialization
    
    init(settingsStore: SettingsStore = .shared) {
        self.settingsStore = settingsStore
        self.useBitcoinSymbol = settingsStore.useBitcoinSymbol
        self.showFiatBalance = settingsStore.showFiatBalance
        self.bitcoinPriceCurrency = settingsStore.bitcoinPriceCurrency
        self.checkSentTokens = settingsStore.checkSentTokens
        self.useWebsockets = settingsStore.useWebsockets
        self.showP2PKButtonInDrawer = settingsStore.showP2PKButtonInDrawer
        self.checkIncomingInvoices = settingsStore.checkIncomingInvoices
        self.periodicallyCheckIncomingInvoices = settingsStore.periodicallyCheckIncomingInvoices
        self.enablePaymentRequests = settingsStore.enablePaymentRequests
        self.receivePaymentRequestsAutomatically = settingsStore.receivePaymentRequestsAutomatically
        self.nostrRelays = settingsStore.nostrRelays
        self.nostrMintBackupEnabled = settingsStore.nostrMintBackupEnabled
        self.amountDisplayPrimary = AmountDisplayPrimary(rawValue: settingsStore.amountDisplayPrimary) ?? .fiat
        self.homeBalancePrimary = AmountDisplayPrimary(rawValue: settingsStore.homeBalancePrimary) ?? .sats
        self.hideBalances = settingsStore.hideBalances
        self.appLockEnabled = settingsStore.appLockEnabled
        self.sentryEnabled = settingsStore.sentryEnabled

        let priceService = PriceService.shared
        if !priceService.isEnabled, priceService.currencyCode != bitcoinPriceCurrency {
            priceService.currencyCode = bitcoinPriceCurrency
        }
        // The currency setting is the one source of truth for whether fiat
        // shows; the price service follows it both ways.
        if priceService.isEnabled != showFiatBalance {
            priceService.isEnabled = showFiatBalance
        }
    }

    func addNostrRelay(_ relay: String) -> Bool {
        let normalized = relay.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !normalized.isEmpty else { return false }
        guard !nostrRelays.contains(where: { $0.caseInsensitiveCompare(normalized) == .orderedSame }) else { return false }
        nostrRelays.append(normalized)
        return true
    }

    func removeNostrRelay(_ relay: String) {
        nostrRelays.removeAll { $0 == relay }
    }

    func resetNostrRelaysToDefault() {
        nostrRelays = Self.defaultNostrRelays
    }

    func resetWalletScopedData(resetRuntimeServices: Bool = true) {
        try? KeychainService().deleteNostrPrivateKey()

        showP2PKButtonInDrawer = false
        nostrMintBackupEnabled = true
        let previousSuppression = suppressPaymentRequestSideEffects
        suppressPaymentRequestSideEffects = resetRuntimeServices
        defer { suppressPaymentRequestSideEffects = previousSuppression }
        enablePaymentRequests = true
        receivePaymentRequestsAutomatically = true

        if resetRuntimeServices {
            NostrService.shared.resetForWalletBoundary()
            NPCService.shared.resetForWalletBoundary()
        }
        NostrMintBackupService.shared.resetForWalletBoundary()
        settingsStore.clearWalletScopedData()
    }

    func reloadWalletScopedData() {
        let previousSuppression = suppressPaymentRequestSideEffects
        suppressPaymentRequestSideEffects = true
        defer { suppressPaymentRequestSideEffects = previousSuppression }
        showP2PKButtonInDrawer = settingsStore.showP2PKButtonInDrawer
        enablePaymentRequests = settingsStore.enablePaymentRequests
        receivePaymentRequestsAutomatically = settingsStore.receivePaymentRequestsAutomatically
        nostrMintBackupEnabled = settingsStore.nostrMintBackupEnabled
    }
    
    /// Writes a home balance step. Callers wrap this in their animation so the
    /// primary and hidden changes land in one transaction.
    func applyHomeBalanceStep(_ step: HomeBalanceStep) {
        let target = HomeBalanceCycle.settings(for: step, keeping: homeBalancePrimary)
        if homeBalancePrimary != target.primary { homeBalancePrimary = target.primary }
        if hideBalances != target.hidden { hideBalances = target.hidden }
    }

    // MARK: - Formatting Helpers
    
    func formatAmountShort(_ sats: UInt64) -> String {
        // Delegate to the canonical formatter so grouping ("2,500") is
        // consistent app-wide. includeUnit:false preserves the original
        // contract (symbol-or-nothing, never a " sat" suffix).
        AmountFormatter.sats(sats, useBitcoinSymbol: useBitcoinSymbol, includeUnit: false)
    }
    
    func formatAmountBalance(_ sats: UInt64) -> String {
        AmountFormatter.sats(sats, useBitcoinSymbol: false, includeUnit: false)
    }

    /// Grouped balance plus the active unit (₿ prefix or " sat" suffix). The
    /// canonical hero-balance string, shared by the wallet hero and the restore
    /// success screen so both render identically including the unit toggle.
    func formatBalanceWithUnit(_ sats: UInt64) -> String {
        let formatted = formatAmountBalance(sats)
        return useBitcoinSymbol ? "₿\(formatted)" : "\(formatted) sat"
    }
}

enum AmountDisplayPrimary: String, Codable {
    case fiat
    case sats

    mutating func toggle() {
        self = (self == .fiat) ? .sats : .fiat
    }
}

// MARK: - Theme Colors Extension
