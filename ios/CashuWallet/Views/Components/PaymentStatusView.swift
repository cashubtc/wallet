import SwiftUI

/// Full-screen payment status shared by every "Pay" flow (Lightning/BOLT11/BOLT12,
/// on-chain, and Cashu requests). Processing / success / failure are ONE layout: a
/// fixed 72pt icon slot morphs `spinner → green check → red X` in place, with the
/// preserved payment facts (amount / mint / method / fee) shown once beneath and a
/// pinned Liquid Glass CTA. The caller owns the toolbar header ("Pay Lightning" …).
///
/// Every face is the same stack at the same place on the screen: the icon, the
/// title, one slot of fixed height for the amount or the message, then the rows.
/// The amount and rows are up from the first processing frame, so a payment
/// landing changes only the icon and the title. Two text styles: the title,
/// and body for the message and every row.
struct PaymentStatusView: View {
    enum Phase: Equatable {
        case processing
        case success
        /// `isCaution` renders an amber warning (e.g. MintSettling) instead of a red X.
        /// `isTerminal` marks a permanent outcome (already paid / issued) so the CTA
        /// becomes "Done" instead of a futile "Try Again".
        case failure(message: String, isCaution: Bool = false, isTerminal: Bool = false)
    }

    /// An extra action on a status face.
    struct CTA {
        let title: String
        let action: () -> Void
    }

    /// A preserved payment fact rendered as one detail row (Amount / Mint / Method / Max fee).
    /// Label-only, matching the receipt rows in TransactionDetailView — no leading glyph.
    struct DetailRow: Identifiable {
        let label: String
        var isAmount: Bool = false
        let value: String
        /// When true the value slot shows a mini spinner instead of `value`, so a row
        /// whose datum is still resolving keeps its slot reserved (no pop-in / reflow).
        var isPending: Bool = false
        var id: String { label }
    }

    let details: [DetailRow]
    let phase: Phase

    /// A payment that didn't go through. Title Case like every title on this
    /// screen; the History row for the same payment reads "Payment failed".
    static let paymentFailedTitle = "Payment Failed"

    var processingTitle: String = "Processing…"
    var successTitle: String = "Payment Sent"
    var failureTitle: String = PaymentStatusView.paymentFailedTitle

    /// The mint accepted the payment for asynchronous settlement (NUT-05) and
    /// pays out in the background. The success face then must not claim
    /// completion: the glyph becomes a pending clock instead of the green
    /// check (no celebration bounce), and the message slot explains what is
    /// still happening.
    var settlementPending: Bool = false

    /// What is still happening while `settlementPending`, when it is something
    /// other than a payment the mint is settling.
    var settlementMessage: String? = nil

    /// What is happening right now while `.processing`, for a flow with more
    /// than one step to report. Changes are announced.
    var processingMessage: String? = nil

    /// Try Again in the quiet secondary style, for a flow whose own actions are
    /// tonal (Transfer: moving between your own mints is no payment).
    var quietRetry: Bool = false

    /// The payment left the wallet but the mint hasn't confirmed its outcome, so
    /// the funds are held, not lost. The failure face then must not claim
    /// failure: the glyph becomes the same pending clock, the title names what
    /// it waits on, and the CTA points at History, where the payment resolves.
    var awaitingMint: Bool = false

    /// The pending face's title when it waits on something other than the
    /// mint (an on-chain payment being checked). Nil: "Waiting for Mint".
    var awaitingTitle: String? = nil

    /// The pending face's action when it has one of its own (Check Again).
    /// Nil: View in History, or Done.
    var awaitingCTA: CTA? = nil
    /// The failed payment's funds are back in the wallet, so a retryable
    /// failure offers Done under Try Again: leaving is as safe as retrying.
    var fundsReturned: Bool = false

    /// An action above Done on a completed success (Transfer's Pay invoice,
    /// when a payment waits on it). Its footprint is held from the first
    /// frame, so nothing moves when it appears.
    var successCTA: CTA? = nil

    /// Opens History from the awaiting-mint face. When nil, that face offers Done.
    var onViewHistory: (() -> Void)? = nil

    /// Success → dismiss/complete (Done tap). Failure → back to confirm (Try Again).
    let onDone: () -> Void
    let onRetry: () -> Void

    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    /// True when this instance was MOUNTED already at `.success` (a payment
    /// that landed while a waiting face was up — receive invoice, token claim,
    /// ecash claimed). Transitions and phase-keyed effects never fire on a
    /// fresh subtree's initial content, so DESIGN.md §6's celebration was
    /// structurally silent on those surfaces; this gate drives the staged
    /// entrance that restores it. Seeded once — a later phase flip (the morph
    /// path) never turns it on, and `@State` keeps the seed across re-inits.
    @State private var mountedCelebrating: Bool
    /// Flipped ~100ms after appear (celebration mounts only): beat 1 (glyph
    /// materialize + bounce + haptic), with the title and details bands riding
    /// delayed animations off the same flip.
    @State private var entered = false

    init(
        details: [DetailRow],
        phase: Phase,
        processingTitle: String = "Processing…",
        successTitle: String = "Payment Sent",
        failureTitle: String = PaymentStatusView.paymentFailedTitle,
        settlementPending: Bool = false,
        settlementMessage: String? = nil,
        processingMessage: String? = nil,
        quietRetry: Bool = false,
        awaitingMint: Bool = false,
        awaitingTitle: String? = nil,
        awaitingCTA: CTA? = nil,
        fundsReturned: Bool = false,
        successCTA: CTA? = nil,
        onViewHistory: (() -> Void)? = nil,
        onDone: @escaping () -> Void,
        onRetry: @escaping () -> Void
    ) {
        self.details = details
        self.phase = phase
        self.processingTitle = processingTitle
        self.successTitle = successTitle
        self.failureTitle = failureTitle
        self.settlementPending = settlementPending
        self.settlementMessage = settlementMessage
        self.processingMessage = processingMessage
        self.quietRetry = quietRetry
        self.awaitingMint = awaitingMint
        self.awaitingTitle = awaitingTitle
        self.awaitingCTA = awaitingCTA
        self.fundsReturned = fundsReturned
        self.successCTA = successCTA
        self.onViewHistory = onViewHistory
        self.onDone = onDone
        self.onRetry = onRetry
        // Failure and settlement-pending mounts stay deliberately still — the
        // staged entrance is the celebration's, and only the celebration's.
        _mountedCelebrating = State(initialValue: {
            if case .success = phase { return !settlementPending }
            return false
        }())
    }

    private var phaseKey: Int {
        switch phase {
        case .processing: return 0
        case .success:    return 1
        case .failure:    return 2
        }
    }

    private static let awaitingMintTitle = "Waiting for Mint"

    private var statusTitle: String {
        switch phase {
        case .processing: return processingTitle
        case .success:    return successTitle
        case .failure:    return awaitingMint ? (awaitingTitle ?? Self.awaitingMintTitle) : failureTitle
        }
    }

    private var statusMessage: String? {
        if case .failure(let message, _, _) = phase, !message.isEmpty { return message }
        if case .success = phase, settlementPending {
            return settlementMessage
                ?? "This payment isn't settled yet. The wallet keeps checking with the mint, and your balance will update automatically."
        }
        return nil
    }

    /// The staged entrance is active for this instance. Reduce Motion keeps
    /// today's single flat fade instead.
    private var staged: Bool { mountedCelebrating && !reduceMotion }
    /// A band is visible when staging is off, or once beat 1 has fired (each
    /// band's own delayed animation supplies its cadence).
    private var bandVisible: Bool { !staged || entered }

    /// The slot under the title holds the amount while the payment runs and
    /// once it has gone through. A failure, a settlement still running, or a
    /// processing step to report puts its words there instead, and the
    /// amount stays among the rows.
    private var amountInSlot: Bool {
        switch phase {
        case .processing: return processingMessage == nil
        case .success: return !settlementPending
        case .failure: return false
        }
    }

    private var amountRow: DetailRow? {
        guard amountInSlot else { return nil }
        return details.first { $0.isAmount }
    }

    /// The amount in the slot, once its value is known.
    private var slotAmount: DetailRow? {
        guard let amountRow, !amountRow.isPending, !amountRow.value.isEmpty else { return nil }
        return amountRow
    }

    private var receiptDetails: [DetailRow] {
        details.filter { $0.id != amountRow?.id }
    }

    /// Room for the 64pt amount; a message of up to three lines fits in it
    /// too, so the rows start on the same line whichever one is shown.
    private static let slotMinHeight: CGFloat = 80

    var body: some View {
        // Reuse the payment scaffold. The amount sits in the slot under the
        // title; the remaining receipt facts stay below it.
        PayFlowScaffold {
            VStack(spacing: 16) {
                iconSlot

                // Beat 2: the title band settles in after the check has
                // landed. Inert (opacity 1, offset 0) outside a celebration
                // mount, so the morph path renders byte-identically.
                VStack(spacing: 8) {
                    // Keep both titles centered during the swap. A Text
                    // content transition interpolates their different widths,
                    // sliding the outgoing title sideways as the amount arrives.
                    // Faded through, not crossed: "Processing…" is gone before
                    // "Payment Sent" comes in.
                    ZStack {
                        Text(statusTitle)
                            .font(.title2.weight(.semibold))
                            .multilineTextAlignment(.center)
                            .frame(maxWidth: .infinity)
                            .id(statusTitle)
                            .transition(SharedAxis.fadeThrough)
                    }

                    // One place for whichever is shown, so an amount giving
                    // way to a message cross-fades on the spot.
                    ZStack(alignment: .top) { slot }
                        .frame(maxWidth: .infinity, minHeight: Self.slotMinHeight, alignment: .top)
                }
                .opacity(bandVisible ? 1 : 0)
                .offset(y: staged && !entered ? 8 : 0)
                .animation(CashuMotion.reflow.delay(0.12), value: entered)
            }
            .frame(minHeight: 220, alignment: .top)
        } details: {
            // Up from the first processing frame, so nothing below the title
            // moves when the payment lands.
            if !receiptDetails.isEmpty {
                DetailRowGroup {
                    ForEach(receiptDetails) { row in
                        detailRow(row)
                    }
                }
                // The footer's inset, so the box lines up with Done.
                .padding(.horizontal)
                // Beat 3: the receipt settles in last. Opacity + a 6pt rise —
                // never blur; these rows are money values.
                .opacity(bandVisible ? 1 : 0)
                .offset(y: staged && !entered ? 6 : 0)
                .animation(CashuMotion.reflow.delay(0.2), value: entered)
            }
        } footer: {
            VStack(spacing: 12) {
                if let successCTA {
                    successActionButton(successCTA)
                }
                actionButton
            }
            .padding(.horizontal)
            .padding(.bottom, 16)
            // Rides beat 3 as opacity only — the hit target never moves,
            // and opacity keeps hit-testing, so Done works from frame 1.
            .opacity(bandVisible ? 1 : 0)
            .animation(CashuMotion.reflow.delay(0.2), value: entered)
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .animation(CashuMotion.reflow, value: phaseKey)
        .onChange(of: phase) { _, newPhase in
            handlePhase(newPhase, announce: true)
        }
        .onChange(of: processingMessage) { _, message in
            guard phase == .processing, let message else { return }
            AccessibilityNotification.Announcement(message).post()
        }
        .onAppear { handlePhase(phase, announce: false) }
        .task {
            // Beat 1, ~100ms after mount so the check materializes once the
            // parent swap's fade has mostly cleared — the haptic lands WITH
            // the check instead of before it.
            guard staged, !entered else { return }
            try? await Task.sleep(for: .milliseconds(100))
            // Done is live from the first frame; a face closed inside the
            // beat gets no late success haptic on its way out.
            guard !Task.isCancelled else { return }
            entered = true
            HapticFeedback.notification(.success)
        }
    }

    /// What sits under the title: the amount, a processing step, or the
    /// outcome's message.
    @ViewBuilder
    private var slot: some View {
        if let amount = slotAmount {
            AmountLockup(
                parts: AmountParts.parse(amount.value),
                role: .amountHero,
                accessibilityPrefix: amount.label
            )
            .padding(.horizontal, 24)
            .transition(.opacity)
        } else if phase == .processing, let processingMessage {
            // Each step replaces the last in place, faded through so two
            // steps never read at once.
            ZStack {
                Text(processingMessage)
                    .font(.body)
                    .foregroundStyle(.secondary)
                    .multilineTextAlignment(.center)
                    .lineLimit(3)
                    .frame(maxWidth: .infinity)
                    .id(processingMessage)
                    .transition(SharedAxis.fadeThrough)
            }
            .padding(.horizontal, 32)
            .animation(CashuMotion.reflow, value: processingMessage)
        } else {
            // No line limit: a mint's own error can run long, and its last
            // sentence (what happened to the ecash) matters most. A long one
            // grows the slot and the screen scrolls.
            Text(statusMessage ?? " ")
                .font(.body)
                .foregroundStyle(.secondary)
                .multilineTextAlignment(.center)
                .fixedSize(horizontal: false, vertical: true)
                .opacity(statusMessage == nil ? 0 : 1)
                .padding(.horizontal, 32)
        }
    }

    // MARK: Morphing icon slot (fixed footprint — never moves or resizes)

    @ViewBuilder
    private var iconSlot: some View {
        ZStack {
            switch phase {
            case .processing:
                SpinnerRing()
                    .transition(reduceMotion ? .opacity : .opacity.combined(with: .scale(scale: 0.9)))
            case .success:
                if settlementPending {
                    // Async settlement isn't the celebration beat: a pending
                    // clock in the app's pending orange, entering like the
                    // failure glyph — no bounce, no green check yet.
                    Image(systemName: "clock.fill")
                        .font(.statusGlyph)
                        .foregroundStyle(.orange)
                        .transition(reduceMotion ? .opacity : .scale(scale: 0.92).combined(with: .opacity))
                } else {
                    // Blur-to-sharp materialize (DESIGN.md §6 carve-out): the check comes
                    // *into focus* as it scales in, riding the same `.smooth(0.3)`. Reduce
                    // Motion drops both blur and scale to a plain fade.
                    //
                    // Two delivery paths for one recipe: the morph (mounted at
                    // processing) gets it via the transition + phaseKey bounce;
                    // a celebration MOUNT gets the state-driven twin below,
                    // because transitions and change-keyed effects never fire
                    // on a fresh subtree's initial content.
                    Image(systemName: "checkmark.circle.fill")
                        .font(.statusGlyph)
                        .foregroundStyle(.green)
                        .symbolEffect(
                            .bounce,
                            value: reduceMotion ? 0 : (mountedCelebrating ? (entered ? 1 : 0) : phaseKey)
                        )
                        .opacity(bandVisible ? 1 : 0)
                        .scaleEffect(staged && !entered ? 0.92 : 1)
                        .blur(radius: staged && !entered ? 4 : 0)
                        .animation(CashuMotion.celebration, value: entered)
                        .transition(reduceMotion ? .opacity : .scale(scale: 0.92).combined(with: .opacity).combined(with: .materializeBlur))
                }
            case .failure(_, let isCaution, _):
                // No `.symbolEffect(.bounce)` here — bounce is the payment-received
                // celebration beat (DESIGN.md §6); a failure/caution glyph must not
                // borrow it. It still scales + fades in, just without the delight.
                // An unconfirmed payment hasn't failed, so it wears the pending clock.
                Image(systemName: awaitingMint
                    ? "clock.fill"
                    : (isCaution ? "exclamationmark.triangle.fill" : "xmark.circle.fill"))
                    .font(.statusGlyph)
                    .foregroundStyle(awaitingMint || isCaution ? .orange : .red)
                    .transition(reduceMotion ? .opacity : .scale(scale: 0.92).combined(with: .opacity))
            }
        }
        .frame(width: 72, height: 72)
    }

    /// Shown only once the outcome is complete (including broadcast on-chain
    /// sends whose explorer link is immediately actionable); until then it
    /// holds its place invisibly, like the processing face's reserved Done.
    private func successActionButton(_ cta: CTA) -> some View {
        let shown: Bool = {
            if case .success = phase { return true }
            return false
        }()
        return Button(action: cta.action) { Text(cta.title) }
            .flatSheetSecondaryButton()
            .disabled(!shown)
            .opacity(shown ? 1 : 0)
            .accessibilityHidden(!shown)
    }

    @ViewBuilder
    private var actionButton: some View {
        switch phase {
        case .processing:
            // Reserve the CTA footprint so Done/Try Again don't shift layout in.
            Button(action: {}) { Text(verbatim: " ") }
                .glassButton()
                .disabled(true)
                .opacity(0)
                .accessibilityHidden(true)
        case .success:
            // Quiet secondary, not the white primary: the payment already
            // happened, Done just closes the screen (matches Android's neutral
            // Done and the Key Imported success face).
            Button(action: onDone) { Text("Done") }
                .flatSheetSecondaryButton()
        case .failure(_, _, let isTerminal):
            if awaitingMint {
                // The same quiet secondary as Done: nothing to retry, and
                // History is where the held payment resolves.
                if let awaitingCTA {
                    // Its own check, and Done: leaving is safe, the check
                    // carries on with the next sync.
                    VStack(spacing: 12) {
                        Button(action: awaitingCTA.action) { Text(awaitingCTA.title) }
                            .flatSheetSecondaryButton()
                        Button(action: onDone) { Text("Done") }
                            .flatSheetSecondaryButton()
                    }
                } else if let onViewHistory {
                    Button(action: onViewHistory) { Text("View in History") }
                        .flatSheetSecondaryButton()
                } else {
                    Button(action: onDone) { Text("Done") }
                        .flatSheetSecondaryButton()
                }
            } else if isTerminal {
                // Same demotion as success — there is nothing left to do here.
                Button(action: onDone) { Text("Done") }
                    .flatSheetSecondaryButton()
            } else if quietRetry {
                Button(action: onRetry) { Text("Try Again") }
                    .flatSheetSecondaryButton()
            } else {
                Button(action: onRetry) { Text("Try Again") }
                    .glassButton()
            }
            if fundsReturned, !awaitingMint, !isTerminal {
                // Nothing was lost, so closing is a real choice beside a
                // retry: the quiet Done under the primary Try Again.
                Button(action: onDone) { Text("Done") }
                    .flatSheetSecondaryButton()
            }
        }
    }

    private func detailRow(_ row: DetailRow) -> some View {
        standardDetailRow(row)
            .paymentDetailRow(layout: .status)
            .accessibilityElement(children: .combine)
    }

    private func standardDetailRow(_ row: DetailRow) -> some View {
        PaymentDetailPair(label: row.label) {
            if row.isPending {
                // Value not resolved yet — hold the slot with a mini spinner (matches
                // the confirm screen's loading-fee treatment) rather than dropping the
                // row, so nothing below it shifts when the value arrives.
                ProgressView().controlSize(.mini)
            } else {
                Text(row.value)
                    .fontWeight(.regular)
                    .truncationMode(.middle)
                    .contentTransition(.opacity)
            }
        }
    }

    private func handlePhase(_ newPhase: Phase, announce: Bool) {
        switch newPhase {
        case .success:
            // On a staged celebration mount the haptic belongs to beat 1 (the
            // `.task` fires it with the check, ~100ms in) — not to onAppear.
            guard !staged else { break }
            HapticFeedback.notification(.success)
            if announce {
                AccessibilityNotification.Announcement(successTitle).post()
            }
        case .failure(_, let isCaution, _):
            HapticFeedback.notification(isCaution ? .warning : .error)
            if announce {
                AccessibilityNotification.Announcement(
                    awaitingMint ? (awaitingTitle ?? Self.awaitingMintTitle) : failureTitle
                ).post()
            }
        case .processing:
            break
        }
    }
}
