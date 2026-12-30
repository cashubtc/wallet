import SwiftUI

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

#Preview {
    SendView(walletManager: WalletManager())
        .wallet(WalletManager())
}
