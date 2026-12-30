import SwiftUI
import Combine

// MARK: - Settings Manager

/// A setting that screens observe. `SettingsStore` declares it; its first value
/// comes from there, and a new value is saved there before `didSet` runs.
@propertyWrapper
struct ObservedSetting<Value> {
    private let setting: ReferenceWritableKeyPath<SettingsStore, Value>
    private var value: Value?

    init(_ setting: ReferenceWritableKeyPath<SettingsStore, Value>) {
        self.setting = setting
    }

    @available(*, unavailable, message: "Only SettingsManager can observe a setting")
    var wrappedValue: Value {
        get { fatalError() }
        set { fatalError() }
    }

    @MainActor
    static subscript(
        _enclosingInstance settings: SettingsManager,
        wrapped _: ReferenceWritableKeyPath<SettingsManager, Value>,
        storage storage: ReferenceWritableKeyPath<SettingsManager, Self>
    ) -> Value {
        get {
            if let value = settings[keyPath: storage].value { return value }
            let stored = settings.settingsStore[keyPath: settings[keyPath: storage].setting]
            settings[keyPath: storage].value = stored
            return stored
        }
        set {
            settings.objectWillChange.send()
            settings[keyPath: storage].value = newValue
            settings.settingsStore[keyPath: settings[keyPath: storage].setting] = newValue
        }
    }
}

@MainActor
class SettingsManager: ObservableObject {
    static let shared = SettingsManager()
    nonisolated let objectWillChange = ObservableObjectPublisher()
    fileprivate let settingsStore: SettingsStore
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

    // MARK: - Observed Settings
    
    @ObservedSetting(\.useBitcoinSymbol) var useBitcoinSymbol: Bool

    @ObservedSetting(\.showFiatBalance) var showFiatBalance: Bool {
        didSet {
            guard showFiatBalance != oldValue else { return }
            // Enable/disable price service based on this setting
            PriceService.shared.isEnabled = showFiatBalance
        }
    }

    @ObservedSetting(\.bitcoinPriceCurrency) var bitcoinPriceCurrency: String {
        didSet {
            guard bitcoinPriceCurrency != oldValue else { return }
            PriceService.shared.currencyCode = bitcoinPriceCurrency
        }
    }

    @ObservedSetting(\.checkSentTokens) var checkSentTokens: Bool

    @ObservedSetting(\.useWebsockets) var useWebsockets: Bool

    @ObservedSetting(\.showP2PKButtonInDrawer) var showP2PKButtonInDrawer: Bool

    @ObservedSetting(\.checkIncomingInvoices) var checkIncomingInvoices: Bool {
        didSet { NPCService.shared.applyPollingPreferences() }
    }

    @ObservedSetting(\.periodicallyCheckIncomingInvoices) var periodicallyCheckIncomingInvoices: Bool {
        didSet { NPCService.shared.applyPollingPreferences() }
    }

    /// Master switch for the NUT-18 Cashu Request listener (incoming ecash over
    /// Nostr). Off tears the relay subscription down entirely.
    @ObservedSetting(\.enablePaymentRequests) var enablePaymentRequests: Bool {
        didSet {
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
    @ObservedSetting(\.receivePaymentRequestsAutomatically) var receivePaymentRequestsAutomatically: Bool {
        didSet {
            guard !suppressPaymentRequestSideEffects else { return }
            guard receivePaymentRequestsAutomatically, !oldValue else { return }
            // Payments held while auto-claim was off can claim silently now
            // (known mints only — unknown mints always need approval).
            Task { @MainActor in
                await CashuRequestListener.shared.claimEligibleHeldPayments()
            }
        }
    }

    @ObservedSetting(\.nostrRelays) var nostrRelays: [String]

    @ObservedSetting(\.nostrMintBackupEnabled) var nostrMintBackupEnabled: Bool

    @ObservedSetting(\.amountDisplayPrimary) var amountDisplayPrimary: AmountDisplayPrimary

    /// Home and history-row amount ordering. Payment entry keeps [amountDisplayPrimary].
    @ObservedSetting(\.homeBalancePrimary) var homeBalancePrimary: AmountDisplayPrimary

    /// The private step of the home balance cycle: masks the home balance and
    /// the Recent and History row amounts. Detail screens and pay flows still
    /// show amounts.
    @ObservedSetting(\.hideBalances) var hideBalances: Bool

    @ObservedSetting(\.appLockEnabled) var appLockEnabled: Bool {
        didSet {
            guard appLockEnabled != oldValue else { return }
            AppLockManager.shared.setEnabled(appLockEnabled)
        }
    }

    /// The privacy a Send that can go either way starts with (Settings →
    /// Savings → Private by default → Sending). Flipping the switch changes
    /// only that payment; submitting it saves the choice here.
    @ObservedSetting(\.sendPrivacyPreference) var sendPrivacyPreference: PaymentPrivacy

    /// The same for Receive; saved when the shown request is copied or
    /// shared, or a payment to it arrives.
    @ObservedSetting(\.receivePrivacyPreference) var receivePrivacyPreference: PaymentPrivacy

    @ObservedSetting(\.sentryEnabled) var sentryEnabled: Bool {
        didSet {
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
        nostrRelays = SettingsStore.defaultNostrRelays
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
