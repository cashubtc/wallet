import SwiftUI

// Where a payment comes from or goes to (onchain-wallet.md §1): Spending is
// ecash at your mints, Savings is your own on-chain Bitcoin. The router picks;
// the review names the pick in one quiet route row, and tapping it opens the
// source list. Internal types keep `PaymentPrivacy` (.private = Spending,
// .standard = Savings); the words here never say "private".

/// Send or Receive: which way the money moves through the chosen source.
enum PaymentSourceDirection {
    case send
    case receive
}

/// One row of the "Pay from" / "Receive to" list.
struct PaymentSourceOption: Identifiable, Equatable {
    enum Kind: Equatable {
        /// Ecash at this mint.
        case spending(mintURL: String)
        /// The wallet's own on-chain Bitcoin.
        case savings
    }

    let kind: Kind
    /// "Spending · Testnut" / "Savings".
    let title: String
    /// What choosing it means, or why it can't (then the row is disabled).
    let supportingText: String
    /// The fee from a real quote ("Up to 1,022 sat", "281 sat"); never invented.
    var fee: String? = nil
    var isSelected = false
    /// Why this source can't take the payment; non-nil disables the row.
    var disabledReason: String? = nil

    var id: String {
        switch kind {
        case .spending(let mintURL): return "spending:\(mintURL)"
        case .savings: return "savings"
        }
    }

    var isEnabled: Bool { disabledReason == nil }

    var privacy: PaymentPrivacy {
        if case .savings = kind { return .standard }
        return .private
    }

    var mintURL: String? {
        if case .spending(let url) = kind { return url }
        return nil
    }
}

// MARK: - Copy

/// The words for sources (onchain-wallet.md §1, §5, §7).
enum PaymentSourceCopy {
    static let spending = "Spending"
    static let savings = "Savings"

    /// "Spending · Testnut", or "Spending" when the mint isn't known yet.
    static func spendingTitle(_ mintName: String?) -> String {
        guard let mintName, !mintName.isEmpty else { return spending }
        return "\(spending) · \(mintName)"
    }

    static func name(_ privacy: PaymentPrivacy) -> String {
        privacy == .private ? spending : savings
    }

    /// The route row's label.
    static func rowLabel(_ direction: PaymentSourceDirection) -> String {
        direction == .send ? "From" : "To"
    }

    /// The source list's title, and the start of the route row's spoken label.
    static func listTitle(_ direction: PaymentSourceDirection) -> String {
        direction == .send ? "Pay from" : "Receive to"
    }

    /// "Pay from, Spending, Testnut" / "Receive to, Savings".
    static func accessibilityLabel(_ direction: PaymentSourceDirection, value: String) -> String {
        "\(listTitle(direction)), \(value.replacingOccurrences(of: " · ", with: ", "))"
    }

    static func accessibilityHint(_ direction: PaymentSourceDirection) -> String {
        direction == .send
            ? "Shows where this payment can come from"
            : "Shows where this payment can go"
    }

    static let receiveSpending = "Arrives at your mint"
    static let receiveSavings = "Your own address, public on the Bitcoin network"

    @MainActor
    static func sendSupporting(_ privacy: PaymentPrivacy, availableSat: UInt64) -> String {
        let available = "\(sats(availableSat)) available"
        return privacy == .private
            ? "Through your mint · \(available)"
            : "Public on the Bitcoin network · \(available)"
    }

    /// A source that can't cover the amount, in the list.
    @MainActor
    static func notEnough(availableSat: UInt64) -> String {
        "Not enough · \(sats(availableSat)) available"
    }

    /// The selected source's own words when nothing can pay (§7 step 7), and
    /// the amount row's when the picked source is short (§5).
    @MainActor
    static func notEnoughIn(_ privacy: PaymentPrivacy, availableSat: UInt64) -> String {
        "Not enough in \(name(privacy)). \(sats(availableSat)) available"
    }

    /// The trailing fee for a real quote; nil for a balance estimate.
    @MainActor
    static func fee(for quote: RailQuote?) -> String? {
        guard let quote else { return nil }
        switch quote.feeKind {
        case .unknown: return nil
        case .upTo: return "Up to \(sats(quote.feeSat))"
        case .exact: return sats(quote.feeSat)
        }
    }

    /// A failure's first sentence only, so a note or a list row keeps to its
    /// lines ("Couldn't reach the mint." without the retry advice).
    static func firstSentence(_ text: String) -> String {
        let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
        if let end = trimmed.range(of: ". ") {
            return String(trimmed[..<end.lowerBound]) + "."
        }
        guard let last = trimmed.last, !".!?…".contains(last) else { return trimmed }
        return trimmed + "."
    }

    @MainActor
    static func sats(_ value: UInt64) -> String {
        AmountFormatter.sats(value, useBitcoinSymbol: SettingsManager.shared.useBitcoinSymbol)
    }
}

// MARK: - Building the list

enum PaymentSourceList {
    /// A source's reason to be disabled, from the router's answer for it.
    @MainActor
    static func disabledReason(for result: RailQuoteResult) -> String? {
        switch result {
        case .quoted: return nil
        case .unaffordable(let available, _, _): return PaymentSourceCopy.notEnough(availableSat: available)
        case .failed(let failure): return PaymentSourceCopy.firstSentence(failure.message)
        }
    }

    /// Send → "Pay from": each mint that can pay this destination, then
    /// Savings when it can. `plan` is the router's current answer (nil before
    /// the first one lands); `evaluatedMintURL` is the mint whose answer the
    /// ecash candidate carries. Other mints are judged by their balance only:
    /// they haven't been asked, so they show no fee.
    @MainActor
    static func send(
        plan: RoutePlan?,
        amountSat: UInt64,
        spendingMints: [MintInfo],
        evaluatedMintURL: String?,
        savingsCanPay: Bool,
        savingsSpendableSat: UInt64,
        pendingSelection: PaymentPrivacy
    ) -> [PaymentSourceOption] {
        let candidates = plan?.candidates ?? []
        let spendingCandidate = candidates.first { $0.privacy == .private }
        let savingsCandidate = candidates.first { $0.privacy == .standard }
        let selectedPrivacy = plan?.selected?.privacy ?? pendingSelection
        // With a plan, only its candidates are sources.
        let includesSpending = plan == nil ? !spendingMints.isEmpty : spendingCandidate != nil
        let includesSavings = plan == nil ? savingsCanPay : savingsCandidate != nil

        var options: [PaymentSourceOption] = []
        if includesSpending {
            let evaluated = evaluatedMintURL ?? spendingMints.first?.url
            for mint in spendingMints {
                let isEvaluated = mint.url == evaluated
                var reason: String?
                var fee: String?
                if isEvaluated, let result = spendingCandidate?.result {
                    reason = disabledReason(for: result)
                    fee = PaymentSourceCopy.fee(for: result.quote)
                } else if amountSat > 0, mint.balance < amountSat {
                    reason = PaymentSourceCopy.notEnough(availableSat: mint.balance)
                }
                options.append(PaymentSourceOption(
                    kind: .spending(mintURL: mint.url),
                    title: PaymentSourceCopy.spendingTitle(mint.name),
                    supportingText: reason ?? PaymentSourceCopy.sendSupporting(.private, availableSat: mint.balance),
                    fee: reason == nil ? fee : nil,
                    isSelected: selectedPrivacy == .private && isEvaluated,
                    disabledReason: reason
                ))
            }
        }
        if includesSavings {
            let reason = savingsCandidate.flatMap { disabledReason(for: $0.result) }
            options.append(PaymentSourceOption(
                kind: .savings,
                title: PaymentSourceCopy.savings,
                supportingText: reason ?? PaymentSourceCopy.sendSupporting(.standard, availableSat: savingsSpendableSat),
                fee: reason == nil ? PaymentSourceCopy.fee(for: savingsCandidate?.result.quote) : nil,
                isSelected: selectedPrivacy == .standard,
                disabledReason: reason
            ))
        }
        return options
    }

    /// Receive → "Receive to": each mint that takes on-chain deposits, then
    /// Savings. Nothing to price, so no fees and nothing disabled.
    static func receive(
        spendingMints: [MintInfo],
        selectedMintURL: String?,
        savingsAvailable: Bool,
        selected: PaymentPrivacy
    ) -> [PaymentSourceOption] {
        var options = spendingMints.map { mint in
            PaymentSourceOption(
                kind: .spending(mintURL: mint.url),
                title: PaymentSourceCopy.spendingTitle(mint.name),
                supportingText: PaymentSourceCopy.receiveSpending,
                isSelected: selected == .private && mint.url == (selectedMintURL ?? spendingMints.first?.url)
            )
        }
        if savingsAvailable {
            options.append(PaymentSourceOption(
                kind: .savings,
                title: PaymentSourceCopy.savings,
                supportingText: PaymentSourceCopy.receiveSavings,
                isSelected: selected == .standard
            ))
        }
        return options
    }

    /// The route row's value: the selected row's title.
    static func selectedTitle(in options: [PaymentSourceOption]) -> String? {
        options.first(where: \.isSelected)?.title
    }
}

// MARK: - Route row

/// The one quiet row that names where a payment comes from or goes to:
/// "From  Spending · Testnut ›" / "To  Savings ›". Same anatomy and height as
/// the other detail rows; with one source it names it without a chevron and
/// does nothing when tapped.
struct PaymentRouteRow: View {
    let direction: PaymentSourceDirection
    let value: String
    /// nil when there is nothing else to pick.
    let onOpen: (() -> Void)?

    var body: some View {
        PaymentSourceDetailRow(
            label: PaymentSourceCopy.rowLabel(direction),
            value: value,
            accessibilityLabel: PaymentSourceCopy.accessibilityLabel(direction, value: value),
            accessibilityHint: PaymentSourceCopy.accessibilityHint(direction),
            inputLabels: [PaymentSourceCopy.rowLabel(direction), PaymentSourceCopy.listTitle(direction)],
            action: onOpen
        )
        .accessibilityIdentifier("cashu.payment.route")
    }
}

/// A detail row that holds a touch target's height whether or not it can be
/// tapped, so a row that gains or loses its chevron (Coins ↔ Mint, one source
/// ↔ several) never moves the rows below it (§8).
struct PaymentSourceDetailRow: View {
    let label: String
    let value: String
    var accessibilityLabel: String? = nil
    var accessibilityHint: String? = nil
    var inputLabels: [String] = []
    let action: (() -> Void)?

    var body: some View {
        if let action {
            Button {
                HapticFeedback.selection()
                action()
            } label: {
                row
            }
            .buttonStyle(.plain)
            .accessibilityLabel(accessibilityLabel ?? label)
            .accessibilityValue(accessibilityLabel == nil ? value : "")
            .accessibilityHint(accessibilityHint ?? "")
            .accessibilityInputLabels(inputLabels.isEmpty ? [label] : inputLabels)
        } else {
            row
                .accessibilityElement(children: .ignore)
                .accessibilityLabel(accessibilityLabel ?? label)
                .accessibilityValue(accessibilityLabel == nil ? value : "")
        }
    }

    @Environment(\.dynamicTypeSize) private var dynamicTypeSize

    private var row: some View {
        Group {
            if dynamicTypeSize.isAccessibilitySize {
                // Accessibility sizes stack label over value, like every
                // other detail row.
                PaymentDetailPair(label: label) { valueAndChevron }
            } else {
                // One line whatever the value's length: a long mint name
                // truncates instead of stacking under the label, so picking a
                // source never changes this row's height (§8).
                HStack(alignment: .firstTextBaseline) {
                    Text(label)
                        .foregroundStyle(.secondary)
                        .layoutPriority(1)
                    Spacer(minLength: 16)
                    valueAndChevron
                }
            }
        }
        .paymentDetailRow(isInteractive: true)
        .contentShape(Rectangle())
    }

    @ViewBuilder
    private var valueAndChevron: some View {
        Text(value)
            .fontWeight(.regular)
            .lineLimit(1)
            .truncationMode(.middle)
            .contentTransition(.opacity)
        // Reserved either way, so the value never shifts sideways.
        Image(systemName: "chevron.right")
            .font(.footnote)
            .foregroundStyle(.tertiary)
            .padding(.leading, 4)
            .opacity(action == nil ? 0 : 1)
            .accessibilityHidden(true)
    }
}

// MARK: - Source list

/// "Pay from" / "Receive to": a native sheet with an inset-grouped list, one
/// row per source. Picking a row closes the sheet; the screen re-plans with
/// that source for this payment only.
struct PaymentSourceSheet: View {
    let direction: PaymentSourceDirection
    let options: [PaymentSourceOption]
    let onPick: (PaymentSourceOption) -> Void

    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            List {
                Section {
                    ForEach(options) { option in
                        Button {
                            HapticFeedback.selection()
                            dismiss()
                            if !option.isSelected { onPick(option) }
                        } label: {
                            PaymentSourceListRow(option: option)
                        }
                        .disabled(!option.isEnabled)
                        // The Button stays the element, so VoiceOver and
                        // tests see a disabled row as dimmed.
                        .accessibilityLabel(option.title.replacingOccurrences(of: " · ", with: ", "))
                        .accessibilityValue([option.supportingText, option.fee.map { "Fee \($0)" }]
                            .compactMap { $0 }.joined(separator: ", "))
                        .accessibilityAddTraits(option.isSelected ? .isSelected : [])
                        .accessibilityInputLabels([option.title, PaymentSourceCopy.name(option.privacy)])
                        .accessibilityIdentifier("cashu.payment.source.\(option.privacy == .private ? "spending" : "savings")")
                    }
                }
            }
            .listStyle(.insetGrouped)
            .navigationTitle(PaymentSourceCopy.listTitle(direction))
            .navigationBarTitleDisplayMode(.inline)
            .accessibilityIdentifier("cashu.payment.sources")
        }
        .presentationDetents([.medium])
        .presentationDragIndicator(.visible)
    }
}

private struct PaymentSourceListRow: View {
    let option: PaymentSourceOption

    var body: some View {
        HStack(alignment: .center, spacing: 12) {
            VStack(alignment: .leading, spacing: 2) {
                Text(option.title)
                    .font(.body)
                    .foregroundStyle(option.isEnabled ? .primary : .secondary)
                    .lineLimit(1)
                    .truncationMode(.middle)
                Text(option.supportingText)
                    .font(.subheadline)
                    .foregroundStyle(.secondary)
                    .monospacedDigit()
                    .fixedSize(horizontal: false, vertical: true)
            }
            Spacer(minLength: 8)
            if let fee = option.fee {
                Text(fee)
                    .font(.subheadline)
                    .foregroundStyle(.secondary)
                    .monospacedDigit()
            }
            Image(systemName: "checkmark")
                .font(.body.weight(.semibold))
                .foregroundStyle(Color.accentColor)
                .opacity(option.isSelected ? 1 : 0)
        }
        .contentShape(Rectangle())
    }
}

#if DEBUG
#Preview("Source list") {
    Color.clear.sheet(isPresented: .constant(true)) {
        PaymentSourceSheet(
            direction: .send,
            options: [
                PaymentSourceOption(kind: .spending(mintURL: "a"), title: "Spending · Testnut",
                                    supportingText: "Through your mint · 849,719 sat available",
                                    fee: "Up to 1,022 sat", isSelected: true),
                PaymentSourceOption(kind: .spending(mintURL: "b"), title: "Spending · Coinmint",
                                    supportingText: "Not enough · 12,000 sat available",
                                    disabledReason: "Not enough · 12,000 sat available"),
                PaymentSourceOption(kind: .savings, title: "Savings",
                                    supportingText: "Public on the Bitcoin network · 79,438 sat available",
                                    fee: "281 sat"),
            ],
            onPick: { _ in }
        )
    }
}
#endif
