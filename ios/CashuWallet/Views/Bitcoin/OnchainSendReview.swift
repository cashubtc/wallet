import SwiftUI

// MARK: - Model

/// Send → Review state for the on-chain rail (Private off): the fee choice,
/// the live quote from an unsigned transaction, coin control and Send max.
@MainActor
final class OnchainSendModel: ObservableObject {
    @MainActor
    enum Failure: Equatable {
        /// The rail can't cover amount + fee. `available` is what it holds.
        case insufficient(available: UInt64)
        case message(String)

        var text: String {
            switch self {
            case .insufficient(let available):
                return OnchainSendCopy.notEnough(available: available)
            case .message(let message):
                return message
            }
        }
    }

    @Published private(set) var fee: FeeSelection = .default
    @Published private(set) var estimates: OnchainFeeEstimates?
    /// Fee rates couldn't be fetched. Only a custom rate can be priced then.
    @Published private(set) var estimatesFailed = false
    @Published private(set) var quote: RailSendQuote?
    @Published private(set) var isQuoting = false
    @Published private(set) var failure: Failure?
    /// Outpoints chosen in coin control; nil is Automatic.
    @Published private(set) var coins: [String]?
    /// Spend everything (Send max) instead of a fixed amount.
    @Published private(set) var sendMax = false
    @Published private(set) var isFindingMax = false

    private var quoteTask: Task<Void, Never>?
    private var maxTask: Task<Void, Never>?
    private var context: (rail: OnchainPaymentRail, address: String, amount: UInt64)?

    func setFee(_ selection: FeeSelection) {
        guard selection != fee else { return }
        fee = selection
        requote()
    }

    func setCoins(_ outpoints: [String]?) {
        guard outpoints != coins else { return }
        coins = outpoints
        requote()
    }

    func setSendMax(_ enabled: Bool) {
        sendMax = enabled
    }

    /// Prices the payment from an unsigned transaction. Replaces any quote in
    /// flight; the last request wins.
    func requestQuote(rail: OnchainPaymentRail, address: String, amount: UInt64) {
        context = (rail, address, amount)
        quoteTask?.cancel()
        let spendable = rail.balance.spendableSat
        if !sendMax, coins == nil, amount > spendable {
            // Plainly over the balance: no transaction to build.
            quote = nil
            isQuoting = false
            failure = .insufficient(available: spendable)
            loadEstimatesIfNeeded(rail: rail)
            return
        }
        isQuoting = true
        failure = nil
        let request = RailSendRequest(
            destination: .bitcoinAddress(address),
            amountSat: amount,
            sendMax: sendMax,
            fee: fee,
            coins: coins
        )
        quoteTask = Task { [weak self] in
            do {
                do {
                    let estimates = try await rail.currentFeeEstimates()
                    guard !Task.isCancelled, let self else { return }
                    self.estimates = estimates
                    self.estimatesFailed = false
                } catch OnchainWalletError.feeRatesUnavailable {
                    guard !Task.isCancelled, let self else { return }
                    self.estimatesFailed = true
                    // A custom rate needs no estimate; a tier can't be priced.
                    guard case .custom = request.fee else { throw OnchainWalletError.feeRatesUnavailable }
                }
                let quote = try await rail.prepareSend(request)
                guard !Task.isCancelled, let self else { return }
                self.quote = quote
                self.isQuoting = false
            } catch {
                guard !Task.isCancelled, let self else { return }
                self.quote = nil
                self.isQuoting = false
                self.failure = Self.failure(for: error, rail: rail, coinsChosen: request.coins != nil)
            }
        }
    }

    func requote() {
        guard let context else { return }
        requestQuote(rail: context.rail, address: context.address, amount: context.amount)
    }

    /// Stops a Max lookup only; a quote in flight keeps going.
    func cancelMax() {
        maxTask?.cancel()
        maxTask = nil
        isFindingMax = false
    }

    func cancel() {
        quoteTask?.cancel()
        quoteTask = nil
        maxTask?.cancel()
        maxTask = nil
        isQuoting = false
        isFindingMax = false
    }

    /// Back to a clean review for a new destination or amount.
    func reset() {
        cancel()
        quote = nil
        failure = nil
        coins = nil
        sendMax = false
        context = nil
        estimatesFailed = false
    }

    /// The most the rail can send to `address` at the current fee, for the
    /// amount step's Max.
    func findMax(rail: OnchainPaymentRail, address: String, completion: @escaping (UInt64?, Failure?) -> Void) {
        maxTask?.cancel()
        isFindingMax = true
        let request = RailSendRequest(
            destination: .bitcoinAddress(address),
            amountSat: 0,
            sendMax: true,
            fee: fee,
            coins: coins
        )
        maxTask = Task { [weak self] in
            do {
                let quote = try await rail.prepareSend(request)
                guard !Task.isCancelled, let self else { return }
                self.isFindingMax = false
                self.sendMax = true
                completion(quote.amountSat, nil)
            } catch {
                guard !Task.isCancelled, let self else { return }
                self.isFindingMax = false
                completion(nil, Self.failure(for: error, rail: rail, coinsChosen: request.coins != nil))
            }
        }
    }

    /// Sends exactly the reviewed quote. Returns what actually went out.
    func send(rail: OnchainPaymentRail) async throws -> RailSendResult {
        guard let quote else { throw OnchainWalletError.notLoaded }
        return try await rail.send(quote)
    }

    private func loadEstimatesIfNeeded(rail: OnchainPaymentRail) {
        guard estimates == nil else { return }
        Task { [weak self] in
            do {
                let estimates = try await rail.currentFeeEstimates()
                self?.estimates = estimates
                self?.estimatesFailed = false
            } catch {
                self?.estimatesFailed = self?.estimates == nil
            }
        }
    }

    private static func failure(for error: Error, rail: OnchainPaymentRail, coinsChosen: Bool) -> Failure {
        if case OnchainWalletError.insufficientFunds(let available)? = error as? OnchainWalletError {
            return .insufficient(available: coinsChosen ? available : rail.balance.spendableSat)
        }
        return .message(OnchainPaymentRail.message(for: error))
    }
}

enum OnchainSendCopy {
    @MainActor
    static func notEnough(available: UInt64) -> String {
        "Not enough on-chain balance. \(AmountFormatter.sats(available, useBitcoinSymbol: SettingsManager.shared.useBitcoinSymbol)) available"
    }

    static let successTitle = "Sent on-chain"
    static let explorerAction = "View in Explorer"
    /// The status face while a payment's broadcast outcome is unknown.
    static let checkingTitle = "Checking Payment"
    static let checkAgainAction = "Check Again"
}

// MARK: - Review

/// Send → Review with Private off. The amount stays the hero; under it the
/// destination, the Private switch, the fee choice with its live fee, the
/// total, and coin control. Insufficient funds keep the switch usable and say
/// so under the amount.
struct OnchainSendReviewBody<PrivacyRow: View>: View {
    @ObservedObject var model: OnchainSendModel
    @ObservedObject var rail: OnchainPaymentRail
    let address: String
    /// The amount entered, before any Send max quote lands.
    let requestedAmount: UInt64
    let isWorking: Bool
    @ViewBuilder let privacyRow: () -> PrivacyRow
    let onSend: () -> Void

    @ObservedObject private var settings = SettingsManager.shared
    @State private var showCustomFee = false
    @State private var showCoins = false

    private var useSymbol: Bool { settings.useBitcoinSymbol }

    private var displayAmount: UInt64? {
        model.quote?.amountSat ?? (model.sendMax ? nil : requestedAmount)
    }

    private var amountNote: AmountNote? {
        guard case .insufficient = model.failure, let failure = model.failure else { return nil }
        return AmountNote(text: failure.text, severity: .error)
    }

    var body: some View {
        VStack(spacing: 0) {
            // A compact hero: the speed, fee, total and coins all sit above
            // Send on a standard iPhone at default text size.
            PayFlowScaffold(heroBand: .compact) {
                if let amount = displayAmount {
                    CurrencyAmountDisplay(
                        sats: amount,
                        primary: $settings.amountDisplayPrimary,
                        isDimmed: amountNote != nil,
                        note: amountNote,
                        holdsNoteLine: true
                    )
                    .animation(CashuMotion.crossFade, value: amountNote)
                } else if case .message(let message)? = model.failure {
                    ConfirmCautionFace(message: message)
                } else {
                    SpinnerRing()
                }
            } details: {
                VStack(spacing: 0) {
                    PaymentDetailTextRow(label: "To", value: address)
                    privacyRow()
                    feeChoice
                    if let quote = model.quote {
                        PaymentDetailTextRow(
                            label: "Network fee",
                            value: feeText(quote.feeSat),
                            isPending: model.isQuoting
                        )
                        PaymentDetailTextRow(
                            label: "Total",
                            value: AmountFormatter.sats(quote.totalSat, useBitcoinSymbol: useSymbol),
                            isPending: model.isQuoting
                        )
                    }
                    PaymentMetadataRow(
                        label: "Coins",
                        value: coinsValue,
                        symbol: "chevron.right",
                        hint: "Chooses which coins pay for this"
                    ) {
                        HapticFeedback.selection()
                        showCoins = true
                    }
                    .disabled(isWorking)
                }
                .padding(.top, 16)
                .padding(.horizontal)

                DetailNotes {
                    if displayAmount != nil, case .message(let message)? = model.failure {
                        InlineNotice(message: message, severity: .caution)
                    }
                }
                .padding(.horizontal)
            } footer: {
                EmptyView()
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)

            footerButton
                .padding(.horizontal)
                .padding(.bottom, 16)
        }
        .animation(CashuMotion.reflow, value: model.quote != nil)
        .animation(CashuMotion.reflow, value: model.failure)
        .sheet(isPresented: $showCustomFee) {
            OnchainCustomFeeSheet(
                estimates: model.estimates,
                initial: customRate ?? model.quote?.feeRateSatPerVb ?? model.estimates?.normal
            ) { rate in
                model.setFee(.custom(satPerVb: rate))
            }
        }
        .sheet(isPresented: $showCoins) {
            OnchainCoinPickerSheet(rail: rail, initialSelection: model.coins) { selection in
                model.setCoins(selection)
            }
        }
    }

    // MARK: Fee

    private var selectedTier: FeeTier? {
        if case .tier(let tier) = model.fee { return tier }
        return nil
    }

    private var customRate: UInt64? {
        if case .custom(let rate) = model.fee { return rate }
        return nil
    }

    private var feeChoice: some View {
        VStack(spacing: 0) {
            VStack(alignment: .leading, spacing: 8) {
                Picker("Fee", selection: Binding(
                    get: { selectedTier ?? .normal },
                    set: { tier in
                        HapticFeedback.selection()
                        model.setFee(.tier(tier))
                    }
                )) {
                    ForEach(FeeTier.allCases) { tier in
                        Text(tier.title).tag(tier)
                    }
                }
                .pickerStyle(.segmented)
                // A custom rate leaves no tier chosen.
                .opacity(customRate == nil ? 1 : 0.6)
                .disabled(isWorking)
                .accessibilityLabel("Fee speed")
                .accessibilityValue(feeHint.spoken)

                Text(feeHint.text)
                    .font(.footnote)
                    .foregroundStyle(.secondary)
                    .accessibilityHidden(true)
            }
            .padding(.vertical, PaymentDetailMetrics.verticalPadding)
            .paymentDetailColumn()

            PaymentMetadataRow(
                label: "Custom fee rate",
                value: customRate.map { "\($0) sat/vB" } ?? "Off",
                symbol: "chevron.right",
                hint: "Sets your own fee rate"
            ) {
                HapticFeedback.selection()
                showCustomFee = true
            }
            .disabled(isWorking)
        }
    }

    private var feeHint: (text: String, spoken: String) {
        if let customRate {
            return ("Custom · \(customRate) sat/vB", "Custom, \(customRate) sats per virtual byte")
        }
        let tier = selectedTier ?? .normal
        guard let rate = model.estimates?.rate(for: tier) else {
            // Never an invented rate: say what's happening until the
            // server's estimates arrive, and say so if they don't.
            if model.estimatesFailed {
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

    private func feeText(_ fee: UInt64) -> String {
        let sats = AmountFormatter.sats(fee, useBitcoinSymbol: useSymbol)
        guard settings.showFiatBalance, let fiat = PriceService.shared.formatSatsAsFiat(fee) else { return sats }
        return "\(sats) · \(fiat)"
    }

    private var coinsValue: String {
        guard let coins = model.coins else { return "Automatic" }
        return coins.count == 1 ? "1 coin" : "\(coins.count) coins"
    }

    // MARK: Footer

    @ViewBuilder
    private var footerButton: some View {
        let amount = model.quote?.amountSat ?? displayAmount ?? 0
        let title = "Send \(AmountFormatter.sats(amount, useBitcoinSymbol: useSymbol))"
        let spoken = "Send \(AmountFormatter.satsParts(amount, useBitcoinSymbol: useSymbol).spoken)"
        if case .message? = model.failure, model.quote == nil {
            Button("Try Again") {
                HapticFeedback.selection()
                model.requote()
            }
            .flatSheetSecondaryButton()
        } else {
            Button(action: onSend) { Text(title) }
                .flatSheetSecondaryButton()
                .accessibilityLabel(spoken)
                .disabled(isWorking || model.isQuoting || model.quote == nil || model.failure != nil)
                .accessibilityIdentifier("cashu.send.onchain.send")
        }
    }
}

// MARK: - Amount step source

/// The amount step's source line when the payment goes on-chain: the on-chain
/// balance and Max (Send max drains the rail, less the fee).
struct OnchainAmountSourceRow: View {
    let balance: UInt64
    let isFindingMax: Bool
    let onUseMax: (() -> Void)?

    @ObservedObject private var settings = SettingsManager.shared

    var body: some View {
        VStack(spacing: 0) {
            Text("From on-chain balance")
                .font(.subheadline)
                .foregroundStyle(.secondary)
                .padding(.horizontal, 8)
                .frame(minHeight: 48)
            ViewThatFits(in: .horizontal) {
                HStack(spacing: 12) { available; maxAction }
                VStack(spacing: 0) { available; maxAction }
            }
        }
        .frame(maxWidth: .infinity)
    }

    private var available: some View {
        Text("\(AmountFormatter.sats(balance, useBitcoinSymbol: settings.useBitcoinSymbol)) available")
            .font(.subheadline)
            .monospacedDigit()
            .foregroundStyle(.secondary)
            .multilineTextAlignment(.center)
    }

    @ViewBuilder
    private var maxAction: some View {
        if let onUseMax {
            Button(action: onUseMax) {
                ZStack {
                    Text("Max").opacity(isFindingMax ? 0 : 1)
                    if isFindingMax {
                        ProgressView().controlSize(.small)
                    }
                }
                .font(.subheadline.weight(.medium))
                .frame(minWidth: 44, minHeight: 44)
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .disabled(isFindingMax)
            .accessibilityLabel("Send maximum")
            .accessibilityInputLabels(["Max", "Send maximum"])
            .accessibilityValue(isFindingMax ? "Checking the network fee" : "")
            .accessibilityHint("Sends your whole on-chain balance, less the network fee")
        }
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
