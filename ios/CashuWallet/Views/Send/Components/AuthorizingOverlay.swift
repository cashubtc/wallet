import SwiftUI

/// Full-screen payment status shared by every "Pay" flow (Lightning/BOLT11/BOLT12,
/// on-chain, and Cashu requests). Processing / success / failure are ONE layout: a
/// fixed 72pt icon slot morphs `spinner → green check → red X` in place, with the
/// preserved payment facts said once beneath, in words, and a pinned Liquid Glass
/// CTA. The caller owns the toolbar header ("Pay Lightning" …).
///
/// Every face is the same stack at the same place on the screen: the icon, the
/// title, then either the amount or a message, with the facts in short centred
/// lines under it. The amount and lines are up from the first processing frame,
/// so a payment landing changes only the icon and the title.
struct PaymentStatusView: View {
    enum Phase: Equatable {
        case processing
        case success
        /// `isCaution` renders an amber warning (e.g. MintSettling) instead of a red X.
        /// `isTerminal` marks a permanent outcome (already paid / issued) so the CTA
        /// becomes "Done" instead of a futile "Try Again".
        case failure(message: String, isCaution: Bool = false, isTerminal: Bool = false)
    }

    /// A custom primary CTA for the failure state (e.g. "Choose another mint"). When
    /// nil, failure falls back to "Done" (terminal) or "Try Again" (retryable).
    struct FailureCTA {
        let title: String
        let action: () -> Void
    }

    /// What is known about the payment. The amount shows large; the rest is
    /// said in lines under it, worded as the review and the receipt word it
    /// (`DetailWords`).
    struct Facts: Equatable {
        /// Formatted, with its unit. Nil while it isn't known.
        var amount: String? = nil
        /// Who is paid, or the mint that takes the money in.
        var to: String? = nil
        /// The mint that pays.
        var from: String? = nil
        /// What it cost on top. Nil once that is known to be nothing.
        var fee: DetailFee? = nil
        /// Anything else worth a line, such as how it was paid.
        var notes: [String] = []
        /// What the payer or the payee wrote.
        var memo: String? = nil

        static let none = Facts()

        /// The lines under the amount, or under a message shown in its place;
        /// the amount then leads the first line. A payment that didn't go
        /// through cost nothing, so its fee is left out.
        func lines(amountIsShown: Bool, failed: Bool) -> [String] {
            DetailWords.parties(
                amount: amountIsShown ? nil : amount,
                to: to,
                from: from,
                fee: failed ? nil : fee
            ) + notes
        }
    }

    let facts: Facts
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

    /// The failed payment's funds are back in the wallet, so a retryable
    /// failure offers Done under Try Again: leaving is as safe as retrying.
    var fundsReturned: Bool = false

    /// Optional custom failure CTA (overrides the default Done / Try Again button).
    var failureCTA: FailureCTA? = nil

    /// An action above Done on a completed success (Transfer's Pay invoice,
    /// when a payment waits on it). Its footprint is held from the first
    /// frame, so nothing moves when it appears.
    var successCTA: FailureCTA? = nil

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
        facts: Facts,
        phase: Phase,
        processingTitle: String = "Processing…",
        successTitle: String = "Payment Sent",
        failureTitle: String = PaymentStatusView.paymentFailedTitle,
        settlementPending: Bool = false,
        settlementMessage: String? = nil,
        processingMessage: String? = nil,
        quietRetry: Bool = false,
        awaitingMint: Bool = false,
        fundsReturned: Bool = false,
        failureCTA: FailureCTA? = nil,
        successCTA: FailureCTA? = nil,
        onViewHistory: (() -> Void)? = nil,
        onDone: @escaping () -> Void,
        onRetry: @escaping () -> Void
    ) {
        self.facts = facts
        self.phase = phase
        self.processingTitle = processingTitle
        self.successTitle = successTitle
        self.failureTitle = failureTitle
        self.settlementPending = settlementPending
        self.settlementMessage = settlementMessage
        self.processingMessage = processingMessage
        self.quietRetry = quietRetry
        self.awaitingMint = awaitingMint
        self.fundsReturned = fundsReturned
        self.failureCTA = failureCTA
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
        case .failure:    return awaitingMint ? Self.awaitingMintTitle : failureTitle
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
    /// amount leads the first line under them.
    private var amountInSlot: Bool {
        switch phase {
        case .processing: return processingMessage == nil
        case .success: return !settlementPending
        case .failure: return false
        }
    }

    /// The payment is over and nothing was paid. One the mint hasn't
    /// confirmed isn't: it may still go through.
    private var didFail: Bool {
        if case .failure = phase { return !awaitingMint }
        return false
    }

    private var amountText: String? {
        facts.amount.flatMap { $0.isEmpty ? nil : $0 }
    }

    /// Room for the 64pt amount; a message of up to three lines fits in it
    /// too.
    private static let slotMinHeight: CGFloat = 80

    var body: some View {
        // Reuse the payment scaffold. The amount sits in the slot under the
        // title, with the rest of the facts in lines right below it.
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
                    // way to a message cross-fades on the spot, each with its
                    // own lines, and nothing slides.
                    ZStack(alignment: .top) { slot }
                        .frame(maxWidth: .infinity, minHeight: Self.slotMinHeight, alignment: .top)
                }
                .opacity(bandVisible ? 1 : 0)
                .offset(y: staged && !entered ? 8 : 0)
                .animation(CashuMotion.reflow.delay(0.12), value: entered)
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
    /// outcome's message, each with the facts it leaves to say.
    @ViewBuilder
    private var slot: some View {
        if amountInSlot, let amountText {
            VStack(spacing: 8) {
                AmountLockup(
                    parts: AmountParts.parse(amountText),
                    role: .amountHero,
                    accessibilityPrefix: "Amount"
                )
                .padding(.horizontal, PayReviewHeroMetrics.amountMargin)
                .frame(minHeight: Self.slotMinHeight, alignment: .top)

                factLines
            }
            .transition(.opacity)
        } else if phase == .processing, let processingMessage {
            VStack(spacing: 16) {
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

                factLines
            }
            .transition(.opacity)
        } else {
            VStack(spacing: 16) {
                if let statusMessage {
                    // No line limit: a mint's own error can run long, and its
                    // last sentence (what happened to the ecash) matters most.
                    // A long one grows the slot and the screen scrolls.
                    Text(statusMessage)
                        .font(.body)
                        .foregroundStyle(.secondary)
                        .multilineTextAlignment(.center)
                        .fixedSize(horizontal: false, vertical: true)
                        .padding(.horizontal, 32)
                }

                factLines
            }
            .transition(.opacity)
        }
    }

    /// Beat 3: the facts settle in last. Opacity only, never blur: some of
    /// them are money.
    private var factLines: some View {
        DetailLines {
            ForEach(Array(facts.lines(amountIsShown: amountInSlot, failed: didFail).enumerated()), id: \.offset) { _, line in
                DetailLine(line)
            }
            if let memo = facts.memo, !didFail {
                DetailQuote(memo, label: "Memo")
            }
        }
        .opacity(bandVisible ? 1 : 0)
        .animation(CashuMotion.reflow.delay(0.2), value: entered)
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

    /// Shown only once the outcome is complete; until then it holds its place
    /// invisibly, like the processing face's reserved Done.
    private func successActionButton(_ cta: FailureCTA) -> some View {
        let shown: Bool = {
            if case .success = phase { return !settlementPending }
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
                if let onViewHistory {
                    Button(action: onViewHistory) { Text("View in History") }
                        .flatSheetSecondaryButton()
                } else {
                    Button(action: onDone) { Text("Done") }
                        .flatSheetSecondaryButton()
                }
            } else if let failureCTA {
                Button(action: failureCTA.action) { Text(failureCTA.title) }
                    .glassButton()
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
            if fundsReturned, !awaitingMint, failureCTA == nil, !isTerminal {
                // Nothing was lost, so closing is a real choice beside a
                // retry: the quiet Done under the primary Try Again.
                Button(action: onDone) { Text("Done") }
                    .flatSheetSecondaryButton()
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
                AccessibilityNotification.Announcement(awaitingMint ? Self.awaitingMintTitle : failureTitle).post()
            }
        case .processing:
            break
        }
    }
}

/// 64pt loading ring that shares the checkmark's diameter, so the processing →
/// success cross-fade reads as the ring "closing" into the check rather than a
/// small pill spinner jumping to a large glyph.
/// Shared indeterminate ring, sized to the status glyph slot. Internal so the
/// melt confirm can put the same spinner in its hero band while the quote is
/// in flight — one wait animation across the whole pay flow.
struct SpinnerRing: View {
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var spinning = false

    var body: some View {
        Group {
            if reduceMotion {
                // Reduce Motion: hand off to the system indicator rather than a
                // hand-rolled infinite rotation. It still conveys indeterminate
                // progress without the custom repeatForever spin.
                ProgressView()
                    .controlSize(.large)
                    .tint(.accentColor)
            } else {
                Circle()
                    .trim(from: 0.1, to: 1.0)
                    .stroke(Color.accentColor, style: StrokeStyle(lineWidth: 6, lineCap: .round))
                    .rotationEffect(.degrees(spinning ? 360 : 0))
                    .animation(.linear(duration: 0.9).repeatForever(autoreverses: false), value: spinning)
                    .onAppear { spinning = true }
            }
        }
        .frame(width: 64, height: 64)
        .accessibilityLabel("Processing")
    }
}

enum PayFlowContentLayout {
    case anchoredScrollable
    case centered
}

/// Shared vertical scaffold for Pay flow screens. Its default anchored layout starts
/// the content at the **same** height across confirm → processing → success (no
/// jump as the state changes). Layout contract:
///
///     [ top inset — the content starts at one height on the screen; `topAccessory`,
///       who or what the payment is between, sits in it ]
///     [ CONTENT ]        ← amount, its lines and notes | spinner/check, title, lines
///     [ flexible gap ]
///     [ FOOTER ]         ← what it costs, then Pay / Done, pinned at the bottom
///
/// A review builds its content with `PayReviewHero`, which keeps the amount on one
/// line of the screen however many lines follow it. Content scrolls if it exceeds the
/// viewport (small devices / large Dynamic Type) rather than clipping. Amount entry
/// can instead center its content in the space above a fixed keypad by selecting
/// `.centered`. The caller still owns the toolbar header.
///
/// Where the content starts is measured from the top of the screen, not from the
/// top of the space under the header (`PayFlowAnchor`), so a sheet with a title
/// bar and a full screen with only a close button put the status icon and the
/// amount on the same line.
struct PayFlowScaffold<TopAccessory: View, Content: View, Footer: View>: View {
    /// Room after the last line. Scrolled to the end, that line (a New mint
    /// note) stops this far above the buttons rather than on them.
    /// While it's still scrolled under the buttons, nothing changes. Android
    /// uses the same 24 (`spacing.section`).
    private static var endRoom: CGFloat { 24 }
    /// Room over the footer, as on receipts: content cut off by it never
    /// touches the cost line or the first button.
    private static var footerGap: CGFloat { 12 }

    private let topAccessory: TopAccessory
    private let content: Content
    private let footer: Footer
    private let contentLayout: PayFlowContentLayout

    init(
        contentLayout: PayFlowContentLayout = .anchoredScrollable,
        @ViewBuilder content: () -> Content,
        @ViewBuilder footer: () -> Footer,
        @ViewBuilder topAccessory: () -> TopAccessory = { EmptyView() }
    ) {
        self.contentLayout = contentLayout
        self.content = content()
        self.footer = footer()
        self.topAccessory = topAccessory()
    }

    var body: some View {
        GeometryReader { geo in
            let topInset = PayFlowAnchor.topInset(
                height: geo.size.height,
                bottomInset: geo.safeAreaInsets.bottom,
                windowHeight: PayFlowAnchor.phoneWindowHeight
            )
            VStack(spacing: 0) {
                if contentLayout == .anchoredScrollable {
                    if #available(iOS 26, *) {
                        // The footer is a bar over the scroll view, so the content
                        // runs on behind the buttons under iOS's own soft scroll edge
                        // effect: what's below (a New mint note) can be seen to be
                        // there, not just a line fading out above Receive. The
                        // buttons and the cost line stand on the canvas.
                        anchoredScroll(topInset: topInset)
                            .scrollEdgeEffectStyle(.soft, for: .bottom)
                            .safeAreaBar(edge: .bottom, spacing: 0) {
                                footer.padding(.top, Self.footerGap).canvasFooter()
                            }
                    } else {
                        anchoredScroll(topInset: topInset)
                            .modifier(PayFlowBottomScrollFade())
                        footer
                    }
                } else {
                    VStack(spacing: 0) {
                        Spacer(minLength: 0)
                        content
                            .frame(maxWidth: .infinity)
                            .layoutPriority(1)
                        Spacer(minLength: 0)
                    }
                    .frame(maxWidth: .infinity, maxHeight: .infinity)
                    .geometryGroup()
                    footer
                }
            }
        }
    }

    /// The content in a scroll view, started in the upper part of the page.
    private func anchoredScroll(topInset: CGFloat) -> some View {
        ScrollView(.vertical, showsIndicators: false) {
            VStack(spacing: 0) {
                // The accessory lives in the inset and the clear space a
                // review keeps above its amount, so it only moves the amount
                // down when it needs more room than both (a long name in
                // large type, a small phone).
                ZStack(alignment: .top) {
                    Color.clear
                        .frame(height: topInset)
                    topAccessory
                        .padding(.bottom, -PayReviewHeroMetrics.accessoryReach)
                }
                content
                    .frame(maxWidth: .infinity)
                    .padding(.bottom, Self.endRoom)
            }
            .frame(maxWidth: .infinity)
            // Resolve the anchored column's geometry as one rigid unit before it
            // combines with the parent. Without this, when the GeometryReader's
            // size goes 0 → real on first layout, the content interpolates
            // from the (0,0) origin under any live ancestor .animation scope
            // (this screen's value: phase, or PaymentStatusView's value: phaseKey)
            // — sliding the amount hero in from the top-left. Isolating geometry
            // leaves opacity/scale transitions (the spinner→check morph) untouched.
            .geometryGroup()
        }
    }
}

enum PayReviewHeroMetrics {
    /// Clear space above the amount in a review.
    static let amountInset: CGFloat = 40
    /// Beside the amount, in a review and on the status screen after it: a
    /// nine-digit amount scales down before it reaches the screen's edges, and
    /// is the same size on both.
    static let amountMargin: CGFloat = 28
    /// How far a top accessory may reach into that space, leaving 16 pt
    /// between it and the amount.
    static let accessoryReach: CGFloat = 24
    /// Above the avatars of a review's top accessory.
    static let accessoryTopPadding: CGFloat = 20
    /// From the amount to the first line, where no mint selector sits between
    /// them. The selector brings its own room.
    static let linesGap: CGFloat = 14
}

/// What a review shows: the amount, the mint it is paid from, whatever else
/// there is to say in lines, and any notes after them. It is laid out from the
/// amount down, so the amount keeps its place on the screen however much
/// follows.
struct PayReviewHero<Content: View>: View {
    @ViewBuilder var content: Content

    var body: some View {
        VStack(spacing: 0) { content }
            .padding(.top, PayReviewHeroMetrics.amountInset)
    }
}

/// Where a pay flow's hero starts. Worked out in layout units (the window's
/// height less the space from the view's top to the window's bottom), never
/// from global frames, which follow a sheet while it is dragged or drawn
/// scaled. Android: `payFlowTopInset` / `PayFlowTopSpacer`.
enum PayFlowAnchor {
    /// Where the hero starts, as a share of the window's height from its top.
    /// It is where a full-height sheet with a title bar put the hero when the
    /// inset was 16% of the space under the header, so sheets stay where they
    /// were and full screens move down to meet them.
    static let screenFraction: CGFloat = 0.268
    /// The older inset, a share of the view's own height. Used where the view
    /// does not run to the bottom of the window (an iPad form sheet, a
    /// part-height sheet), so the screen's height says nothing about it.
    static let fallbackFraction: CGFloat = 0.16
    static let minimumInset: CGFloat = 16

    /// The space above the hero for a view `height` tall with `bottomInset`
    /// of safe area under it, in a window `windowHeight` tall (nil off iPhone).
    /// A view that runs to the window's bottom starts `windowHeight` less its
    /// height and that inset from the window's top; the hero then starts at
    /// the screen anchor. A view that starts low in the window keeps the
    /// older share of its own height.
    static func topInset(height: CGFloat, bottomInset: CGFloat, windowHeight: CGFloat?) -> CGFloat {
        let fallback = height * fallbackFraction
        guard let windowHeight, windowHeight > 0 else { return fallback }
        let viewTop = windowHeight - height - bottomInset
        guard viewTop >= 0, viewTop <= windowHeight * 0.25 else { return fallback }
        return max(minimumInset, windowHeight * screenFraction - viewTop)
    }

    /// The window's height on iPhone, in layout points. iPad presents these
    /// flows in form sheets that float mid-screen, so it keeps the older inset.
    @MainActor
    static var phoneWindowHeight: CGFloat? {
        guard UIDevice.current.userInterfaceIdiom == .phone else { return nil }
        return ContentFitSheetMetrics.activeWindow?.bounds.height
    }
}

/// Before iOS 26: fades the bottom of the scroll view while content still runs
/// on under the footer, shrinking to nothing as the last line arrives. Isolated
/// in its own modifier so scroll-frame updates don't re-evaluate `PayFlowScaffold`.
struct PayFlowBottomScrollFade: ViewModifier {
    @State private var fadeBelow: CGFloat = 0

    func body(content: Content) -> some View {
        content
            .onScrollGeometryChange(for: CGFloat.self) { geometry in
                Self.fadeBand(
                    contentOffsetY: geometry.contentOffset.y,
                    containerHeight: geometry.containerSize.height,
                    contentHeight: geometry.contentSize.height,
                    bottomInset: geometry.contentInsets.bottom
                )
            } action: { _, below in
                fadeBelow = below
            }
            .scrollEdgeFade(bottom: 0, band: fadeBelow)
    }

    static func fadeBand(
        contentOffsetY: CGFloat,
        containerHeight: CGFloat,
        contentHeight: CGFloat,
        bottomInset: CGFloat
    ) -> CGFloat {
        let visibleBottom = contentOffsetY + containerHeight
        let contentBottom = contentHeight + bottomInset
        return min(ScrollFadeMetrics.band, max(0, contentBottom - visibleBottom))
    }
}

/// Preflight caution, in the status screens' hero anatomy — glyph, message,
/// secondary detail — centered where the amount hero sits. Always the orange
/// warning triangle: a quote failure or balance shortfall spends nothing, so
/// it never wears the terminal failures' red. Shared by the pay confirm and
/// the transfer review (Android renders the identical `ConfirmCautionFace`).
struct ConfirmCautionFace: View {
    let message: String
    var detail: String?

    var body: some View {
        VStack(spacing: 16) {
            Image(systemName: "exclamationmark.triangle.fill")
                .font(.statusGlyph)
                .foregroundStyle(.orange)
                // The status screen's icon slot, so its title lands where theirs does.
                .frame(width: 72, height: 72)

            VStack(spacing: 8) {
                Text(message)
                    .font(.title2.weight(.semibold))
                    .multilineTextAlignment(.center)

                if let detail {
                    Text(detail)
                        .font(.body)
                        .foregroundStyle(.secondary)
                        .multilineTextAlignment(.center)
                }
            }
            .padding(.horizontal, 32)
        }
        .accessibilityElement(children: .combine)
    }

    /// In a review, where it takes the amount's place: started above it, so its
    /// icon and title land where the status screen's do.
    func inReviewHero() -> some View {
        padding(.top, -PayReviewHeroMetrics.amountInset)
    }
}

// The materialize transition this overlay's confirmation glyph rides
// (`AnyTransition.materializeBlur`) lives in LiquidGlassModifiers.swift —
// promoted there so the onboarding stage swaps can share it.
