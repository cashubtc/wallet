import SwiftUI

// Send → Review for a routed payment (onchain-wallet.md §7). The screen
// renders the plan's selected quote; everything that belongs to one rail
// (the mint selector and fee reserve rows, the on-chain fee picker, custom
// fee and coins) comes from that rail's own view, picked here from the
// quote's payload. Send screens never name a rail.

// MARK: - Context

/// What the review screen hands a rail's view.
struct RailReviewContext {
    /// The amount entered (0 when the destination carries its own).
    let requestedAmount: UInt64
    /// The rail whose Max filled the amount, if any.
    let sendMaxRailID: PaymentRailID?
    /// The options every quote is asked with (mint, fee speed, coins).
    let options: RailQuoteOptions
    /// A payment is going out: controls hold still.
    let isWorking: Bool
    /// A new quote is on its way: priced rows show pending.
    let isRefreshing: Bool
    /// The plan's note explains why the selected rail can't pay, so its
    /// hero shows the amount rather than a second explanation.
    let noteExplainsShortfall: Bool
    /// The mint the review pays from when no quote names one.
    let fallbackMint: MintInfo?
    let mintForURL: (String) -> MintInfo?
    let canChangeMint: Bool
    let onChooseMint: () -> Void
    /// The selected rail's own control changed an option.
    let updateOptions: ((inout RailQuoteOptions) -> Void) -> Void
    /// The rail whose rows are on screen (the selected one).
    var railKind: RailReviewKind = .ecash
    /// The route row's source list chooses the mint, so the review's Mint
    /// row only names it (§8). Without the route row (no Savings) the Mint
    /// row keeps today's chevron to another mint.
    var mintChosenInSourceList = false

    func sendsMax(_ railID: PaymentRailID) -> Bool { sendMaxRailID == railID }

    /// Speed picked a tier: the mint's fee option or the wallet's fee tier,
    /// for whichever rail is on screen.
    func selectSpeed(_ tier: FeeTier) {
        switch railKind {
        case .ecash:
            guard options.mintFeeTier != tier else { return }
            updateOptions { $0.mintFeeTier = tier }
        case .onchain:
            guard options.fee != .tier(tier) else { return }
            updateOptions { $0.fee = .tier(tier) }
        }
    }
}

/// Which rail's view a candidate wears: from its payload when it has one,
/// else from the rail that answered.
enum RailReviewKind: Equatable {
    case ecash
    case onchain

    init(_ candidate: RouteCandidate) {
        let payload = candidate.result.quote?.payload ?? candidate.result.shortfall?.detail?.payload
        switch payload {
        case .ecashMelt?: self = .ecash
        case .onchain?: self = .onchain
        case .balanceEstimate?, nil: self = candidate.railID == .onchain ? .onchain : .ecash
        }
    }

    init(railID: PaymentRailID) {
        self = railID == .onchain ? .onchain : .ecash
    }

    init(_ quote: RailQuote) {
        switch quote.payload {
        case .ecashMelt: self = .ecash
        case .onchain: self = .onchain
        case .balanceEstimate: self = quote.railID == .onchain ? .onchain : .ecash
        }
    }
}

/// The few words and choices that differ by rail around the shared scaffold.
struct RailReviewTraits {
    /// The commit's verb: "Pay ₿N" through a mint, "Send ₿N" on-chain.
    let payVerb: String
    let payButtonIdentifier: String?
    /// Re-pricing after a failed quote.
    let retryTitle: String
    /// The review always uses the compact hero band.
    let compactHero: Bool
    /// Its rows (fee choice, coins) stay up while there's no price, so the
    /// user can change what failed.
    let keepsRowsWithoutQuote: Bool
    /// A shortfall can be fixed on the review: another amount, another mint.
    let offersShortfallRecovery: Bool
    /// The success screen's title, when the rail has its own.
    let successTitle: String?
    /// The pending face's title for an outcome still being checked.
    let checkingTitle: String?
    let checkAgainTitle: String
    let explorerTitle: String

    static func of(_ kind: RailReviewKind) -> RailReviewTraits {
        switch kind {
        case .ecash:
            return RailReviewTraits(
                payVerb: "Pay",
                payButtonIdentifier: nil,
                retryTitle: "Retry Quote",
                compactHero: false,
                keepsRowsWithoutQuote: false,
                offersShortfallRecovery: true,
                successTitle: nil,
                checkingTitle: nil,
                checkAgainTitle: OnchainSendCopy.checkAgainAction,
                explorerTitle: OnchainSendCopy.explorerAction
            )
        case .onchain:
            return RailReviewTraits(
                payVerb: "Send",
                payButtonIdentifier: "cashu.send.onchain.send",
                retryTitle: "Try Again",
                compactHero: true,
                keepsRowsWithoutQuote: true,
                offersShortfallRecovery: false,
                successTitle: OnchainSendCopy.successTitle,
                checkingTitle: OnchainSendCopy.checkingTitle,
                checkAgainTitle: OnchainSendCopy.checkAgainAction,
                explorerTitle: OnchainSendCopy.explorerAction
            )
        }
    }

    static func of(_ candidate: RouteCandidate?) -> RailReviewTraits {
        of(candidate.map(RailReviewKind.init) ?? .ecash)
    }
}

// MARK: - Dispatch

/// One part of the selected rail's review, from that rail's own view.
struct RailReviewPart: View {
    enum Part {
        /// The amount, or the rail's own words for why it can't pay.
        case hero
        /// Under the hero: the mint the payment comes from.
        case heroAccessory
        /// The rail's detail rows (fee reserve and total; fee speed and coins).
        case rows
        /// The rail's own notes under the rows.
        case notes
    }

    let part: Part
    let candidate: RouteCandidate
    let context: RailReviewContext

    var body: some View {
        switch RailReviewKind(candidate) {
        case .ecash: EcashReviewPart(part: part, candidate: candidate, context: context)
        // A Bitcoin address, the only destination the on-chain rail pays,
        // always reviews in `BitcoinAddressReviewBody`.
        case .onchain: EmptyView()
        }
    }
}

/// The amount step's balance line for a Bitcoin address, whichever rail §7
/// selected: "N available · Max". The rail is named on review's From row.
struct AvailableBalanceLine: View {
    let balance: UInt64
    let isFindingMax: Bool
    let onUseMax: (() -> Void)?

    @ObservedObject private var settings = SettingsManager.shared

    var body: some View {
        ViewThatFits(in: .horizontal) {
            HStack(spacing: 4) { available; maxAction }
            VStack(spacing: 0) { available; maxAction }
        }
        .frame(maxWidth: .infinity, minHeight: 48)
        .accessibilityIdentifier("cashu.send.amount.available")
    }

    private var available: some View {
        Text("\(AmountFormatter.sats(balance, useBitcoinSymbol: settings.useBitcoinSymbol)) available")
            .font(.subheadline)
            .monospacedDigit()
            .foregroundStyle(.secondary)
            .contentTransition(.numericText())
            .animation(CashuMotion.crossFade, value: balance)
            .multilineTextAlignment(.center)
    }

    @ViewBuilder
    private var maxAction: some View {
        if let onUseMax {
            HStack(spacing: 4) {
                Text("·").font(.subheadline).foregroundStyle(.secondary).accessibilityHidden(true)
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
                .accessibilityHint("Fills the most you can send, less the network fee")
            }
        }
    }
}

// MARK: - Ecash (through a mint)

/// The mint's part of Send → Review: today's melt review. The fee is the
/// mint's reserve ("Up to"), a shortfall wears the centered caution face.
private struct EcashReviewPart: View {
    let part: RailReviewPart.Part
    let candidate: RouteCandidate
    let context: RailReviewContext

    @ObservedObject private var settings = SettingsManager.shared

    private var useSymbol: Bool { settings.useBitcoinSymbol }

    private var meltQuote: MeltQuoteInfo? {
        if case .ecashMelt(let quote)? = candidate.result.quote?.payload { return quote }
        return nil
    }

    /// A landed quote the mint's balance can't cover.
    private var shortQuote: MeltQuoteInfo? {
        if case .ecashMelt(let quote)? = candidate.result.shortfall?.detail?.payload { return quote }
        return nil
    }

    var body: some View {
        switch part {
        case .hero: hero
        case .heroAccessory: mintSelector
        case .rows: rows
        case .notes: EmptyView()
        }
    }

    @ViewBuilder
    private var hero: some View {
        switch candidate.result {
        case .quoted(let quote):
            CurrencyAmountDisplay(amount: quote.amountSat, primary: $settings.amountDisplayPrimary)
                .transition(.opacity)
        case .unaffordable(_, _, let detail) where !context.noteExplainsShortfall:
            if let quote = shortQuote {
                ConfirmCautionFace(
                    message: "Not enough balance.",
                    detail: context.mintForURL(quote.mintUrl).map { mint in
                        "This mint holds \(AmountFormatter.sats(mint.balance, useBitcoinSymbol: useSymbol)); the payment reserves up to \(AmountFormatter.sats(quote.totalAmount, useBitcoinSymbol: useSymbol))."
                    }
                )
                .transition(.opacity)
            } else {
                ConfirmCautionFace(
                    message: detail?.message ?? "Not enough balance.",
                    detail: context.fallbackMint.map { mint in
                        "You have \(AmountFormatter.sats(mint.balance, useBitcoinSymbol: useSymbol)) in \(mint.name)."
                    }
                )
                .transition(.opacity)
            }
        case .failed(let failure) where !context.noteExplainsShortfall:
            ConfirmCautionFace(message: failure.message)
                .transition(.opacity)
        default:
            // The plan's note says why; the hero keeps the amount.
            CurrencyAmountDisplay(
                amount: context.requestedAmount,
                primary: $settings.amountDisplayPrimary,
                isDimmed: true
            )
            .transition(.opacity)
        }
    }

    @ViewBuilder
    private var mintSelector: some View {
        let quoteMint = (meltQuote ?? shortQuote).flatMap { context.mintForURL($0.mintUrl) }
        if let mint = quoteMint ?? context.fallbackMint {
            AmountEntryMintSelector(
                direction: .source,
                mint: mint,
                onChooseMint: context.canChangeMint ? {
                    HapticFeedback.selection()
                    context.onChooseMint()
                } : nil
            )
            .padding(.horizontal)
        }
    }

    @ViewBuilder
    private var rows: some View {
        if let quote = meltQuote {
            let summary = MeltPaymentSummary(quote: quote)
            // Only a fee known to be zero leaves its row out.
            if !summary.isFree {
                PaymentDetailTextRow(
                    label: "Network fee",
                    value: summary.feeText { AmountFormatter.sats($0, useBitcoinSymbol: useSymbol) },
                    isPending: context.isRefreshing
                )
            }
            PaymentDetailTextRow(
                label: summary.totalLabel,
                value: summary.totalText { AmountFormatter.sats($0, useBitcoinSymbol: useSymbol) },
                isPending: context.isRefreshing
            )
        }
    }
}

// MARK: - Status rows

/// The status screen's facts for a committed payment, per rail.
enum RailStatusRows {
    struct Context {
        /// The destination as given (the address for on-chain).
        let destination: String
        let methodName: String
        let routeExplanation: CashuRequestRouteExplanation?
        let mintForURL: (String) -> MintInfo?
        let fallbackMint: MintInfo?
        let useBitcoinSymbol: Bool
    }

    static func rows(
        for quote: RailQuote,
        receipt: RailPaymentReceipt?,
        context: Context
    ) -> [PaymentStatusView.DetailRow] {
        let sats = { AmountFormatter.sats($0, useBitcoinSymbol: context.useBitcoinSymbol) }
        switch quote.payload {
        case .ecashMelt(let melt):
            var meltResult: MeltPaymentResult?
            if case .ecashMelt(let result)? = receipt?.payload { meltResult = result }
            let summary = MeltPaymentSummary(quote: melt, result: meltResult)
            // Method → To → Amount → fee → total → Mint, stable through processing.
            var rows: [PaymentStatusView.DetailRow] = [.init(label: "Method", value: context.methodName)]
            if melt.paymentMethod == .onchain {
                rows.append(.init(label: "To", value: context.destination))
            }
            rows.append(.init(label: "Amount", isAmount: true, value: sats(summary.amount)))
            if let explanation = context.routeExplanation {
                rows.append(.init(label: "Route", value: explanation.localizedValue))
            }
            // A payment that cost nothing has no fee row.
            if !summary.isFree {
                rows.append(.init(label: "Network fee", value: summary.feeText(format: sats)))
            }
            rows.append(.init(label: summary.totalLabel, value: summary.totalText(format: sats)))
            if let mint = context.mintForURL(melt.mintUrl) ?? context.fallbackMint {
                rows.append(.init(label: "Mint", value: mint.name))
            }
            return rows
        case .onchain(let sendQuote):
            var rows: [PaymentStatusView.DetailRow] = [
                .init(label: "Method", value: PaymentMethodKind.onchain.displayName),
                .init(label: "To", value: context.destination)
            ]
            // Once sent, the broadcast transaction's own amount and fee.
            var amounts = (amount: sendQuote.amountSat, fee: sendQuote.feeSat, total: sendQuote.totalSat)
            if case .onchain(let sent)? = receipt?.payload {
                amounts = (sent.amountSat, sent.feeSat, sent.totalSat)
            }
            rows.append(.init(label: "Amount", isAmount: true, value: sats(amounts.amount)))
            rows.append(.init(label: "Network fee", value: sats(amounts.fee)))
            rows.append(.init(label: "Total", value: sats(amounts.total)))
            rows.append(.init(label: "From", value: PaymentSourceCopy.savings))
            return rows
        case .balanceEstimate:
            return []
        }
    }
}

extension RailStatusRows {
    /// A Bitcoin address's status title, whichever rail paid (§8).
    static let bitcoinSentTitle = "Bitcoin sent"

    /// A Bitcoin address's status facts, the same rows in the same order for
    /// both sources (§8): Amount, To, Network fee, Total, From ("Spending ·
    /// <mint>" or "Savings"), then the extras (the transaction ID for Savings).
    static func bitcoinRows(
        for quote: RailQuote,
        receipt: RailPaymentReceipt?,
        destination: String,
        mintForURL: (String) -> MintInfo?,
        fallbackMint: MintInfo?,
        useBitcoinSymbol: Bool
    ) -> [PaymentStatusView.DetailRow] {
        let sats = { AmountFormatter.sats($0, useBitcoinSymbol: useBitcoinSymbol) }
        var amount = sats(quote.amountSat)
        var fee = sats(quote.feeSat)
        var total = sats(quote.totalSat)
        var from = PaymentSourceCopy.savings
        var extras: [PaymentStatusView.DetailRow] = []
        switch quote.payload {
        case .ecashMelt(let melt):
            var meltResult: MeltPaymentResult?
            if case .ecashMelt(let result)? = receipt?.payload { meltResult = result }
            let summary = MeltPaymentSummary(quote: melt, result: meltResult)
            amount = sats(summary.amount)
            fee = summary.feeText(format: sats)
            total = summary.totalText(format: sats)
            from = PaymentSourceCopy.spendingTitle((mintForURL(melt.mintUrl) ?? fallbackMint)?.name)
        case .onchain:
            if case .onchain(let sent)? = receipt?.payload {
                amount = sats(sent.amountSat)
                fee = sats(sent.feeSat)
                total = sats(sent.totalSat)
                extras.append(.init(label: "Transaction ID", value: PaymentRequestDecoder.middleTruncated(sent.reference)))
            }
        case .balanceEstimate:
            break
        }
        return [
            .init(label: "Amount", isAmount: true, value: amount),
            // The 8…6 cut, as on the review's To header and the receipt.
            .init(label: "To", value: PaymentRequestDecoder.middleTruncated(destination)),
            .init(label: "Network fee", value: fee),
            .init(label: "Total", value: total),
            .init(label: "From", value: from),
        ] + extras
    }
}

// MARK: - Route copy

/// The words for what the plan decided (onchain-wallet.md §7). Spending is
/// the private side (ecash at a mint), Savings the standard one (on-chain).
enum RouteCopy {
    /// The note under the review's rows, if the plan has one to say.
    /// `savingsAvailableSat`: what Savings can spend, for the note that
    /// points there.
    @MainActor
    static func note(for plan: RoutePlan, savingsAvailableSat: UInt64) -> (text: String, severity: ErrorSeverity)? {
        switch plan.note {
        case .keepPrivateCannotPay:
            guard let selected = plan.selected else { return nil }
            if let failure = selected.result.failure {
                return ("\(PaymentSourceCopy.firstSentence(failure.message)) Pay from Savings instead.", .caution)
            }
            return ("Not enough in Spending. Pay from Savings instead (\(PaymentSourceCopy.sats(savingsAvailableSat)) available).", .caution)
        case .fellBackToPrivate:
            return ("Not enough in Savings, paying from Spending.", .info)
        case .nothingCanPay:
            // The selected source's own words.
            guard let selected = plan.selected else { return nil }
            if let shortfall = selected.result.shortfall {
                return (PaymentSourceCopy.notEnoughIn(selected.privacy, availableSat: shortfall.availableSat), .caution)
            }
            return selected.result.failure.map { ($0.message, .caution) }
        case .none, .otherSideCannotPay:
            // The source list says why the other source can't pay.
            return nil
        }
    }
}

// MARK: - One look for both rails (onchain-wallet.md §8)

/// What the review's own rows ask the screen to open.
enum RailReviewAction: String, Identifiable {
    /// Ecash: another mint pays.
    case chooseMint
    /// On-chain: coin control.
    case chooseCoins
    /// On-chain: a custom fee rate.
    case customFee
    /// How fast it confirms: the wallet's fee tiers or the mint's options.
    case speed

    var id: String { rawValue }
}

/// Every value a Bitcoin-address review shows. Each rail fills it; one
/// anatomy renders it (`BitcoinAddressReviewBody`), so picking another source
/// changes values, never rows.
struct BitcoinReviewRows: Equatable {
    struct Speed: Equatable {
        /// One speed on offer, for the Speed sheet.
        struct Option: Equatable, Identifiable {
            let tier: FeeTier
            /// What it costs, from real numbers only: the wallet's rate
            /// ("12 sat/vB") or the mint's reserve ("Fee up to ₿1,554").
            var detail: String? = nil
            var id: String { tier.rawValue }
        }

        /// nil while unknown or when a custom rate is set.
        var selected: FeeTier?
        /// The Arrives row's value: "~1 hr", "Custom · 5 sat/vB", "Checking…".
        var value: String
        var spokenValue: String
        /// The speeds this source can pay at, fastest first.
        var options: [Option]
        /// On-chain: a custom rate is one tap deeper.
        var offersCustom: Bool = false
        var customRate: UInt64? = nil
        /// Under the Speed sheet's rows.
        var footnote: String

        /// With one speed and nothing to set, the row only names it.
        var canChange: Bool { options.count > 1 || offersCustom }
        var enabled: Set<FeeTier> { Set(options.map(\.tier)) }
    }

    var speed: Speed
    /// nil while priced again or not known.
    var networkFee: String?
    var total: String?
    /// Savings: what coin control is set to ("Automatic", "2 coins"), reached
    /// from the Speed sheet. nil for Spending.
    var coins: String? = nil
    /// Spending without a route row (no Savings): the review's first row
    /// names the mint instead, with a chevron when another mint can pay.
    var mintName: String? = nil
    var canChooseMint = false
    /// The rail's own words when it can't pay (short, or not priced).
    var problem: String?

    /// The rows for the selected candidate, from its rail's own builder.
    /// Before the first plan lands, `pendingRailID` says whose rows wait.
    @MainActor
    static func make(
        candidate: RouteCandidate?,
        pendingRailID: PaymentRailID?,
        context: RailReviewContext,
        rails: PaymentRailRegistry
    ) -> BitcoinReviewRows {
        let kind = candidate.map(RailReviewKind.init) ?? RailReviewKind(railID: pendingRailID ?? .cashu)
        switch kind {
        case .ecash: return EcashBitcoinReview.rows(candidate: candidate, context: context)
        case .onchain: return OnchainBitcoinReview.rows(candidate: candidate, context: context, rail: rails.onchain)
        }
    }
}

/// The mint's values for a Bitcoin-address review: its on-chain fee options
/// as speeds, the reserve as "Up to", and the mint it pays from.
enum EcashBitcoinReview {
    @MainActor
    static func rows(candidate: RouteCandidate?, context: RailReviewContext) -> BitcoinReviewRows {
        let useSymbol = SettingsManager.shared.useBitcoinSymbol
        let sats = { AmountFormatter.sats($0, useBitcoinSymbol: useSymbol) }
        let result = candidate?.result
        var melt: MeltQuoteInfo?
        if case .ecashMelt(let quote)? = result?.quote?.payload ?? result?.shortfall?.detail?.payload { melt = quote }

        // One row per tier the mint offers, fastest first, with the reserve
        // of the option picking it quotes (the tier's cheapest).
        var byTier: [FeeTier: OnchainMeltFeeOption] = [:]
        for option in melt?.onchainFeeOptions ?? [] {
            if let known = byTier[option.tier], known.feeReserve <= option.feeReserve { continue }
            byTier[option.tier] = option
        }
        let options = FeeTier.fastestFirst.compactMap { tier in
            byTier[tier].map { BitcoinReviewRows.Speed.Option(tier: tier, detail: "Fee up to \(sats($0.feeReserve))") }
        }
        let selected = context.options.mintFeeTier.flatMap { byTier[$0] == nil ? nil : $0 }
            ?? melt?.estimatedBlocks.map(FeeTier.init(estimatedBlocks:))
        let value: (String, String) = selected.map { ($0.arrivalHint, $0.spokenArrivalHint) }
            ?? (melt == nil && (candidate == nil || context.isRefreshing) ? ("Checking…", "Checking the mint's fee") : ("—", "Not known"))

        let summary = melt.map { MeltPaymentSummary(quote: $0) }
        let mint = melt.flatMap { context.mintForURL($0.mintUrl) } ?? context.fallbackMint

        var problem: String?
        switch result {
        case .unaffordable(let available, _, _)?:
            problem = PaymentSourceCopy.notEnoughIn(.private, availableSat: available)
        case .failed(let failure)?:
            problem = failure.message
        default:
            break
        }

        return BitcoinReviewRows(
            speed: .init(
                selected: selected,
                value: value.0,
                spokenValue: value.1,
                options: options,
                footnote: "Your mint sets these fees."
            ),
            networkFee: summary?.feeText(format: sats),
            total: summary?.totalText(format: sats),
            mintName: context.mintChosenInSourceList ? nil : (mint?.name ?? "—"),
            canChooseMint: context.canChangeMint && !context.mintChosenInSourceList,
            problem: problem
        )
    }
}

extension FeeTier {
    /// The Speed sheet's order.
    static let fastestFirst: [FeeTier] = [.fast, .normal, .slow]
}

/// Send → Review for a Bitcoin address, the same anatomy whichever source
/// pays: compact hero, then four quiet rows (From, Arrives, Network fee,
/// Total), one reserved note line, and "Send ₿N". The choices most people
/// never make (speed, a custom rate, coins) are one tap deeper, in the Speed
/// sheet. Only values change between sources (content transitions); a
/// re-quote shows pending values at final height.
struct BitcoinAddressReviewBody<RouteRow: View>: View {
    struct Commit {
        let title: String
        let spokenTitle: String
        let isEnabled: Bool
        let action: () -> Void
    }

    let rows: BitcoinReviewRows
    let amount: UInt64
    let amountIsDimmed: Bool
    /// A plan or quote is on its way: the priced rows show pending.
    let isPending: Bool
    let isWorking: Bool
    let note: (text: String, severity: ErrorSeverity)?
    let commit: Commit
    let context: RailReviewContext
    @ViewBuilder let routeRow: () -> RouteRow

    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @ObservedObject private var settings = SettingsManager.shared
    @State private var sheet: RailReviewAction?

    var body: some View {
        VStack(spacing: 0) {
            PayFlowScaffold(heroBand: .compact) {
                CurrencyAmountDisplay(
                    amount: amount,
                    primary: $settings.amountDisplayPrimary,
                    isDimmed: amountIsDimmed
                )
                .animation(CashuMotion.crossFade, value: amount)
                .animation(CashuMotion.crossFade, value: amountIsDimmed)
            } details: {
                VStack(spacing: 0) {
                    routeRow()
                        .disabled(isWorking)
                    // Without Savings there is no route row: the first row
                    // names the mint, as on every other send.
                    if let mintName = rows.mintName {
                        PaymentSourceDetailRow(
                            label: "Mint",
                            value: mintName,
                            accessibilityHint: "Chooses the mint that pays",
                            action: rows.canChooseMint ? { open(.chooseMint) } : nil
                        )
                        .disabled(isWorking)
                        .accessibilityIdentifier("cashu.send.review.detail")
                    }
                    PaymentSourceDetailRow(
                        label: "Arrives",
                        value: rows.speed.value,
                        accessibilityLabel: "Arrives, \(rows.speed.spokenValue)",
                        accessibilityHint: "Changes how fast the payment confirms",
                        inputLabels: ["Arrives", "Speed"],
                        action: rows.speed.canChange ? { open(.speed) } : nil
                    )
                    .disabled(isWorking)
                    .accessibilityIdentifier("cashu.send.review.speed")
                    // The same row as From and Arrives, so all four share one
                    // height and their values one right edge.
                    PaymentSourceDetailRow(
                        label: "Network fee",
                        value: rows.networkFee ?? "—",
                        accessibilityLabel: "Network fee, \(rows.networkFee ?? "not known")",
                        isPending: isPending || rows.networkFee == nil && rows.problem == nil,
                        action: nil
                    )
                    PaymentSourceDetailRow(
                        label: "Total",
                        value: rows.total ?? "—",
                        accessibilityLabel: "Total, \(rows.total ?? "not known")",
                        isPending: isPending || rows.total == nil && rows.problem == nil,
                        action: nil
                    )
                    noteLine
                }
                .contentTransition(.opacity)
                .animation(CashuMotion.crossFade, value: rows)
                .padding(.top, 16)
                .padding(.horizontal)
            } footer: {
                EmptyView()
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)

            Button(action: commit.action) {
                Text(commit.title)
                    .contentTransition(.numericText())
            }
            .flatSheetSecondaryButton()
            .accessibilityLabel(commit.spokenTitle)
            .disabled(!commit.isEnabled)
            .accessibilityIdentifier("cashu.send.onchain.send")
            .padding(.horizontal)
            .padding(.bottom, 16)
        }
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("cashu.send.review")
        .sheet(item: $sheet) { action in
            RailReviewSheet(action: action, rows: rows, context: context) { next in
                sheet = next
            }
        }
    }

    private func open(_ action: RailReviewAction) {
        if action == .chooseMint {
            context.onChooseMint()
        } else {
            sheet = action
        }
    }

    /// One line, always reserved, for the plan's note or the rail's problem.
    private var noteLine: some View {
        Group {
            if dynamicTypeSize.isAccessibilitySize {
                Text(note?.text ?? " ")
                    .lineLimit(nil)
            } else {
                Text(note?.text ?? " ")
                    .lineLimit(2, reservesSpace: true)
            }
        }
        .font(.footnote)
        .foregroundStyle((note?.severity ?? .info).noteForeground)
        .multilineTextAlignment(.leading)
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(.top, 12)
        .paymentDetailColumn()
        .contentTransition(.opacity)
        .accessibilityHidden(note == nil)
        .accessibilityIdentifier("cashu.send.review.note")
    }
}

/// The sheets a review's rows open, from the rail that owns them.
private struct RailReviewSheet: View {
    let action: RailReviewAction
    let rows: BitcoinReviewRows
    let context: RailReviewContext
    /// A link in the Speed sheet opens the next sheet in its place.
    let open: (RailReviewAction) -> Void

    @EnvironmentObject private var rails: PaymentRailRegistry

    var body: some View {
        switch action {
        case .speed:
            speedSheet
        case .customFee:
            OnchainCustomFeeSheet(
                estimates: rails.onchain.feeEstimates,
                initial: {
                    if case .custom(let rate) = context.options.fee { return rate }
                    return rails.onchain.feeEstimates?.normal
                }()
            ) { rate in
                context.updateOptions { $0.fee = .custom(satPerVb: rate) }
            }
        case .chooseCoins:
            OnchainCoinPickerSheet(rail: rails.onchain, initialSelection: context.options.coins) { selection in
                guard selection != context.options.coins else { return }
                context.updateOptions { $0.coins = selection }
            }
        case .chooseMint:
            EmptyView()
        }
    }

    /// "Speed": the tiers on offer, fastest first, then what only Savings
    /// has (a custom rate, coin control).
    private var speedSheet: some View {
        var links: [PaymentChoiceLink] = []
        if rows.speed.offersCustom {
            links.append(PaymentChoiceLink(
                id: RailReviewAction.customFee.rawValue,
                title: "Custom",
                value: rows.speed.customRate.map { "\($0) sat/vB" },
                hint: "Sets your own fee rate",
                identifier: "cashu.send.speed.custom"
            ))
        }
        if let coins = rows.coins {
            links.append(PaymentChoiceLink(
                id: RailReviewAction.chooseCoins.rawValue,
                title: "Coins",
                value: coins,
                hint: "Chooses which coins pay for this",
                identifier: "cashu.send.speed.coins"
            ))
        }
        return PaymentChoiceSheet(
            title: "Speed",
            rows: rows.speed.options.map { option in
                PaymentChoiceRow(
                    id: option.tier.rawValue,
                    title: option.tier.title,
                    supporting: "Arrives in \(option.tier.arrivalHint)",
                    trailing: option.detail,
                    isSelected: rows.speed.selected == option.tier,
                    isEnabled: option.detail != nil,
                    spokenTitle: "\(option.tier.title), arrives in \(option.tier.spokenArrivalHint)",
                    inputLabels: [option.tier.title],
                    identifier: "cashu.send.speed.\(option.tier.rawValue)"
                )
            },
            links: links,
            footnote: rows.speed.footnote,
            identifier: "cashu.send.speeds",
            onPick: { id in
                guard let tier = FeeTier(rawValue: id) else { return }
                context.selectSpeed(tier)
            },
            onLink: { id in
                guard let next = RailReviewAction(rawValue: id) else { return }
                open(next)
            }
        )
    }
}

// MARK: - History receipts (§8)

/// The rows of a Bitcoin receipt in History, the same for both sources in
/// the same order (onchain-wallet.md §8). Sent: Amount, To, Network fee,
/// Total, From, then Status, Date and the extras. Received: Address, To, then
/// Status, Date and the extras (the amount is the receipt's hero). From/To name the source: "Spending ·
/// <mint>" or "Savings".
enum BitcoinReceiptRows {
    struct Row: Equatable {
        let label: String
        let value: String
        var copyValue: String? = nil
    }

    struct Facts {
        let isOutgoing: Bool
        let amount: UInt64
        /// What the sender paid the network; nil when not known.
        let fee: UInt64?
        /// The recipient of a send.
        let counterpartyAddress: String?
        /// The address a receive arrived at.
        let ownAddress: String?
        /// "Spending · <mint>" or "Savings": where the money came from or went.
        let sourceName: String
        /// nil while a seen deposit's stage sits under its amount instead.
        let status: String?
        let date: Date
        var feeRate: String? = nil
        var blockHeight: UInt32? = nil
        var txid: String? = nil
    }

    static let savingsName = PaymentSourceCopy.savings

    static func spendingName(_ mintName: String?) -> String {
        PaymentSourceCopy.spendingTitle(mintName)
    }

    static func rows(_ facts: Facts, useBitcoinSymbol: Bool = false) -> [Row] {
        let sats = { AmountFormatter.sats($0, useBitcoinSymbol: useBitcoinSymbol) }
        var rows: [Row] = []
        if facts.isOutgoing {
            // Amount + Network fee = Total. A receive's amount is the hero alone.
            rows.append(Row(label: "Amount", value: sats(facts.amount)))
            rows.append(address("To", facts.counterpartyAddress))
            let fee = facts.fee.flatMap { $0 > 0 ? $0 : nil }
            rows.append(Row(label: "Network fee", value: fee.map(sats) ?? "—"))
            rows.append(Row(label: "Total", value: sats(facts.amount.saturatingAdd(fee ?? 0))))
            rows.append(Row(label: "From", value: facts.sourceName))
        } else {
            rows.append(address("Address", facts.ownAddress))
            rows.append(Row(label: "To", value: facts.sourceName))
        }
        if let status = facts.status {
            rows.append(Row(label: "Status", value: status))
        }
        rows.append(Row(label: "Date", value: facts.date.formatted(date: .abbreviated, time: .shortened)))
        if let rate = facts.feeRate {
            rows.append(Row(label: "Fee rate", value: rate))
        }
        if let height = facts.blockHeight {
            rows.append(Row(label: "Block height", value: height.formatted()))
        }
        if let txid = facts.txid {
            rows.append(Row(label: "Transaction ID", value: PaymentRequestDecoder.middleTruncated(txid), copyValue: txid))
        }
        return rows
    }

    private static func address(_ label: String, _ address: String?) -> Row {
        guard let address else { return Row(label: label, value: "—") }
        return Row(label: label, value: PaymentRequestDecoder.middleTruncated(address), copyValue: address)
    }
}
