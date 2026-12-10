import SwiftUI

/// Receipt for a payment on the on-chain rail: amount, Private: No, the
/// address, fee and fee rate, status with confirmations, block height, the
/// transaction ID and the explorer, plus Speed up while an outgoing payment
/// is unconfirmed. Shares the activity sheet and receipt rows of
/// `TransactionDetailView`.
struct OnchainTransactionDetailView: View {
    @EnvironmentObject private var rails: PaymentRailRegistry
    @ObservedObject private var settings = SettingsManager.shared
    private let priceService = PriceService.shared

    /// The row at open. The live row is followed by id, then by its
    /// replacement after a speed-up.
    private let seed: WalletTransaction
    @State private var followedID: String
    @State private var contentHeight: CGFloat = 0
    @State private var showSpeedUp = false

    init(transaction: WalletTransaction) {
        seed = transaction
        _followedID = State(initialValue: transaction.id)
    }

    private var transaction: WalletTransaction {
        rails.onchain.walletTransactions.first { $0.id == followedID }
            ?? (followedID == seed.id ? seed : rails.onchain.walletTransactions.first { $0.id == seed.id } ?? seed)
    }

    private var details: OnchainRailDetails? { transaction.onchainRail }

    var body: some View {
        ActivityDetailSheet(
            title: transaction.displayTitle,
            contentHeight: contentHeight,
            fitsContent: true
        ) {
            VStack(spacing: 12) {
                VStack(spacing: 16) {
                    hero
                    receiptDetails
                }
                if details?.canSpeedUp == true {
                    Button("Speed Up") {
                        HapticFeedback.selection()
                        showSpeedUp = true
                    }
                    .flatSheetSecondaryButton()
                    .accessibilityHint("Pays a higher fee so this payment confirms sooner")
                    .accessibilityIdentifier("cashu.history.onchain.speed-up")
                }
            }
            .padding(.horizontal)
            .padding(.bottom, 16)
            .contentFitMeasured { contentHeight = $0 }
            .sheet(isPresented: $showSpeedUp) {
                if let details {
                    OnchainSpeedUpSheet(
                        rail: rails.onchain,
                        txid: details.txid,
                        currentRate: details.feeRateSatPerVb,
                        isConfirmed: details.confirmations > 0
                    ) { replacementTxid in
                        followedID = OnchainActivityProjection.rowID(txid: replacementTxid)
                    }
                }
            }
        }
        .accessibilityIdentifier("cashu.history.onchain-detail")
        // While an outgoing payment waits for its first block, keep its
        // status current: Speed Up disappears the moment it confirms, and an
        // open Speed Up sheet turns into its quiet "already confirmed" face
        // instead of offering a replacement the network can only refuse.
        .task(id: watchesConfirmation) {
            guard watchesConfirmation else { return }
            while !Task.isCancelled {
                try? await Task.sleep(for: .seconds(showSpeedUp ? 15 : 30))
                guard !Task.isCancelled else { return }
                await rails.refreshOnchain()
            }
        }
    }

    /// An unconfirmed outgoing payment is watched while its receipt is open.
    private var watchesConfirmation: Bool {
        transaction.type == .outgoing && (details?.confirmations ?? 0) == 0
    }

    @ViewBuilder
    private var hero: some View {
        VStack(spacing: 4) {
            if transaction.status == .completed {
                Image(systemName: "checkmark.circle.fill")
                    .font(.statusGlyph)
                    .foregroundStyle(.green)
                    .padding(.top, 16)
                    .padding(.bottom, 8)
                    .accessibilityLabel("Confirmed")
            }
            TransactionReceiptAmountPair(
                transaction: transaction,
                role: .amountConfirm,
                preferredPrimary: settings.homeBalancePrimary,
                showFiat: settings.showFiatBalance,
                btcPrice: priceService.btcPriceUSD,
                currencyCode: settings.bitcoinPriceCurrency,
                useBitcoinSymbol: settings.useBitcoinSymbol
            )
            .padding(.top, transaction.status == .completed ? 0 : 16)
        }
    }

    private var receiptDetails: some View {
        VStack(spacing: 0) {
            ForEach(Array(rows.enumerated()), id: \.offset) { _, row in
                if let copyValue = row.copyValue {
                    PaymentMetadataRow(
                        label: row.label,
                        value: row.value,
                        layout: .history,
                        symbol: "doc.on.doc",
                        hint: "Copies the \(row.label.lowercased()) to clipboard"
                    ) {
                        UIPasteboard.general.string = copyValue
                        HapticFeedback.notification(.success)
                        ConfirmationToast.show(row.copied)
                    }
                } else {
                    PaymentMetadataRow(label: row.label, value: row.value, layout: .history)
                }
            }
            if let url = details?.explorerURL {
                PaymentExplorerLink(label: "View in block explorer", url: url, layout: .history)
            }
        }
        .padding(.horizontal, 4)
    }

    private struct Row {
        let label: String
        let value: String
        var copyValue: String? = nil
        var copied: String = ""
    }

    private var rows: [Row] {
        var rows: [Row] = [
            Row(label: "Status", value: statusText),
            Row(label: "Date", value: transaction.date.formatted(date: .abbreviated, time: .shortened)),
            Row(label: "Private", value: "No")
        ]
        let isOutgoing = transaction.type == .outgoing
        if isOutgoing, let address = details?.counterpartyAddress {
            rows.append(Row(
                label: "To",
                value: PaymentRequestDecoder.middleTruncated(address),
                copyValue: address,
                copied: "Copied Bitcoin address"
            ))
        } else if !isOutgoing, let address = details?.ownAddress {
            rows.append(Row(
                label: "Address",
                value: PaymentRequestDecoder.middleTruncated(address),
                copyValue: address,
                copied: "Copied Bitcoin address"
            ))
        }
        // A receipt records what was paid: no fee row at zero, and none for a
        // payment someone else paid the fee on.
        if isOutgoing, transaction.fee > 0 {
            rows.append(Row(label: "Fee", value: AmountFormatter.sats(transaction.fee, useBitcoinSymbol: false)))
        }
        if let rate = details?.feeRateSatPerVb {
            rows.append(Row(label: "Fee rate", value: Self.feeRateText(rate)))
        }
        if let height = details?.blockHeight {
            rows.append(Row(label: "Block height", value: height.formatted()))
        }
        if let txid = details?.txid {
            rows.append(Row(
                label: "Transaction ID",
                value: PaymentRequestDecoder.middleTruncated(txid),
                copyValue: txid,
                copied: "Copied transaction ID"
            ))
        }
        return rows
    }

    private var statusText: String {
        let confirmations = details?.confirmations ?? 0
        switch confirmations {
        case 0:
            return "Pending, 0 of \(OnchainActivityProjection.settledConfirmations) confirmations"
        case ..<OnchainActivityProjection.settledConfirmations:
            return "Confirmed, \(confirmations) of \(OnchainActivityProjection.settledConfirmations) confirmations"
        default:
            return "Confirmed, \(confirmations.formatted()) confirmations"
        }
    }

    static func feeRateText(_ rate: Double) -> String {
        let formatted = rate.formatted(.number.precision(.fractionLength(0...1)))
        return "\(formatted) sat/vB"
    }
}

// MARK: - Speed up

/// Replace-by-fee for an unconfirmed outgoing payment: pick a faster speed or
/// a custom rate, see the new fee, confirm. Every option pays strictly more
/// than the original rate (BIP125), even when the network's estimates are at
/// or below it.
struct OnchainSpeedUpSheet: View {
    @ObservedObject var rail: OnchainPaymentRail
    let txid: String
    let currentRate: Double?
    /// The payment confirmed while the sheet was open: nothing to speed up.
    var isConfirmed: Bool = false
    let onReplaced: (String) -> Void

    private enum Choice: Hashable {
        case normal
        case fast
        case custom
    }

    @Environment(\.dismiss) private var dismiss
    @ObservedObject private var settings = SettingsManager.shared
    @State private var estimates: OnchainFeeEstimates?
    @State private var estimatesFailed = false
    @State private var choice: Choice = .fast
    @State private var customText = ""
    @State private var preview: OnchainSendPreview?
    @State private var errorMessage: String?
    @State private var isLoading = false
    @State private var isSending = false
    @FocusState private var customFocused: Bool

    private var rates: OnchainSpeedUpRates {
        OnchainSpeedUpRates(originalRate: currentRate, estimates: estimates)
    }

    /// The rate the replacement pays, or nil while it isn't known yet (no
    /// estimates for a tier, or an unusable custom entry). Never invented.
    private var rate: UInt64? {
        switch choice {
        case .normal, .fast:
            // Without estimates a tier still has a floor that beats the
            // original, but it isn't the network's rate: wait for it, or
            // let the user set one when it can't be had.
            guard estimates != nil else { return nil }
            return rates.rate(for: choice == .fast ? .fast : .normal)
        case .custom:
            guard let value = UInt64(customText.trimmingCharacters(in: .whitespaces)),
                  rates.accepts(value) else { return nil }
            return value
        }
    }

    var body: some View {
        if isConfirmed {
            confirmedFace
        } else {
            speedUpForm
        }
    }

    /// Quiet end state once a block includes the payment: no error, no
    /// action to take.
    private var confirmedFace: some View {
        NavigationStack {
            VStack(spacing: 12) {
                Image(systemName: "checkmark.circle.fill")
                    .font(.statusGlyph)
                    .foregroundStyle(.green)
                    .accessibilityHidden(true)
                Text("Already confirmed")
                    .font(.headline)
                Text("This payment doesn't need a higher fee.")
                    .font(.subheadline)
                    .foregroundStyle(.secondary)
                    .multilineTextAlignment(.center)
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            .padding()
            .accessibilityElement(children: .combine)
            .navigationTitle("Speed Up")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button("Done") { dismiss() }
                }
            }
        }
        .presentationDetents([.medium])
    }

    private var speedUpForm: some View {
        NavigationStack {
            Form {
                Section {
                    Picker("Speed", selection: $choice) {
                        Text("Normal").tag(Choice.normal)
                        Text("Fast").tag(Choice.fast)
                        Text("Custom").tag(Choice.custom)
                    }
                    .pickerStyle(.segmented)
                    .disabled(isSending)

                    if choice == .custom {
                        HStack {
                            TextField("At least \(rates.minimum)", text: $customText)
                                .keyboardType(.numberPad)
                                .focused($customFocused)
                                .disabled(isSending)
                                .accessibilityLabel("Fee rate in sats per virtual byte")
                            Text("sat/vB")
                                .foregroundStyle(.secondary)
                                .accessibilityHidden(true)
                        }
                    } else {
                        LabeledContent("Fee rate") {
                            if let rate {
                                Text("\(rate) sat/vB")
                            } else if estimatesFailed {
                                Text("Unavailable")
                            } else {
                                ProgressView()
                            }
                        }
                    }
                    LabeledContent("New fee") {
                        if let preview, rate != nil {
                            Text(AmountFormatter.sats(preview.fee, useBitcoinSymbol: settings.useBitcoinSymbol))
                        } else if isLoading {
                            ProgressView()
                        } else {
                            Text("—").accessibilityLabel("Unavailable")
                        }
                    }
                } footer: {
                    Text(footerText)
                        .foregroundStyle(errorMessage == nil ? Color.secondary : ErrorSeverity.error.noteForeground)
                }
            }
            .navigationTitle("Speed Up")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel") { dismiss() }
                        .disabled(isSending)
                }
                ToolbarItem(placement: .confirmationAction) {
                    if isSending {
                        ProgressView()
                    } else {
                        Button("Speed Up", action: speedUp)
                            .disabled(preview == nil || rate == nil || isLoading)
                    }
                }
            }
            .task { await loadEstimates() }
            .task(id: rate) { await loadPreview() }
            .onChange(of: choice) { _, newChoice in
                errorMessage = nil
                if newChoice == .custom {
                    if customText.isEmpty { customText = String(rates.minimum) }
                    customFocused = true
                }
            }
        }
        .presentationDetents([.medium])
        .interactiveDismissDisabled(isSending)
    }

    private var footerText: String {
        if let errorMessage { return errorMessage }
        if choice == .custom, rate == nil {
            return "Enter at least \(rates.minimum) sat/vB, more than this payment pays now."
        }
        if estimatesFailed, choice != .custom {
            return "Couldn't get fee rates from the server. Set a custom fee rate."
        }
        return "Replaces this payment with one that pays a higher fee, so it confirms sooner. The recipient gets the same amount."
    }

    private func loadEstimates() async {
        do {
            estimates = try await rail.currentFeeEstimates(forceRefresh: true)
            estimatesFailed = false
        } catch {
            estimatesFailed = true
            if choice != .custom { choice = .custom }
        }
    }

    private func loadPreview() async {
        guard let rate else {
            preview = nil
            return
        }
        isLoading = true
        errorMessage = nil
        defer { isLoading = false }
        do {
            let preview = try await rail.previewSpeedUp(txid: txid, feeRateSatPerVb: rate)
            guard !Task.isCancelled else { return }
            self.preview = preview
        } catch {
            guard !Task.isCancelled else { return }
            preview = nil
            errorMessage = OnchainPaymentRail.message(for: error)
        }
    }

    private func speedUp() {
        guard let rate else { return }
        HapticFeedback.impact(.medium)
        isSending = true
        errorMessage = nil
        Task { @MainActor in
            defer { isSending = false }
            do {
                let replacement = try await rail.speedUp(txid: txid, feeRateSatPerVb: rate)
                HapticFeedback.notification(.success)
                ConfirmationToast.show("Payment sped up")
                onReplaced(replacement)
                dismiss()
            } catch {
                errorMessage = OnchainPaymentRail.message(for: error)
                // A refusal often means a block just included the original:
                // re-read the chain so the sheet can say so instead.
                await rail.refresh()
            }
        }
    }
}
