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
    /// How far the top-up has come (Android `SendTopUp.Phase`).
    enum Phase: Equatable {
        /// The invoice is on screen and its quote is watched.
        case awaitingPayment
        /// The invoice is paid and the request is being paid from it.
        case payingRequest
        case failed(SendFailure)
    }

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
/// Lightning from an external wallet. While it is up the flow watches the quote;
/// once paid, it mints the proofs and pays the Cashu request, then closes this
/// sheet at once and shows its own payment success face, the same ending as
/// every other payment. Used when no held mint can bankroll
/// the transfer (the `NeedsExternalTopUp` fallback).
struct CashuTopUpInvoiceSheet: View {
    let context: TopUpContext
    let flow: SendFlow

    @ObservedObject private var settings = SettingsManager.shared

    /// VoiceOver Share action for the QR: ShareLink can't be invoked
    /// imperatively, so the accessibility action presents the share sheet.
    @State private var showShareSheet = false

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
                            .animation(CashuMotion.reflow, value: flow.topUpPhase)

                        if case .failed(let failure) = flow.topUpPhase {
                            InlineNotice(message: failure.message.text, severity: failure.message.severity)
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
                .disabled(flow.topUpPhase == .payingRequest)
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
            .task { await flow.followTopUp(context) }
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
        switch flow.topUpPhase {
        case .awaitingPayment, .failed:
            EmptyView()
        case .payingRequest:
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
}
