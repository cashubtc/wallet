import SwiftUI

// MARK: - Copy

enum OnchainSendCopy {
    /// The amount row's words when Savings can't cover the payment (§5).
    @MainActor
    static func notEnough(available: UInt64) -> String {
        PaymentSourceCopy.notEnoughIn(.standard, availableSat: available)
    }

    /// Every Bitcoin-address send is titled the same, whichever source paid (§8).
    static let successTitle = RailStatusRows.bitcoinSentTitle
    static let explorerAction = "View in Explorer"
    /// The status face while a payment's broadcast outcome is unknown.
    static let checkingTitle = "Checking Payment"
    static let checkAgainAction = "Check Again"
}

// MARK: - Review values (onchain-wallet.md §8)

/// The on-chain rail's values for a Bitcoin-address review: the wallet's fee
/// tiers (a custom rate one tap deeper), the exact fee, and the coins that pay.
enum OnchainBitcoinReview {
    @MainActor
    static func rows(candidate: RouteCandidate?, context: RailReviewContext, rail: OnchainPaymentRail) -> BitcoinReviewRows {
        let settings = SettingsManager.shared
        let useSymbol = settings.useBitcoinSymbol
        let options = context.options
        let tier: FeeTier? = { if case .tier(let tier) = options.fee { return tier }; return nil }()
        let customRate: UInt64? = { if case .custom(let rate) = options.fee { return rate }; return nil }()
        let hint = feeHint(tier: tier ?? .normal, customRate: customRate, rail: rail)
        let quote = candidate?.result.quote

        var problem: String?
        switch candidate?.result {
        case .unaffordable(let available, _, _)?:
            problem = OnchainSendCopy.notEnough(available: available)
        case .failed(let failure)?:
            problem = failure.message
        default:
            break
        }

        let coins: String = {
            guard let coins = options.coins else { return "Automatic" }
            return coins.count == 1 ? "1 coin" : "\(coins.count) coins"
        }()

        return BitcoinReviewRows(
            speed: .init(
                selected: customRate == nil ? (tier ?? .normal) : nil,
                enabled: Set(FeeTier.allCases),
                hint: hint.text,
                spokenHint: hint.spoken,
                offersCustom: true,
                customRate: customRate
            ),
            networkFee: quote.map { feeText($0.feeSat, settings: settings) },
            total: quote.map { AmountFormatter.sats($0.totalSat, useBitcoinSymbol: useSymbol) },
            detailLabel: "Coins",
            detailValue: coins,
            detailHint: "Chooses which coins pay for this",
            detailAction: .chooseCoins,
            problem: problem
        )
    }

    @MainActor
    private static func feeHint(tier: FeeTier, customRate: UInt64?, rail: OnchainPaymentRail) -> (text: String, spoken: String) {
        if let customRate {
            return ("Custom · \(customRate) sat/vB", "Custom, \(customRate) sats per virtual byte")
        }
        guard let rate = rail.feeEstimates?.rate(for: tier) else {
            // Never an invented rate: say what's happening until the
            // server's estimates arrive, and say so if they don't.
            if rail.feeEstimatesFailed {
                return (
                    "Fee rates unavailable. Set a custom fee rate.",
                    "\(tier.title). Fee rates unavailable. Set a custom fee rate."
                )
            }
            return (
                "Arrives in \(tier.arrivalHint) · Checking fee rate…",
                "\(tier.title), arrives in \(tier.spokenArrivalHint). Checking the fee rate."
            )
        }
        return (
            "Arrives in \(tier.arrivalHint) · \(rate) sat/vB",
            "\(tier.title), arrives in \(tier.spokenArrivalHint), \(rate) sats per virtual byte"
        )
    }

    @MainActor
    private static func feeText(_ fee: UInt64, settings: SettingsManager) -> String {
        let sats = AmountFormatter.sats(fee, useBitcoinSymbol: settings.useBitcoinSymbol)
        guard settings.showFiatBalance, let fiat = PriceService.shared.formatSatsAsFiat(fee) else { return sats }
        return "\(sats) · \(fiat)"
    }
}

// MARK: - Custom fee

struct OnchainCustomFeeSheet: View {
    let estimates: OnchainFeeEstimates?
    let onDone: (UInt64) -> Void

    @Environment(\.dismiss) private var dismiss
    @State private var text: String
    @FocusState private var focused: Bool

    static let maximumRate: UInt64 = OnchainFeeEstimates.maximumRateSatPerVb

    /// `initial`: the rate in use, if any. Without one the field starts
    /// empty rather than with an invented rate.
    init(estimates: OnchainFeeEstimates?, initial: UInt64?, onDone: @escaping (UInt64) -> Void) {
        self.estimates = estimates
        self.onDone = onDone
        _text = State(initialValue: initial.map(String.init) ?? "")
    }

    private var rate: UInt64? {
        guard let value = UInt64(text.trimmingCharacters(in: .whitespaces)),
              (1...Self.maximumRate).contains(value) else { return nil }
        return value
    }

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    HStack {
                        TextField("Fee rate", text: $text)
                            .keyboardType(.numberPad)
                            .focused($focused)
                            .accessibilityLabel("Fee rate in sats per virtual byte")
                        Text("sat/vB")
                            .foregroundStyle(.secondary)
                            .accessibilityHidden(true)
                    }
                } footer: {
                    if let estimates {
                        Text("Right now: Slow \(estimates.slow), Normal \(estimates.normal), Fast \(estimates.fast) sat/vB. A higher rate confirms sooner.")
                    } else {
                        Text("A higher rate confirms sooner.")
                    }
                }
            }
            .navigationTitle("Custom Fee")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel") { dismiss() }
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Done") {
                        guard let rate else { return }
                        HapticFeedback.selection()
                        onDone(rate)
                        dismiss()
                    }
                    .disabled(rate == nil)
                }
            }
            .onAppear { focused = true }
        }
        .presentationDetents([.medium])
    }
}

// MARK: - Coin control

/// Pick the coins that pay (Send → Review → Coins). Automatic lets the wallet
/// choose; frozen coins are shown but can't be picked.
struct OnchainCoinPickerSheet: View {
    @ObservedObject var rail: OnchainPaymentRail
    let initialSelection: [String]?
    let onDone: ([String]?) -> Void

    @Environment(\.dismiss) private var dismiss
    @ObservedObject private var settings = SettingsManager.shared
    @State private var coins: [OnchainCoin] = []
    @State private var automatic: Bool
    @State private var selection: Set<String>
    @State private var loadError: String?
    @State private var isLoading = true

    init(rail: OnchainPaymentRail, initialSelection: [String]?, onDone: @escaping ([String]?) -> Void) {
        self.rail = rail
        self.initialSelection = initialSelection
        self.onDone = onDone
        _automatic = State(initialValue: initialSelection == nil)
        _selection = State(initialValue: Set(initialSelection ?? []))
    }

    private var selectedTotal: UInt64 {
        coins.filter { selection.contains($0.outpoint) }.reduce(0) { $0.saturatingAdd($1.amount) }
    }

    var body: some View {
        NavigationStack {
            List {
                Section {
                    Toggle("Automatic", isOn: $automatic.animation(CashuMotion.reflow))
                } footer: {
                    Text(automatic
                         ? "The wallet picks the coins for this payment."
                         : "Selected: \(AmountFormatter.sats(selectedTotal, useBitcoinSymbol: settings.useBitcoinSymbol))")
                }

                if !automatic {
                    Section("Coins") {
                        if isLoading {
                            ProgressView().frame(maxWidth: .infinity)
                        } else if let loadError {
                            Text(loadError).foregroundStyle(.secondary)
                        } else if coins.isEmpty {
                            Text("No coins yet.").foregroundStyle(.secondary)
                        } else {
                            ForEach(coins) { coin in
                                coinRow(coin)
                            }
                        }
                    }
                }
            }
            .navigationTitle("Coins")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel") { dismiss() }
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Done") {
                        HapticFeedback.selection()
                        let chosen = coins.filter { selection.contains($0.outpoint) && $0.isSpendable }.map(\.outpoint)
                        onDone(automatic || chosen.isEmpty ? nil : chosen)
                        dismiss()
                    }
                }
            }
            .task { await load() }
        }
    }

    private func coinRow(_ coin: OnchainCoin) -> some View {
        let isSelected = selection.contains(coin.outpoint)
        return Button {
            HapticFeedback.selection()
            if isSelected { selection.remove(coin.outpoint) } else { selection.insert(coin.outpoint) }
        } label: {
            HStack(spacing: 12) {
                OnchainCoinSummary(coin: coin, tipHeight: rail.snapshot.tipHeight)
                Spacer(minLength: 8)
                if !coin.isSpendable {
                    Text(coin.isFrozen ? "Frozen" : "Unconfirmed")
                        .font(.footnote)
                        .foregroundStyle(.secondary)
                } else {
                    Image(systemName: isSelected ? "checkmark.circle.fill" : "circle")
                        .font(.title3)
                        .foregroundStyle(isSelected ? Color.accentColor : Color.secondary)
                        .accessibilityHidden(true)
                }
            }
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .disabled(!coin.isSpendable)
        .accessibilityAddTraits(isSelected ? .isSelected : [])
        .accessibilityHint(coin.isFrozen
            ? "Frozen coins can't be spent"
            : (coin.isPendingIncoming ? "Can be spent once it confirms" : "Selects this coin"))
    }

    private func load() async {
        isLoading = true
        defer { isLoading = false }
        do {
            coins = try await rail.coins()
            selection = selection.filter { outpoint in coins.contains { $0.outpoint == outpoint && $0.isSpendable } }
            loadError = nil
        } catch {
            loadError = OnchainPaymentRail.message(for: error)
        }
    }
}

/// A coin's amount, confirmations and address, shared by coin control and
/// Settings → Bitcoin → Coins.
struct OnchainCoinSummary: View {
    let coin: OnchainCoin
    let tipHeight: UInt32?

    @ObservedObject private var settings = SettingsManager.shared

    private var confirmationsText: String {
        let count = coin.confirmations(tipHeight: tipHeight)
        switch count {
        case 0: return "Unconfirmed"
        case 1: return "1 confirmation"
        default: return "\(count) confirmations"
        }
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 2) {
            Text(AmountFormatter.sats(coin.amount, useBitcoinSymbol: settings.useBitcoinSymbol))
                .font(.body)
                .monospacedDigit()
            Text([confirmationsText, coin.address.map(PaymentRequestDecoder.middleTruncated)]
                .compactMap { $0 }
                .joined(separator: " · "))
                .font(.footnote)
                .foregroundStyle(.secondary)
                .lineLimit(1)
                .truncationMode(.middle)
        }
        .accessibilityElement(children: .combine)
    }
}
