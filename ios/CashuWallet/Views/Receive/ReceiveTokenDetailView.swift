import SwiftUI
import Cdk

/// Immutable review copy derived from a decoded token before the recipient can
/// claim it. Keeping normalization and accessibility text outside the view
/// makes nil/blank handling and the review-before-claim order directly testable.
struct ReceiveTokenReviewPresentation: Equatable {
    struct Memo: Equatable {
        let text: String

        var accessibilityLabel: String { "Memo" }
        var accessibilityValue: String { text }
        var accessibilityIdentifier: String { "receive-token-review-memo" }
    }

    enum ConfirmationElement: Equatable {
        case memo(String)
        case claimAction
    }

    let memo: Memo?

    var claimActionTitle: String { "Receive" }

    init(rawMemo: String?) {
        let trimmed = rawMemo?.trimmingCharacters(in: .whitespacesAndNewlines)
        memo = trimmed.flatMap { $0.isEmpty ? nil : Memo(text: $0) }
    }

    /// The confirmation contract: when a sender memo exists, the recipient
    /// reviews it before the claim action becomes the next flow element.
    var confirmationElements: [ConfirmationElement] {
        var elements = memo.map { [ConfirmationElement.memo($0.text)] } ?? []
        elements.append(.claimAction)
        return elements
    }
}

struct ReceiveTokenDetailView: View {
    let tokenString: String
    var onComplete: (() -> Void)? = nil
    /// Custom redeem path. When set it replaces `walletManager.receiveTokens`
    /// on the Receive tap (the NUT-18 approval flow claims through the
    /// listener so the payment stays linked to its Cashu Request). The owner
    /// of the closure also owns the received-toast notification.
    var claim: (() async throws -> UInt64)? = nil
    /// Replaces the "Receive Later" secondary action when set — approval-flow
    /// payments can't be parked for later, only claimed or declined.
    var secondaryActionTitle: String? = nil
    var onSecondaryAction: (() -> Void)? = nil
    @EnvironmentObject var walletManager: WalletManager
    @Environment(\.dismiss) var dismiss
    @ObservedObject private var settings = SettingsManager.shared

    @State private var reviewPresentation: ReceiveTokenReviewPresentation
    @State private var tokenAmount: UInt64
    /// The token's own unit ("sat", "eur", "usd", or a custom string). Drives
    /// unit-native amount/fee formatting so a non-sat token isn't shown as sats.
    @State private var tokenUnit: String
    @State private var receiveFee: UInt64?
    @State private var feeFailure: ReceiveFeeFailure?
    @State private var isValidToken = false
    /// The net amount CDK actually credited (token value minus the mint's
    /// receive-swap fee), set once the claim completes. Drives the success
    /// screen so "Amount" matches the balance change instead of the token's
    /// gross value — receiving an 11-sat token that nets 10 must read as 10.
    @State private var claimedAmount: UInt64?
    @State private var mintUrl: String = ""
    @State private var errorMessage: String?
    @State private var isLoadingFee = true
    /// Incremented on Retry so the fee retry runs inside `.task(id:)` and
    /// cancels automatically if the sheet is dismissed mid-retry.
    @State private var feeAttempt = 0
    /// Set when Retry is first tapped: from then on the answer fades through
    /// (the warning giving way to the amount, Amount to Fee) instead of
    /// cutting. The first load stays as it was, with nothing to fade from.
    @State private var feeOutcomeFades = false
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var p2pkPubkeys: [String] = []
    @State private var tokenLockedToKnownKey = true

    /// Drives the shared full-screen status view once the user taps Receive:
    /// nil = confirm screen, .processing = "Claiming…", .success = "Payment
    /// Received!". A brief `.processing` beat lets the redeem read as an
    /// action that happened rather than an instant jump. Mirrors the send/pay
    /// side (`SendView.paymentPhase`).
    @State private var phase: PaymentStatusView.Phase?
    /// Set when the page closes without claiming (the X, Receive Later,
    /// Decline). A cheap one-shot guard: once the token is set aside, nothing
    /// on this page redeems it or parks it again.
    @State private var hasClosed = false

    init(
        tokenString: String,
        onComplete: (() -> Void)? = nil,
        claim: (() async throws -> UInt64)? = nil,
        secondaryActionTitle: String? = nil,
        onSecondaryAction: (() -> Void)? = nil
    ) {
        self.tokenString = tokenString
        self.onComplete = onComplete
        self.claim = claim
        self.secondaryActionTitle = secondaryActionTitle
        self.onSecondaryAction = onSecondaryAction
        // Parse the amount eagerly so the hero starts at the token's value on
        // frame 1. Token.decode is a pure Cdk call (no wallet/settings env), so
        // this is safe in init. Deriving it here avoids the 0 → N flip that
        // parseToken() in .onAppear would otherwise make, which fires
        // CurrencyAmountDisplay's .animation(value: sats) while PayFlowScaffold's
        // GeometryReader is still resolving — sliding the hero in from the
        // top-left. Env-dependent state (tokenLockedToKnownKey / fee) still
        // resolves in onAppear; the hero may tick down by the fee once the
        // preview lands (netReceiveAmount), which animates in place. The mint is
        // read here too, so the "New mint" notice is right on frame 1.
        let decoded = try? Token.decode(encodedToken: tokenString)
        let amount = decoded.flatMap { try? $0.value().value } ?? 0
        _tokenAmount = State(initialValue: amount)
        let unit = (decoded?.unit() ?? nil).map(PaymentRequestDecoder.unitDescription) ?? "sat"
        _tokenUnit = State(initialValue: unit)
        _reviewPresentation = State(initialValue: ReceiveTokenReviewPresentation(rawMemo: decoded?.memo()))
        _mintUrl = State(initialValue: Self.tokenMintUrl(decoded))
    }

    /// The mint a token is from, read as the page is made; empty when the token doesn't decode.
    static func tokenMintUrl(_ token: Token?) -> String {
        (token.flatMap { try? $0.mintUrl() })?.url ?? ""
    }

    /// Whether the page says "New mint". Only the mint decides it, so it shows from the first
    /// frame: while the fee preview loads, once it lands, and if it fails (the mint is no less
    /// new, and the page holds still through Retry). Waiting for the fee put it in after
    /// Receive was live.
    static func warnsOfNewMint(mintUrl: String, mintIsKnown: Bool) -> Bool {
        !mintUrl.isEmpty && !mintIsKnown
    }

    /// The body under "New mint", word for word as Android says it.
    static func newMintMessage(host: String) -> String {
        "You haven't used \(host) before. Receiving adds it to your wallet, so only continue if you trust it."
    }

    /// Read live, as Android does: a mint added meanwhile (a claim that got that far before
    /// failing) is no longer new.
    private var mintIsKnown: Bool {
        walletManager.isMintKnown(url: mintUrl)
    }

    /// Whether the token is denominated in sats (the common path — keep the
    /// sats↔fiat hero) versus a mint account unit (eur/usd/custom).
    private var isSatUnit: Bool { tokenUnit.lowercased() == "sat" }

    /// Whether the first row is there: the Amount while the fee can't be
    /// fetched, the Fee's spinner while it loads, a fee the mint charges, or
    /// Fee unavailable. Only a fee known to be zero has no row, so a fee not
    /// yet known never reads as none. Receive waits for the answer either way.
    private var showsFeeSlot: Bool {
        if feeFailure != nil || isLoadingFee { return true }
        guard let receiveFee else { return true }
        return receiveFee > 0
    }

    /// What claiming will actually credit: the token's gross value minus the
    /// previewed receive-swap fee. The hero and the success estimate both show
    /// this — a 5001-sat token that redeems for 5000 must read as 5000, with
    /// the fee row accounting for the difference. Equals the gross value until
    /// the async fee preview lands.
    private var netReceiveAmount: UInt64 { tokenAmount - min(receiveFee ?? 0, tokenAmount) }

    private var unitCurrency: any Currency { CurrencyRegistry.currency(forMintUnit: tokenUnit) }

    /// Format a base-unit amount in the token's unit: sats keep the existing
    /// style; other units render via their `Currency` (e.g. "€5.00", "500 EUR").
    private func formatAmount(_ base: UInt64) -> String {
        isSatUnit
            ? AmountFormatter.sats(base, useBitcoinSymbol: settings.useBitcoinSymbol)
            : CurrencyAmount(value: base, currency: unitCurrency).formatted()
    }

    /// Fee formatted in the token's unit, honoring the ₿-symbol setting exactly
    /// as `formatAmount` does — a screen must never pair "₿1" with "1 sat".
    private func formatFee(_ base: UInt64) -> String {
        isSatUnit
            ? AmountFormatter.sats(base, useBitcoinSymbol: settings.useBitcoinSymbol)
            : CurrencyAmount(value: base, currency: unitCurrency).formatted()
    }

    var body: some View {
        NavigationStack {
            Group {
            // The confirm face stops taking touches as Claiming replaces it,
            // so Receive Later or Decline cannot land on a token mid-redeem.
            if let phase {
                statusView(phase)
                    .transition(AnyTransition.opacity.combined(with: .leavesInert))
            } else {
                confirmContent
                    .transition(AnyTransition.opacity.combined(with: .leavesInert))
            }
            }
            .animation(CashuMotion.reflow, value: phase)
            // Opacity-only fade on screen entry (once). Sits OUTSIDE the phase-morph
            // scope above; each .animation keys on a different value, so the entry
            // fade and the confirm→success morph never cross-animate each other.
            .screenEntryFade()
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    SheetCloseButton {
                        switch phase {
                        case .none:
                            hasClosed = true
                            dismiss()
                        case .success, .failure: finish()
                        default:                 break   // .processing — button stays disabled
                        }
                    }
                    .disabled(phase == .processing)
                }

                ToolbarItem(placement: .principal) {
                    Text("Receive Ecash")
                        .font(.headline)
                }
            }
        }
        .task(id: tokenString) {
            await parseToken()
        }
        .task(id: feeAttempt) {
            guard feeAttempt > 0 else { return }
            await calculateFee()
        }
        .interactiveDismissDisabled(phase == .processing)
    }

    /// The confirm step, on the shared `PayFlowScaffold` so its details block
    /// sits at the SAME locked Y as the success screen (`PaymentStatusView`
    /// uses the same scaffold). Tapping Receive then morphs the hero
    /// (amount → checkmark + title) in place, with no layout jump — and the
    /// rows sit in the shared grouped box, matching every other detail surface.
    private var confirmContent: some View {
        PayFlowScaffold {
            // One slot: the warning and the amount fade through each other in
            // place rather than stacking for the length of the swap.
            ZStack {
                if let feeFailure {
                    // Holds still through Retry: only the button says "Retrying…".
                    // Swapping in a spinner flashed it for a frame when the retry
                    // failed at once (offline).
                    ConfirmCautionFace(message: feeFailure.title, detail: feeFailure.message)
                        .accessibilityElement(children: .combine)
                        .accessibilityIdentifier("receive-token-fee-failure")
                        .onAppear {
                            AccessibilityNotification.Announcement(feeFailure.title + ". " + feeFailure.message).post()
                        }
                        .transition(feeWarningTransition)
                } else if isSatUnit {
                    CurrencyAmountDisplay(
                        sats: netReceiveAmount,
                        primary: $settings.amountDisplayPrimary
                    )
                    // A nine-digit amount scales down before it reaches the screen's
                    // edges, as on Android (`spacing.page`).
                    .padding(.horizontal, 28)
                    .transition(feeAnswerTransition)
                } else {
                    // Non-sat account unit: show it directly, no BTC-price flip.
                    AmountLockup(
                        parts: AmountParts.parse(formatAmount(netReceiveAmount)),
                        role: .amountHero,
                        value: Double(netReceiveAmount)
                    )
                    .padding(.horizontal, 28)
                    .transition(feeAnswerTransition)
                }
            }
        } details: {
            VStack(spacing: 0) {
                DetailRowGroup {
                    // Only a slot with a row in it is a subview here: an empty
                    // one would still draw its hairline in the box.
                    if showsFeeSlot {
                        // Amount gives way to Fee in place, like the warning above it.
                        ZStack {
                            if feeFailure != nil {
                                detailRow(label: "Amount", value: formatAmount(tokenAmount))
                                    .transition(feeWarningTransition)
                            } else if isLoadingFee {
                                PaymentDetailPair(label: "Fee") {
                                    ProgressView().scaleEffect(0.8)
                                }
                                .paymentDetailRow()
                                .accessibilityElement(children: .ignore)
                                .accessibilityLabel("Fee")
                                .accessibilityValue("Calculating")
                            } else if let receiveFee {
                                detailRow(label: "Fee", value: formatFee(receiveFee))
                                    .transition(feeAnswerTransition)
                            } else {
                                PaymentDetailPair(label: feeFailure?.title ?? "Fee unavailable") {
                                    Button(action: retryFee) {
                                        Text("Retry")
                                            .frame(minHeight: PaymentDetailMetrics.minimumTouchHeight)
                                    }
                                    .textLinkButton()
                                    .disabled(!isValidToken)
                                }
                                .paymentDetailRow()
                            }
                        }
                        .transition(feeSlotTransition)
                    }
                    detailRow(label: "Mint", value: MintInfo.displayName(for: mintUrl, in: walletManager.mints))
                    if let memo = reviewPresentation.memo {
                        memoRow(memo)
                    }
                    if !p2pkPubkeys.isEmpty {
                        lockedToRow
                    }
                }

                DetailNotes {
                    if Self.warnsOfNewMint(mintUrl: mintUrl, mintIsKnown: mintIsKnown) {
                        InlineNotice(
                            message: Self.newMintMessage(host: shortMintUrl(mintUrl)),
                            title: "New mint",
                            severity: .caution
                        )
                    }

                    if let error = errorMessage {
                        InlineNotice(message: error, severity: .error)
                    }
                }
            }
            .padding(.horizontal)
        } footer: {
            VStack(spacing: 12) {
                // One button for Retry and Receive, so its glass stays put and
                // only the words change: at once when tapped, faded when the
                // answer comes in (calculateFee animates that).
                let retries = feeFailure != nil
                Button {
                    if retries { retryFee() } else { receiveToken() }
                } label: {
                    Text(retries ? (isLoadingFee ? "Retrying…" : "Retry") : reviewPresentation.claimActionTitle)
                        .contentTransition(.opacity)
                }
                .accessibilityIdentifier(retries ? "receive-token-retry" : "receive-token-confirm")
                .glassButton()
                .disabled(retries
                    ? isLoadingFee
                    : !isValidToken || !tokenLockedToKnownKey || isLoadingFee || receiveFee == nil)

                if let secondaryActionTitle, let onSecondaryAction {
                    Button {
                        // Like Receive Later: no declining a payment being claimed.
                        guard phase == nil, !hasClosed else { return }
                        hasClosed = true
                        onSecondaryAction()
                    } label: {
                        Text(secondaryActionTitle)
                    }
                    .ctaStackTextLinkButton()
                } else {
                    Button(action: receiveLater) {
                        Text("Receive Later")
                    }
                    .ctaStackTextLinkButton()
                }
            }
            .padding(.horizontal)
            .padding(.bottom, 16)
        }
    }

    /// Full-screen status shown once the user taps Receive — the exact same
    /// `PaymentStatusView` the pay/send flows use, so receiving reads
    /// identically (spinner → checkmark → title → detail block → Done). Passing
    /// the live `phase` through keeps one mounted instance, so the ring morphs
    /// into the check in place and the success haptic fires exactly once.
    private func statusView(_ phase: PaymentStatusView.Phase) -> some View {
        PaymentStatusView(
            details: successRows,
            phase: phase,
            processingTitle: "Claiming…",
            successTitle: "Payment Received!",
            failureTitle: "Couldn't Receive",
            onDone: { finish() },
            onRetry: { withAnimation(CashuMotion.reflow) { self.phase = nil } }   // back to the confirm screen
        )
    }

    /// Status rows for the processing/success screen. "Amount" is the net
    /// credited to the balance: the estimate (token value − previewed fee)
    /// while claiming, then the exact net CDK returned. The fee row likewise
    /// firms up from the preview to the actually charged fee; a zero fee
    /// omits the row — receipts never render "0 sat" (accounting value,
    /// docs/product/copy-guidance.md).
    private var successRows: [PaymentStatusView.DetailRow] {
        let paidFee = claimedAmount.map { tokenAmount - min($0, tokenAmount) }
        var rows: [PaymentStatusView.DetailRow] = [
            .init(
                label: "Amount",
                isAmount: true,
                value: formatAmount(claimedAmount ?? netReceiveAmount)
            ),
        ]
        let settledFee = paidFee ?? receiveFee ?? 0
        if settledFee > 0 {
            rows.append(.init(label: "Fee", value: formatFee(settledFee)))
        }
        if !mintUrl.isEmpty {
            rows.append(.init(
                label: "Mint",
                value: MintInfo.displayName(for: mintUrl, in: walletManager.mints)
            ))
        }
        return rows
    }

    /// Finalize the flow (Done / close after success): hand control back to the
    /// presenter if it owns dismissal, otherwise dismiss directly.
    private func finish() {
        if let onComplete = onComplete {
            onComplete()
        } else {
            dismiss()
        }
    }

    // MARK: - Helpers

    /// The "locked to" row: shows "Your key" when the wallet holds the matching
    /// key, otherwise the npub the ecash is locked to plus a caution glyph.
    private var lockedToRow: some View {
        PaymentDetailPair(label: "Locked to") {
            HStack(spacing: 6) {
                Text(lockedKeyLabel)
                    .fontWeight(.regular)
                    .truncationMode(.middle)
                Image(systemName: tokenLockedToKnownKey ? "checkmark.seal.fill" : "exclamationmark.triangle.fill")
                    .font(.caption)
                    .foregroundStyle(tokenLockedToKnownKey ? Color.secondary : Color.orange)
            }
        }
        .paymentDetailRow()
    }

    private var lockedKeyLabel: String {
        if tokenLockedToKnownKey { return "Your key" }
        if let first = p2pkPubkeys.first { return P2PKKeyDisplay.shortLabel(forPubkey: first) }
        return "Unknown key"
    }

    private func detailRow(label: String, value: String) -> some View {
        PaymentDetailPair(label: label) {
            Text(value)
                .fontWeight(.regular)
                .truncationMode(.middle)
        }
        .paymentDetailRow()
    }

    /// Sender-provided prose stays fully reviewable instead of inheriting the
    /// single-line, middle-truncated treatment used for identifiers.
    private func memoRow(_ memo: ReceiveTokenReviewPresentation.Memo) -> some View {
        PaymentDetailPair(label: memo.accessibilityLabel) {
            Text(memo.text)
                .fontWeight(.regular)
                .fixedSize(horizontal: false, vertical: true)
        }
        .paymentDetailRow()
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(memo.accessibilityLabel)
        .accessibilityValue(memo.accessibilityValue)
        .accessibilityIdentifier(memo.accessibilityIdentifier)
    }

    func shortMintUrl(_ url: String) -> String {
        URL(string: url)?.host ?? url
    }

    // MARK: - Actions

    private func parseToken() async {
        feeAttempt = 0
        isValidToken = false
        do {
            let token = try walletManager.decodeToken(tokenString: tokenString)
            // `tokenAmount` is parsed eagerly in init (same Token.decode path), so
            // the hero already holds the final value — no reassignment here, which
            // would be a no-op at best and re-trigger the entry animation at worst.
            let mint = try token.mintUrl()
            self.mintUrl = mint.url
            isValidToken = true

            let tokenP2PKPubkeys = token.p2pkPubkeys()
            self.p2pkPubkeys = tokenP2PKPubkeys
            let hasMatch = tokenP2PKPubkeys.contains { settings.isKnownP2PKPublicKey($0) }
            self.tokenLockedToKnownKey = tokenP2PKPubkeys.isEmpty || hasMatch
            if !self.tokenLockedToKnownKey {
                errorMessage = "This ecash is locked to a key you don't hold. Ask the sender to lock it to your key instead."
            }

            await calculateFee()
        } catch {
            errorMessage = "Invalid token. \(error.userFacingWalletMessage)"
            isLoadingFee = false
        }
    }

    private func retryFee() {
        isLoadingFee = true
        feeAttempt += 1
    }

    /// Runs a fee preview check, holding retries for at least `retryHold` so an
    /// instant offline failure reads as a check rather than a flicker. Returns
    /// `nil` if cancelled while awaiting the mint or the hold.
    static func awaitFeePreview<T>(
        isRetry: Bool,
        retryHold: Duration = .milliseconds(500),
        fetch: () async throws -> T
    ) async -> Result<T, Error>? {
        guard !Task.isCancelled else { return nil }
        let hold: Duration? = isRetry ? retryHold : nil
        let started = ContinuousClock.now
        let outcome: Result<T, Error>
        do {
            outcome = .success(try await fetch())
        } catch {
            outcome = .failure(error)
        }
        if let hold {
            try? await Task.sleep(until: started + hold, clock: .continuous)
        }
        guard !Task.isCancelled else { return nil }
        return outcome
    }

    private func calculateFee() async {
        guard !Task.isCancelled else { return }
        // A retry shows "Retrying…" for at least half a second, so one that
        // fails at once (offline) reads as a check rather than a flicker. The
        // first load isn't held: it has no button to answer.
        let isRetry = feeFailure != nil
        if isRetry { feeOutcomeFades = true }
        isLoadingFee = true
        receiveFee = nil
        // A retry's answer lands as one change: the warning fading through to the
        // amount, Amount to Fee (or Amount leaving, when there is no fee), and
        // Retrying… to Receive (or back to Retry).
        let land: Animation? = isRetry ? SharedAxis.animation(reduceMotion: reduceMotion) : nil
        guard let outcome = await Self.awaitFeePreview(isRetry: isRetry, fetch: {
            try await walletManager.previewReceiveToken(tokenString: tokenString)
        }) else {
            return
        }
        switch outcome {
        case .success(let preview):
            // The first load's answer lands in the Fee row's place: a fee
            // replaces the spinner, and no fee closes the row while the rows
            // below move up, rather than jumping at once.
            let arrival: Animation? = reduceMotion ? CashuMotion.reducedFade : CashuMotion.reflow
            withAnimation(land ?? arrival) {
                tokenAmount = preview.info.amount
                tokenUnit = preview.info.unit
                mintUrl = preview.info.mint
                reviewPresentation = ReceiveTokenReviewPresentation(rawMemo: preview.info.memo)
                receiveFee = preview.fee
                feeFailure = nil
                isLoadingFee = false
            }
        case .failure(let error):
            let failure = ReceiveFeeFailure.classify(error)
            withAnimation(land) {
                feeFailure = failure
                isLoadingFee = false
            }
            // The face stayed on screen, so its own announcement doesn't run again.
            if isRetry {
                AccessibilityNotification.Announcement(failure.title + ". " + failure.message).post()
            }
        }
    }

    /// The warning and the Amount row. They only leave when a Retry is
    /// answered, so they always fade out (the first half of
    /// `SharedAxis.fadeThrough`), and they arrive at once on the first load.
    private var feeWarningTransition: AnyTransition {
        .asymmetric(insertion: feeOutcomeFades ? SharedAxis.fadeThroughIn : .identity,
                    removal: SharedAxis.fadeThroughOut)
    }

    /// The amount and the Fee row: faded in once the warning has gone after a
    /// Retry, so the two never share the slot; in place on the first load. They
    /// only leave when the first load fails, which stays a cut.
    private var feeAnswerTransition: AnyTransition {
        .asymmetric(insertion: feeOutcomeFades ? SharedAxis.fadeThroughIn : .identity,
                    removal: .identity)
    }

    /// The first row arriving or leaving as a whole. It leaves when the fee
    /// turns out to be zero, on the first load or after a Retry, fading out
    /// while the rows below close the gap, and comes back when a Retry starts
    /// loading again.
    private var feeSlotTransition: AnyTransition {
        .asymmetric(insertion: .opacity, removal: SharedAxis.fadeThroughOut)
    }

    func receiveToken() {
        guard !hasClosed, phase != .processing, isValidToken, !isLoadingFee, receiveFee != nil else { return }
        guard tokenLockedToKnownKey else {
            errorMessage = "This token is locked to a key you don't have. Ask the sender to lock it to your key instead."
            return
        }

        errorMessage = nil
        withAnimation(CashuMotion.reflow) { phase = .processing }
        Task {
            // Minimum on-screen time for the "Claiming…" spinner, run
            // concurrently with the real redeem so we wait max(network, 0.5s) —
            // a legible beat when redemption is instant, no extra cost when it
            // isn't. Not a fake delay: the redeem itself hits the mint.
            async let minHold: Void = Task.sleep(nanoseconds: 500_000_000)
            do {
                let receivedAmount: UInt64
                if let claim {
                    receivedAmount = try await claim()
                } else {
                    receivedAmount = try await walletManager.receiveTokens(tokenString: tokenString)
                }
                try? await minHold
                await MainActor.run {
                    // CDK returns the net amount credited; the difference to the
                    // token's gross value is the mint's receive-swap fee.
                    claimedAmount = receivedAmount
                    let paidFee = tokenAmount - min(receivedAmount, tokenAmount)
                    // Post the home-screen receipt toast (seen after Done), then
                    // morph the spinner into the shared full-screen success. It
                    // owns the success haptic on the transition, so don't buzz here.

                    // A custom claim path posts its own notification, so don't
                    // double up here.
                    if claim == nil {
                        NotificationCenter.default.post(
                            name: .cashuTokenReceived,
                            object: nil,
                            userInfo: ["amount": receivedAmount, "fee": paidFee, "unit": tokenUnit]
                        )
                    }
                    withAnimation(CashuMotion.reflow) { phase = .success }
                }
            } catch {
                try? await minHold   // let the spinner settle before the failure
                await MainActor.run {
                    // Route redeem failures through the SAME full-screen status view
                    // as success (red X + terminal-aware CTA), mirroring the send/pay
                    // side — not the inline confirm-screen notice. PaymentStatusView
                    // owns the error haptic, so don't buzz here.
                    let message = error.walletMessage
                    withAnimation(CashuMotion.reflow) {
                        phase = .failure(
                            message: message.text,
                            isCaution: message.severity == .caution,
                            isTerminal: message.recoverability == .terminal
                        )
                    }
                }
            }
        }
    }

    func receiveLater() {
        // Once: a cheap guard against a second submit parking the token twice.
        guard !hasClosed, isValidToken, phase != .processing else { return }
        hasClosed = true
        let pendingReceive = PendingReceiveToken(
            tokenId: UUID().uuidString,
            token: tokenString,
            amount: tokenAmount,
            unit: tokenUnit,
            date: Date(),
            mintUrl: mintUrl,
            memo: reviewPresentation.memo?.text
        )
        walletManager.savePendingReceiveToken(pendingReceive)
        // Rebuild History so the parked token shows as a claimable row right away.
        Task { await walletManager.loadTransactions(includeRemoteObservations: false) }
        if let onComplete = onComplete {
            onComplete()
        } else {
            dismiss()
        }
    }
}
