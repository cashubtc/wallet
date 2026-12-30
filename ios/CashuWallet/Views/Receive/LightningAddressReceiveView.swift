import SwiftUI

/// Shared by Lightning settings and Receive Bitcoin; this modal owns
/// focused polling, so copy/share and dismissal keep their existing behavior.
struct LightningAddressReceiveView: View {
    let address: String
    @Environment(\.dismiss) private var dismiss
    @Environment(\.scenePhase) private var scenePhase
    @ObservedObject private var npcService: NPCService
    @ObservedObject private var settings: SettingsManager
    private let announce: (String) -> Void
    @StateObject private var session: NPCReceiveSession
    @State private var receipt: NPCPaymentReceipt?
    @State private var pendingReceipt: NPCPaymentReceipt?

    init(address: String, npcService: NPCService = .shared, settings: SettingsManager = .shared,
         announce: @escaping (String) -> Void = { AccessibilityNotification.Announcement($0).post() }) {
        self.address = address
        self.npcService = npcService
        self.settings = settings
        self.announce = announce
        _session = StateObject(wrappedValue: NPCReceiveSession(address: address))
    }

    var body: some View {
        LightningAddressReceiveContent(
            address: address,
            receivedAmount: receipt.map { AmountFormatter.sats($0.amount, useBitcoinSymbol: settings.useBitcoinSymbol) },
            statusMessage: statusMessage,
            onRetry: canRetry ? { Task { await npcService.retryPayments() } } : nil,
            retrying: npcService.paymentCheckInProgress,
            preparing: settings.checkIncomingInvoices && session.priorPaidQuoteIDs == nil,
            announce: announce
        )
        .task(id: scenePhase == .active && receipt == nil) {
            guard scenePhase == .active, receipt == nil else { return }
            await npcService.monitorPayments(session)
        }
        .onReceive(NotificationCenter.default.publisher(for: .npcPaymentReceived)) { notification in
            guard receipt == nil, let payment = notification.userInfo?["receipt"] as? NPCPaymentReceipt,
                  payment.belongsToReceiveSession(session) else { return }
            receipt = payment
        }
        .onReceive(NotificationCenter.default.publisher(for: .npcPaymentPending)) { notification in
            guard let payment = notification.userInfo?["receipt"] as? NPCPaymentReceipt,
                  payment.belongsToReceiveSession(session) else { return }
            pendingReceipt = payment
        }
        .onChange(of: npcService.isEnabled) { _, enabled in if !enabled { dismiss() } }
        .onChange(of: npcService.lightningAddress) { _, value in if value != address { dismiss() } }
    }

    private var activeClaim: NPCPaymentClaim? {
        npcService.paymentClaims.values
            .filter { $0.receipt.belongsToReceiveSession(session) }
            .sorted { ($0.receipt.paidAt ?? 0) > ($1.receipt.paidAt ?? 0) }
            .first
    }

    private var canRetry: Bool {
        settings.checkIncomingInvoices && (activeClaim?.phase == .failed || npcService.errorMessage != nil)
    }

    private var statusMessage: String? {
        if !settings.checkIncomingInvoices {
            return "Payment checks are off in Privacy settings."
        }
        if activeClaim?.phase == .failed {
            return "Payment detected, but it couldn't be added to your wallet."
        }
        if let error = npcService.errorMessage { return error }
        if activeClaim?.phase == .claiming { return "Payment detected. Adding to your wallet…" }
        if !npcService.automaticClaim {
            if let pendingReceipt {
                return "Payment detected: \(AmountFormatter.sats(pendingReceipt.amount, useBitcoinSymbol: settings.useBitcoinSymbol)). Auto-claim is off."
            }
            return "Auto-claim is off. Enable it in Lightning settings to add payments to your wallet."
        }
        return nil
    }
}

/// The modal and its navigation chrome stay mounted while only the body changes.
struct LightningAddressReceiveContent: View {
    let address: String
    var receivedAmount: String? = nil
    var statusMessage: String? = nil
    var onRetry: (() -> Void)? = nil
    var retrying = false
    var preparing = false
    var announce: (String) -> Void = { AccessibilityNotification.Announcement($0).post() }
    @Environment(\.dismiss) private var dismiss
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    var body: some View {
        NavigationStack {
            Group {
                if let receivedAmount {
                    PaymentStatusView(
                        details: [.init(label: "Amount", isAmount: true, value: receivedAmount)],
                        phase: .success,
                        successTitle: "Payment Received",
                        onDone: { dismiss() },
                        onRetry: {}
                    )
                    .accessibilityIdentifier("lightning-address-payment-received")
                    .transition(faceTransition)
                } else {
                    // Copy and Share sit where Done lands, so the waiting face
                    // stops taking touches as a payment fades it out.
                    waitingContent.transition(faceTransition)
                }
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            .animation(reduceMotion ? CashuMotion.reducedFade : CashuMotion.reflow, value: receivedAmount != nil)
            .navigationTitle("Lightning Address")
            .navigationBarTitleDisplayMode(.inline)
            .toolbarBackground(.hidden, for: .navigationBar)
            .toolbar {
                ToolbarItem(placement: .topBarLeading) { SheetCloseButton() }
            }
        }
        .onChange(of: statusMessage) { oldValue, newValue in
            if receivedAmount == nil, let message = newValue, message != oldValue {
                announce(message)
            }
        }
        .onChange(of: receivedAmount) { _, amount in
            if let amount {
                announce("Payment received. \(amount)")
            }
        }
    }

    private var faceTransition: AnyTransition {
        AnyTransition.opacity.combined(with: .leavesInert)
    }

    /// The same feedback as copying the address from its Settings row.
    private func copyAddress() {
        Clipboard.copy(address, confirmation: "Copied Lightning address")
    }

    static func showsQRCodeAndActions(for address: String) -> Bool {
        !address.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
    }

    private var waitingContent: some View {
        let hasAddress = Self.showsQRCodeAndActions(for: address)
        return GeometryReader { geometry in
            ScrollView {
                VStack(spacing: 24) {
                    if hasAddress {
                        QRCodeView(content: address, showControls: false, staticOnly: true)
                            .padding()
                            .frame(width: min(280, geometry.size.width - 48),
                                   height: min(280, geometry.size.width - 48))
                            .background(Color.white)
                            .clipShape(.rect(cornerRadius: 16))
                            // Long press offers Copy and Share, as every
                            // shareable QR does (`PaymentCodeCard`).
                            .contextMenu {
                                Button(action: copyAddress) {
                                    Label("Copy", systemImage: "doc.on.doc")
                                }
                                ShareLink(item: address) {
                                    Label("Share", systemImage: "square.and.arrow.up")
                                }
                            }
                        Text(address)
                            .font(.system(.subheadline, design: .monospaced))
                            .foregroundStyle(.secondary)
                            .lineLimit(1)
                            .truncationMode(.middle)
                            .padding(.horizontal, 24)
                            .accessibilityLabel("Lightning address")
                            .accessibilityValue(address)
                    } else if preparing {
                        ProgressView("Preparing to receive…")
                    }
                    if let statusMessage {
                        Text(statusMessage)
                            .font(.subheadline)
                            .foregroundStyle(.secondary)
                            .multilineTextAlignment(.center)
                            .fixedSize(horizontal: false, vertical: true)
                            .padding(.horizontal, 24)
                    }
                    if let onRetry {
                        // A text link like every other retry, so it also
                        // dims while the retry runs instead of looking live.
                        Button(action: onRetry) {
                            Text("Try again")
                                .frame(minHeight: 44)
                        }
                        .textLinkButton()
                        .disabled(retrying)
                    }
                }
                .frame(maxWidth: .infinity, minHeight: geometry.size.height)
            }
            .scrollBounceBehavior(.basedOnSize)
        }
        .safeAreaInset(edge: .bottom) {
            if hasAddress {
                HStack(spacing: 12) {
                    Button("Copy", action: copyAddress)
                    .flatSheetSecondaryButton()
                    ShareLink(item: address) { Text("Share") }
                        .glassButton(prominent: true)
                }
                .padding(.horizontal, 16)
                .padding(.bottom, 16)
            }
        }
    }
}
