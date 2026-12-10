import SwiftUI

/// Receive → Bitcoin address, the same sheet and height whichever way the
/// Private switch is set (onchain-wallet.md §8): QR, Private, Address (copy),
/// Amount ("Any amount" without one), To ("Ecash · <mint>" or "Your
/// Bitcoin"), the explorer once a payment is seen, and "Copy address".
/// Flipping the switch cross-fades the QR and the values in place. Once a
/// payment is seen its amount takes the QR's square, with its progress.
struct OnchainReceiveCard<PrivacyRow: View>: View {
    struct Deposit: Equatable {
        let status: OnchainDepositStatus
        let requiredConfirmations: Int?
    }

    struct Explorer: Equatable {
        let label: String
        let url: URL
    }

    /// What the QR, Copy and Share carry (a BIP21 URI with an amount); nil
    /// while the address is being made.
    let paymentURI: String?
    let address: String?
    let amountText: String
    let toText: String
    /// A seen payment, shown in the QR's square.
    let deposit: Deposit?
    let explorer: Explorer?
    /// A status the address itself has (expired with nothing paid).
    let addressStatus: OnchainDepositStatus?
    /// "Private: No" when the switch isn't there to say it.
    let privateValue: String?
    let primaryTitle: String
    let primaryHint: String
    let isBusy: Bool
    @ViewBuilder let privacyRow: () -> PrivacyRow
    let onCopy: () -> Void
    let onShare: () -> Void
    let onPrimary: () -> Void
    let onContentHeight: (CGFloat) -> Void
    let onActionHeight: (CGFloat) -> Void

    @ObservedObject private var settings = SettingsManager.shared
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    private var showsDeposit: Bool { deposit != nil }

    var body: some View {
        VStack(spacing: 0) {
            PaymentDetailContent(fitsContent: true) { qrSize in
                ZStack {
                    PaymentCodeCard(
                        content: paymentURI ?? "",
                        size: qrSize,
                        isLoading: paymentURI == nil || isBusy,
                        onCopy: onCopy,
                        onShare: onShare
                    )
                    // A new address cross-fades in place.
                    .id(paymentURI ?? "")
                    .transition(.opacity)
                    .opacity(showsDeposit ? 0 : 1)
                    .allowsHitTesting(!showsDeposit)
                    .accessibilityHidden(showsDeposit)

                    if let deposit {
                        depositFace(deposit)
                            .frame(width: qrSize + 32, height: qrSize + 32)
                            .transition(.opacity)
                    }
                }
                .animation(reduceMotion ? nil : CashuMotion.crossFade, value: paymentURI)
                .animation(reduceMotion ? nil : CashuMotion.crossFade, value: showsDeposit)
            } details: {
                VStack(spacing: 0) {
                    privacyRow()
                    if let addressStatus {
                        OnchainDepositStatusRow(status: addressStatus, useBitcoinSymbol: settings.useBitcoinSymbol)
                    }
                    PaymentMetadataRow(
                        label: "Address",
                        value: address.map(PaymentRequestDecoder.middleTruncated) ?? "—",
                        symbol: "doc.on.doc",
                        hint: "Copies the Bitcoin address",
                        action: address == nil ? nil : onCopy
                    )
                    .disabled(isBusy)
                    PaymentMetadataRow(label: "Amount", value: amountText)
                    PaymentMetadataRow(label: "To", value: toText)
                        .accessibilityIdentifier("cashu.receive.onchain.to")
                    if let privateValue {
                        PaymentMetadataRow(label: "Private", value: privateValue)
                    }
                    if let explorer {
                        PaymentExplorerLink(label: explorer.label, url: explorer.url)
                    }
                }
                .contentTransition(.opacity)
                .animation(reduceMotion ? nil : CashuMotion.crossFade, value: toText)
                .animation(reduceMotion ? nil : CashuMotion.crossFade, value: address)
                .padding(.horizontal, 4)
            }
            .contentFitMeasured { onContentHeight($0) }

            Button(action: onPrimary) {
                Text(primaryTitle)
            }
            .flatSheetSecondaryButton()
            .disabled(isBusy || (paymentURI == nil && !showsDeposit))
            .accessibilityHint(primaryHint)
            .accessibilityIdentifier("cashu.receive.onchain.primary")
            .padding(.horizontal)
            .padding(.bottom, 16)
            .fixedSize(horizontal: false, vertical: true)
            .onGeometryChange(for: CGFloat.self) { $0.size.height } action: { onActionHeight($0) }
        }
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("cashu.receive.onchain-card")
    }

    private func depositFace(_ deposit: Deposit) -> some View {
        let amount = deposit.status.depositAmount ?? 0
        return VStack(spacing: 4) {
            AmountLockup(
                parts: AmountFormatter.satsParts(amount, useBitcoinSymbol: settings.useBitcoinSymbol),
                role: .amountConfirm,
                value: Double(amount)
            )
            OnchainDepositProgress(
                status: deposit.status,
                requiredConfirmations: deposit.requiredConfirmations
            )
        }
        .accessibilityElement(children: .combine)
        .accessibilityIdentifier("cashu.receive.onchain-deposit")
    }
}
