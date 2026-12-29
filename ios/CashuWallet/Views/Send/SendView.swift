import SwiftUI
import CoreNFC

struct SendView: View {
    @Environment(\.dismiss) private var dismiss
    @EnvironmentObject var walletManager: WalletManager
    @Environment(WalletMints.self) private var walletMints
    @ObservedObject private var settings = SettingsManager.shared

    @State private var flow: SendEcashFlow
    @State private var showMintPicker = false
    @State private var showUnitPicker = false
    @State private var showShareSheet = false
    // Lock-ecash flow (scan a public key to lock the token to)
    @State private var showLockScanner = false
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    @ObservedObject private var priceService = PriceService.shared

    init(walletManager: WalletManager) {
        _flow = State(initialValue: SendEcashFlow(wallet: walletManager))
    }

    var body: some View {
        NavigationStack {
            // A real container, not a Group: under a Group the faces were the
            // stack's root content, which never runs insertion or removal
            // transitions, so every swap below fell back to a plain cross-fade
            // (the keypad's amount over the token's QR).
            ZStack {
                switch flow.step {
                case .failed(let failure):
                    if let recovery = failure.recovery {
                        PendingSendRecoveryView(recovery: recovery, onDone: {
                            // Blocked before sending: back to the keypad with the
                            // amount kept, rather than closing Send.
                            if recovery.preventedNewSend {
                                withAnimation(CashuMotion.reflow) { flow.returnToInput() }
                            } else {
                                dismiss()
                            }
                        }, onWorkingChanged: { flow.recoveryIsWorking($0) })
                    } else {
                        tokenCreationFailureView(failure.message)
                            .transition(AnyTransition.opacity.combined(with: .leavesInert))
                    }
                case .claimed(let sent):
                    // Recipient claimed → the same full-screen success the
                    // pay/receive flows use, replacing the QR entirely.
                    claimedSuccessView(sent)
                        .transition(.opacity)
                case .generated(let sent):
                    tokenDisplayView(sent)
                        .transition(.asymmetric(
                            // The keypad face hands over with the shared
                            // axis (Android's TwoFaceScreen): staged fades,
                            // so the outgoing amount never lies over the QR.
                            insertion: reduceMotion ? SharedAxis.fadeThrough
                                : SharedAxis.transition(forward: true, reduceMotion: false),
                            // Fast opacity exit (DESIGN.md's subtler-exits
                            // rule): when the claim lands, the QR clears
                            // quickly so the success terminal's staged
                            // check owns the moment. Copy and Share sit
                            // where Done lands, so the QR face stops
                            // taking touches as it goes.
                            removal: AnyTransition.opacity.animation(CashuMotion.crossFade)
                                .combined(with: .leavesInert)
                        ))
                case .input:
                    sendInputView
                        .transition(reduceMotion ? SharedAxis.fadeThrough
                            : SharedAxis.transition(forward: true, reduceMotion: false))
                }
            }
            .animation(CashuMotion.reflow, value: sentEcash != nil)
            .animation(CashuMotion.reflow, value: flow.step.isClaimed)
            .animation(CashuMotion.reflow, value: hasPlainFailure)
            .navigationBarTitleDisplayMode(.inline)
            .navigationTitle(sentEcash != nil ? "Pending Ecash" : "Send Ecash")
            // Match the Lightning Invoice screen: float the title + chrome
            // over the black canvas, no secondary gray strip.
            .toolbarBackground(.hidden, for: .navigationBar)
            .toolbar {
                // Always a close, never a chevron. This flow is swapped into the
                // home sheet rather than pushed onto it, so "back" had to
                // re-present the Send sheet — which slid in behind the user on
                // the way out. Leaving lands on the wallet, so the glyph says so.
                ToolbarItem(placement: .topBarLeading) {
                    SheetCloseButton()
                        .disabled(flow.isSending)
                }

                if isEntering {
                    ToolbarItem(placement: .topBarTrailing) {
                        Button {
                            HapticFeedback.selection()
                            showLockScanner = true
                        } label: {
                            Image(systemName: "lock")
                                .toolbarIconTapTarget()
                        }
                        .accessibilityLabel("Lock ecash")
                        .accessibilityHint("Lock this ecash to a public key")
                    }
                }

                // Unit selector — only when the active mint offers more than one
                // unit. Declared after the lock so it sits to the lock's right.
                if isEntering, let mint = flow.unitContextMint, mint.supportsMultipleUnits {
                    ToolbarItem(placement: .topBarTrailing) {
                        Button {
                            HapticFeedback.selection()
                            showUnitPicker = true
                        } label: {
                            Text(flow.unit.uppercased())
                                .font(.subheadline.weight(.semibold))
                        }
                        .accessibilityLabel("Unit: \(flow.unit.uppercased())")
                        .accessibilityHint("Choose the unit for this ecash")
                    }
                }

                if sentEcash != nil && !flow.step.isClaimed {
                    ToolbarItem(placement: .topBarTrailing) {
                        Button(action: { showShareSheet = true }) {
                            Image(systemName: "square.and.arrow.up")
                                .toolbarIconTapTarget()
                        }
                        .accessibilityLabel("Share token")
                    }
                }
            }
            .sheet(isPresented: $showMintPicker) {
                MintSelectorSheet(
                    selectedMint: sendMintSelection,
                    minimumAmount: flow.amountSats > 0 ? flow.amountSats : nil,
                    onSelect: { flow.selectMint($0) }
                )
                    .wallet(walletManager)
            }
            .sheet(isPresented: $showUnitPicker) {
                UnitSelectorSheet(
                    units: flow.unitContextMint?.units ?? ["sat"],
                    selectedUnit: flow.unit,
                    onSelect: { flow.selectUnit($0) }
                )
            }
            .sheet(isPresented: $showShareSheet) {
                if let sentEcash {
                    CashuTokenShareSheet(token: sentEcash.token)
                }
            }
            .sheet(isPresented: $showLockScanner) {
                ScannerWrapperView(
                    onScanned: { flow.lock(to: $0) },
                    promptText: "Scan a public key to lock to",
                    quickFills: lockQuickFills
                )
                .wallet(walletManager)
                .canvasSheetBackground()
            }
            .onDisappear { flow.stopCheckingClaim() }
            .keepsAmountEntry($flow.typedAmount, as: flow.amount)
            .task(id: flow.unitBalanceKey) {
                await flow.loadUnitBalance()
            }
        }
        // A stray swipe must not tear down the flow while proofs are being
        // swapped into the locked/pending token.
        .interactiveDismissDisabled(flow.isSending)
        .walletSheetSurface(fillsScreen: true)
    }

    private var sentEcash: SentEcash? { flow.step.sentEcash }

    private var isEntering: Bool {
        if case .input = flow.step { return true }
        return false
    }

    /// A failure other than earlier ecash that has to be settled first.
    private var hasPlainFailure: Bool {
        if case .failed(let failure) = flow.step { return failure.recovery == nil }
        return false
    }

    // MARK: - Send Input View

    private func tokenCreationFailureView(_ message: String) -> some View {
        PaymentStatusView(
            details: [],
            phase: .failure(message: message),
            failureTitle: "Couldn't Create Ecash",
            onDone: { flow.returnToInput() },
            onRetry: { flow.returnToInput() }
        )
    }

    private var sendInputView: some View {
        AmountEntryColumn {
            // Locked-to-key indicator (when the token will be P2PK-locked)
            if let locked = flow.lockKey {
                lockedKeyChip(key: locked)
                    .padding(.horizontal)
                    .padding(.top, 10)
            }

            // Flexible cell between mint row and keypad, the amount centered in
            // it (Android InputFace weight spacers). A note takes the
            // conversion line under the amount.
            CurrencyAmountDisplay(
                entry: flow.amount,
                primary: $settings.amountDisplayPrimary,
                isDimmed: flow.isOverBalance,
                note: sendInputNote,
                holdsNoteLine: true
            )
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            .animation(reduceMotion ? CashuMotion.crossFade : CashuMotion.flip, value: sendInputNote)

            // The selector sits under the amount and over the keypad, not under
            // the toolbar: it qualifies the amount, so it reads as a setting on
            // the way to the action rather than a second header.
            // Stays mounted while the token is generated, as Receive's does
            // while it creates: removing it re-centred the hero amount 27pt
            // lower in a single frame. Disabled rather than stripped of Max and
            // the picker, which would re-centre the row itself.
            if let mint = flow.mint {
                mintSelector(mint: mint)
                    .disabled(flow.isSending)
                    // Aligned to the number pad below, not the CTA: the pad is
                    // the block this row reads against.
                    .padding(.horizontal, NumberPadMetrics.gutter)
                    .padding(.bottom, 8)
            }

            NumberPadAmountInput(entry: Binding(get: { flow.amount }, set: { flow.typedAmount = $0 }))
                .padding(.horizontal, NumberPadMetrics.gutter)

            Button(action: {
                HapticFeedback.impact(.light)
                flow.send()
            }) {
                LoadingButtonLabel(title: "Send", isLoading: flow.isSending)
            }
            // Quiet tonal fill, not the white primary — Android's keypad CTA
            // is the gray neutral, and the white ink stays reserved for the
            // pay-confirm commit.
            .flatSheetSecondaryButton()
            .disabled(!flow.canSend || flow.isSending)
            .accessibilityLabel("Send")
            .accessibilityIdentifier("cashu.send.ecash.submit")
            .accessibilityValue(flow.isSending ? "In progress" : "")
            .padding(.horizontal)
            .padding(.top, 16)
            .padding(.bottom, 16)
        }
        // The lock chip is a block arriving under the amount, so it rides
        // the reflow role rather than a one-off spring.
        .animation(CashuMotion.reflow, value: flow.isLocked)
    }

    /// The send amount face's note, said in the conversion line's place.
    private var sendInputNote: AmountNote? {
        if flow.isOverBalance {
            // The mint selector states the available balance, so repeating it
            // here would add visual noise.
            return AmountNote(text: "Insufficient balance", severity: .caution)
        }
        return flow.inputError.map { AmountNote(text: $0, severity: .error) }
    }

    // MARK: - Mint Selector

    private func mintSelector(mint: MintInfo) -> some View {
        AmountEntryMintSelector(
            direction: .source,
            mint: mint,
            balanceText: sendBalanceText,
            // Gated on a spendable balance: an empty mint offered a Max that
            // filled in zero.
            onUseMax: flow.balance > 0 ? { flow.useMax() } : nil,
            onChooseMint: canChangeMint ? { showMintPicker = true } : nil
        )
    }

    private var amountDisplay: AmountDisplayContext {
        AmountDisplayContext(settings: settings, price: priceService)
    }

    /// One mint means nothing to choose between, so the row drops its chevron
    /// and stops opening a picker that would list a single row.
    private var canChangeMint: Bool { walletMints.all.count > 1 }

    /// The mint-row balance line, in the active unit ("…" while non-sat loads).
    private var sendBalanceText: String {
        if flow.isBalanceLoading { return "…" }
        return formatAmount(flow.balance, unit: flow.unit)
    }

    private var sendMintSelection: Binding<MintInfo?> {
        Binding(
            get: { flow.mint },
            set: { newMint in
                if let newMint {
                    flow.selectMint(newMint)
                } else {
                    flow.clearSelectedMint()
                }
            }
        )
    }

    /// Compact, removable indicator that the token will be P2PK-locked. Tapping
    /// the body reopens the scanner to change the key; the × clears the lock.
    private func lockedKeyChip(key: String) -> some View {
        HStack(spacing: 12) {
            Button(action: {
                HapticFeedback.selection()
                showLockScanner = true
            }) {
                HStack(spacing: 10) {
                    Image(systemName: "lock.fill")
                        .font(.callout.weight(.semibold))
                        .foregroundStyle(.primary)
                        .frame(width: 30, height: 30)
                        .background(.thinMaterial, in: Circle())

                    VStack(alignment: .leading, spacing: 1) {
                        Text("Locked to")
                            .font(.caption.weight(.semibold))
                            .foregroundStyle(.secondary)
                            .textCase(.uppercase)
                            .tracking(0.5)
                        Text(lockedKeyLabel(key))
                            .font(.subheadline.weight(.medium))
                            .lineLimit(1)
                            .truncationMode(.middle)
                    }

                    Spacer(minLength: 0)
                }
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityLabel("Locked to public key")
            .accessibilityHint("Double-tap to change the key")

            Button(action: {
                HapticFeedback.selection()
                flow.removeLock()
            }) {
                Image(systemName: "xmark")
                    .font(.caption.weight(.bold))
                    .foregroundStyle(.secondary)
                    .frame(width: 44, height: 44)
                    .contentShape(Circle())
            }
            .buttonStyle(.plain)
            .accessibilityLabel("Remove lock")
        }
        .padding(.horizontal, 12)
        .padding(.vertical, 10)
        .background(.thinMaterial, in: RoundedRectangle(cornerRadius: 14))
        // Once removed, the chip stops taking touches, so a tap as it leaves
        // cannot reopen the key scanner.
        .transition((reduceMotion ? AnyTransition.opacity : .opacity.combined(with: .move(edge: .top)))
            .combined(with: .leavesInert))
    }

    /// Label for the locked-to chip: "Your key" when locking to the recoverable
    /// primary key, otherwise the recipient's npub-style short form.
    private func lockedKeyLabel(_ key: String) -> String {
        if let primary = P2PKKeyStore.shared.primaryP2PKPublicKey,
           normalizeForCompare(primary) == normalizeForCompare(key) {
            return "Your key"
        }
        return P2PKKeyDisplay.shortLabel(forPubkey: key)
    }

    private func normalizeForCompare(_ pubkey: String) -> String {
        P2PKPublicKey.normalizedForComparison(pubkey)
    }

    // MARK: - Token Display View

    private func tokenDisplayView(_ sent: SentEcash) -> some View {
        VStack(spacing: 0) {
            ScrollView {
                VStack(spacing: 24) {
                    // QR Code — same dimensions and corner radius as the
                    // Lightning Invoice screen for visual consistency.
                    // Cashu tokens often exceed a single QR's capacity so
                    // UR encoding stays on, but the SPEED/SIZE dev HUD is
                    // suppressed from production.
                    QRCodeView(
                        content: sent.token,
                        showControls: false,
                        onCopy: { copyToken(sent.token) },
                        onShare: { showShareSheet = true }
                    )
                        .frame(width: 280, height: 280)
                        .padding(16)
                        .background(Color.white, in: RoundedRectangle(cornerRadius: 20))
                        .padding(.top, 8)
                        .contextMenu {
                            Button(action: { copyToken(sent.token) }) {
                                Label("Copy", systemImage: "doc.on.doc")
                            }
                            Button(action: { showShareSheet = true }) {
                                Label("Share", systemImage: "square.and.arrow.up")
                            }
                        }

                    CurrencyAmountDisplay(
                        amount: sent.amount,
                        unit: sent.unit,
                        primary: $settings.amountDisplayPrimary,
                        role: .amountCompact
                    )

                    // Show feedback only while a claim check is active.
                    // No `tokenClaimed` branch: the body swaps to the
                    // full-screen success terminal the instant the claim
                    // lands, so an inline Claimed badge here could never
                    // render — the celebration lives in `PaymentStatusView`'s
                    // staged entrance.
                    // Only for the automatic check: a manual check already
                    // shows its spinner in the Check Status button, and a
                    // second line here pushed the rows down, then gave way to
                    // the result notice, so they moved twice.
                    Group {
                        if flow.isCheckingClaim && settings.checkSentTokens {
                            HStack(spacing: 6) {
                                ProgressView().scaleEffect(0.8)
                                Text("Checking…")
                            }
                            .font(.subheadline)
                            .foregroundStyle(.secondary)
                            .transition(.opacity)
                        }
                    }
                    .animation(reduceMotion ? CashuMotion.crossFade : CashuMotion.celebration, value: flow.step.isClaimed)
                    .animation(CashuMotion.crossFade, value: flow.isCheckingClaim)

                    if !settings.checkSentTokens {
                        switch flow.claimCheckResult {
                        case .notClaimed:
                            InlineNotice(
                                message: "This token has not been claimed yet.",
                                title: "Status checked",
                                severity: .info
                            )
                        case .failed(let message):
                            InlineNotice(
                                message: message.text,
                                title: "Couldn't check status",
                                severity: message.severity
                            )
                        case .claimed, nil:
                            EmptyView()
                        }
                    }

                    // Detail rows in their grouped box — same pattern as the
                    // Lightning Invoice screen.
                    DetailRowGroup {
                        // Sender's send fee — zero unless the send needed a
                        // change swap. The receiver's redeem fee is shown on
                        // their side, so a "0 sat" row here only misleads.
                        if sent.fee > 0 {
                            detailRow(label: "Fee", value: feeText(of: sent))
                        }
                        detailRow(label: "Unit", value: sent.unit.uppercased())
                        // Only for sats, only when the user opted into fiat
                        // balances, and only for amounts worth at least a cent.
                        if let fiatValue = AmountFormatter.fiatText(
                            amount: sent.amount, unit: sent.unit, display: amountDisplay
                        ) {
                            detailRow(label: "Fiat", value: fiatValue)
                        }
                        detailRow(label: "Mint", value: MintInfo.displayName(for: sent.mintURL, in: walletMints.all))
                    }
                    .padding(.top, 8)
                }
                .padding(.horizontal)
            }

            VStack(spacing: 12) {
                // Both are helper actions on an already-created token — gray
                // tonal fill like Android's, never the inverted-ink primary.
                Button(action: { copyToken(sent.token) }) {
                    Text("Copy")
                }
                .flatSheetSecondaryButton()

                if !settings.checkSentTokens {
                    Button(action: { flow.checkClaimNow() }) {
                        // Holds the label's size while the spinner stands in,
                        // so Copy above it doesn't move.
                        LoadingButtonLabel(title: "Check Status", isLoading: flow.isCheckingClaim)
                    }
                    .flatSheetSecondaryButton()
                    .disabled(flow.isCheckingClaim)
                    .accessibilityIdentifier("cashu.send.ecash.check-status")
                    .accessibilityLabel(flow.isCheckingClaim ? "Checking claim status" : "Check Status")
                    .accessibilityInputLabels(["Check Status"])
                }
            }
            // Copy and Check Status arrive where Send was, so they wait out
            // the swap before taking a tap.
            .settlesBeforeTaps()
            .padding(.horizontal)
            .padding(.bottom, 16)
        }
        .onAppear {
            guard settings.checkSentTokens else { return }
            flow.watchClaim()
        }
        .onDisappear { flow.stopCheckingClaim() }
    }

    /// Full-screen success shown once the recipient claims the token — the exact
    /// same `PaymentStatusView` the pay/receive flows use, so "Claimed" reads
    /// identically to a sent payment (checkmark → title → detail block → Done).
    /// Stays until the user taps Done.
    private func claimedSuccessView(_ sent: SentEcash) -> some View {
        PaymentStatusView(
            details: claimedSuccessRows(sent),
            phase: .success,
            successTitle: "Claimed",
            onDone: { dismiss() },
            onRetry: {}
        )
    }

    private func claimedSuccessRows(_ sent: SentEcash) -> [PaymentStatusView.DetailRow] {
        var rows: [PaymentStatusView.DetailRow] = [
            .init(label: "Amount", isAmount: true, value: formatAmount(sent.amount, unit: sent.unit)),
        ]
        if sent.fee > 0 {
            rows.append(.init(label: "Fee", value: feeText(of: sent)))
        }
        rows.append(.init(
            label: "Mint",
            value: MintInfo.displayName(for: sent.mintURL, in: walletMints.all)
        ))
        return rows
    }

    // MARK: - Generated-token display helpers

    private func feeText(of sent: SentEcash) -> String {
        AmountFormatter.mintUnitText(sent.fee, unit: sent.unit, useBitcoinSymbol: false)
    }

    private func detailRow(label: String, value: String) -> some View {
        PaymentDetailPair(label: label) {
            Text(value)
                .fontWeight(.regular)
                .truncationMode(.middle)
        }
        .paymentDetailRow()
    }

    private func formatAmount(_ amount: UInt64, unit: String) -> String {
        AmountFormatter.mintUnitText(amount, unit: unit, useBitcoinSymbol: settings.useBitcoinSymbol)
    }

    // MARK: - Lock Ecash

    private func lockQuickFills() -> [ScannerWrapperView.ScannerQuickFill] {
        Self.makeLockQuickFills(
            showQuickLockToMyKey: settings.showP2PKButtonInDrawer,
            primaryPublicKey: P2PKKeyStore.shared.primaryP2PKPublicKey,
            hasClipboardStrings: UIPasteboard.general.hasStrings,
            readClipboard: { UIPasteboard.general.string }
        )
    }

    /// Builds lock-scanner quick-fill chips without reading clipboard text on
    /// scanner open. Checking `UIPasteboard.general.hasStrings` avoids triggering
    /// iOS's system paste permission sheet until the user explicitly taps Paste.
    static func makeLockQuickFills(
        showQuickLockToMyKey: Bool,
        primaryPublicKey: String?,
        hasClipboardStrings: Bool,
        readClipboard: @escaping () -> String?
    ) -> [ScannerWrapperView.ScannerQuickFill] {
        var fills: [ScannerWrapperView.ScannerQuickFill] = []
        // "Lock to my key" is opt-in via Settings → Locked Ecash → Quick lock to my key.
        if showQuickLockToMyKey, let myKey = primaryPublicKey {
            fills.append(.init(title: "Lock to my key", systemImage: "key.fill", value: myKey))
        }
        if hasClipboardStrings {
            fills.append(.init(title: "Paste key", systemImage: "doc.on.clipboard") {
                readClipboard()?.trimmingCharacters(in: .whitespacesAndNewlines)
            })
        }
        return fills
    }

    private func copyToken(_ token: String) {
        Clipboard.copy(token, confirmation: "Copied ecash token")
    }
}

// MARK: - Melt View

// MARK: - Unified destination-first Send

enum SendPaymentCopy {
    static let unsupportedCashuRequestUnit = String(
        localized: "Cashu Wallet can only pay sat-denominated Cashu Requests.",
        comment: "Warning shown when a Cashu payment request uses a unit the wallet cannot pay."
    )
}

/// A destination that needs an amount before it can be paid. Keeping this as
/// route data lets the compact destination sheet dismiss completely before the
/// large amount sheet appears, matching the native Send Ecash handoff.
enum SendAmountDestination: Equatable {
    case melt(request: String, mode: MeltMode, decoded: PaymentRequestDecodeResult)
    /// `fromScan` changes only the chrome (Android `LockedRail.Creq` parity):
    /// a request scanned from home names itself in the title and has no "To"
    /// row, since nobody typed a recipient to show or edit.
    case cashuRequest(CashuPaymentRequestSummary, fromScan: Bool = false)

    var rawInput: String {
        switch self {
        case .melt(let request, _, _): request
        case .cashuRequest(let summary, _): summary.encoded
        }
    }

    /// True when the destination itself fixes the amount (an amount-carrying
    /// invoice/offer or Cashu request). The routed payment sheet then opens
    /// straight on confirm, with no amount step behind it — its leading control
    /// is a close, not a back.
    var carriesAmount: Bool {
        switch self {
        case .melt(_, _, let decoded):
            switch decoded {
            case .bolt11(let amount, _), .bolt12(let amount, _): return amount != nil
            default: return false
            }
        case .cashuRequest(let summary, _):
            return summary.amount != nil
        }
    }
}

/// The single entry point for sending — one grounded screen modeled on the Family
/// wallet. The title "Send" and a pinned "To [recipient]" pill stay put; only the
/// area below transitions through steps: input → amount keypad → confirm(fee) →
/// sending → sent. A "Send to" field accepts a Lightning address, BOLT11 invoice,
/// BOLT12 offer, on-chain address, or Cashu request; detecting a valid destination
/// advances automatically (paste/scan/recent immediately, hand-typing after a short
/// settle). Every locked destination leaves the compact input via a native sheet
/// handoff: the routed payment sheet is a fixed `.large` modal (the Receive
/// convention — X to abandon, back arrow from confirm to amount), never a detent
/// that stretches in place. A pasted bearer *token* routes out to the
/// Receive-this claim screen.
struct UnifiedSendView: View {
    let onClose: () -> Void
    /// CTA out of the zero-balance empty state — opens the Receive chooser.
    let onReceive: () -> Void
    /// Start the NFC tap-to-pay session (dismisses this sheet first).
    let onContactless: () -> Void
    /// Swap the sheet content to the Create-Ecash flow.
    let onSendEcash: () -> Void
    /// Open the Nearby Bluetooth payment sheet.
    let onNearbyPay: () -> Void
    /// Opens Transfer toward the mint (by URL) that can pay this destination
    /// once funded, carrying the destination so Transfer can hand it back.
    private let onTransferToMint: ((String, SendAmountDestination) -> Void)?
    /// Closes the sheet on the History tab, where an unconfirmed payment resolves.
    private let onViewHistory: (() -> Void)?
    /// True for the routed payment sheet (`initialAmountDestination != nil`):
    /// a fixed `.large` modal wearing the Receive convention's chrome — X to
    /// abandon, back arrow from confirm when an amount step sits behind it.
    /// False for the compact input sheet, which hugs its content and only ever
    /// shows the input faces.
    private let routedPresentation: Bool

    @EnvironmentObject var walletManager: WalletManager
    @Environment(WalletMints.self) private var walletMints
    @Environment(WalletBalances.self) private var walletBalances
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @ObservedObject private var settings = SettingsManager.shared
    @ObservedObject private var priceService = PriceService.shared
    @State private var flow: SendFlow

    /// Whether the routed sheet has its X or back arrow. A failed Cashu Request
    /// and pending ecash keep the X, since neither is sure to offer Done.
    private var showsRoutedLeadingControl: Bool {
        guard let failure = flow.failure else { return statusPhase == nil }
        return failure.recovery != nil || flow.request != nil
    }

    /// Secondary line under an insufficient-balance notice: what's actually here.
    private var insufficientDetail: String? {
        guard let mint = flow.shortMint else { return nil }
        return "You have \(AmountFormatter.sats(mint.balance, useBitcoinSymbol: settings.useBitcoinSymbol)) in \(mint.name)."
    }

    /// The unified error surface for this flow. Insufficient-balance errors carry the
    /// live mint balance as a second line; the recovery action lives in the bottom
    /// CTA (see `meltConfirmBody`), never inside the notice.
    private func failureNotice(_ failure: SendFailure) -> some View {
        InlineNotice(
            message: failure.message.text,
            severity: failure.message.severity,
            detail: failure.showsMintAction ? insufficientDetail : nil
        )
    }

    // Scanner / mint picker / empty state
    @State private var showingScanner = false
    @State private var showingMintPicker = false
    @State private var addMintError: String?
    /// Pushed connect-a-mint step, when the wallet has no mints yet.
    @State private var connectMintRoute: ConnectMintRoute?

    /// Measured height of the compact input-step body (field + methods / empty
    /// states). Drives a content-fit detent so Scan/Ecash/Tap stay thumb-reachable
    /// instead of sitting at the bottom of a `.large` sheet.
    @State private var compactContentHeight: CGFloat = 0
    /// The pushed connect-a-mint step measures into its own store, not into
    /// `compactContentHeight`. Sharing one value cannot survive the pop back:
    /// `contentFitMeasured` only reports on *change*, and the input face settles
    /// back to the height it already had, so nothing fires to undo the pushed
    /// step's height and the sheet stays sized for the step just left.
    @State private var connectMintContentHeight: CGFloat = 0

    /// - Parameters:
    ///   - initialDestination: Pre-fills the destination field on open — used
    ///     when the Receive sheet hands a pasted/scanned *payable* (invoice,
    ///     address, Cashu Request) back to Send. Consumed once, then decoded
    ///     exactly like a paste.
    ///   - onOpenReceiveToken: A pasted bearer *token* is a receive: hand it to
    ///     the shell for the full-screen claim page — this sheet closes first,
    ///     so the claim page's X lands on the wallet, never back on this input.
    ///   - onRoutePayment: Every locked destination leaves the compact input
    ///     sheet and reopens in the dedicated large payment sheet (amount entry,
    ///     or straight to confirm when the destination carries its amount).
    ///     Avoids an in-place detent + keyboard race, and keeps the compact
    ///     sheet from stretching to `.large`.
    ///   - onEditDestination: Present only when this instance started as the
    ///     routed amount sheet.
    init(
        walletManager: WalletManager,
        initialDestination: String? = nil,
        initialAmountDestination: SendAmountDestination? = nil,
        autoAdvanceInitialDestination: Bool = true,
        onClose: @escaping () -> Void,
        onReceive: @escaping () -> Void,
        onContactless: @escaping () -> Void,
        onOpenReceiveToken: @escaping (String) -> Void,
        onSendEcash: @escaping () -> Void,
        onNearbyPay: @escaping () -> Void = {},
        onRoutePayment: @escaping (SendAmountDestination, CashuRequestRouteExplanation?) -> Void,
        onEditDestination: (() -> Void)? = nil,
        onTransferToMint: ((String, SendAmountDestination) -> Void)? = nil,
        onViewHistory: (() -> Void)? = nil,
        initialRouteExplanation: CashuRequestRouteExplanation? = nil
    ) {
        self.onClose = onClose
        self.onReceive = onReceive
        self.onContactless = onContactless
        self.onSendEcash = onSendEcash
        self.onNearbyPay = onNearbyPay
        self.onTransferToMint = onTransferToMint
        self.onViewHistory = onViewHistory

        routedPresentation = initialAmountDestination != nil
        _flow = State(initialValue: SendFlow(
            wallet: walletManager,
            initialDestination: initialDestination,
            initialAmountDestination: initialAmountDestination,
            autoAdvancesInitialDestination: autoAdvanceInitialDestination,
            initialRouteExplanation: initialRouteExplanation,
            routePayment: onRoutePayment,
            openReceiveToken: onOpenReceiveToken,
            editDestination: onEditDestination ?? {}
        ))
    }

    /// Whichever step currently owns the sheet's height — each hugs its own
    /// content, and the resize rides the swap. See `SharedAxis`.
    private var sheetContentHeight: CGFloat {
        connectMintRoute == nil ? compactContentHeight : connectMintContentHeight
    }

    /// The detent owner must change with both the main flow and the nested
    /// connect-mint flow. Keying only on `connectMintRoute` left input → amount
    /// as an uncoordinated height change on physical devices.
    private enum SheetSizingStep: Hashable {
        case send(SendFlow.Face)
        case connectMint(ConnectMintRoute)
    }

    private var sheetSizingStep: SheetSizingStep {
        if let connectMintRoute { return .connectMint(connectMintRoute) }
        return .send(flow.face)
    }

    // MARK: Body

    /// Input step (with balance, or empty states) hugs content. Amount / confirm /
    /// status expand to `.large` so the keypad and pay scaffold have room.
    private var prefersCompactSheet: Bool {
        // The pushed URL step rides the input face's height; only discovery
        // needs the full sheet.
        flow.step == .input && connectMintRoute != .discover
    }

    var body: some View {
        NavigationStack {
            VStack(spacing: 0) {
                // The pinned "To" row is shared by the amount AND confirm steps,
                // rendered once up here so the recipient is the swap's fixed
                // anchor: it never travels, fades, or double-renders while the
                // content below it changes. (It used to be re-rendered inside
                // confirm's header, which read as the row escaping upward and
                // reappearing lower down.)
                if let locked = flow.locked, !isScannedCreq, flow.step == .amount || flow.step == .confirm, !flow.isQuotePending {
                    toRow(locked)
                        .padding(.horizontal)
                        .padding(.top, 8)
                        // A plain fade, matching the status faces' own opacity
                        // swap. The row only ever enters/leaves against the
                        // full-screen status (pay → processing, retry → back),
                        // and a move-up exit read as the recipient escaping the
                        // screen while everything else cross-faded in place.
                        // It stops taking touches as Pay fades it out, so it
                        // cannot reopen the recipient under a payment.
                        .transition(AnyTransition.opacity.combined(with: .leavesInert))
                }

                Group {
                    if let recovery = flow.recovery {
                        PendingSendRecoveryView(recovery: recovery, onDone: {
                            // Blocked before paying: back to the confirm step
                            // with the destination and amount kept.
                            if recovery.preventedNewSend {
                                flow.returnToReview()
                            } else {
                                onClose()
                            }
                        }, onWorkingChanged: { flow.recoveryIsWorking($0) })
                    } else if let statusPhase = statusPhase ?? (flow.isQuotePending ? .processing : nil) {
                        // Single branch keeps the status screen's identity stable across
                        // processing → sent → failed, so PaymentStatusView owns the morph.
                        // It and the amount/confirm faces fade through each other:
                        // crossed, "Processing…" sat over the amount as the quote
                        // landed and again as Pay was tapped.
                        statusView(statusPhase)
                            .transition(SharedAxis.fadeThrough)
                    } else if let connectMintRoute {
                        // Swapped in place rather than pushed: the sheet resizes
                        // with the step, and a push lays the arriving page out at
                        // the departing page's height. See `SharedAxis`.
                        connectMintDestination(
                            connectMintRoute,
                            onAdded: { self.connectMintRoute = nil },
                            onHeightChange: { connectMintContentHeight = $0 }
                        )
                        .transition(SharedAxis.transition(forward: true, reduceMotion: reduceMotion))
                    } else {
                        switch flow.step {
                        case .input:
                            // The method rows stop taking touches as a pasted
                            // or scanned destination moves the flow on.
                            inputContent
                                .transition(AnyTransition.opacity.combined(with: .leavesInert))
                        case .amount:
                            if let block = flow.amountlessBlock {
                                amountlessBlockedStep(block)
                                    .transition(SharedAxis.fadeThrough)
                            } else {
                                amountStep
                                    .transition(SharedAxis.fadeThrough)
                            }
                        case .confirm: confirmStep.transition(SharedAxis.fadeThrough)
                        case .sending, .sent, .failed: EmptyView()
                        }
                    }
                }
                .frame(maxWidth: .infinity, alignment: .top)
                // Compact input sizes intrinsically so the detent can hug it; later
                // steps fill the large sheet.
                .frame(maxHeight: prefersCompactSheet ? nil : .infinity, alignment: .top)
            }
            .frame(maxWidth: .infinity, alignment: .top)
            .frame(maxHeight: prefersCompactSheet ? nil : .infinity, alignment: .top)
            .animation(CashuMotion.reflow, value: flow.step)
            .animation(CashuMotion.reflow, value: flow.locked != nil)
            .animation(CashuMotion.reflow, value: flow.amountlessBlock)
            .navigationTitle(connectMintRoute?.navigationTitle ?? (isScannedCreq ? "Pay Cashu Request" : "Send"))
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                if connectMintRoute != nil {
                    ToolbarItem(placement: .topBarLeading) {
                        ConnectMintBackButton {
                            withAnimation(SharedAxis.animation(reduceMotion: reduceMotion)) {
                                connectMintRoute = nil
                            }
                        }
                    }
                } else if routedPresentation, showsRoutedLeadingControl {
                    // Receive-modal chrome: X abandons to the wallet; confirm
                    // reached from the amount step gets a back arrow instead.
                    // The status faces drop the leading control — Done owns
                    // dismissal there, and a swipe stays disabled mid-melt.
                    ToolbarItem(placement: .topBarLeading) {
                        if flow.step == .confirm && flow.canChangeAmount {
                            ConnectMintBackButton { flow.back() }
                        } else {
                            // Takes Back's spot as the amount returns; a
                            // double tap on Back must not close the payment.
                            SheetCloseButton(action: onClose)
                                .disabled(flow.isWorking)
                                .settlesBeforeTaps()
                        }
                    }
                }
            }
            .sheet(isPresented: $showingScanner) {
                ScannerWrapperView(onScanned: { flow.scan($0) })
                    .wallet(walletManager)
                    .canvasSheetBackground()
            }
            .sheet(isPresented: $showingMintPicker) { mintPickerSheet }
            .sheet(item: Binding(get: { flow.topUp }, set: { if $0 == nil { flow.closeTopUp() } })) { context in
                CashuTopUpInvoiceSheet(context: context, flow: flow)
                .wallet(walletManager)
                .flatBottomSheetSurface()
            }
            .task(id: flow.awaitedQuoteID) { await flow.followSettlement() }
            .onChange(of: flow.destination) { flow.destinationChanged() }
            .onChange(of: flow.mint?.id) { flow.mintChanged() }
            .onChange(of: flow.requestAmount) { flow.repriceRequest() }
            // A mint that was still settling can now pay: its fee has no
            // estimate yet, since the mint could not cover the amount before.
            .onChange(of: flow.needsAcquire) { flow.repriceRequest() }
            .keepsAmountEntry($flow.typedAmount, as: flow.amount)
            .onChange(of: flow.amount.primary) { flow.displayChanged() }
            .onAppear { flow.start() }
            .onDisappear { flow.stopPreparing() }
        }
        .onSheetClosingChange { flow.sheetClosing($0) }
        // Own the sheet chrome so the detent can follow the step: compact for
        // input, `.large` + flat canvas for amount/confirm/status.
        // Keyed on the actual visible face so compact → amount/confirm and the
        // connect-mint steps resize in the same motion as their content swap.
        .contentFitDetent(
            sheetContentHeight,
            enabled: prefersCompactSheet,
            step: sheetSizingStep,
            stepResize: SharedAxis.duration
        )
        // The routed payment sheet wears the Receive convention: the X is the
        // dismiss affordance, so no grabber competes with it.
        .presentationDragIndicator(routedPresentation ? .hidden : .visible)
        // A stray swipe must not tear down the flow while the melt is executing,
        // or while pending ecash is being checked or reclaimed.
        .interactiveDismissDisabled(flow.isPaying)
        .walletSheetSurface(fillsScreen: !prefersCompactSheet)
    }

    // MARK: Input step

    @ViewBuilder
    private var inputContent: some View {
        if walletMints.all.isEmpty {
            noMintsState
        } else if !walletBalances.hasAny {
            noBalanceState
        } else {
            inputForm
        }
    }

    private var inputForm: some View {
        VStack(alignment: .leading, spacing: 0) {
            destinationField
                .padding(.horizontal)
                .padding(.top, 12)

            if let inputHint = flow.inputHint {
                InlineNotice(message: inputHint, severity: .caution)
                    .padding(.horizontal, 20)
                    .padding(.top, 10)
            }

            sendMethodList
                .padding(.horizontal)
                .padding(.top, 24)
        }
        .padding(.bottom, 24)
        .contentFitMeasured { compactContentHeight = $0 }
        .scrollDismissesKeyboard(.interactively)
    }

    // MARK: Send-method actions

    private var sendMethodList: some View {
        let tapAvailable = NFCNDEFReaderSession.readingAvailable
        let nearbyAvailable = BitchatPaymentCoordinator.shared.hasBleHardware

        return VStack(spacing: 12) {
            MethodActionRow(
                icon: "qrcode.viewfinder",
                title: "Scan",
                subtitle: "Scan an invoice, address, or request",
                accessibilityLabel: "Scan. Scan QR code",
                action: openScanner
            )

            MethodActionRow(
                icon: "banknote",
                title: "Ecash",
                subtitle: "Create ecash to share",
                accessibilityLabel: "Ecash. Create ecash"
            ) {
                HapticFeedback.selection()
                onSendEcash()
            }

            MethodActionRow(
                icon: NearbyIcon.systemName,
                title: NearbyCopy.methodTitle,
                subtitle: NearbyCopy.methodSubtitle,
                accessibilityLabel: NearbyCopy.methodAccessibility,
                accessibilityIdentifier: "cashu.send.nearby",
                enabled: nearbyAvailable,
                status: nearbyAvailable ? nil : NearbyCopy.methodUnavailable
            ) {
                HapticFeedback.selection()
                onNearbyPay()
            }

            MethodActionRow(
                icon: "wave.3.right",
                title: "Tap",
                subtitle: "Pay contactlessly with NFC",
                accessibilityLabel: "Tap. Contactless, tap to pay nearby",
                enabled: tapAvailable,
                status: tapAvailable ? nil : "Unavailable"
            ) {
                HapticFeedback.selection()
                onContactless()
            }
        }
    }

    private var destinationField: some View {
        HStack(alignment: .top, spacing: 12) {
            TextField("Address, invoice, or Cashu Request", text: $flow.destination, axis: .vertical)
                .font(.body)
                .lineLimit(1...4)
                .textInputAutocapitalization(.never)
                .autocorrectionDisabled()
                // Everything this field takes is plain ASCII, so the keyboard
                // opens on Latin letters whatever the language keyboard in use.
                .keyboardType(.asciiCapable)
                .returnClosesKeyboard($flow.destination)

            if flow.destination.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                if UIPasteboard.general.hasStrings {
                    // Shown only while the clipboard holds text. Paste and
                    // Clear trade places in one spot, so each waits out the
                    // swap before it takes a tap.
                    PasteTextLink(onPaste: { flow.paste($0) })
                        .settlesBeforeTaps()
                }
            } else {
                Button {
                    HapticFeedback.selection()
                    flow.destination = ""
                } label: {
                    // Padding expands the hit area; the negative outer padding
                    // cancels the layout growth so the field row keeps its height.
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

    // MARK: Pinned "To" row

    /// The recipient stays pinned above the step swap and remains tappable
    /// to change the destination.
    private func toRow(_ locked: SendAmountDestination) -> some View {
        Button(action: { flow.editRecipient() }) {
            HStack(alignment: .firstTextBaseline, spacing: FlowRowMetrics.gap) {
                Text("To")
                    .cashuText(.textLink)
                    .foregroundStyle(.secondary)
                Text(recipientValue(locked))
                    // Keeps a long Lightning address on one line. Inside
                    // `cashuText`: a role applies its own line limit next to the
                    // text, which would win over one added after it.
                    .lineLimit(1)
                    .truncationMode(.middle)
                    .cashuText(.body)
                    .fontWeight(.medium)
                Spacer(minLength: 0)
            }
            .padding(.vertical, FlowRowMetrics.verticalPadding)
            .frame(minHeight: FlowRowMetrics.minHeight)
            .frame(maxWidth: .infinity, alignment: .leading)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .disabled(statusPhase != nil)
        .accessibilityLabel("Recipient \(recipientValue(locked))")
        .accessibilityHint("Double-tap to change the recipient")
    }

    /// The source mint accompanies the amount, matching Receive amount entry.
    @ViewBuilder
    private func confirmMintSelector(mint: MintInfo?) -> some View {
        if let mint {
            AmountEntryMintSelector(
                direction: .source,
                mint: mint,
                onChooseMint: flow.canChangeMint ? {
                    HapticFeedback.selection()
                    showingMintPicker = true
                } : nil
            )
            .padding(.horizontal)
        }
    }

    /// The recipient as a fixed 8…6 cut, or a Lightning address whole (Android
    /// parity).
    private func recipientValue(_ locked: SendAmountDestination) -> String {
        switch locked {
        case .melt(let request, _, let decoded):
            return PaymentRequestDecoder.displayRequest(request, result: decoded)
        case .cashuRequest(let summary, _):
            // Mirror the Lightning row: show the opaque request string, truncated. The
            // memo still surfaces in the confirm's dedicated Memo detail row.
            return PaymentRequestDecoder.middleTruncated(summary.encoded)
        }
    }

    // MARK: Amount step

    private var amountStep: some View {
        GeometryReader { proxy in
            ScrollView {
                VStack(spacing: 0) {
                    Spacer(minLength: 0)

                    // A note takes the conversion line under the amount.
                    CurrencyAmountDisplay(
                        entry: flow.amount,
                        primary: $settings.amountDisplayPrimary,
                        isDimmed: flow.amountExceedsBalance,
                        note: amountStepNote,
                        holdsNoteLine: true
                    )
                    .animation(reduceMotion ? CashuMotion.crossFade : CashuMotion.flip, value: amountStepNote)

                    Spacer(minLength: 0)

                    if let creq = flow.request, creq.isSatUnit {
                        creqAmountEntryRows(creq)
                            .padding(.horizontal, NumberPadMetrics.gutter)
                            .padding(.bottom, 8)
                    }

                    // Keep the source selector in the same pre-keypad slot as Receive.
                    if let mint = flow.mint, !flow.isRequestUnitUnsupported {
                        amountMintRow(mint)
                            // Aligned to the number pad below, not the CTA.
                            .padding(.horizontal, NumberPadMetrics.gutter)
                            .padding(.bottom, 8)
                    }

                    NumberPadAmountInput(entry: Binding(get: { flow.amount }, set: { flow.type($0) }))
                        .padding(.horizontal, NumberPadMetrics.gutter)

                    Button(action: { flow.continueToReview() }) {
                        Text("Continue")
                    }
                    // Quiet tonal fill, matching Android's gray keypad CTA —
                    // the white ink stays reserved for the pay-confirm commit.
                    .flatSheetSecondaryButton()
                    .disabled(
                        flow.amountSats == 0 || flow.amountExceedsBalance
                            || flow.isFindingMax || flow.isRequestUnitUnsupported
                    )
                    // Confirm's Pay and Change Amount take this spot, so
                    // each arriving button waits out the swap.
                    .settlesBeforeTaps()
                    .padding(.horizontal)
                    .padding(.top, 12)
                    .padding(.bottom, 16)
                }
                // The large detent gets the anchored layout. While the sheet is
                // still growing from its compact input detent, the intrinsic
                // content scrolls instead of being compressed into an overlap.
                .frame(minHeight: proxy.size.height)
            }
            .scrollBounceBehavior(.basedOnSize)
            .scrollIndicators(.hidden)
        }
    }

    private func amountMintRow(_ mint: MintInfo) -> some View {
        let isMelt = flow.request == nil
        return AmountEntryMintSelector(
            direction: .source,
            mint: mint,
            balanceText: AmountFormatter.sats(mint.balance, useBitcoinSymbol: settings.useBitcoinSymbol),
            // Gated on a spendable balance, matching Send Ecash — this row
            // offered a Max on an empty mint that filled in zero.
            onUseMax: mint.balance > 0 ? { flow.useMax() } : nil,
            isFindingMax: flow.isFindingMax,
            maxHint: isMelt
                ? "Fill the amount with the most this mint can pay after the network fee"
                : AmountEntryMintSelector.grossMaxHint,
            onChooseMint: flow.canChangeMint ? {
                HapticFeedback.selection()
                showingMintPicker = true
            } : nil
        )
    }

    private var amountStepNote: AmountNote? {
        if flow.isRequestUnitUnsupported {
            return AmountNote(text: SendPaymentCopy.unsupportedCashuRequestUnit, severity: .caution)
        }
        if flow.amountExceedsBalance {
            // The mint row states the available balance, so repeating it
            // here would add visual noise.
            return AmountNote(text: "Insufficient balance", severity: .caution)
        }
        return flow.maxNotice
    }

    // MARK: Can't-pay step

    /// Confirm's shortfall face in the amount step's place, with the Transfer
    /// that funds a mint able to pay, when one can.
    private func amountlessBlockedStep(_ block: AmountlessMeltBlock) -> some View {
        VStack(spacing: 0) {
            PayFlowScaffold {
                ConfirmCautionFace(
                    message: AmountlessMeltBlock.headline,
                    detail: block.detail(zero: AmountFormatter.sats(0, useBitcoinSymbol: settings.useBitcoinSymbol))
                )
            } details: {
                EmptyView()
            } footer: {
                EmptyView()
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)

            if let title = block.transferActionTitle,
               case .capableMintsEmpty(_, let mintURL?) = block,
               let locked = flow.locked, let onTransferToMint {
                // Quiet tonal, like confirm's Choose Another Mint.
                Button {
                    HapticFeedback.selection()
                    onTransferToMint(mintURL, locked)
                } label: {
                    Text(title)
                }
                .flatSheetSecondaryButton()
                .accessibilityIdentifier("cashu.send.amountless.transfer")
                .padding(.horizontal)
                .padding(.bottom, 16)
            }
        }
    }

    // MARK: Confirm step

    @ViewBuilder
    private var confirmStep: some View {
        switch flow.locked {
        case .melt:
            meltConfirmBody
        case .cashuRequest(let summary, _):
            creqConfirmBody(summary)
        case nil:
            EmptyView()
        }
    }

    /// Melt confirm. The quote lifecycle owns the hero slot with the status
    /// screens' anatomy, so every wait and failure in the pay flow reads the
    /// same: a lone centered spinner while the quote is in flight (no skeleton
    /// rows), a centered glyph + message when the preflight fails (no corner
    /// notice), and the amount over its fee/total rows once the quote lands.
    private var meltConfirmBody: some View {
        let meltQuote = flow.meltQuote
        let failure = flow.reviewFailure
        let displayAmount = meltQuote?.amount ?? flow.knownMeltAmount ?? 0
        let payButtonTitle = "Pay \(AmountFormatter.sats(displayAmount, useBitcoinSymbol: settings.useBitcoinSymbol))"
        // VoiceOver reads the unit as a word, never a bare ₿.
        let payButtonSpoken = "Pay \(AmountFormatter.satsParts(displayAmount, useBitcoinSymbol: settings.useBitcoinSymbol).spoken)"
        let canPay = meltQuote.map { flow.hasSufficientBalance(for: $0) } ?? false
        let quotePending = meltQuote == nil && failure == nil
        // A quote that landed but exceeds the mint's balance is the same user
        // situation as a mint refusing the quote for balance — both wear the
        // one centered caution face, never an inline banner on one platform
        // and a face on the other.
        let shortQuote = meltQuote.flatMap { flow.hasSufficientBalance(for: $0) ? nil : $0 }
        // Both shortfall shapes — the mint refusing the quote for balance, and
        // a landed quote the balance can't cover — share one recovery CTA.
        let shortfall = shortQuote != nil
            || (meltQuote == nil && failure?.showsMintAction == true)
        return VStack(spacing: 0) {
            PayFlowScaffold {
                VStack(spacing: 8) {
                    if let quote = shortQuote {
                        ConfirmCautionFace(
                            message: "Not enough balance.",
                            detail: flow.heldMint(of: quote).map { mint in
                                "This mint holds \(AmountFormatter.sats(mint.balance, useBitcoinSymbol: settings.useBitcoinSymbol)); the payment reserves up to \(AmountFormatter.sats(quote.totalAmount, useBitcoinSymbol: settings.useBitcoinSymbol))."
                            }
                        )
                        .transition(.opacity)
                    } else if let quote = meltQuote {
                        CurrencyAmountDisplay(amount: quote.amount, primary: $settings.amountDisplayPrimary)
                            .transition(.opacity)
                    } else if let failure {
                        ConfirmCautionFace(
                            message: failure.message.text,
                            detail: failure.showsMintAction ? insufficientDetail : nil
                        )
                        .transition(.opacity)
                    } else {
                        SpinnerRing()
                            .transition(.opacity)
                    }
                    if !quotePending {
                        confirmMintSelector(mint: meltQuote.flatMap { flow.heldMint(of: $0) } ?? flow.meltMint)
                    }
                }
            } details: {
                if let quote = meltQuote, shortQuote == nil {
                    VStack(spacing: 0) {
                        meltConfirmRows(quote)

                        // Post-payment-failure context (Try Again returns here with
                        // the quote intact) — the hero stays the amount, so the
                        // message rides inline under the rows.
                        DetailNotes {
                            if let failure {
                                failureNotice(failure)
                            }
                        }
                    }
                    .padding(.horizontal)
                }
            } footer: {
                EmptyView()
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)

            Group {
                if quotePending {
                    // Reserve the CTA footprint while the hero spinner owns the
                    // wait (PaymentStatusView.processing parity) — no second
                    // spinner in the button.
                    Button(action: {}) { Text(verbatim: " ") }
                        .flatSheetSecondaryButton()
                        .disabled(true)
                        .opacity(0)
                        .accessibilityHidden(true)
                } else if shortfall {
                    // A balance shortfall can never be fixed by re-fetching
                    // the same quote. Offer the recovery that actually works:
                    if flow.canChangeAmount {
                        // re-enter an amount that leaves room for the fee…
                        Button(action: { flow.back() }) { Text("Change Amount") }
                            .flatSheetSecondaryButton()
                            .settlesBeforeTaps()
                    } else if flow.meltMints.count > 1 {
                        // …or, when the invoice fixes the amount, a mint that
                        // can cover it (picking re-fetches the quote).
                        Button(action: {
                            HapticFeedback.selection()
                            showingMintPicker = true
                        }) { Text("Choose Another Mint") }
                            .flatSheetSecondaryButton()
                    } else {
                        // Nothing actionable — the X closes; the ask stays
                        // visible on the disabled commit.
                        Button(action: { flow.pay() }) { Text(payButtonTitle) }
                            .flatSheetSecondaryButton()
                            .accessibilityLabel(payButtonSpoken)
                            .disabled(true)
                    }
                } else if meltQuote == nil {
                    // Quiet secondary, kept only for transient failures
                    // (network, mint down) where retrying can actually work.
                    Button(action: { flow.retryQuote() }) { Text("Retry Quote") }
                        .flatSheetSecondaryButton()
                } else {
                    // Quiet tonal, like the Cashu request's Pay and Transfer's
                    // commit; Android's neutral fill is the same.
                    Button(action: { flow.pay() }) { Text(payButtonTitle) }
                        .flatSheetSecondaryButton()
                        .accessibilityLabel(payButtonSpoken)
                        .disabled(flow.isWorking || !canPay)
                        .settlesBeforeTaps()
                }
            }
            .padding(.horizontal)
            .padding(.bottom, 16)
        }
        .animation(CashuMotion.reflow, value: meltQuote != nil)
        .animation(CashuMotion.reflow, value: failure != nil)
    }

    /// Read-only summary rows: the network fee and the total that leaves the
    /// balance — equal-weight details beneath the amount. The address is not
    /// repeated here: the pinned To row above already shows it. Rendered only
    /// once the quote has landed; the in-flight state is the hero spinner,
    /// never skeleton rows. A quote's fee is a bound, so its row always shows;
    /// only a fee known to be zero leaves it out.
    private func meltConfirmRows(_ quote: MeltQuoteInfo) -> some View {
        let summary = MeltPaymentSummary(quote: quote)
        return DetailRowGroup {
            if let explanation = flow.activeRouteExplanation {
                CashuRequestRouteExplanationRow(explanation: explanation)
            }
            if !summary.isFree {
                PaymentDetailTextRow(
                    label: "Network fee",
                    value: summary.feeText { AmountFormatter.sats($0, useBitcoinSymbol: settings.useBitcoinSymbol) }
                )
            }
            PaymentDetailTextRow(
                label: summary.totalLabel,
                value: summary.totalText { AmountFormatter.sats($0, useBitcoinSymbol: settings.useBitcoinSymbol) }
            )
        }
        .padding(.top, 16)
    }

    /// Shared mint detail row (used by both the melt and Cashu-request confirms):
    /// a "From"/"Mint" label, the mint's name, and a chevron when the mint can be
    /// switched. Tapping a switchable row opens the mint picker. No avatar: the
    /// name says which mint, as on every other detail row (and on Android).
    @ViewBuilder
    private func mintDetailRow(label: String, mint: MintInfo, switchable: Bool) -> some View {
        let content = PaymentDetailPair(label: label) {
            Text(mint.name)
                .fontWeight(.regular)
                .foregroundStyle(.primary)
                .truncationMode(.middle)
            if switchable {
                Image(systemName: "chevron.down")
                    .font(.caption.weight(.semibold))
                    .foregroundStyle(.secondary)
            }
        }
        .paymentDetailRow(isInteractive: switchable)

        if switchable {
            Button(action: {
                HapticFeedback.selection()
                showingMintPicker = true
            }) {
                content.contentShape(Rectangle())
            }
            .buttonStyle(.detailRow)
            .accessibilityLabel("Pay from \(mint.name)")
            .accessibilityHint("Double-tap to choose a different mint")
        } else {
            content
                .accessibilityElement(children: .combine)
                .accessibilityLabel("\(label): \(mint.name)")
        }
    }

    // MARK: Sending / sent / failed — shared full-screen status

    /// Maps the three terminal steps onto the shared status screen's phase; nil for
    /// the input/amount/confirm steps.
    private var statusPhase: PaymentStatusView.Phase? {
        switch flow.step {
        case .sending: return .processing
        case .sent:    return .success
        case .failed(let failure):
            return .failure(
                message: failure.message.text,
                isCaution: failure.message.severity == .caution,
                isTerminal: flow.isTerminal(failure)
            )
        case .input, .amount, .confirm: return nil
        }
    }

    /// Full-screen processing → success → failure status, preserving the payment
    /// facts as rows. Branches on the locked destination (melt vs Cashu request).
    private func statusView(_ phase: PaymentStatusView.Phase) -> some View {
        var rows: [PaymentStatusView.DetailRow] = []
        let settlementPending = flow.meltResult?.settlement == .pending
        switch flow.locked {
        case .melt(let request, _, let decoded):
            if let quote = flow.meltQuote {
                let summary = MeltPaymentSummary(quote: quote, result: flow.meltResult)
                // Status rows run Method → To → Amount →
                // fee → total → Mint) so both Lightning/on-chain pay screens read alike and the
                // rows stay stable through processing.
                rows.append(.init(label: "Method", value: flow.meltPaymentMethod.displayName))
                if quote.paymentMethod == .onchain {
                    // The fixed 8…6 cut, as on the review before it.
                    rows.append(.init(label: "To", value: PaymentRequestDecoder.displayRequest(request, result: decoded)))
                }
                rows.append(.init(
                    label: "Amount",
                    isAmount: true,
                    value: AmountFormatter.sats(summary.amount, useBitcoinSymbol: settings.useBitcoinSymbol)
                ))
                if let explanation = flow.activeRouteExplanation {
                    rows.append(.init(
                        label: "Route",
                        value: explanation.localizedValue
                    ))
                }
                // A payment that cost nothing has no fee row.
                if !summary.isFree {
                    rows.append(.init(
                        label: "Network fee",
                        value: summary.feeText { AmountFormatter.sats($0, useBitcoinSymbol: settings.useBitcoinSymbol) }
                    ))
                }
                rows.append(.init(
                    label: summary.totalLabel,
                    value: summary.totalText { AmountFormatter.sats($0, useBitcoinSymbol: settings.useBitcoinSymbol) }
                ))
                if let mint = flow.heldMint(of: quote) ?? flow.meltMint {
                    rows.append(.init(label: "Mint", value: mint.name))
                }
            }
        case .cashuRequest(let creq, _):
            // Fixed slot order so a late-resolving
            // value (the mint in the acquire path) fills its reserved slot in place
            // instead of inserting mid-list and shoving the rows below down. A
            // payment that cost nothing has no Fees row.
            let amount = flow.receipt.topUp?.amount ?? flow.receipt.amount
            rows.append(.init(
                label: "Amount",
                isAmount: true,
                value: amount.map {
                    AmountFormatter.sats($0, useBitcoinSymbol: settings.useBitcoinSymbol)
                } ?? "",
                isPending: amount == nil
            ))
            rows.append(creqStatusMintRow)
            if let explanation = flow.activeRouteExplanation {
                rows.append(.init(
                    label: "Route",
                    value: explanation.localizedValue
                ))
            }
            if let feeRow = creqStatusFeeRow {
                rows.append(feeRow)
            }
            if let memo = creq.description?.trimmingCharacters(in: .whitespacesAndNewlines), !memo.isEmpty {
                rows.append(.init(label: "Memo", value: memo))
            }
        case nil:
            break
        }
        return PaymentStatusView(
            details: rows,
            phase: phase,
            // An async-accepted (NUT-05) melt — typical for on-chain — isn't settled
            // yet: the mint took the payment and pays out in the background.
            successTitle: settlementPending ? "Payment Processing" : "Payment Sent",
            settlementPending: settlementPending,
            awaitingMint: flow.failure?.message.awaitsMintConfirmation == true,
            fundsReturned: flow.failure?.message.fundsReturned == true,
            onViewHistory: onViewHistory,
            onDone: onClose,
            onRetry: { flow.retryPayment() }
        )
    }

    // MARK: Mint picker (branches on the locked destination)

    @ViewBuilder
    private var mintPickerSheet: some View {
        switch flow.locked {
        case .melt:
            MintSelectorSheet(
                selectedMint: .constant(flow.selectedMint),
                paymentMethod: flow.meltPaymentMethod,
                amountlessBolt11: flow.meltIsAmountlessBolt11,
                minimumAmount: flow.meltMinimumAmount,
                onSelect: { flow.selectMint($0) }
            )
            .wallet(walletManager)
        case .cashuRequest:
            MintSelectorSheet(
                selectedMint: .constant(flow.selectedMint),
                mints: flow.requestMints,
                minimumAmount: flow.requestAmount,
                onSelect: { flow.selectMint($0) }
            )
            .wallet(walletManager)
        case nil:
            EmptyView()
        }
    }

    // MARK: Cashu-request confirm

    /// A request scanned from home (`SendAmountDestination.cashuRequest`).
    private var isScannedCreq: Bool {
        if case .cashuRequest(_, fromScan: true) = flow.locked { return true }
        return false
    }

    private func creqConfirmBody(_ creq: CashuPaymentRequestSummary) -> some View {
        // Shared Pay-flow scaffold so the request facts sit at the same Y as the
        // processing / success screens.
        PayFlowScaffold {
            VStack(spacing: 8) {
                if creq.isSatUnit {
                    CurrencyAmountDisplay(
                        amount: flow.requestAmount ?? 0,
                        primary: $settings.amountDisplayPrimary
                    )
                    confirmMintSelector(mint: creqTopMint(creq))
                } else {
                    creqForeignAmount(creq)
                }
            }
        } details: {
            VStack(spacing: 0) {
                creqRequestDetails(creq)

                DetailNotes {
                    if !creq.isSatUnit {
                        InlineNotice(
                            message: SendPaymentCopy.unsupportedCashuRequestUnit,
                            severity: .caution
                        )
                    }

                    if let failure = flow.reviewFailure {
                        failureNotice(failure)
                    }
                }
            }
            .padding(.horizontal)
            // A fee that turns out to be zero closes its row, and the notes
            // under the box move with it.
            .animation(reduceMotion ? CashuMotion.reducedFade : CashuMotion.reflow, value: creqShowsFeesRow)
        } footer: {
            Button(action: { flow.pay() }) {
                Text(creqPayButtonTitle)
            }
            .flatSheetSecondaryButton()
            .disabled(!flow.canPayRequest)
            // Pay sits where Continue and Try Again were: the second tap of a
            // double tap must not pay.
            .settlesBeforeTaps()
            .padding(.horizontal)
            .padding(.bottom, 16)
            .sheet(isPresented: Binding(
                get: { flow.isChoosingTargetMint },
                set: { if !$0 { flow.closeTargetMints() } }
            )) {
                AddMintToPaySheet(mints: flow.request?.mints ?? []) { flow.payThrough($0) }
                .wallet(walletManager)
            }
        }
    }

    /// The amount in the request's own unit, never read out as sats.
    private func creqForeignAmount(_ creq: CashuPaymentRequestSummary) -> some View {
        VStack(spacing: 6) {
            if let amount = creq.amount {
                Text(AmountFormatter.grouped(amount))
                    .cashuAmount(.amountHero, value: Double(amount))
            }
            if let unit = creq.unit {
                Text(unit)
                    .font(.headline)
                    .foregroundStyle(.secondary)
            }
        }
        .accessibilityElement(children: .combine)
    }

    private func extractMintHost(_ url: String) -> String { URL(string: url)?.host ?? url }

    private var creqPayButtonTitle: String {
        guard flow.needsAcquire else { return "Pay" }
        if flow.acquireAddsNewMint {
            if flow.mustChooseTargetMint { return "Add a mint & pay" }
            return flow.acquireTargetName.map { "Add \($0) & pay" } ?? "Add mint & pay"
        }
        return flow.acquireTargetName.map { "Fund \($0) & pay" } ?? "Fund mint & pay"
    }

    /// The paying mint as a status detail row, always present so its slot is reserved:
    /// the held mint's name; in the acquire path the target host; a spinner only if
    /// neither is known yet.
    private var creqStatusMintRow: PaymentStatusView.DetailRow {
        if let topUp = flow.receipt.topUp {
            return .init(label: "Mint", value: topUp.mintName(in: walletMints.all))
        }
        if let mint = flow.receipt.payingMint ?? flow.requestMint {
            return .init(label: "Mint", value: mint.name)
        }
        if let host = flow.acquireTargetName {
            return .init(label: "Mint", value: host)
        }
        return .init(label: "Mint", value: "", isPending: true)
    }

    /// The swap fee as a status detail row. Nil once the payment is known to
    /// cost nothing; a spinner while the estimate is still being worked out, so
    /// an unknown fee never reads as no fee. A payment that funded its mint first
    /// shows that transfer's fee once it is known, with a spinner while the
    /// transfer runs, since a Lightning transfer nearly always costs something;
    /// an external top-up was paid from another wallet, whose fee this wallet
    /// never sees.
    private var creqStatusFeeRow: PaymentStatusView.DetailRow? {
        if flow.receipt.topUp != nil {
            return .init(label: "Fees", value: "Unavailable")
        }
        if let fundingFee = flow.receipt.fundingFee {
            if fundingFee.isFree { return nil }
            guard let text = fundingFee.text(format: {
                AmountFormatter.sats($0, useBitcoinSymbol: settings.useBitcoinSymbol)
            }) else {
                return .init(label: "Fees", value: "", isPending: true)
            }
            return .init(label: "Fees", value: text)
        }
        switch flow.feeEstimate {
        case .loading:
            return .init(label: "Fees", value: "", isPending: true)
        case .noFee:
            return nil
        case .amount(_, let fee):
            return .init(
                label: "Fees",
                value: AmountFormatter.sats(fee, useBitcoinSymbol: settings.useBitcoinSymbol)
            )
        case .unrequested:
            return .init(label: "Fees", value: "—")
        case .unavailable:
            return .init(label: "Fees", value: "Unavailable")
        }
    }

    // creq mint-identity header + detail rows

    private enum CreqMintPresentation {
        case picker(selected: MintInfo)
        case fixed(MintInfo)
        case unavailable(requiredHosts: [String])
    }

    private func creqMintPresentation(_ creq: CashuPaymentRequestSummary) -> CreqMintPresentation {
        guard let selected = flow.requestMint else {
            return .unavailable(requiredHosts: creq.mints.map(extractMintHost))
        }
        if creq.mints.count == 1 { return .fixed(selected) }
        return .picker(selected: selected)
    }

    /// The mint shown in the top header pill — only the switchable `.picker` state, since
    /// that pill is tappable-to-change. A `.fixed` required mint (can't switch) stays a
    /// read-only "Mint" detail row, and the acquire/unavailable states keep their
    /// actionable rows; a plain mint pill can't honestly represent any of those.
    private func creqTopMint(_ creq: CashuPaymentRequestSummary) -> MintInfo? {
        if case .picker(let selected) = creqMintPresentation(creq) { return selected }
        return nil
    }

    private func creqMemo(_ creq: CashuPaymentRequestSummary) -> String? {
        guard let description = creq.description?.trimmingCharacters(in: .whitespacesAndNewlines),
              !description.isEmpty else { return nil }
        return description
    }

    /// Detail rows beneath the amount: the memo and the live fee. The source mint now
    /// lives in the top header pill for the payable states; only the acquire/unavailable
    /// states (no held mint) keep their actionable mint row here. The fee's row
    /// comes and goes with `creqShowsFeesRow`.
    @ViewBuilder
    private func creqRequestDetails(_ creq: CashuPaymentRequestSummary) -> some View {
        if creq.isSatUnit {
            DetailRowGroup {
                if creqTopMint(creq) == nil {
                    creqMintRow(creq)
                }
                if let explanation = flow.requestRouteExplanation {
                    CashuRequestRouteExplanationRow(explanation: explanation)
                }
                if let memo = creqMemo(creq) {
                    PaymentDetailTextRow(label: "Memo", value: memo)
                }
                if creqShowsFeesRow {
                    creqFeesRow
                }
            }
            .padding(.top, 16)
        }
    }

    /// The mint as a detail row: switchable for an any-/multi-mint request, read-only
    /// for a required mint, or a warning when the user holds none of the requested mints.
    @ViewBuilder
    private func creqMintRow(_ creq: CashuPaymentRequestSummary) -> some View {
        switch creqMintPresentation(creq) {
        case .picker(let selected):
            mintDetailRow(label: "From", mint: selected, switchable: true)
        case .fixed(let mint):
            if flow.needsAcquire {
                creqActionableMintRow(host: mint.name, subtitle: "Balance too low — fund to pay")
            } else {
                mintDetailRow(label: "Mint", mint: mint, switchable: false)
            }
        case .unavailable(let hosts):
            // Recoverable: add the required mint and fund it — a neutral action, not a warning.
            if flow.needsAcquire {
                let host = hosts.count == 1 ? (hosts.first ?? "a mint") : "Add a mint"
                let subtitle = hosts.count == 1 ? "Tap Add & pay to fund it" : "This request accepts \(hosts.count) mints"
                creqActionableMintRow(host: host, subtitle: subtitle)
            } else {
                HStack(spacing: 8) {
                    Text("Mint")
                        .foregroundStyle(.orange)
                    Spacer()
                    Text(hosts.isEmpty ? "Add a mint to pay"
                            : (hosts.count == 1 ? hosts[0] : "You hold none of these"))
                        .fontWeight(.regular)
                        .foregroundStyle(.orange)
                        .lineLimit(2)
                        .truncationMode(.middle)
                }
                .paymentDetailRow()
                .accessibilityElement(children: .combine)
            }
        }
    }

    /// The mint row when the request isn't payable from ecash yet but is
    /// recoverable — names the target mint with a quiet "what to do" subtitle,
    /// no alarming color (the CTA does the work).
    private func creqActionableMintRow(host: String, subtitle: String) -> some View {
        PaymentDetailPair(label: "Mint") {
            VStack(alignment: .trailing, spacing: 2) {
                Text(host)
                    .fontWeight(.regular)
                    .foregroundStyle(.primary)
                    .truncationMode(.middle)
                Text(subtitle)
                    .font(.caption)
                    .foregroundStyle(.secondary)
            }
        }
        .paymentDetailRow()
        .accessibilityElement(children: .combine)
    }

    /// The Fees row is left out only once the payment is known to cost
    /// nothing. While the fee is still being worked out the row holds a
    /// spinner, so an unknown fee never reads as no fee.
    private var creqShowsFeesRow: Bool {
        if flow.needsAcquire { return true }
        switch flow.feeEstimate {
        case .noFee: return false
        case .loading, .amount, .unrequested, .unavailable: return true
        }
    }

    private var creqFeesRow: some View {
        creqFeeRow(label: "Fees")
    }

    private func creqFeeRow(label: String) -> some View {
        PaymentDetailPair(label: label) {
            creqFeeValueText
        }
        .paymentDetailRow()
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(label)
        .accessibilityValue(creqFeeAccessibilityValue)
    }

    /// Bare rows over the keypad: the fee as it is typed, and the mint the
    /// request asks for while the wallet holds none it accepts (a held one has
    /// the selector below). The fee holds its row while the estimate loads, so
    /// neither the selector nor the keypad jumps.
    @ViewBuilder
    private func creqAmountEntryRows(_ creq: CashuPaymentRequestSummary) -> some View {
        VStack(spacing: 0) {
            if flow.requestMint == nil {
                let hosts = creq.mints.map(extractMintHost)
                if hosts.isEmpty {
                    creqActionableMintRow(host: "Any mint", subtitle: "Add a mint to pay")
                } else if hosts.count == 1 {
                    creqActionableMintRow(host: hosts[0], subtitle: "Not in your wallet")
                } else {
                    creqActionableMintRow(host: "Multiple mints", subtitle: "You hold none of these")
                }
            }
            creqFeeRow(label: "Estimated fee")
        }
    }

    @ViewBuilder
    private var creqFeeValueText: some View {
        if flow.needsAcquire {
            // Funding the mint routes over Lightning, which always carries a fee;
            // the exact reserve is confirmed during the transfer and in History.
            Text("Network fee").fontWeight(.regular).foregroundStyle(.secondary)
        } else {
            switch flow.feeEstimate {
            case .amount(_, let fee):
                Text(AmountFormatter.sats(fee, useBitcoinSymbol: settings.useBitcoinSymbol))
                    .fontWeight(.regular)
            case .unrequested:
                Text("—").foregroundStyle(.secondary)
            case .unavailable:
                Text("Unavailable").foregroundStyle(.secondary)
            case .loading:
                ProgressView().controlSize(.mini)
            case .noFee:
                // Only over the keypad; confirm has no row (`creqShowsFeesRow`).
                Text("No fee").fontWeight(.regular)
            }
        }
    }

    private var creqFeeAccessibilityValue: String {
        if flow.needsAcquire { return "Network fee" }
        switch flow.feeEstimate {
        case .unrequested: return "Not yet calculated"
        case .loading: return "Calculating"
        case .noFee: return "No fee"
        case .amount(_, let fee):
            return AmountFormatter.sats(fee, useBitcoinSymbol: settings.useBitcoinSymbol)
        case .unavailable: return "Unavailable"
        }
    }

    // MARK: Input actions

    private func openScanner() {
        HapticFeedback.selection()
        showingScanner = true
    }

    // MARK: Empty states (reproduced from the old send chooser)

    /// Same surface the wallet-home "Add mint" CTA opens, in its Send dress:
    /// the sheet is still titled "Send", so the headline carries why the flow
    /// stalled.
    private var noMintsState: some View {
        ConnectMintPicker(
            context: .send,
            route: $connectMintRoute,
            onAdd: addMint,
            existingURLs: Set(walletMints.all.map(\.url)),
            discoveryAvailable: settings.useWebsockets,
            errorMessage: addMintError,
            onHeightChange: { newHeight in
                // Ignore re-measures from the off-screen picker while a step is
                // pushed — the pushed view reports its own height.
                guard connectMintRoute == nil else { return }
                compactContentHeight = newHeight
            }
        )
    }

    /// An empty wallet, in the shape of Home's "No Activity Yet": the ecash
    /// note from the Ecash rows (what is missing), a title and one line, then
    /// Receive. Receive only moves to another sheet, so it is the quiet filled
    /// button, never the white primary. `.section` keeps intrinsic height so
    /// the sheet hugs it (content-fit detent). Android draws the same face.
    private var noBalanceState: some View {
        VStack(spacing: 0) {
            NativeEmptyState(
                title: "Nothing to Send Yet",
                systemImage: "banknote",
                description: "Receive some ecash before you can send.",
                style: .section
            )
            Button("Receive", action: onReceive)
                .flatSheetSecondaryButton()
                .padding(.horizontal, 20)
        }
        .padding(.bottom, 24)
        .contentFitMeasured { compactContentHeight = $0 }
    }

    private func addMint(_ url: String) {
        addMintError = nil
        Task {
            do {
                try await walletManager.addMint(url: url)
            } catch {
                addMintError = error.userFacingWalletMessage
            }
        }
    }
}

/// The rail a locked melt destination pays over.
enum MeltMode: String, CaseIterable {
    case lightning
    case onchain
}

// MARK: - Mint Selector Sheet (for Send/Receive flows)

/// Bottom-sheet unit chooser for the Send / Create-Ecash flow. Lists the units
/// a mint advertises; the current one is checkmarked. Mirrors `MintSelectorSheet`.
struct UnitSelectorSheet: View {
    @Environment(\.dismiss) private var dismiss
    let units: [String]
    let selectedUnit: String
    let onSelect: (String) -> Void
    var title = "Select Unit"
    var usesList = false

    /// Measured height of the rows, driving a content-fit detent so the sheet
    /// hugs its units instead of stretching to `.medium`. Mirrors `AddMintToPaySheet`.
    @State private var rowsHeight: CGFloat = 0

    var body: some View {
        NavigationStack {
            Group {
                if usesList {
                    List(units, id: \.self) { unit in
                        Button(action: { select(unit) }) { unitRow(unit) }
                            .listRowSeparator(.hidden)
                            .listRowBackground(Color.clear)
                            .buttonStyle(.plain)
                    }
                    .listStyle(.plain)
                    .scrollContentBackground(.hidden)
                    .background(Color.clear)
                } else {
                    scrollRows
                }
            }
            .navigationTitle(title)
            .navigationBarTitleDisplayMode(.inline)
        }
        .contentFitDetent(rowsHeight, enabled: !usesList)
        .presentationDragIndicator(.visible)
        .compactBottomSheetSurface()
    }

    private var scrollRows: some View {
        ScrollView {
            VStack(spacing: 0) {
                ForEach(units, id: \.self) { unit in
                    Button(action: { select(unit) }) {
                        unitRow(unit)
                            .padding(.horizontal, 20)
                            .padding(.vertical, 12)
                            .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                }
            }
            .onGeometryChange(for: CGFloat.self) { proxy in
                proxy.size.height
            } action: { newHeight in
                rowsHeight = newHeight
            }
        }
        .scrollBounceBehavior(.basedOnSize)
    }

    private func unitRow(_ unit: String) -> some View {
        HStack(spacing: 12) {
            VStack(alignment: .leading, spacing: 2) {
                Text(unit.uppercased())
                    .font(.body.weight(.medium))
                if let subtitle = unitSubtitle(unit) {
                    Text(subtitle)
                        .font(.subheadline)
                        .foregroundStyle(.secondary)
                }
            }

            Spacer()

            if unit == selectedUnit {
                Image(systemName: "checkmark")
                    .foregroundStyle(Color.accentColor)
            }
        }
        .contentShape(Rectangle())
    }

    private func select(_ unit: String) {
        HapticFeedback.selection()
        onSelect(unit)
        dismiss()
    }

    /// Full currency name (e.g. "Euro"), omitted for a custom unit whose name is
    /// just its own code to avoid a redundant second line.
    private func unitSubtitle(_ unit: String) -> String? {
        let name = CurrencyRegistry.currency(forMintUnit: unit).displayName
        return name.uppercased() == unit.uppercased() ? nil : name
    }
}

struct MintSelectorSheet: View {
    @Environment(\.dismiss) private var dismiss
    @EnvironmentObject var walletManager: WalletManager
    @Environment(WalletMints.self) private var walletMints
    @Binding private var selectedMint: MintInfo?
    private let mints: [MintInfo]?
    private let paymentMethod: PaymentMethodKind?
    private let amountlessBolt11: Bool
    private let minimumAmount: UInt64?
    private let title: LocalizedStringKey
    /// Why a listed mint cannot be chosen, or nil when it can. Such a mint
    /// stays in the list, dimmed, with the reason in place of its balance, so
    /// the user can see why it is not on offer.
    private let unavailableReason: ((MintInfo) -> String?)?
    private let onSelect: ((MintInfo) -> Void)?

    /// A stable viewport for the title and roughly four mint rows. Additional
    /// mints scroll within the picker rather than increasing the sheet height.
    private static let pickerHeight: CGFloat = 368

    init(
        selectedMint: Binding<MintInfo?>,
        mints: [MintInfo]? = nil,
        paymentMethod: PaymentMethodKind? = nil,
        amountlessBolt11: Bool = false,
        minimumAmount: UInt64? = nil,
        title: LocalizedStringKey = "Choose mint",
        unavailableReason: ((MintInfo) -> String?)? = nil,
        onSelect: ((MintInfo) -> Void)? = nil
    ) {
        _selectedMint = selectedMint
        self.mints = mints
        self.paymentMethod = paymentMethod
        self.amountlessBolt11 = amountlessBolt11
        self.minimumAmount = minimumAmount
        self.title = title
        self.unavailableReason = unavailableReason
        self.onSelect = onSelect
    }

    var body: some View {
        NavigationStack {
            Group {
                if sourceMints.isEmpty {
                    emptyStateView
                } else {
                    mintListView
                }
            }
            .navigationTitle(title)
            .navigationBarTitleDisplayMode(.inline)
        }
        .presentationDetents([.height(Self.pickerHeight)])
        .presentationDragIndicator(.visible)
        .compactBottomSheetSurface()
    }

    private var emptyStateView: some View {
        NativeEmptyState(
            title: "No Mints Available",
            systemImage: "bitcoinsign.bank.building",
            description: "Add a mint from Settings to get started."
        )
    }

    /// A mint that can't pay with `paymentMethod` stays listed, dimmed, with
    /// the reason in place of its balance, so the user sees why it is not on
    /// offer rather than finding it missing.
    private func reason(for mint: MintInfo) -> String? {
        if let reason = unavailableReason?(mint) { return reason }
        guard let paymentMethod, !mint.canMelt(paymentMethod, amountless: amountlessBolt11) else { return nil }
        return paymentMethod.meltUnavailableReason(amountless: amountlessBolt11)
    }

    private var displayMints: [MintInfo] {
        MintSelection.sorted(
            sourceMints,
            selectedID: selectedMint?.id,
            isAvailable: unavailableReason != nil || paymentMethod != nil
                ? { reason(for: $0) == nil }
                : nil,
            minimumAmount: minimumAmount
        )
    }

    private var sourceMints: [MintInfo] {
        mints ?? walletMints.all
    }

    private var mintListView: some View {
        ScrollView {
            VStack(spacing: 0) {
                ForEach(displayMints) { mint in
                    let reason = reason(for: mint)
                    Button(action: { selectMint(mint) }) {
                        MintPickerRow(mint: mint, subtitle: reason ?? mintSubtitle(for: mint), isSelected: selectedMint?.id == mint.id, showsSelectionBadge: true,
                                      subtitleIsAmount: reason == nil && mintSubtitle(for: mint) == balanceSubtitle(for: mint),
                                      address: MintInfo.distinguishingAddress(for: mint, among: displayMints))
                        .padding(.horizontal, 20)
                        .padding(.vertical, 12)
                        .contentShape(Rectangle())
                        .opacity(reason == nil ? 1 : DisabledControlOpacity.content)
                    }
                    .buttonStyle(.plain)
                    .disabled(reason != nil)
                }
            }
        }
        .scrollBounceBehavior(.basedOnSize)
    }

    private func balanceSubtitle(for mint: MintInfo) -> String {
        SettingsManager.shared.formatAmountBalance(mint.balance) + " sat"
    }

    private func mintSubtitle(for mint: MintInfo) -> String {
        let balance = balanceSubtitle(for: mint)
        if let minimumAmount, mint.balance < minimumAmount {
            return "\(balance) - below amount"
        }

        guard paymentMethod != nil else {
            return balance
        }

        let methods = mint.supportedMeltMethods
            .sorted { $0.sortOrder < $1.sortOrder }
            .map(\.displayName)
            .joined(separator: ", ")
        return "\(balance) - \(methods)"
    }

    private func selectMint(_ mint: MintInfo) {
        if let onSelect {
            selectedMint = mint
            onSelect(mint)
            dismiss()
            return
        }

        Task {
            do {
                try await walletManager.setActiveMint(mint)
                await MainActor.run {
                    selectedMint = mint
                    dismiss()
                }
            } catch {
                print("Failed to set active mint: \(error)")
                await MainActor.run {
                    selectedMint = mint
                    dismiss()
                }
            }
        }
    }
}

// MARK: - Add Mint To Pay Sheet

/// Medium-detent picker shown when a Cashu Request can only be paid by adding a
/// mint the user doesn't hold yet. Lists the request's accepted mint URLs as
/// rich rows — real name + icon fetched through CDK
/// (`WalletManager.fetchMintPreviewInfo`), degrading to host + monogram when
/// offline. Tapping a row hands the URL back to the caller, which runs the
/// acquire-then-pay flow (and owns its own haptic). Replaces the old
/// `.confirmationDialog` balloon so this matches the app's other mint pickers.
struct AddMintToPaySheet: View {
    @Environment(\.dismiss) private var dismiss
    @EnvironmentObject private var walletManager: WalletManager

    let mints: [String]
    let onSelect: (String) -> Void

    /// CDK mint-info previews keyed by mint URL. Rows show host + monogram
    /// immediately and upgrade to real name + icon as these land.
    @State private var previews: [String: MintPreview] = [:]
    @State private var previewTask: Task<Void, Never>?

    private struct MintPreview {
        let name: String?
        let iconUrl: String?
    }

    /// Measured height of the rows, driving a content-fit detent so the sheet
    /// hugs its mints instead of stretching to `.medium`.
    @State private var rowsHeight: CGFloat = 0

    /// Fixed sheet chrome around the measured rows: drag indicator + inline nav
    /// bar + a little bottom breathing room. Device- and width-independent — it's
    /// system chrome, not per-row or per-device layout padding.
    private static let navChrome: CGFloat = 96

    private var detentHeight: CGFloat {
        // Estimate the first frame (before measurement lands) so the sheet opens
        // near the right size instead of growing up from zero.
        let rows = rowsHeight > 0 ? rowsHeight : CGFloat(mints.count) * 68
        return rows + Self.navChrome
    }

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(spacing: 0) {
                    ForEach(mints, id: \.self) { url in
                        Button {
                            cancelPreviews()
                            dismiss()
                            onSelect(url)
                        } label: {
                            row(for: url)
                        }
                        .buttonStyle(.plain)
                    }
                }
                .onGeometryChange(for: CGFloat.self) { proxy in
                    proxy.size.height
                } action: { newHeight in
                    rowsHeight = newHeight
                }
            }
            .scrollBounceBehavior(.basedOnSize)
            .navigationTitle("Add a mint to pay")
            .navigationBarTitleDisplayMode(.inline)
        }
        .presentationDetents([.height(detentHeight)])
        .presentationDragIndicator(.visible)
        .compactBottomSheetSurface()
        .onAppear(perform: loadPreviews)
        .onDisappear(perform: cancelPreviews)
    }

    @ViewBuilder
    private func row(for url: String) -> some View {
        let host = mintHost(url)
        let name = resolvedName(for: url)
        HStack(spacing: 12) {
            MintAvatarView(iconUrl: previews[url]?.iconUrl, name: name ?? host, size: 40)

            VStack(alignment: .leading, spacing: 2) {
                Text(name ?? host)
                    .font(.body.weight(.medium))
                    .foregroundStyle(.primary)
                    .lineLimit(1)
                    .truncationMode(.middle)
                Text(name == nil ? "Not in your wallet yet" : host)
                    .font(.subheadline)
                    .foregroundStyle(.secondary)
                    .lineLimit(1)
                    .truncationMode(.middle)
            }

            Spacer()

            Image(systemName: "chevron.right")
                .font(.footnote.weight(.semibold))
                .foregroundStyle(.tertiary)
        }
        .padding(.horizontal, 20)
        .padding(.vertical, 12)
        .contentShape(Rectangle())
        .accessibilityElement(children: .combine)
        .accessibilityLabel(name ?? host)
        .accessibilityHint("Adds this mint and pays")
    }

    private func resolvedName(for url: String) -> String? {
        guard let name = previews[url]?.name, !name.isEmpty else { return nil }
        return name
    }

    private func mintHost(_ url: String) -> String { URL(string: url)?.host ?? url }

    private func loadPreviews() {
        cancelPreviews()
        let pendingURLs = mints.filter { previews[$0] == nil }
        guard !pendingURLs.isEmpty else { return }
        previewTask = Task { @MainActor in
            for url in pendingURLs {
                guard !Task.isCancelled else { return }
                guard let info = await walletManager.fetchMintPreviewInfo(url: url) else { continue }
                guard !Task.isCancelled else { return }
                previews[url] = MintPreview(name: info.name, iconUrl: info.iconUrl)
            }
        }
    }

    private func cancelPreviews() {
        previewTask?.cancel()
        previewTask = nil
    }
}

// MARK: - Method Picker Sheet

/// Content-fit picker for choosing a receive/send rail. Mirrors
/// `MintSelectorSheet`: plain rows with a friendly title + descriptor and a
/// trailing checkmark, dismiss-on-select. Sizes itself to its (2-4) rows
/// instead of stretching to `.medium` — same technique as `AddMintToPaySheet`.
struct MethodPickerSheet: View {
    @Environment(\.dismiss) private var dismiss
    /// The live option, for the trailing checkmark + VoiceOver `.isSelected`.
    /// Read-only: the parent owns the (method, isAmountless) state this maps
    /// to, so the parent can react to a pick with side effects (e.g.
    /// auto-create) race-free.
    let selectedOption: ReceiveMethodOption
    let options: [ReceiveMethodOption]
    var onSelect: (ReceiveMethodOption) -> Void

    /// Measured height of the option rows, driving a content-fit detent.
    @State private var rowsHeight: CGFloat = 0

    /// Fixed sheet chrome around the measured rows: drag indicator + inline nav
    /// bar + a little bottom breathing room.
    private static let navChrome: CGFloat = 96

    private var detentHeight: CGFloat {
        let rows = rowsHeight > 0 ? rowsHeight : CGFloat(options.count) * 68
        return rows + Self.navChrome
    }

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(spacing: 0) {
                    ForEach(options) { option in
                        Button(action: { select(option) }) {
                            HStack(spacing: 12) {
                                optionIcon(for: option)

                                VStack(alignment: .leading, spacing: 2) {
                                    Text(option.friendlyTitle)
                                        .font(.body.weight(.medium))
                                    Text(option.friendlyDescriptor)
                                        .font(.subheadline)
                                        .foregroundStyle(.secondary)
                                }

                                Spacer()

                                if selectedOption == option {
                                    Image(systemName: "checkmark")
                                        .foregroundStyle(Color.accentColor)
                                }
                            }
                            .padding(.horizontal, 20)
                            .padding(.vertical, 12)
                            .contentShape(Rectangle())
                        }
                        .buttonStyle(.plain)
                        .accessibilityElement(children: .combine)
                        .accessibilityLabel("\(option.friendlyTitle). \(option.friendlyDescriptor)")
                        .accessibilityAddTraits(selectedOption == option ? .isSelected : [])
                    }
                }
                .onGeometryChange(for: CGFloat.self) { proxy in
                    proxy.size.height
                } action: { newHeight in
                    rowsHeight = newHeight
                }
            }
            .scrollBounceBehavior(.basedOnSize)
            .navigationTitle("Receive with")
            .navigationBarTitleDisplayMode(.inline)
        }
        .presentationDetents([.height(detentHeight)])
        .presentationDragIndicator(.visible)
        .compactBottomSheetSurface()
    }

    private func select(_ option: ReceiveMethodOption) {
        if option != selectedOption {
            HapticFeedback.selection()
        }
        onSelect(option)   // parent mutates state + may auto-create
        dismiss()
    }

    private func optionIcon(for option: ReceiveMethodOption) -> some View {
        Image(systemName: option.navSymbol)
            .font(.title3.weight(.medium))
            .foregroundStyle(.secondary)
            .frame(width: 24)
            .accessibilityHidden(true)
    }
}

// MARK: - Share Sheet

struct ShareSheet: UIViewControllerRepresentable {
    let items: [Any]

    func makeUIViewController(context: Context) -> UIActivityViewController {
        UIActivityViewController(activityItems: items, applicationActivities: nil)
    }

    func updateUIViewController(_ uiViewController: UIActivityViewController, context: Context) {}
}

// MARK: - Cashu Token Share Sheet

/// Share sheet that formats cashu tokens with the cashu: URL scheme
struct CashuTokenShareSheet: UIViewControllerRepresentable {
    let token: String

    func makeUIViewController(context: Context) -> UIActivityViewController {
        // Format token with cashu: URL scheme for easy sharing
        let cashuUrl = "cashu:\(token)"
        return UIActivityViewController(activityItems: [cashuUrl], applicationActivities: nil)
    }

    func updateUIViewController(_ uiViewController: UIActivityViewController, context: Context) {}
}

#Preview {
    SendView(walletManager: WalletManager())
        .wallet(WalletManager())
}
