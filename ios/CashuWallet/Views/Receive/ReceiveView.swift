import SwiftUI
import UIKit

// MARK: - Receive input routing

/// Where text pasted, typed or scanned into Receive leads. Pure, so the
/// table is unit tested.
enum ReceiveInputRoute: Equatable {
    case claimToken(String)
    case send
    case hint(String)

    static let notATokenMessage = "That doesn't look like a Cashu token. Paste an ecash token to receive."
    static let unreadableTokenMessage = "This token can't be read. Check that you copied all of it."

    static func route(_ trimmed: String) -> ReceiveInputRoute {
        if let token = TokenParser.normalizedToken(from: trimmed) {
            // A token-shaped string that won't decode stays here with a plain
            // hint, like any other bad input, instead of opening the claim
            // page on a raw decoder error.
            guard TokenParser.isDecodableToken(token) else { return .hint(unreadableTokenMessage) }
            return .claimToken(token)
        }
        let decoded = PaymentRequestDecoder.decode(
            trimmed, includeCashuPaymentRequests: true, preferCashuPaymentRequests: true
        )
        if case .unrecognized = decoded { return .hint(notATokenMessage) }
        return .send
    }
}

// MARK: - Unified receive sheet (Send-style)

/// The single entry point for receiving — the mirror of `UnifiedSendView`'s
/// input step so Send and Receive read as one system. A paste field ("Paste a
/// Cashu token") sits above three full-width destination rows: Scan, Ecash, and
/// Bitcoin. Pasting or scanning a bearer *token*
/// routes into the claim screen; pasting anything else payable (invoice,
/// address, Cashu Request) is really a Send, so it's handed back to the Send
/// flow — the symmetric inverse of `UnifiedSendView` bouncing a pasted token to
/// the receive-this screen. Ecash mints a fresh Cashu Request and shows its QR;
/// Bitcoin opens the mint's Lightning / on-chain receive dialog.
struct UnifiedReceiveView: View {
    let onClose: () -> Void
    /// Hand a pasted / scanned *payable* destination back to Home's Send flow.
    let onSend: (String) -> Void
    /// A pasted/scanned bearer *token* opens the full-screen claim page via
    /// the shell — this sheet closes first, so the claim page's X lands on
    /// the wallet, never back on this input.
    let onOpenReceiveToken: (String) -> Void
    /// Swap the sheet content to the Lightning / on-chain receive flow.
    let onReceiveLightning: () -> Void
    var onReceiveBitcoin: () -> Void = {}

    @EnvironmentObject var walletManager: WalletManager
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    @State private var tokenInput = ""
    @State private var inputHint: String?
    @State private var route: ReceiveRoute?
    @State private var showingScanner = false
    @State private var autoRouteTask: Task<Void, Never>?
    /// A typed token was still settling when the sheet started to close.
    @State private var routeHeldForClose = false

    /// Measured height of the input body (field + methods). Drives a content-fit
    /// detent so the actions stay thumb-reachable — same technique as
    /// `UnifiedSendView`'s compact input step.
    @State private var compactContentHeight: CGFloat = 0

    /// The freshly-minted Cashu Request detail — the one destination this
    /// sheet still presents itself; its close tears down to the wallet.
    private enum ReceiveRoute: Identifiable {
        case request(CashuRequest)
        case requestFailure(String)
        var id: String {
            switch self {
            case .request(let request): return "request-\(request.id)"
            case .requestFailure: return "request-failure"
            }
        }
    }

    var body: some View {
        NavigationStack {
            inputForm
                .frame(maxWidth: .infinity, alignment: .top)
                .navigationTitle("Receive")
                .navigationBarTitleDisplayMode(.inline)
                .sheet(isPresented: $showingScanner) {
                    ScannerWrapperView(onScanned: handleScanned)
                        .environmentObject(walletManager)
                        .canvasSheetBackground()
                }
                .fullScreenCover(item: $route) { routeView($0).canvasSheetBackground() }
                .onChange(of: tokenInput) { handleInputChange() }
                .onDisappear { autoRouteTask?.cancel() }
        }
        // A typed token still settling waits on the close: a close that
        // finishes drops it, so the claim page never opens over a Receive the
        // user has just put away, and a swipe let go of routes it.
        .onSheetClosingChange { closing in
            if closing {
                guard autoRouteTask != nil else { return }
                autoRouteTask?.cancel()
                autoRouteTask = nil
                routeHeldForClose = true
            } else if routeHeldForClose {
                routeHeldForClose = false
                handleInputChange()
            }
        }
        .contentFitDetent(compactContentHeight)
        .presentationDragIndicator(.visible)
        .compactBottomSheetSurface()
    }

    // MARK: Input step

    private var inputForm: some View {
        VStack(alignment: .leading, spacing: 0) {
            destinationField
                .padding(.horizontal)
                .padding(.top, 12)

            if let inputHint {
                InlineNotice(message: inputHint, severity: .caution)
                    .padding(.horizontal, 20)
                    .padding(.top, 10)
                    .transition(
                        reduceMotion
                            ? .opacity
                            : .opacity.combined(with: .scale(scale: 0.95, anchor: .top))
                    )
            }

            receiveMethodList
                .padding(.horizontal)
                .padding(.top, 24)
        }
        .padding(.bottom, 24)
        // Animate on the measured body, inside the content-fit ScrollView, so the
        // hint's entrance and the detent's resize run as one motion.
        .animation(reduceMotion ? CashuMotion.crossFade : CashuMotion.flip, value: inputHint != nil)
        .contentFitMeasured { compactContentHeight = $0 }
        .scrollDismissesKeyboard(.interactively)
    }

    private var destinationField: some View {
        HStack(alignment: .top, spacing: 12) {
            TextField("Paste a Cashu token", text: $tokenInput, axis: .vertical)
                .font(.body)
                .lineLimit(1...4)
                .textInputAutocapitalization(.never)
                .autocorrectionDisabled()
                // Everything this field takes is plain ASCII, so the keyboard
                // opens on Latin letters whatever the language keyboard in use.
                .keyboardType(.asciiCapable)
                .returnClosesKeyboard($tokenInput)

            if tokenInput.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                // Paste stays in place with an empty clipboard, and a tap then
                // gives a light tick so it doesn't feel dead. Paste and Clear
                // trade places in one spot, so each waits out the swap before
                // it takes a tap.
                PasteTextLink(onPaste: paste, onEmptyClipboard: { HapticFeedback.impact(.light) })
                    .settlesBeforeTaps()
            } else {
                Button {
                    HapticFeedback.selection()
                    tokenInput = ""
                } label: {
                    Image(systemName: "xmark.circle.fill")
                        .font(.title3)
                        .foregroundStyle(.secondary)
                        .padding(10)
                        .contentShape(Rectangle())
                        .padding(-10)
                }
                .buttonStyle(.plain)
                .accessibilityLabel("Clear")
                .settlesBeforeTaps()
            }
        }
        .padding()
        .liquidGlassInput(in: RoundedRectangle(cornerRadius: 12))
    }

    // MARK: Receive-method actions

    private var receiveMethodList: some View {
        VStack(spacing: 12) {
            MethodActionRow(
                icon: "qrcode.viewfinder",
                title: "Scan",
                subtitle: "Scan an ecash token",
                accessibilityLabel: "Scan. Scan QR code"
            ) {
                HapticFeedback.selection()
                showingScanner = true
            }

            MethodActionRow(
                icon: "banknote",
                title: "Ecash",
                subtitle: "Create an ecash request",
                accessibilityLabel: "Ecash. Create a Cashu request",
                accessibilityIdentifier: "wallet-flow-receiveEcash",
                action: createNewRequest
            )

            MethodActionRow(
                icon: "bitcoinsign",
                title: "Bitcoin",
                subtitle: "Lightning or on-chain",
                accessibilityLabel: "Bitcoin. Receive over Lightning or on-chain",
                accessibilityIdentifier: "wallet-flow-receiveLightning",
                enabled: walletManager.activeMint != nil,
                status: walletManager.activeMint == nil ? "Mint needed" : nil
            ) {
                HapticFeedback.selection()
                onReceiveLightning()
            }

            if walletManager.canReceiveBitcoin {
                MethodActionRow(
                    icon: "bitcoinsign",
                    title: "Bitcoin wallet",
                    subtitle: "Receive to your own address",
                    accessibilityLabel: "Bitcoin wallet. Receive to your own address",
                    accessibilityIdentifier: "wallet-flow-receiveBitcoin",
                    action: onReceiveBitcoin
                )
            }
        }
    }

    // MARK: Routing out

    @ViewBuilder
    private func routeView(_ route: ReceiveRoute) -> some View {
        switch route {
        case .request(let request):
            // CashuRequestDetailView renders its chrome via `.toolbar`, so it
            // needs an enclosing NavigationStack.
            NavigationStack {
                CashuRequestDetailView(
                    request: request,
                    onClose: { self.route = nil; onClose() }
                )
                .environmentObject(walletManager)
            }
        case .requestFailure(let message):
            NavigationStack {
                PaymentStatusView(
                    details: [],
                    phase: .failure(message: message),
                    failureTitle: "Couldn't Create Request",
                    onDone: { self.route = nil },
                    onRetry: { self.route = nil }
                )
                .navigationTitle("Receive Ecash")
                .navigationBarTitleDisplayMode(.inline)
                .toolbar {
                    ToolbarItem(placement: .cancellationAction) {
                        SheetCloseButton(action: { self.route = nil })
                    }
                }
            }
        }
    }

    // MARK: Actions

    private func paste(_ content: String) {
        let trimmed = content.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return }
        HapticFeedback.selection()
        tokenInput = trimmed
        autoRouteNow(trimmed)
    }

    private func handleScanned(_ scanned: String) {
        let trimmed = scanned.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return }
        tokenInput = trimmed
        autoRouteNow(trimmed)
    }

    /// Typed input settles for a beat before routing (mirrors Send). Paste and
    /// scan are discrete high-confidence events and skip the debounce.
    private func handleInputChange() {
        autoRouteTask?.cancel()
        autoRouteTask = nil
        inputHint = nil
        let trimmed = tokenInput.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return }
        autoRouteTask = Task { @MainActor in
            try? await Task.sleep(nanoseconds: 400_000_000)
            guard !Task.isCancelled,
                  tokenInput.trimmingCharacters(in: .whitespacesAndNewlines) == trimmed else { return }
            autoRouteTask = nil
            autoRoute(trimmed)
        }
    }

    private func autoRouteNow(_ raw: String) {
        autoRouteTask?.cancel()
        autoRouteTask = nil
        autoRoute(raw.trimmingCharacters(in: .whitespacesAndNewlines))
    }

    /// A bearer token redeems on the full-screen claim page; anything else
    /// payable is a Send, handed back to the Send flow. Inverts
    /// `UnifiedSendView.advance`'s token special-case.
    private func autoRoute(_ trimmed: String) {
        guard !trimmed.isEmpty, route == nil else { return }
        switch ReceiveInputRoute.route(trimmed) {
        case .claimToken(let token):
            HapticFeedback.selection()
            onOpenReceiveToken(token)
        case .send:
            HapticFeedback.selection()
            onSend(trimmed)
        case .hint(let message):
            inputHint = message
        }
    }

    /// Mint a fresh NUT-18 Cashu Request and show its shareable QR — no
    /// intermediate form (past requests live in History).
    private func createNewRequest() {
        HapticFeedback.selection()
        let readiness = CashuRequestNostrReadiness.current()
        guard let configuration = readiness.requestConfiguration else {
            inputHint = readiness.recoveryMessage
            return
        }
        let id = CashuRequest.newId()
        do {
            let encoded = try PaymentRequestBuilder.build(
                id: id,
                amount: nil,
                unit: "sat",
                mints: [],
                description: nil,
                nostrPubkeyHex: configuration.publicKeyHex,
                relays: configuration.relays
            )
            let request = CashuRequestStore.shared.createNew(
                id: id,
                amount: nil,
                unit: "sat",
                mints: [],
                memo: nil,
                encoded: encoded
            )
            route = .request(request)
        } catch {
            AppLogger.ui.error("createNewRequest failed: \(String(describing: error), privacy: .public)")
            route = .requestFailure(error.userFacingWalletMessage)
        }
    }
}

struct BitcoinReceiveView: View {
    @EnvironmentObject private var walletManager: WalletManager
    @ObservedObject private var settings = SettingsManager.shared
    @State private var address: String?
    @State private var isLoading = true
    @State private var loadFailed = false

    var body: some View {
        ActivityDetailSheet(title: "Bitcoin wallet") {
            PaymentDetailContent { size in
                if let address {
                    QRCodeView(content: "bitcoin:\(address)", showControls: false, staticOnly: true)
                        .frame(width: size, height: size)
                        .padding(16)
                        .background(.white, in: RoundedRectangle(cornerRadius: 20))
                        .accessibilityLabel("Bitcoin address QR code")
                } else if isLoading {
                    ProgressView()
                        .accessibilityLabel("Preparing Bitcoin address")
                }
            } details: {
                VStack(spacing: 12) {
                    Text(walletManager.bitcoinChain.description)
                        .cashuText(.metadata)
                        .foregroundStyle(.secondary)
                    if let error = walletManager.bitcoinSyncError {
                        InlineNotice(message: error.localizedDescription + " Balance may be out of date.", severity: .caution)
                    }
                    if let address {
                        Text(address)
                            .cashuText(.monoCaption)
                            .multilineTextAlignment(.center)
                            .accessibilityIdentifier("bitcoin-receive-address")
                        if !settings.hideBalances, let snapshot = walletManager.bitcoinSnapshot {
                            LabeledContent("Available", value: "\(snapshot.confirmed.formatted()) sats")
                            if snapshot.pending > 0 {
                                LabeledContent("Pending", value: "\(snapshot.pending.formatted()) sats")
                            }
                        }
                        Button("Copy address") {
                            UIPasteboard.general.string = address
                            HapticFeedback.notification(.success)
                            ConfirmationToast.show("Copied Bitcoin address")
                        }
                        .flatSheetSecondaryButton()
                    }
                    if loadFailed {
                        InlineNotice(message: "Couldn’t prepare a Bitcoin address. Try again.", severity: .caution)
                    }
                    if address != nil || loadFailed {
                        Button(address == nil ? "Try again" : "New address") {
                            Task { await loadAddress(new: address != nil) }
                        }
                        .flatSheetSecondaryButton()
                        .disabled(isLoading)
                    }
                }
            }
            .task { await loadAddress(new: false) }
        }
    }

    private func loadAddress(new: Bool) async {
        isLoading = true
        defer { isLoading = false }
        do {
            address = try await walletManager.bitcoinReceiveAddress(new: new)
            loadFailed = false
        } catch is CancellationError {
        } catch {
            loadFailed = true
        }
    }
}

#Preview {
    UnifiedReceiveView(
        onClose: {},
        onSend: { _ in },
        onOpenReceiveToken: { _ in },
        onReceiveLightning: {}
    )
    .environmentObject(WalletManager())
}
