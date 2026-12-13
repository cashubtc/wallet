import SwiftUI

// MARK: - Wallet surfaces

/// The home bottom-sheet slot, bound by `MainWalletView`'s single
/// `.sheet(item:)`. Exactly one flow sheet is ever presented: story
/// progression swaps the case in place (SwiftUI morphs the open sheet), and
/// any transition to a *different* surface goes through
/// `NavigationManager.present` so the outgoing dismissal finishes first.
enum WalletSheet: Identifiable {
    case receive
    case send(prefill: String?)
    case sendEdit(prefill: String)
    /// The payment steps (amount, confirm, status) for a locked destination.
    /// Scans, NFC and Send's own input all land here, so there is one payment UI.
    case sendAmount(SendAmountDestination, explanation: CashuRequestRouteExplanation? = nil)
    case cashuRequestPay(CashuPaymentRequestSummary)
    /// Transfer opened from Send's can't-pay face: route preset toward the
    /// mint that can pay, carrying the payment to return to once it is funded.
    case mintTransfer(openedFromMintURL: String, pendingPayment: SendAmountDestination)
    case scanner
    case sendEcash
    case nearbyPay
    case receiveLightning
    case receiveBitcoin
    case moveBitcoinToEcash(mintURL: String?, amount: UInt64?)
    case moveEcashToBitcoin
    case connectMint
    case discoverMints

    var id: String {
        switch self {
        case .receive: return "receive"
        // Prefill rides the payload without changing identity, so handing a
        // pasted payable from Receive to Send morphs the open sheet instead
        // of tearing it down and re-presenting.
        case .send: return "send"
        case .sendEdit: return "sendEdit"
        // A new destination is a new sheet, never a stale one re-shown.
        case .sendAmount(let destination, _):
            return "sendAmount-\(Data(destination.rawInput.utf8).sha256().base64EncodedString())"
        case .cashuRequestPay(let summary): return "creq-\(Data(summary.encoded.utf8).sha256().base64EncodedString())"
        case .mintTransfer: return "mintTransfer"
        case .scanner: return "scanner"
        case .sendEcash: return "sendEcash"
        case .nearbyPay: return "nearbyPay"
        case .receiveLightning: return "receiveLightning"
        case .receiveBitcoin: return "receiveBitcoin"
        case .moveBitcoinToEcash: return "moveBitcoinToEcash"
        case .moveEcashToBitcoin: return "moveEcashToBitcoin"
        case .connectMint: return "connectMint"
        case .discoverMints: return "discoverMints"
        }
    }
}

/// The full-screen flow-page slot, bound by `ContentView`'s single
/// `.fullScreenCover(item:)`: payment pages that read as a brand-new screen
/// with nothing visible beneath (token claim, held approval).
enum FlowCover: Identifiable {
    case receiveToken(String)
    case heldApproval(PendingReceiveToken)

    var id: String {
        switch self {
        case .receiveToken(let token): return "token-\(Data(token.utf8).sha256().base64EncodedString())"
        case .heldApproval(let pending): return "held-\(pending.tokenId)"
        }
    }
}

/// What a cashu: deep link carries: an ecash token to claim, or something
/// to pay (a Cashu payment request, invoice, address).
enum DeepLinkPayload: Equatable {
    case token(String)
    case payable(String)
}

/// One of the two mutually exclusive flow-surface slots.
enum FlowSurface {
    case sheet(WalletSheet)
    case cover(FlowCover)
}

// MARK: - Navigation Manager

/// The single owner of the app's payment surfaces, and the deep-link entry
/// point for the cashu: URL scheme.
///
/// Contract (mirror of Android's `AuthenticatedShell`): at most one flow
/// surface is open at a time; progression replaces, never stacks; dismissing
/// a surface lands on the screen beneath it; unprompted surfaces (deep-linked
/// tokens, incoming NUT-18 approvals) defer until the shell is idle.
@MainActor
final class NavigationManager: ObservableObject {

    // MARK: Surface slots

    /// The home bottom sheet. Direct assignment swaps content in place (the
    /// iOS analogue of Android's AnimatedContent flow swap); use `present`
    /// when another surface may still be up.
    @Published var activeWalletSheet: WalletSheet? {
        didSet {
            if oldValue != nil, activeWalletSheet == nil { dismissalInFlight = true }
        }
    }

    /// The full-screen flow page.
    @Published var activeFlowCover: FlowCover? {
        didSet {
            if oldValue != nil, activeFlowCover == nil { dismissalInFlight = true }
        }
    }

    /// True from a surface starting to dismiss (programmatic nil or user
    /// swipe — both nil the slot) until its `onDismiss` callback. Presenting
    /// inside that window must park, not stack.
    @Published private(set) var dismissalInFlight = false

    /// Parked destination, promoted when the outgoing surface's dismiss
    /// animation completes — the analogue of Android's
    /// `WalletFlowHandoffCoordinator`. Consume-once; last request wins.
    private var pendingSurface: FlowSurface?

    /// Deep-linked payloads held until the shell is idle. Nothing is dropped:
    /// the queue drains one payload per idle transition.
    @Published private(set) var heldDeepLinks: [DeepLinkPayload] = []

    var isFlowSurfaceOpen: Bool {
        activeWalletSheet != nil || activeFlowCover != nil || dismissalInFlight
    }

    // MARK: Presenting

    /// Present `surface` now if the shell is idle; otherwise dismiss whatever
    /// is up and park `surface` to present once the dismissal completes.
    func present(_ surface: FlowSurface) {
        guard isFlowSurfaceOpen else {
            apply(surface)
            return
        }
        pendingSurface = surface
        if activeWalletSheet != nil { activeWalletSheet = nil }
        if activeFlowCover != nil { activeFlowCover = nil }
    }

    /// Drop the page parked behind a closing surface. A tap on home while a
    /// sheet hands off (a Recent row, the History tab, Receive, Send or Scan)
    /// starts something else, so the page it was handing off to must not
    /// appear later. Held deep links and held payment approvals queue
    /// separately and are left alone.
    func cancelPendingSurface() {
        pendingSurface = nil
    }

    /// Open a home sheet from a home control. Any page still waiting on a
    /// closing surface is dropped first: the user's tap wins over it.
    func openFromHome(_ sheet: WalletSheet) {
        cancelPendingSurface()
        activeWalletSheet = sheet
    }

    /// Whether a page waits for the closing surface to finish.
    var hasPendingSurface: Bool { pendingSurface != nil }

    /// Wire to the home sheet's `onDismiss` — SwiftUI fires it after the
    /// dismiss animation, the equivalent of Android's `invokeOnCompletion`.
    func sheetDidDismiss() { surfaceDidDismiss() }

    /// Wire to the flow cover's `onDismiss`.
    func coverDidDismiss() { surfaceDidDismiss() }

    private func surfaceDidDismiss() {
        dismissalInFlight = false
        if let pending = pendingSurface {
            pendingSurface = nil
            apply(pending)
        }
    }

    private func apply(_ surface: FlowSurface) {
        switch surface {
        case .sheet(let sheet): activeWalletSheet = sheet
        case .cover(let cover): activeFlowCover = cover
        }
    }

    // MARK: Deep links

    /// Handle an incoming cashu: URL. The payload is queued, never presented
    /// directly: `ContentView` presents it once the shell is idle and the
    /// wallet runtime is ready. An open payment flow is never interrupted.
    func handleDeepLink(url: URL) {
        guard let payload = Self.deepLinkPayload(for: url) else {
            AppLogger.wallet.debug("Unrecognized cashu deep link")
            return
        }
        heldDeepLinks.append(payload)
    }

    /// Pop the next queued deep link. Call only when about to present it.
    func consumeHeldDeepLink() -> DeepLinkPayload? {
        guard !heldDeepLinks.isEmpty else { return nil }
        return heldDeepLinks.removeFirst()
    }

    /// The surface a held deep link opens. A payable goes to Send with the
    /// payload filled in, the same as pasting it there, so Send's own
    /// routing (ecash, Lightning fallback, can't-pay face) applies.
    static func surface(for payload: DeepLinkPayload) -> FlowSurface {
        switch payload {
        case .token(let token): return .cover(.receiveToken(token))
        case .payable(let payable): return .sheet(.send(prefill: payable))
        }
    }

    /// Classify a cashu: URL (cashu:<payload> or cashu://<payload>). Mirrors
    /// Android's `NavigationManager.routeForDeepLink`: a token opens the claim
    /// page; a Cashu payment request or any other payable opens Send.
    static func deepLinkPayload(for url: URL) -> DeepLinkPayload? {
        guard url.scheme?.lowercased() == "cashu" else { return nil }

        let raw = url.absoluteString
        let payloadRaw: String
        if raw.lowercased().hasPrefix("cashu://") {
            payloadRaw = String(raw.dropFirst("cashu://".count))
        } else {
            payloadRaw = String(raw.dropFirst("cashu:".count))
        }
        let payload = (payloadRaw.removingPercentEncoding ?? payloadRaw)
            .trimmingCharacters(in: .whitespacesAndNewlines)
        guard !payload.isEmpty else { return nil }

        if TokenParser.isCashuDeepLinkToken(payload) {
            return .token(payload)
        }
        if PaymentRequestDecoder.encodedCashuPaymentRequest(from: payload) != nil {
            return .payable(payload)
        }
        switch PaymentRequestDecoder.decode(
            payload, includeCashuPaymentRequests: true, preferCashuPaymentRequests: true
        ) {
        case .unrecognized: return nil
        default: return .payable(payload)
        }
    }

    // MARK: Home-scanner intake

    /// Classify and route a payload scanned on the home scanner in a single
    /// `ScanRouter.route` pass: junk is rejected inline (the scanner shows the
    /// error and re-arms), a mint URL is copied and confirmed, and routable
    /// payloads park their destination for presentation once the scanner sheet
    /// finishes dismissing (Android scanner parity).
    func handleScannedPayload(_ content: String, walletManager: WalletManager) -> ScanIntake {
        handleScannedPayload(
            content,
            routeForCashuPaymentRequest: walletManager.routeForCashuPaymentRequest
        )
    }

    func handleScannedPayload(
        _ content: String,
        routeForCashuPaymentRequest: (CashuPaymentRequestSummary, String) -> CashuRequestRoute,
        copyMintURL: @MainActor (String) -> Void = { Clipboard.copy($0, confirmation: nil) }
    ) -> ScanIntake {
        switch ScanRouter.route(
            content,
            routeForCashuPaymentRequest: routeForCashuPaymentRequest
        ) {
        // An invoice no mint can pay as it stands is accepted too: the payment
        // sheet explains why, with the Transfer that fixes it when one can.
        case .receiveToken(let token):
            present(.cover(.receiveToken(token)))
            return .accept
        case .cashuRequestPay(let summary):
            present(.sheet(.cashuRequestPay(summary)))
            return .accept
        case .send(let destination, let explanation):
            present(.sheet(.sendAmount(destination, explanation: explanation)))
            return .accept
        case .mintURL(let url):
            copyMintURL(url)
            return .notice(message: "Copied mint URL")
        case .unrecognized:
            return .reject(
                message: "This QR code isn't a payment code we recognize. Scan a Lightning invoice, ecash token, or Cashu Request."
            )
        }
    }
}

// MARK: - Scanned-payload routing

/// The scanner's verdict on a payload: deliver it, reject it inline and
/// re-arm, or show a neutral confirmation and close.
enum ScanIntake: Equatable {
    case accept
    case reject(message: String)
    case notice(message: String)
}

/// Where a scanned payload leads — mirrors Android's `routeScannedPayload`
/// decode table so the two scanners route identically.
enum ScannedPayloadRoute {
    case receiveToken(String)
    case cashuRequestPay(CashuPaymentRequestSummary)
    /// Straight into Send's amount or confirm step (Android `onSend` parity).
    case send(SendAmountDestination, explanation: CashuRequestRouteExplanation?)
    case mintURL(String)
    case unrecognized
}

enum ScanRouter {
    /// Decode a scanned payload. Pure aside from the injected Cashu-request
    /// routing policy, so unit tests can drive the whole table.
    static func route(
        _ content: String,
        routeForCashuPaymentRequest: (CashuPaymentRequestSummary, String) -> CashuRequestRoute
    ) -> ScannedPayloadRoute {
        let trimmed = content.trimmingCharacters(in: .whitespacesAndNewlines)
        if let token = TokenParser.normalizedToken(from: trimmed) {
            return .receiveToken(token)
        }
        if case .cashuPaymentRequest(let summary) = PaymentRequestDecoder.decode(
            trimmed, includeCashuPaymentRequests: true, preferCashuPaymentRequests: true
        ) {
            // Prefer ecash when a held mint can pay; otherwise fall back to a
            // bundled bolt11 (BIP-321) rather than dead-ending on an unheld mint.
            switch routeForCashuPaymentRequest(summary, trimmed) {
            case .payWithEcash, .acquireThenPay:
                return .cashuRequestPay(summary)
            case .payBolt11Fallback(let bolt11):
                return .send(
                    .melt(request: bolt11, mode: .lightning, decoded: PaymentRequestDecoder.decode(bolt11)),
                    explanation: CashuRequestRouteExplanation(state: .lightningFallback)
                )
            }
        }
        let decoded = PaymentRequestDecoder.decode(trimmed)
        switch decoded {
        case .bolt11, .bolt12:
            let request = PaymentRequestDecoder.encodedLightningRequest(from: trimmed)
                ?? PaymentRequestParser.normalizeLightningRequest(trimmed)
            return .send(.melt(request: request, mode: .lightning, decoded: decoded), explanation: nil)
        case .onchain:
            return .send(
                .melt(request: trimmed, mode: .onchain, decoded: decoded),
                explanation: nil
            )
        case .lightningAddress:
            return .send(.melt(request: trimmed, mode: .lightning, decoded: decoded), explanation: nil)
        case .cashuPaymentRequest, .unrecognized:
            if trimmed.lowercased().hasPrefix("https://"), trimmed.contains("mint") {
                return .mintURL(trimmed)
            }
            return .unrecognized
        }
    }
}
