import SwiftUI

/// Native detail row used whenever a Cashu Request changes rail or enters a
/// recovery route. Grouping keeps VoiceOver's route label and value together.
struct CashuRequestRouteExplanationRow: View {
    let explanation: CashuRequestRouteExplanation

    var body: some View {
        PaymentDetailPair(label: "Route") {
            Text(explanation.localizedValue)
                .fontWeight(.regular)
                .truncationMode(.tail)
        }
        .paymentDetailRow()
        .accessibilityElement(children: .combine)
    }
}

/// Context for the Lightning top-up sheet: fund a freshly-added mint by paying
/// its invoice, then mint proofs and pay the pending Cashu request.
struct TopUpContext: Identifiable {
    let id = UUID()
    let summary: CashuPaymentRequestSummary
    let amount: UInt64
    let targetMintURL: String
    let quote: MintQuoteInfo

    /// The topped-up mint as the receipt names it: its name once the wallet
    /// holds it, else its host.
    func mintName(in mints: [MintInfo]) -> String {
        let target = MintURLIdentity.normalized(targetMintURL)
        if let mint = mints.first(where: { MintURLIdentity.normalized($0.url) == target }) {
            return mint.name
        }
        return URL(string: targetMintURL)?.host ?? targetMintURL
    }

    /// The route the receipt shows: the payment went through this mint's top-up.
    var routeExplanation: CashuRequestRouteExplanation? {
        CashuRequestRouteExplanation(state: .topUpTargetMint(targetMintURL: targetMintURL))
    }
}

/// Presents the target mint's bolt11 as a QR so the user can top up over
/// Lightning from an external wallet. Watches the quote; once paid, mints the
/// proofs and pays the Cashu request, then calls `onComplete` at once: the
/// presenting flow closes this sheet and shows its own payment success face,
/// the same ending as every other payment. Used when no held mint can bankroll
/// the transfer (the `NeedsExternalTopUp` fallback).
struct CashuTopUpInvoiceSheet: View {
    let context: TopUpContext
    var onComplete: () -> Void

    @Environment(\.dismiss) private var dismiss
    @EnvironmentObject private var walletManager: WalletManager
    @ObservedObject private var settings = SettingsManager.shared

    @State private var phase: Phase = .awaitingPayment
    @State private var monitorTask: Task<Void, Never>?
    @State private var errorMessage: String?
    @State private var errorSeverity: ErrorSeverity = .error
    /// VoiceOver Share action for the QR: ShareLink can't be invoked
    /// imperatively, so the accessibility action presents the share sheet.
    @State private var showShareSheet = false

    private enum Phase: Equatable {
        case awaitingPayment   // showing the QR, watching the quote
        case paying            // payment detected — minting + paying the request
    }

    private var host: String { URL(string: context.targetMintURL)?.host ?? context.targetMintURL }

    var body: some View {
        NavigationStack {
            VStack(spacing: 0) {
                ScrollView {
                    VStack(spacing: 24) {
                        header

                        QRCodeView(
                            content: context.quote.request,
                            showControls: false,
                            staticOnly: true,
                            onCopy: copyInvoice,
                            onShare: { showShareSheet = true }
                        )
                            .frame(width: 280, height: 280)
                            .padding(16)
                            .background(Color.white, in: RoundedRectangle(cornerRadius: 20))
                            .padding(.top, 8)
                            .contextMenu {
                                Button(action: copyInvoice) {
                                    Label("Copy", systemImage: "doc.on.doc")
                                }
                                ShareLink(item: context.quote.request) {
                                    Label("Share", systemImage: "square.and.arrow.up")
                                }
                            }
                            .sheet(isPresented: $showShareSheet) {
                                ShareSheet(items: [context.quote.request])
                            }

                        // The invoice's own amount: a held mint is topped up
                        // only by what its balance is missing, not the request.
                        CurrencyAmountDisplay(
                            amount: context.quote.amount ?? context.amount,
                            primary: $settings.amountDisplayPrimary
                        )

                        if let explanation = CashuRequestRouteExplanation(
                            state: .topUpTargetMint(targetMintURL: context.targetMintURL)
                        ) {
                            CashuRequestRouteExplanationRow(explanation: explanation)
                                .padding(.horizontal)
                        }

                        statusRow
                            .animation(CashuMotion.reflow, value: phase)

                        if let errorMessage {
                            InlineNotice(message: errorMessage, severity: errorSeverity)
                                .padding(.horizontal)
                                .transition(.opacity)
                        }
                    }
                    .padding(.top, 12)
                    .frame(maxWidth: .infinity)
                }

                // Copying an invoice is a helper action, quiet like Copy under
                // every Receive invoice; solid ink is kept for a commit.
                Button("Copy Invoice", action: copyInvoice)
                .flatSheetSecondaryButton()
                .disabled(phase != .awaitingPayment)
                .padding(.horizontal)
                .padding(.bottom, 16)
            }
            .navigationTitle("Top up to pay")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    SheetCloseButton()
                }
            }
            .onAppear { startMonitoring() }
            .onDisappear { monitorTask?.cancel() }
        }
        .flatBottomSheetSurface()
    }

    private var header: some View {
        VStack(spacing: 6) {
            Text(host)
                .font(.headline)
                .lineLimit(1)
                .truncationMode(.middle)
            Text("Pay this invoice to fund the mint and complete the request.")
                .font(.subheadline)
                .foregroundStyle(.secondary)
                .multilineTextAlignment(.center)
        }
        .padding(.horizontal)
    }

    @ViewBuilder
    private var statusRow: some View {
        // Phase swaps fade through (the app-wide .smooth(0.3) payment
        // choreography) instead of popping.
        switch phase {
        case .awaitingPayment:
            EmptyView()
        case .paying:
            HStack(spacing: 8) {
                ProgressView().controlSize(.small)
                Text("Payment received — paying request…")
                    .font(.subheadline)
                    .foregroundStyle(.secondary)
            }
            .transition(.opacity)
        }
    }

    private func copyInvoice() {
        Clipboard.copy(context.quote.request, confirmation: "Copied payment request")
    }

    /// Watch the target mint's quote until it's paid, then mint + pay the request.
    private func startMonitoring() {
        monitorTask?.cancel()
        monitorTask = Task { @MainActor in
            var isPaid = false
            // No one confirms this: it is the user's own money arriving at
            // another mint, not a payment received.
            for await update in walletManager.watchMintQuote(quoteID: context.quote.id, confirmationOwner: nil)
            where update.isPaid {
                isPaid = true
                break
            }
            guard !Task.isCancelled else { return }
            guard isPaid else {
                withAnimation(CashuMotion.reflow) {
                    errorMessage = "This top-up quote is no longer payable. Close it and try again."
                    errorSeverity = .error
                }
                return
            }

            withAnimation(CashuMotion.reflow) { phase = .paying }
            do {
                try await walletManager.finishTopUpAndPayCashuRequest(
                    context.summary,
                    amount: context.amount,
                    targetMintURL: context.targetMintURL,
                    targetQuoteId: context.quote.id
                )
                // No success of its own here: the flow beneath shows its
                // payment success face, check and haptic included.
                onComplete()
            } catch is MintSettling {
                withAnimation(CashuMotion.reflow) {
                    errorMessage = MintSettling.message
                    errorSeverity = .caution
                    phase = .awaitingPayment
                }
            } catch {
                let walletMessage = error.walletMessage
                withAnimation(CashuMotion.reflow) {
                    errorMessage = walletMessage.text
                    errorSeverity = walletMessage.severity
                    phase = .awaitingPayment
                }
            }
        }
    }
}
