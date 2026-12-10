import SwiftUI

/// Receive → On-chain address with Private off: the wallet's own next unused
/// address (BIP21 with the amount, when one was entered). It wears the mint
/// deposit address's anatomy — QR, the Private switch below it, the address
/// row — and once a payment is seen its amount takes the QR's place with
/// "Pending" and the confirmation count, as the mint deposit does.
struct OnchainOwnAddressContent<PrivacyRow: View>: View {
    let request: RailReceiveRequest
    @ObservedObject var rail: OnchainPaymentRail
    /// The Private switch is on screen, so "Private: No" goes without saying.
    var showsPrivacySwitch = false
    @ViewBuilder let privacyRow: () -> PrivacyRow
    let onContentHeight: (CGFloat) -> Void
    let onActionHeight: (CGFloat) -> Void
    let onDone: () -> Void

    @ObservedObject private var settings = SettingsManager.shared
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var showShareSheet = false

    /// While this address waits, look for the payment more often than the
    /// rail's background schedule.
    static var watchInterval: Duration { .seconds(30) }

    private var incoming: OnchainTransaction? {
        rail.incomingTransaction(to: request.address)
    }

    /// The payment to this address, in the mint deposit's vocabulary.
    private var depositStatus: OnchainDepositStatus? {
        guard let incoming else { return nil }
        let confirmations = incoming.confirmations(tipHeight: rail.snapshot.tipHeight)
        if confirmations >= OnchainActivityProjection.settledConfirmations {
            return .received(amount: incoming.amount)
        }
        return confirmations == 0
            ? .inMempool(amount: incoming.amount)
            : .confirming(amount: incoming.amount, confirmations: confirmations)
    }

    private var showsDeposit: Bool { depositStatus != nil }

    var body: some View {
        VStack(spacing: 0) {
            PaymentDetailContent(fitsContent: true) { qrSize in
                ZStack {
                    PaymentCodeCard(
                        content: request.paymentURI,
                        size: qrSize,
                        onCopy: copy,
                        onShare: { showShareSheet = true }
                    )
                    .opacity(showsDeposit ? 0 : 1)
                    .allowsHitTesting(!showsDeposit)
                    .accessibilityHidden(showsDeposit)

                    if let depositStatus {
                        depositFace(depositStatus)
                            .frame(width: qrSize + 32, height: qrSize + 32)
                            .opacity(showsDeposit ? 1 : 0)
                            .accessibilityHidden(!showsDeposit)
                    }
                }
                .animation(reduceMotion ? nil : CashuMotion.crossFade, value: showsDeposit)
                .sheet(isPresented: $showShareSheet) {
                    ShareSheet(items: [request.paymentURI])
                }
            } details: {
                VStack(spacing: 0) {
                    privacyRow()
                    PaymentMetadataRow(
                        label: "Address",
                        value: PaymentRequestDecoder.middleTruncated(request.address),
                        symbol: "doc.on.doc",
                        hint: "Copies the Bitcoin address",
                        action: copy
                    )
                    if let amount = request.amountSat {
                        PaymentMetadataRow(
                            label: "Amount",
                            value: AmountFormatter.sats(amount, useBitcoinSymbol: settings.useBitcoinSymbol)
                        )
                    }
                    if !showsPrivacySwitch {
                        PaymentMetadataRow(label: "Private", value: "No")
                    }
                    if let txid = incoming?.txid, let url = rail.network?.explorerTransactionURL(txid: txid) {
                        PaymentExplorerLink(label: "View in block explorer", url: url)
                    }
                }
                .padding(.horizontal, 4)
            }
            .contentFitMeasured { onContentHeight($0) }

            Button(action: primaryAction) {
                Text(showsDeposit ? "Done" : "Copy")
            }
            .flatSheetSecondaryButton()
            .accessibilityHint(showsDeposit ? "Closes this screen" : "Copies the Bitcoin address")
            .padding(.horizontal)
            .padding(.bottom, 16)
            .fixedSize(horizontal: false, vertical: true)
            .onGeometryChange(for: CGFloat.self) { $0.size.height } action: { onActionHeight($0) }
        }
        .accessibilityIdentifier("cashu.receive.onchain-own-address")
        .task(id: request.address) {
            while !Task.isCancelled {
                try? await Task.sleep(for: Self.watchInterval)
                guard !Task.isCancelled else { return }
                await rail.syncNow()
            }
        }
        .onChange(of: depositStatus?.isSeen == true) { _, seen in
            guard seen else { return }
            AccessibilityNotification.Announcement("Payment seen. Waiting for confirmations.").post()
        }
    }

    private func depositFace(_ status: OnchainDepositStatus) -> some View {
        let amount = status.depositAmount ?? 0
        return VStack(spacing: 4) {
            AmountLockup(
                parts: AmountFormatter.satsParts(amount, useBitcoinSymbol: settings.useBitcoinSymbol),
                role: .amountConfirm,
                value: Double(amount)
            )
            OnchainDepositProgress(
                status: status,
                requiredConfirmations: OnchainActivityProjection.settledConfirmations
            )
        }
        .accessibilityElement(children: .combine)
    }

    private func primaryAction() {
        if showsDeposit {
            HapticFeedback.selection()
            onDone()
        } else {
            copy()
        }
    }

    private func copy() {
        UIPasteboard.general.string = request.paymentURI
        HapticFeedback.notification(.success)
        ConfirmationToast.show("Copied Bitcoin address")
    }
}
