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
    /// The fee from a real quote ("Fee up to 1,022 sat", "Fee 281 sat"); never invented.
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
    static let receiveSavings = "Your own address"

    /// One line per row: what the source can spend. The trade-off is said
    /// once, under the list (`listFootnote`).
    @MainActor
    static func sendSupporting(_ privacy: PaymentPrivacy, availableSat: UInt64) -> String {
        "\(sats(availableSat)) available"
    }

    /// The trade-off between the sources, said once under the list.
    static func listFootnote(_ direction: PaymentSourceDirection) -> String {
        direction == .send
            ? "Spending pays through your mint. Savings pays from your own Bitcoin, and its payments are public on the Bitcoin network."
            : "Spending arrives at your mint. Savings arrives at your own address, which is public on the Bitcoin network."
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
        case .upTo: return "Fee up to \(sats(quote.feeSat))"
        case .exact: return "Fee \(sats(quote.feeSat))"
        }
    }

    /// The row's one supporting line: "849,719 sat available · fee up to
    /// 1,022 sat".
    static func supportingLine(_ supporting: String, fee: String?) -> String {
        guard let fee, let first = fee.first else { return supporting }
        return "\(supporting) · \(first.lowercased())\(fee.dropFirst())"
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
    /// The value is being worked out again: it keeps its width, unseen,
    /// under a mini spinner, so the row holds still.
    var isPending = false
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
                .accessibilityAddTraits(.isStaticText)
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
            .opacity(isPending ? 0 : 1)
            .overlay(alignment: .trailing) {
                if isPending {
                    ProgressView().controlSize(.mini)
                }
            }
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

/// "Pay from" / "Receive to": the app's content-fit choice sheet, one row per
/// source and the trade-off said once underneath. Picking a row closes the
/// sheet; the screen re-plans with that source for this payment only.
struct PaymentSourceSheet: View {
    let direction: PaymentSourceDirection
    let options: [PaymentSourceOption]
    let onPick: (PaymentSourceOption) -> Void

    var body: some View {
        var spendingIndex = 0
        let choiceRows: [PaymentChoiceRow] = options.map { option in
            let identifier: String
            if option.privacy == .private {
                identifier = spendingIndex == 0 ? "cashu.payment.source.spending" : "cashu.payment.source.spending.\(spendingIndex)"
                spendingIndex += 1
            } else {
                identifier = "cashu.payment.source.savings"
            }
            return PaymentChoiceRow(
                id: option.id,
                title: option.title,
                // The fee follows the balance on the supporting line, so
                // a long mint name keeps the title's whole width.
                supporting: PaymentSourceCopy.supportingLine(option.supportingText, fee: option.fee),
                isSelected: option.isSelected,
                isEnabled: option.isEnabled,
                spokenTitle: option.title.replacingOccurrences(of: " · ", with: ", "),
                inputLabels: [option.title, PaymentSourceCopy.name(option.privacy)],
                identifier: identifier
            )
        }
        return PaymentChoiceSheet(
            title: PaymentSourceCopy.listTitle(direction),
            rows: choiceRows,
            footnote: PaymentSourceCopy.listFootnote(direction),
            identifier: "cashu.payment.sources",
            onPick: { id in
                guard let option = options.first(where: { $0.id == id }), !option.isSelected else { return }
                onPick(option)
            }
        )
    }
}

// MARK: - Choice sheet

/// One row of a `PaymentChoiceSheet`.
struct PaymentChoiceRow: Identifiable, Equatable {
    let id: String
    let title: String
    /// One secondary line under the title.
    var supporting: String? = nil
    /// A quiet trailing fact (a fee, a rate).
    var trailing: String? = nil
    var isSelected = false
    var isEnabled = true
    var spokenTitle: String? = nil
    var inputLabels: [String] = []
    var identifier: String? = nil
}

/// A row under the choices that opens something deeper (Custom, Coins).
struct PaymentChoiceLink: Identifiable, Equatable {
    let id: String
    let title: String
    var value: String? = nil
    var hint: String? = nil
    var identifier: String? = nil
}

/// The one sheet every payment choice uses (source, speed): a short titled
/// list that hugs its rows, a checkmark on the current choice, an optional
/// group of deeper links and one footnote. Picking a row closes the sheet.
struct PaymentChoiceSheet: View {
    let title: String
    let rows: [PaymentChoiceRow]
    var links: [PaymentChoiceLink] = []
    var footnote: String? = nil
    var identifier: String? = nil
    let onPick: (String) -> Void
    var onLink: (String) -> Void = { _ in }

    @Environment(\.dismiss) private var dismiss
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @State private var contentHeight: CGFloat = 0

    /// Drag indicator, inline title bar and the room under the last line.
    private static let chrome: CGFloat = 84

    private var detents: Set<PresentationDetent> {
        let estimate = CGFloat(rows.count + links.count) * 64 + (footnote == nil ? 0 : 64)
        let height = (contentHeight > 0 ? contentHeight : estimate) + Self.chrome
        // Large text can outgrow any fixed height: let it open fully.
        return dynamicTypeSize.isAccessibilitySize ? [.height(height), .large] : [.height(height)]
    }

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(spacing: 0) {
                    ForEach(rows) { row in
                        choiceButton(row)
                    }
                    if !links.isEmpty {
                        Rectangle()
                            .fill(Color(.separator))
                            .frame(height: 0.5)
                            .padding(.horizontal, 20)
                            .padding(.vertical, 4)
                        ForEach(links) { link in
                            linkButton(link)
                        }
                    }
                    if let footnote {
                        Text(footnote)
                            .font(.footnote)
                            .foregroundStyle(.secondary)
                            .fixedSize(horizontal: false, vertical: true)
                            .frame(maxWidth: .infinity, alignment: .leading)
                            .padding(.horizontal, 20)
                            .padding(.top, 12)
                            .padding(.bottom, 4)
                    }
                }
                .onGeometryChange(for: CGFloat.self) { proxy in
                    proxy.size.height
                } action: { height in
                    contentHeight = height
                }
                .accessibilityElement(children: .contain)
                .accessibilityIdentifier(identifier ?? "cashu.payment.choices")
            }
            .scrollBounceBehavior(.basedOnSize)
            .navigationTitle(title)
            .navigationBarTitleDisplayMode(.inline)
        }
        .presentationDetents(detents)
        .presentationDragIndicator(.visible)
        .compactBottomSheetSurface()
    }

    private func choiceButton(_ row: PaymentChoiceRow) -> some View {
        let value = [row.supporting, row.trailing].compactMap { $0 }.joined(separator: ", ")
        return Button {
            HapticFeedback.selection()
            dismiss()
            onPick(row.id)
        } label: {
            choiceLabel(row)
        }
        .buttonStyle(.plain)
        .disabled(!row.isEnabled)
        .accessibilityLabel(row.spokenTitle ?? row.title)
        .accessibilityValue(value)
        .accessibilityAddTraits(row.isSelected ? .isSelected : [])
        .accessibilityInputLabels(row.inputLabels.isEmpty ? [row.title] : row.inputLabels)
        .accessibilityIdentifier(row.identifier ?? row.id)
    }

    private func linkButton(_ link: PaymentChoiceLink) -> some View {
        Button {
            // The caller swaps this sheet for the next.
            HapticFeedback.selection()
            onLink(link.id)
        } label: {
            linkLabel(link)
        }
        .buttonStyle(.plain)
        .accessibilityLabel(link.title)
        .accessibilityValue(link.value ?? "")
        .accessibilityHint(link.hint ?? "")
        .accessibilityIdentifier(link.identifier ?? link.id)
    }

    private func choiceLabel(_ row: PaymentChoiceRow) -> some View {
        HStack(alignment: .center, spacing: 12) {
            VStack(alignment: .leading, spacing: 2) {
                Text(row.title)
                    .font(.body)
                    .foregroundStyle(row.isEnabled ? .primary : .secondary)
                    .lineLimit(1)
                    .truncationMode(.middle)
                if let supporting = row.supporting {
                    Text(supporting)
                        .font(.subheadline)
                        .foregroundStyle(.secondary)
                        .monospacedDigit()
                        .lineLimit(dynamicTypeSize.isAccessibilitySize ? nil : 2)
                }
            }
            Spacer(minLength: 8)
            if let trailing = row.trailing {
                Text(trailing)
                    .font(.subheadline)
                    .foregroundStyle(.secondary)
                    .monospacedDigit()
                    .lineLimit(1)
                    .layoutPriority(1)
            }
            // Reserved either way, so nothing shifts when the choice moves.
            Image(systemName: "checkmark")
                .font(.body.weight(.semibold))
                .foregroundStyle(Color.accentColor)
                .opacity(row.isSelected ? 1 : 0)
                .accessibilityHidden(true)
        }
        .padding(.horizontal, 20)
        .padding(.vertical, 12)
        .frame(minHeight: 56)
        .contentShape(Rectangle())
    }

    private func linkLabel(_ link: PaymentChoiceLink) -> some View {
        HStack(spacing: 12) {
            Text(link.title)
                .font(.body)
            Spacer(minLength: 8)
            if let value = link.value {
                Text(value)
                    .font(.subheadline)
                    .foregroundStyle(.secondary)
                    .monospacedDigit()
                    .lineLimit(1)
            }
            Image(systemName: "chevron.right")
                .font(.footnote.weight(.semibold))
                .foregroundStyle(.tertiary)
                .accessibilityHidden(true)
        }
        .padding(.horizontal, 20)
        .padding(.vertical, 12)
        .frame(minHeight: 48)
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
                                    supportingText: "849,719 sat available",
                                    fee: "Fee up to 1,022 sat", isSelected: true),
                PaymentSourceOption(kind: .spending(mintURL: "b"), title: "Spending · Coinmint",
                                    supportingText: "Not enough · 12,000 sat available",
                                    disabledReason: "Not enough · 12,000 sat available"),
                PaymentSourceOption(kind: .savings, title: "Savings",
                                    supportingText: "79,438 sat available",
                                    fee: "Fee 281 sat"),
            ],
            onPick: { _ in }
        )
    }
}
#endif
