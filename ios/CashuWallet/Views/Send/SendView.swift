import SwiftUI
import CoreNFC

struct SendView: View {
    var onBitcoinTopUp: ((String, UInt64?) -> Void)? = nil

    @Environment(\.dismiss) private var dismiss
    @EnvironmentObject var walletManager: WalletManager
    @ObservedObject private var settings = SettingsManager.shared

    @State private var amountString = ""
    @State private var memo = ""
    @State private var generatedToken: String?
    @State private var generatedTokenMintURL: String?
    @State private var tokenFee: UInt64 = 0
    @State private var isGenerating = false
    @State private var errorMessage: String?
    @State private var sendRecovery: PendingSendRecovery?
    @State private var tokenCreationFailure: String?
    @State private var errorSeverity: ErrorSeverity = .error
    @State private var showMintPicker = false
    @State private var selectedSendMint: MintInfo?

    // Multi-unit send: the user's explicit unit choice for this flow (nil = use
    // the mint's default), the picker sheet flag, and the async-loaded balance
    // for the active non-sat unit (sat uses the cached mint balance instead).
    @State private var selectedSendUnit: String?
    @State private var showUnitPicker = false
    @State private var selectedUnitBalance: UInt64?
    // Unit + amount captured at generation time so the pending-token screen keeps
    // showing the right denomination even if the live selection later changes.
    @State private var generatedTokenUnit: String = "sat"
    @State private var generatedAmount: UInt64 = 0
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    // Token claim detection
    @State private var isCheckingClaim = false
    @State private var tokenClaimed = false
    @State private var checkingTask: Task<Void, Never>?
    @State private var manualClaimCheckResult: PendingTokenClaimCheckResult?

    @State private var showShareSheet = false
    @State private var lockWithP2PK = false
    @State private var p2pkPubkeyInput = ""

    // Lock-ecash flow (scan a public key to lock the token to)
    @State private var showLockScanner = false

    @ObservedObject private var priceService = PriceService.shared

    var body: some View {
        NavigationStack {
            // A real container, not a Group: under a Group the faces were the
            // stack's root content, which never runs insertion or removal
            // transitions, so every swap below fell back to a plain cross-fade
            // (the keypad's amount over the token's QR).
            ZStack {
                if let sendRecovery {
                    PendingSendRecoveryView(recovery: sendRecovery, onDone: {
                        // Blocked before sending: back to the keypad with the
                        // amount kept, rather than closing Send.
                        if sendRecovery.preventedNewSend {
                            withAnimation(CashuMotion.reflow) { self.sendRecovery = nil }
                        } else {
                            dismiss()
                        }
                    }, onWorkingChanged: { isGenerating = $0 })
                } else if let failure = tokenCreationFailure {
                    tokenCreationFailureView(failure)
                        .transition(AnyTransition.opacity.combined(with: .leavesInert))
                } else if let token = generatedToken {
                    if tokenClaimed {
                        // Recipient claimed → the same full-screen success the
                        // pay/receive flows use, replacing the QR entirely.
                        claimedSuccessView
                            .transition(.opacity)
                    } else {
                        tokenDisplayView(token: token)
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
                    }
                } else {
                    sendInputView
                        .transition(reduceMotion ? SharedAxis.fadeThrough
                            : SharedAxis.transition(forward: true, reduceMotion: false))
                }
            }
            .animation(CashuMotion.reflow, value: generatedToken != nil)
            .animation(CashuMotion.reflow, value: tokenClaimed)
            .animation(CashuMotion.reflow, value: tokenCreationFailure != nil)
            .navigationBarTitleDisplayMode(.inline)
            .navigationTitle(generatedToken != nil ? "Pending Ecash" : "Send Ecash")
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
                        .disabled(isGenerating)
                }

                if generatedToken == nil && tokenCreationFailure == nil && sendRecovery == nil {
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
                if generatedToken == nil, tokenCreationFailure == nil, sendRecovery == nil,
                   let mint = unitContextMint, mint.supportsMultipleUnits {
                    ToolbarItem(placement: .topBarTrailing) {
                        Button {
                            HapticFeedback.selection()
                            showUnitPicker = true
                        } label: {
                            Text(effectiveSendUnit.uppercased())
                                .font(.subheadline.weight(.semibold))
                        }
                        .accessibilityLabel("Unit: \(effectiveSendUnit.uppercased())")
                        .accessibilityHint("Choose the unit for this ecash")
                    }
                }

                if generatedToken != nil && !tokenClaimed {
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
                    minimumAmount: amountSats > 0 ? amountSats : nil,
                    onSelect: selectSendMint
                )
                    .environmentObject(walletManager)
            }
            .sheet(isPresented: $showUnitPicker) {
                UnitSelectorSheet(
                    units: unitContextMint?.units ?? ["sat"],
                    selectedUnit: effectiveSendUnit,
                    onSelect: selectSendUnit
                )
            }
            .sheet(isPresented: $showShareSheet) {
                if let token = generatedToken {
                    CashuTokenShareSheet(token: token)
                }
            }
            .sheet(isPresented: $showLockScanner) {
                ScannerWrapperView(
                    onScanned: handleScannedPubkey,
                    promptText: "Scan a public key to lock to",
                    quickFills: lockQuickFills
                )
                .environmentObject(walletManager)
                .canvasSheetBackground()
            }
            .onDisappear {
                checkingTask?.cancel()
                checkingTask = nil
                isCheckingClaim = false
            }
            .onChange(of: entryUnit) { oldUnit, newUnit in
                // Only the sats↔fiat display flip re-expresses the typed string.
                // A non-sat mint unit is entered directly and must not be
                // reinterpreted through the sat price.
                guard isSatSend else { return }
                amountString = AmountFormatter.entryConverted(raw: amountString, from: oldUnit, to: newUnit)
            }
            .task(id: unitBalanceKey) {
                await loadUnitBalance()
            }
        }
        // A stray swipe must not tear down the flow while proofs are being
        // swapped into the locked/pending token.
        .interactiveDismissDisabled(isGenerating)
        .walletSheetSurface(fillsScreen: true)
    }

    // MARK: - Send Input View

    private func tokenCreationFailureView(_ message: String) -> some View {
        PaymentStatusView(
            details: [],
            phase: .failure(message: message),
            failureTitle: "Couldn't Create Ecash",
            onDone: { tokenCreationFailure = nil },
            onRetry: { tokenCreationFailure = nil }
        )
    }

    private var sendInputView: some View {
        AmountEntryColumn {
            // Locked-to-key indicator (when the token will be P2PK-locked)
            if lockWithP2PK, let locked = normalizedP2PKPubkeyInput {
                lockedKeyChip(key: locked)
                    .padding(.horizontal)
                    .padding(.top, 10)
            }

            // Flexible cell between mint row and keypad, the amount centered in
            // it (Android InputFace weight spacers). A note takes the
            // conversion line under the amount.
            Group {
                if isSatSend {
                    CurrencyAmountDisplay(
                        sats: amountSats,
                        primary: $settings.amountDisplayPrimary,
                        entryRaw: amountString,
                        isDimmed: isInsufficientBalance,
                        note: sendInputNote,
                        holdsNoteLine: true
                    )
                } else {
                    // A unit with no conversion keeps the line for its notes.
                    VStack(spacing: AmountPairMetrics.spacing) {
                        AmountLockup(
                            parts: AmountParts.parse(sendUnitEntryDisplay),
                            role: .amountHero,
                            value: Double(amountBaseUnits),
                            isDimmed: isInsufficientBalance
                        )
                        .animation(CashuMotion.settle, value: isInsufficientBalance)
                        if let sendInputNote {
                            AmountNoteLine(note: sendInputNote)
                                .transition(.asymmetric(insertion: .opacity, removal: .identity))
                        } else {
                            AmountNoteLine.placeholder
                        }
                    }
                }
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            .animation(reduceMotion ? CashuMotion.crossFade : CashuMotion.flip, value: sendInputNote)

            // The selector sits under the amount and over the keypad, not under
            // the toolbar: it qualifies the amount, so it reads as a setting on
            // the way to the action rather than a second header.
            // Stays mounted while the token is generated, as Receive's does
            // while it creates: removing it re-centred the hero amount 27pt
            // lower in a single frame. Disabled rather than stripped of Max and
            // the picker, which would re-centre the row itself.
            if let mint = displaySendMint {
                mintSelector(mint: mint)
                    .disabled(isGenerating)
                    // Aligned to the number pad below, not the CTA: the pad is
                    // the block this row reads against.
                    .padding(.horizontal, NumberPadMetrics.gutter)
                    .padding(.bottom, 8)
            }

            // Number pad — sats/fiat display entry, or direct entry in the
            // active mint unit's own precision (0 decimals for sat, 2 for eur/usd).
            Group {
                if isSatSend {
                    NumberPadAmountInput(amountString: $amountString, unit: entryUnit)
                } else {
                    NumberPadAmountInput(amountString: $amountString, decimals: sendUnitDecimals)
                }
            }
            .padding(.horizontal, NumberPadMetrics.gutter)

            Button(action: {
                HapticFeedback.impact(.light)
                generateToken()
            }) {
                LoadingButtonLabel(title: "Send", isLoading: isGenerating)
            }
            // Quiet tonal fill, not the white primary — Android's keypad CTA
            // is the gray neutral, and the white ink stays reserved for the
            // pay-confirm commit.
            .flatSheetSecondaryButton()
            .disabled(!canSend || isGenerating)
            .accessibilityLabel("Send")
            .accessibilityIdentifier("cashu.send.ecash.submit")
            .accessibilityValue(isGenerating ? "In progress" : "")
            .padding(.horizontal)
            .padding(.top, 16)
            if isSatSend && isInsufficientBalance {
                BitcoinTopUpButton(mint: displaySendMint, required: amountSats, onTopUp: onBitcoinTopUp)
                    .padding(.horizontal)
            }
        }
        .padding(.bottom, 16)
        // The lock chip is a block arriving under the amount, so it rides
        // the reflow role rather than a one-off spring.
        .animation(CashuMotion.reflow, value: lockWithP2PK)
    }

    /// The send amount face's note, said in the conversion line's place.
    private var sendInputNote: AmountNote? {
        if isInsufficientBalance {
            // The mint selector states the available balance, so repeating it
            // here would add visual noise.
            return AmountNote(text: "Insufficient balance", severity: .caution)
        }
        return errorMessage.map { AmountNote(text: $0, severity: errorSeverity) }
    }

    // MARK: - Mint Selector

    private func mintSelector(mint: MintInfo) -> some View {
        AmountEntryMintSelector(
            direction: .source,
            mint: mint,
            balanceText: sendBalanceText,
            // Gated on a spendable balance: an empty mint offered a Max that
            // filled in zero.
            onUseMax: effectiveSendBalance > 0 ? { useMax(mint: mint) } : nil,
            onChooseMint: canChangeMint ? { showMintPicker = true } : nil
        )
    }

    /// The unit the keypad is entering in: fiat only when fiat is primary AND a
    /// price is loaded, else sats (mirrors `CurrencyAmountDisplay.effectivePrimary`).
    private var entryUnit: AmountDisplayPrimary {
        priceService.entryUnit(preferred: settings.amountDisplayPrimary)
    }

    /// Satoshis represented by the typed amount, interpreted per `entryUnit`.
    /// Zero outside sat mode (a non-sat amount has no sat value) — this also
    /// keeps `displaySendMint`'s balance-minimum from filtering on a garbage
    /// value while the keypad holds a eur/usd amount.
    private var amountSats: UInt64 {
        guard isSatSend else { return 0 }
        return AmountFormatter.entrySats(raw: amountString, unit: entryUnit)
    }

    // MARK: - Active unit

    /// The mint whose supported units drive the selector. Uses no sat-minimum,
    /// so resolving the active unit never (recursively) depends on the entered
    /// amount. Equals `displaySendMint` whenever a mint is explicitly chosen or
    /// the unit is non-sat.
    private var unitContextMint: MintInfo? {
        resolvedSelectedSendMint ?? recommendedSendMint(minimumAmount: nil)
    }

    /// The unit this send is denominated in — the user's pick when the mint
    /// supports it, otherwise a unit the wallet can actually spend. Auto-resets
    /// when the mint changes to one lacking the selected unit.
    private var effectiveSendUnit: String {
        guard let mint = unitContextMint else { return "sat" }
        if let selectedSendUnit, mint.units.contains(selectedSendUnit) {
            return selectedSendUnit
        }
        return defaultSpendableUnit(for: mint)
    }

    /// The unit to default to when the user hasn't chosen one: the mint's
    /// preferred unit while it holds a balance, otherwise the first supported
    /// unit the wallet can spend — so a USD-only wallet lands on USD instead of
    /// an empty sat form.
    private func defaultSpendableUnit(for mint: MintInfo) -> String {
        let preferred = mint.defaultUnit
        if unitHasSpendableBalance(preferred, mint: mint) { return preferred }
        return mint.units.first { unitHasSpendableBalance($0, mint: mint) } ?? preferred
    }

    /// Whether `unit` currently holds a spendable balance. Sat reads the cached
    /// per-mint balance; other units use the wallet-wide per-unit totals (the
    /// same source as the home hero) since non-sat per-mint balances load async.
    private func unitHasSpendableBalance(_ unit: String, mint: MintInfo) -> Bool {
        if unit.lowercased() == "sat" { return mint.balance > 0 }
        return (walletManager.balancesByUnit[unit] ?? 0) > 0
    }

    private var isSatSend: Bool { effectiveSendUnit.lowercased() == "sat" }
    private var sendUnitCurrency: any Currency { CurrencyRegistry.currency(forMintUnit: effectiveSendUnit) }
    private var sendUnitDecimals: Int { sendUnitCurrency.decimals }

    /// The amount actually created, in the active unit's base units (sats for
    /// sat; cents for eur/usd; integer for a custom unit).
    private var amountBaseUnits: UInt64 {
        isSatSend ? amountSats : AmountFormatter.entryBaseUnits(raw: amountString, decimals: sendUnitDecimals)
    }

    /// The active unit's spendable balance: sat from the cached mint balance,
    /// other units from the async-loaded `selectedUnitBalance`.
    private var effectiveSendBalance: UInt64 {
        isSatSend ? (displaySendMint?.balance ?? 0) : (selectedUnitBalance ?? 0)
    }

    /// Big-number display for a non-sat entry, formatted in the active unit.
    private var sendUnitEntryDisplay: String {
        CurrencyAmount(value: amountBaseUnits, currency: sendUnitCurrency).formatted()
    }

    /// The mint-row balance line, in the active unit ("…" while non-sat loads).
    /// One mint means nothing to choose between, so the row drops its chevron
    /// and stops opening a picker that would list a single row.
    private var canChangeMint: Bool { walletManager.mints.count > 1 }

    private var sendBalanceText: String {
        if isSatSend { return formatBalance(displaySendMint?.balance ?? 0) }
        guard let bal = selectedUnitBalance else { return "…" }
        return CurrencyAmount(value: bal, currency: sendUnitCurrency).formatted()
    }

    /// Re-loads `selectedUnitBalance` whenever the (mint, unit) pair changes.
    private var unitBalanceKey: String { "\(displaySendMint?.url ?? "")|\(effectiveSendUnit)" }

    private func selectSendUnit(_ unit: String) {
        let previousUnit = effectiveSendUnit
        selectedSendUnit = unit
        // Selecting the current unit does not restart the balance task. Keep
        // its loaded balance and amount instead of leaving Send disabled.
        guard unit != previousUnit else { return }
        // The typed amount's meaning changes with the unit — clear it and its
        // now-stale balance rather than reinterpret the digits.
        amountString = ""
        selectedUnitBalance = nil
        errorMessage = nil
        HapticFeedback.selection()
    }

    private func loadUnitBalance() async {
        guard !isSatSend, let mint = displaySendMint else {
            selectedUnitBalance = nil
            return
        }
        let unit = effectiveSendUnit
        let balance = await walletManager.unitBalance(mintURL: mint.url, unit: unit)
        // Ignore a result that arrived after the user moved on to another unit/mint.
        guard effectiveSendUnit == unit, displaySendMint?.url == mint.url else { return }
        selectedUnitBalance = balance
    }

    private func useMax(mint: MintInfo) {
        HapticFeedback.impact(.light)
        // The gross balance is always sendable: sends don't include fees
        // (TokenService includeFee: false), and a full-balance send matches
        // the proof set exactly — no swap, no fee, also on fee-charging mints.
        fillAmount(baseUnits: effectiveSendBalance)
    }

    /// Writes a base-unit amount into the keypad string in the current entry
    /// mode. Fiat entry is coarser than sats, so the cents round-trip is
    /// trimmed via `AmountFormatter.maxEntryString` until it fits `baseUnits`.
    private func fillAmount(baseUnits: UInt64) {
        if isSatSend {
            amountString = AmountFormatter.maxEntryString(maxSats: baseUnits, unit: entryUnit)
        } else {
            amountString = AmountFormatter.entryString(baseUnits: baseUnits, decimals: sendUnitDecimals)
        }
    }

    private var canSend: Bool {
        let amount = amountBaseUnits
        guard amount > 0 else { return false }
        guard displaySendMint != nil else { return false }
        if lockWithP2PK && normalizedP2PKPubkeyInput == nil { return false }
        return amount <= effectiveSendBalance
    }

    /// Live over-balance while typing — drives amount dimming + the caution notice
    /// above the keypad (mirrors Android Send Ecash / AmountEntryView).
    private var isInsufficientBalance: Bool {
        // Non-sat balances load async; don't flash "insufficient" at 0 while pending.
        if !isSatSend && selectedUnitBalance == nil { return false }
        let amount = amountBaseUnits
        return amount > 0 && amount > effectiveSendBalance
    }

    private var availableSendMints: [MintInfo] {
        var mints = walletManager.mints
        if let activeMint = walletManager.activeMint,
           !mints.contains(where: { $0.id == activeMint.id }) {
            mints.insert(activeMint, at: 0)
        }
        return mints
    }

    private var resolvedSelectedSendMint: MintInfo? {
        guard let selectedSendMint else { return nil }
        return availableSendMints.first { $0.id == selectedSendMint.id } ?? selectedSendMint
    }

    private var displaySendMint: MintInfo? {
        resolvedSelectedSendMint ?? recommendedSendMint(minimumAmount: amountSats > 0 ? amountSats : nil)
    }

    private var sendMintSelection: Binding<MintInfo?> {
        Binding(
            get: { displaySendMint },
            set: { newMint in
                if let newMint {
                    selectSendMint(newMint)
                } else {
                    selectedSendMint = nil
                }
            }
        )
    }

    private func recommendedSendMint(minimumAmount: UInt64?) -> MintInfo? {
        guard !availableSendMints.isEmpty else { return nil }

        let candidates: [MintInfo]
        if let minimumAmount, minimumAmount > 0 {
            let affordable = availableSendMints.filter { $0.balance >= minimumAmount }
            candidates = affordable.isEmpty ? availableSendMints : affordable
        } else {
            candidates = availableSendMints
        }

        if let activeMint = walletManager.activeMint,
           let activeCandidate = candidates.first(where: { $0.id == activeMint.id }) {
            return activeCandidate
        }

        return MintSelection.sorted(candidates).first
    }

    private func selectSendMint(_ mint: MintInfo) {
        selectedSendMint = mint
        errorMessage = nil
        HapticFeedback.selection()
    }

    /// Compact, removable indicator that the token will be P2PK-locked. Tapping
    /// the body reopens the scanner to change the key; the × clears the lock.
    /// Mirrors `ClipboardPaymentChip`'s visual language.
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
                lockWithP2PK = false
                p2pkPubkeyInput = ""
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
        if let primary = settings.primaryP2PKPublicKey,
           normalizeForCompare(primary) == normalizeForCompare(key) {
            return "Your key"
        }
        return P2PKKeyDisplay.shortLabel(forPubkey: key)
    }

    private func normalizeForCompare(_ pubkey: String) -> String {
        P2PKPublicKey.normalizedForComparison(pubkey)
    }

    // MARK: - Token Display View

    private func tokenDisplayView(token: String) -> some View {
        VStack(spacing: 0) {
            ScrollView {
                VStack(spacing: 24) {
                    // QR Code — same dimensions and corner radius as the
                    // Lightning Invoice screen for visual consistency.
                    // Cashu tokens often exceed a single QR's capacity so
                    // UR encoding stays on, but the SPEED/SIZE dev HUD is
                    // suppressed from production.
                    QRCodeView(
                        content: token,
                        showControls: false,
                        onCopy: { copyToken(token) },
                        onShare: { showShareSheet = true }
                    )
                        .frame(width: 280, height: 280)
                        .padding(16)
                        .background(Color.white, in: RoundedRectangle(cornerRadius: 20))
                        .padding(.top, 8)
                        .contextMenu {
                            Button(action: { copyToken(token) }) {
                                Label("Copy", systemImage: "doc.on.doc")
                            }
                            Button(action: { showShareSheet = true }) {
                                Label("Share", systemImage: "square.and.arrow.up")
                            }
                        }

                    // Amount — sats keep the fiat-flip display; a non-sat token
                    // shows its own unit directly.
                    if generatedIsSat {
                        CurrencyAmountDisplay(
                            sats: generatedAmount,
                            primary: $settings.amountDisplayPrimary,
                            role: .amountCompact
                        )
                    } else {
                        AmountLockup(
                            parts: AmountParts.parse(
                                CurrencyAmount(value: generatedAmount, currency: generatedUnitCurrency).formatted()
                            ),
                            role: .amountCompact,
                            value: Double(generatedAmount)
                        )
                    }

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
                        if isCheckingClaim && settings.checkSentTokens {
                            HStack(spacing: 6) {
                                ProgressView().scaleEffect(0.8)
                                Text("Checking…")
                            }
                            .font(.subheadline)
                            .foregroundStyle(.secondary)
                            .transition(.opacity)
                        }
                    }
                    .animation(reduceMotion ? CashuMotion.crossFade : CashuMotion.celebration, value: tokenClaimed)
                    .animation(CashuMotion.crossFade, value: isCheckingClaim)

                    if !settings.checkSentTokens {
                        switch manualClaimCheckResult {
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
                        if tokenFee > 0 {
                            detailRow(label: "Fee", value: generatedFeeText)
                        }
                        detailRow(label: "Unit", value: generatedTokenUnit.uppercased())
                        // Fiat conversion is only meaningful for sats, only when
                        // the user opted into fiat balances, and only for amounts
                        // worth at least a cent — matches Android's gating.
                        if generatedIsSat, settings.showFiatBalance,
                           let fiatValue = priceService.formatSatsAsFiat(generatedAmount) {
                            detailRow(label: "Fiat", value: fiatValue)
                        }
                        if let mintURL = generatedTokenMintURL {
                            detailRow(label: "Mint", value: MintInfo.displayName(for: mintURL, in: walletManager.mints))
                        }
                    }
                    .padding(.top, 8)
                }
                .padding(.horizontal)
            }

            VStack(spacing: 12) {
                // Both are helper actions on an already-created token — gray
                // tonal fill like Android's, never the inverted-ink primary.
                Button(action: { copyToken(token) }) {
                    Text("Copy")
                }
                .flatSheetSecondaryButton()

                if !settings.checkSentTokens {
                    Button(action: { startManualClaimCheck(token: token) }) {
                        // Holds the label's size while the spinner stands in,
                        // so Copy above it doesn't move.
                        LoadingButtonLabel(title: "Check Status", isLoading: isCheckingClaim)
                    }
                    .flatSheetSecondaryButton()
                    .disabled(isCheckingClaim)
                    .accessibilityIdentifier("cashu.send.ecash.check-status")
                    .accessibilityLabel(isCheckingClaim ? "Checking claim status" : "Check Status")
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
            guard settings.checkSentTokens,
                  let mintUrl = generatedTokenMintURL else { return }
            startClaimPolling(token: token, mintUrl: mintUrl)
        }
        .onDisappear {
            checkingTask?.cancel()
            checkingTask = nil
            isCheckingClaim = false
        }
    }

    /// Full-screen success shown once the recipient claims the token — the exact
    /// same `PaymentStatusView` the pay/receive flows use, so "Claimed" reads
    /// identically to a sent payment (checkmark → title → detail block → Done).
    /// Stays until the user taps Done.
    private var claimedSuccessView: some View {
        PaymentStatusView(
            details: claimedSuccessRows,
            phase: .success,
            successTitle: "Claimed",
            onDone: { dismiss() },
            onRetry: {}
        )
    }

    private var claimedSuccessRows: [PaymentStatusView.DetailRow] {
        let amountText = generatedIsSat
            ? AmountFormatter.sats(generatedAmount, useBitcoinSymbol: settings.useBitcoinSymbol)
            : CurrencyAmount(value: generatedAmount, currency: generatedUnitCurrency).formatted()
        var rows: [PaymentStatusView.DetailRow] = [
            .init(label: "Amount", isAmount: true, value: amountText),
        ]
        if tokenFee > 0 {
            rows.append(.init(label: "Fee", value: generatedFeeText))
        }
        if let mintURL = generatedTokenMintURL {
            rows.append(.init(
                label: "Mint",
                value: MintInfo.displayName(for: mintURL, in: walletManager.mints)
            ))
        }
        return rows
    }

    // MARK: - Generated-token display helpers

    private var generatedIsSat: Bool { generatedTokenUnit.lowercased() == "sat" }
    private var generatedUnitCurrency: any Currency { CurrencyRegistry.currency(forMintUnit: generatedTokenUnit) }
    private var generatedFeeText: String {
        generatedIsSat ? AmountFormatter.sats(tokenFee, useBitcoinSymbol: false) : CurrencyAmount(value: tokenFee, currency: generatedUnitCurrency).formatted()
    }

    private func detailRow(label: String, value: String) -> some View {
        PaymentDetailPair(label: label) {
            Text(value)
                .fontWeight(.regular)
                .truncationMode(.middle)
        }
        .paymentDetailRow()
    }

    private func formatBalance(_ sats: UInt64) -> String {
        AmountFormatter.sats(sats, useBitcoinSymbol: settings.useBitcoinSymbol)
    }

    private func presentError(_ message: String, severity: ErrorSeverity = .error) {
        errorMessage = message
        errorSeverity = severity
    }

    private func extractMintHost(_ url: String) -> String {
        URL(string: url)?.host ?? url
    }

    // MARK: - Actions

    private func generateToken() {
        let amount = amountBaseUnits
        guard amount > 0 else { return }
        guard let mint = displaySendMint else {
            presentError("No mint available.")
            return
        }
        let unit = effectiveSendUnit
        let selectedP2PKPubkey = lockWithP2PK ? normalizedP2PKPubkeyInput : nil
        guard !lockWithP2PK || selectedP2PKPubkey != nil else {
            presentError("Choose a valid key to lock to.")
            return
        }

        isGenerating = true
        errorMessage = nil
        tokenCreationFailure = nil

        Task { @MainActor in
            do {
                let result = try await walletManager.sendTokens(
                    amount: amount,
                    memo: memo.isEmpty ? nil : memo,
                    p2pkPubkey: selectedP2PKPubkey,
                    mintUrl: mint.url,
                    unit: unit
                )
                // `sendTokens` refreshes the balance and history (published,
                // unanimated) right before it returns. Landing in that same
                // run-loop pass folds this animated write into the unanimated
                // update and the keypad → token swap renders as a one-frame
                // cut, so give the landing a pass of its own first.
                try? await Task.sleep(for: .milliseconds(1))
                // Every body-read change of the landing goes inside one
                // animation. `isGenerating` cleared after the do/catch landed
                // outside it in the same update and cut the swap as well.
                withAnimation(CashuMotion.reflow) {
                    generatedToken = result.token
                    generatedTokenMintURL = mint.url
                    generatedTokenUnit = unit
                    generatedAmount = amount
                    tokenFee = result.fee
                    isGenerating = false
                }
                HapticFeedback.notification(.success)
            } catch let recovery as PendingSendRecovery {
                withAnimation(CashuMotion.reflow) {
                    sendRecovery = recovery
                    isGenerating = false
                }
            } catch {
                let walletMessage = error.walletMessage
                let failure: String
                if error.isInsufficientBalanceError, amount <= effectiveSendBalance {
                    // The balance covers the amount, but the swap that makes
                    // change for it carries a fee the remainder can't absorb —
                    // the plain "Not enough balance." reads as a wallet bug when
                    // the user typed exactly what the screen says they hold.
                    failure = "Not enough balance to cover the mint fee. Try Send Max."
                } else {
                    failure = walletMessage.text
                }
                withAnimation(CashuMotion.reflow) {
                    tokenCreationFailure = failure
                    errorMessage = nil
                    isGenerating = false
                }
            }
        }
    }

    private var normalizedP2PKPubkeyInput: String? {
        Self.normalizeP2PKPubkey(p2pkPubkeyInput)
    }

    /// Normalizes a P2PK public key string: accepts a 66-char `02`/`03`-prefixed
    /// hex key, or bare 64-char hex (auto-prefixed `02`). Returns nil for anything
    /// else — including Nostr `npub`s, which this scheme can't lock to.
    static func normalizeP2PKPubkey(_ raw: String) -> String? {
        P2PKPublicKey.validatedCompressed(raw)
    }

    // MARK: - Lock Ecash

    /// Lock-flow intake: a scanned/pasted public key arms P2PK locking for the
    /// next send; invalid input (junk, or an `npub`) is rejected.
    private func handleScannedPubkey(_ scanned: String) {
        guard let normalized = Self.normalizeP2PKPubkey(scanned) else {
            presentError("That's not a valid public key.")
            HapticFeedback.notification(.error)
            return
        }
        p2pkPubkeyInput = normalized
        lockWithP2PK = true
        errorMessage = nil
        HapticFeedback.notification(.success)
    }

    private func lockQuickFills() -> [ScannerWrapperView.ScannerQuickFill] {
        Self.makeLockQuickFills(
            showQuickLockToMyKey: settings.showP2PKButtonInDrawer,
            primaryPublicKey: settings.primaryP2PKPublicKey,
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

    // MARK: - Token Claim Detection

    private func startClaimPolling(token: String, mintUrl: String) {
        // Cancel any existing task
        checkingTask?.cancel()

        isCheckingClaim = true

        checkingTask = Task { @MainActor in
            let maxInterval = 15
            var interval = 5

            while !Task.isCancelled && !tokenClaimed {
                do {
                    try await Task.sleep(for: .seconds(interval))
                } catch {
                    break
                }

                let outcome: PendingTokenClaimCheckResult
                do {
                    outcome = try await runPendingTokenClaimCheck {
                        try await checkGeneratedTokenClaim(token: token, mintUrl: mintUrl)
                    }
                } catch {
                    break
                }

                if case .claimed = outcome {
                    // Flipping `tokenClaimed` swaps the body to the full-screen
                    // success (owns its own success haptic on appear, so don't
                    // buzz here). It stays until the user taps Done. Both flags
                    // change inside one animation, on a run-loop pass of their
                    // own (the claim check publishes wallet state as it returns),
                    // or the swap renders as a cut.
                    try? await Task.sleep(for: .milliseconds(1))
                    guard !Task.isCancelled else { break }
                    withAnimation(CashuMotion.reflow) {
                        tokenClaimed = true
                        isCheckingClaim = false
                    }
                    break
                }

                interval = min(interval + 1, maxInterval)
            }

            if !Task.isCancelled {
                isCheckingClaim = false
            }
        }
    }

    private func startManualClaimCheck(token: String) {
        guard let mintUrl = generatedTokenMintURL else {
            let message = WalletError.notInitialized.walletMessage
            manualClaimCheckResult = .failed(message)
            announceClaimCheckResult(.failed(message))
            return
        }

        checkingTask?.cancel()
        checkingTask = Task {
            isCheckingClaim = true
            manualClaimCheckResult = nil

            do {
                let outcome = try await runPendingTokenClaimCheck {
                    try await checkGeneratedTokenClaim(token: token, mintUrl: mintUrl)
                }
                guard !Task.isCancelled else {
                    isCheckingClaim = false
                    return
                }

                // The checking flag clears inside the same animation as the
                // claimed swap; a `defer` would clear it outside and cut the swap.
                // Same run-loop hop as the polling path above.
                try? await Task.sleep(for: .milliseconds(1))
                guard !Task.isCancelled else {
                    isCheckingClaim = false
                    return
                }
                withAnimation(CashuMotion.reflow) {
                    manualClaimCheckResult = outcome
                    if case .claimed = outcome {
                        tokenClaimed = true
                    }
                    isCheckingClaim = false
                }
                announceClaimCheckResult(outcome)
            } catch is CancellationError {
                isCheckingClaim = false
                return
            } catch {
                isCheckingClaim = false
                return
            }
        }
    }

    private func checkGeneratedTokenClaim(token: String, mintUrl: String) async throws -> Bool {
        // CDK flips the send transaction to completed when the mint reports the
        // proofs spent; the token-string probe covers tokens this install did
        // not send itself.
        try await walletManager.checkSentTokenClaim(token: token, mintUrl: mintUrl)
    }

    private func announceClaimCheckResult(_ outcome: PendingTokenClaimCheckResult) {
        let announcement: String
        switch outcome {
        case .claimed:
            announcement = "Token claimed."
        case .notClaimed:
            announcement = "Status checked. This token has not been claimed yet."
        case .failed(let message):
            announcement = "Couldn't check status. \(message.text)"
        }
        AccessibilityNotification.Announcement(announcement).post()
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
    case cashuRequest(CashuPaymentRequestSummary)

    var rawInput: String {
        switch self {
        case .melt(let request, _, _): request
        case .cashuRequest(let summary): summary.encoded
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
        case .cashuRequest(let summary):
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
    /// Pre-fills the destination field on open — used when the Receive sheet
    /// hands a pasted/scanned *payable* (invoice, address, Cashu Request) back to
    /// Send. Consumed once, then decoded exactly like a paste.
    var initialDestination: String? = nil
    private let autoAdvanceInitialDestination: Bool
    let onClose: () -> Void
    /// CTA out of the zero-balance empty state — opens the Receive chooser.
    let onReceive: () -> Void
    /// Start the NFC tap-to-pay session (dismisses this sheet first).
    let onContactless: () -> Void
    /// A pasted bearer *token* is a receive: hand it to the shell for the
    /// full-screen claim page — this sheet closes first, so the claim page's
    /// X lands on the wallet, never back on this input.
    let onOpenReceiveToken: (String) -> Void
    /// Swap the sheet content to the Create-Ecash flow.
    let onSendEcash: () -> Void
    /// Open the Nearby Bluetooth payment sheet.
    let onNearbyPay: () -> Void
    /// Every locked destination leaves the compact input sheet and reopens in
    /// the dedicated large payment sheet (amount entry, or straight to confirm
    /// when the destination carries its amount). Avoids an in-place detent +
    /// keyboard race, and keeps the compact sheet from stretching to `.large`.
    let onRoutePayment: (SendAmountDestination, CashuRequestRouteExplanation?) -> Void
    /// Present only when this instance started as the routed amount sheet.
    private let onEditDestination: (() -> Void)?
    /// Opens Transfer toward the mint (by URL) that can pay this destination
    /// once funded, carrying the destination so Transfer can hand it back.
    private let onTransferToMint: ((String, SendAmountDestination) -> Void)?
    private let onBitcoinTopUp: ((String, UInt64?) -> Void)?
    /// Closes the sheet on the History tab, where an unconfirmed payment resolves.
    private let onViewHistory: (() -> Void)?
    /// True for the routed payment sheet (`initialAmountDestination != nil`):
    /// a fixed `.large` modal wearing the Receive convention's chrome — X to
    /// abandon, back arrow from confirm when an amount step sits behind it.
    /// False for the compact input sheet, which hugs its content and only ever
    /// shows the input faces.
    private let routedPresentation: Bool
    /// The destination carried its own amount, so this routed sheet opened
    /// straight on confirm — there is no amount step to go back to.
    private let startedAtConfirm: Bool
    private let startsWithBitcoinAmount: Bool

    @EnvironmentObject var walletManager: WalletManager
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @ObservedObject private var settings = SettingsManager.shared
    @ObservedObject private var priceService = PriceService.shared
    // Step machine
    @State private var step: Step
    @State private var destination: String
    @State private var locked: SendAmountDestination?

    // Amount + melt quote
    @State private var amountString = ""
    @State private var meltQuote: MeltQuoteInfo?
    @State private var cachedMaxMeltQuote: CachedMaxMeltQuote?
    @State private var meltQuoteTask: Task<Void, Never>?
    /// Fee-aware Max for melts quotes the mint before filling the keypad.
    @State private var maxTask: Task<Void, Never>?
    @State private var isFindingMax = false
    @State private var maxFeedback: String?
    @State private var selectedMint: MintInfo?
    @State private var meltResult: MeltPaymentResult?
    /// An asynchronously accepted melt is still processing after the sheet returns.
    private var meltSettlementPending: Bool { meltResult?.settlement == .pending }

    // Cashu-request live fee (ported from CashuPaymentRequestPayView)
    @State private var feeState: FeeState = .idle
    @State private var feePpkByMint: [String: UInt64] = [:]
    @State private var feeTask: Task<Void, Never>?

    // Cashu-request "add mint & pay" recovery (mirrors CashuPaymentRequestPayView)
    @State private var selectedAddMintURL: String?
    @State private var addMintChooserPresented = false
    @State private var topUpContext: TopUpContext?
    /// The top-up that paid the request; the success face reads its amount
    /// and mint, since the request's own route has moved on by then.
    @State private var paidTopUp: TopUpContext?
    /// The fee of the transfer that funded the target mint, for the receipt.
    /// Nil unless this attempt funded a mint first.
    @State private var fundingFee: CashuRequestFundingFee?

    // Flow control
    @State private var sendRecovery: PendingSendRecovery?
    @State private var isWorking = false
    @State private var errorMessage: String?
    @State private var errorSeverity: ErrorSeverity = .error
    @State private var errorShowsMintAction = false
    @State private var errorIsTerminal = false
    /// The payment left the wallet but the mint hasn't confirmed it yet.
    @State private var errorAwaitsMint = false
    /// The payment failed and its funds are back, so the failure face offers Done.
    @State private var errorFundsReturned = false
    /// The melt quote whose outcome the status screen is still waiting on:
    /// the Waiting for Mint face, or a payment the mint is settling. The face
    /// follows it until it is final, then shows success or failure.
    @State private var awaitedMeltQuoteID: String?
    @State private var meltRequiredBalance: UInt64?
    @State private var meltRetryNeedsFreshQuote = false
    /// Persisted across confirmation → processing/success/failure so a
    /// rail-changing or recovery route cannot disappear as wallet state updates.
    @State private var activeRouteExplanation: CashuRequestRouteExplanation?
    @State private var inputHint: String?
    @State private var autoAdvanceTask: Task<Void, Never>?
    /// A typed destination was still settling when the sheet started to close.
    @State private var advanceHeldForClose = false
    /// Set when the user taps the pill to edit: auto-advance stays suppressed while
    /// the field text equals this value, so a still-valid recipient doesn't bounce
    /// straight back forward. Cleared the instant the text differs.
    @State private var suppressedValue: String?
    /// Guards `initialDestination` so a pre-filled payable is consumed only once.
    @State private var didConsumeInitialDestination = false
    /// Guards the confirm-first open's quote/fee kickoff so a re-appear (for
    /// example after a presented picker dismisses) can't refetch underneath a
    /// settled confirm screen.
    @State private var didStartInitialConfirm = false

    private func presentError(_ message: String, severity: ErrorSeverity = .error) {
        meltRequiredBalance = nil
        errorMessage = message
        errorSeverity = severity
        errorShowsMintAction = false
        errorIsTerminal = false
        errorAwaitsMint = false
        errorFundsReturned = false
        awaitedMeltQuoteID = nil
    }

    private func presentError(from error: Error, tracksMeltSettlement: Bool = true) {
        if case NFCPaymentError.insufficientBalance(let required, _) = error {
            meltRequiredBalance = required
        } else {
            meltRequiredBalance = nil
        }
        sendRecovery = error as? PendingSendRecovery
        let walletMessage = error.walletMessage
        errorMessage = walletMessage.text
        errorSeverity = walletMessage.severity
        errorShowsMintAction = error.isInsufficientBalanceError
        errorIsTerminal = walletMessage.recoverability == .terminal
        errorAwaitsMint = walletMessage.awaitsMintConfirmation
        errorFundsReturned = walletMessage.fundsReturned
        awaitedMeltQuoteID = (tracksMeltSettlement && walletMessage.awaitsMintConfirmation)
            ? (error as? MeltPaymentRecoveryError)?.unresolvedQuote?.id
            : nil
    }

    /// A payment the status screen waited on is now final. A failure takes the
    /// same face as one that fails at once, with Try Again on a fresh quote,
    /// since CDK has returned the held funds; a success takes the success face.
    private func applyMeltFinalOutcome(_ outcome: MeltFinalOutcome, quoteID: String) {
        guard awaitedMeltQuoteID == quoteID, step == .failed || step == .sent else { return }
        if case .cashuRequest = locked { return }
        withAnimation(CashuMotion.reflow) {
            awaitedMeltQuoteID = nil
            switch outcome {
            case .paid(let amount, let fee):
                errorMessage = nil
                errorAwaitsMint = false
                meltResult = MeltPaymentResult(
                    preimage: meltResult?.preimage,
                    amount: amount > 0 ? amount : meltResult?.amount ?? meltQuote?.amount ?? 0,
                    feePaid: fee,
                    mintUrl: meltResult?.mintUrl ?? meltQuote?.mintUrl ?? "",
                    settlement: .settled
                )
                step = .sent
            case .failed:
                let message = MeltPaymentRecoveryError.compensated(operationID: quoteID).walletMessage
                errorMessage = message.text
                errorSeverity = message.severity
                errorShowsMintAction = false
                errorIsTerminal = message.recoverability == .terminal
                errorAwaitsMint = false
                errorFundsReturned = message.fundsReturned
                meltRetryNeedsFreshQuote = true
                meltResult = nil
                step = .failed
            }
        }
    }

    /// Secondary line under an insufficient-balance notice: what's actually here.
    private var meltInsufficientDetail: String? {
        guard let mint = activeMeltMint else { return nil }
        return "You have \(AmountFormatter.sats(mint.balance, useBitcoinSymbol: settings.useBitcoinSymbol)) in \(mint.name)."
    }

    /// The unified error surface for this flow. Insufficient-balance errors carry the
    /// live mint balance as a second line; the recovery action lives in the bottom
    /// CTA (see `meltConfirmBody`), never inside the notice.
    @ViewBuilder
    private func errorNotice(_ message: String) -> some View {
        InlineNotice(
            message: message,
            severity: errorSeverity,
            detail: errorShowsMintAction ? meltInsufficientDetail : nil
        )
    }

    /// Another compatible mint exists to fall back to when this one is short.
    private var canSwitchMintForBalance: Bool {
        errorShowsMintAction && meltCompatibleMints.count > 1
    }

    /// A melt failure is terminal (offer "Done", not a futile retry) when the error is a
    /// permanent fact, or when its only recovery — switching mints — isn't available.
    private var meltFailureIsTerminal: Bool {
        errorIsTerminal || (errorShowsMintAction && !canSwitchMintForBalance)
    }

    /// "Choose another mint" recovery for an insufficient-balance quote failure, when a
    /// compatible mint exists to fall back to. Only offered on the confirm step, where
    /// picking a mint re-fetches the quote.
    private var meltSwitchMintCTA: PaymentStatusView.FailureCTA? {
        guard case .melt = locked, step == .confirm, canSwitchMintForBalance else { return nil }
        return .init(title: "Choose another mint") {
            HapticFeedback.selection()
            showingMintPicker = true
        }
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

    init(
        initialDestination: String? = nil,
        initialAmountDestination: SendAmountDestination? = nil,
        initialAmountSats: UInt64? = nil,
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
        onBitcoinTopUp: ((String, UInt64?) -> Void)? = nil,
        onViewHistory: (() -> Void)? = nil,
        initialRouteExplanation: CashuRequestRouteExplanation? = nil
    ) {
        self.initialDestination = initialDestination
        self.autoAdvanceInitialDestination = autoAdvanceInitialDestination
        self.onClose = onClose
        self.onReceive = onReceive
        self.onContactless = onContactless
        self.onOpenReceiveToken = onOpenReceiveToken
        self.onSendEcash = onSendEcash
        self.onNearbyPay = onNearbyPay
        self.onRoutePayment = onRoutePayment
        self.onEditDestination = onEditDestination
        self.onTransferToMint = onTransferToMint
        self.onBitcoinTopUp = onBitcoinTopUp
        self.onViewHistory = onViewHistory

        routedPresentation = initialAmountDestination != nil
        startedAtConfirm = initialAmountDestination?.carriesAmount ?? false
        startsWithBitcoinAmount = initialAmountSats != nil
        _step = State(initialValue: initialAmountDestination == nil
            ? .input
            : (startedAtConfirm ? .confirm : .amount))
        _destination = State(initialValue: initialAmountDestination?.rawInput ?? initialDestination ?? "")
        _locked = State(initialValue: initialAmountDestination)
        _amountString = State(initialValue: initialAmountSats.map(String.init) ?? "")
        _activeRouteExplanation = State(initialValue: initialRouteExplanation)
    }

    /// Whichever step currently owns the sheet's height — each hugs its own
    /// content, and the resize rides the swap. See `SharedAxis`.
    private var sheetContentHeight: CGFloat {
        connectMintRoute == nil ? compactContentHeight : connectMintContentHeight
    }

    enum Step: Hashable { case input, amount, confirm, sending, sent, failed }

    /// The detent owner must change with both the main flow and the nested
    /// connect-mint flow. Keying only on `connectMintRoute` left input → amount
    /// as an uncoordinated height change on physical devices.
    private enum SheetSizingStep: Hashable {
        case send(Step)
        case connectMint(ConnectMintRoute)
    }

    private var sheetSizingStep: SheetSizingStep {
        if let connectMintRoute { return .connectMint(connectMintRoute) }
        return .send(step)
    }

    /// Resolved fee for the current creq mint + amount.
    private enum FeeState: Equatable { case idle, loading, free, amount(UInt64), unavailable }

    // MARK: Body

    /// Input step (with balance, or empty states) hugs content. Amount / confirm /
    /// status expand to `.large` so the keypad and pay scaffold have room.
    private var prefersCompactSheet: Bool {
        // The pushed URL step rides the input face's height; only discovery
        // needs the full sheet.
        statusPhase == nil && step == .input && connectMintRoute != .discover
    }

    private var isLoadingMeltQuote: Bool {
        guard step == .confirm, case .melt = locked else { return false }
        return meltQuote == nil && errorMessage == nil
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
                if let locked, step == .amount || step == .confirm, statusPhase == nil, !isLoadingMeltQuote {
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
                    if let sendRecovery {
                        PendingSendRecoveryView(recovery: sendRecovery, onDone: {
                            // Blocked before paying: back to the confirm step
                            // with the destination and amount kept.
                            if sendRecovery.preventedNewSend {
                                withAnimation(CashuMotion.reflow) {
                                    self.sendRecovery = nil
                                    errorMessage = nil
                                    step = .confirm
                                }
                            } else {
                                onClose()
                            }
                        }, onWorkingChanged: { isWorking = $0 })
                    } else if let statusPhase = statusPhase ?? (isLoadingMeltQuote ? .processing : nil) {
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
                        switch step {
                        case .input:
                            // The method rows stop taking touches as a pasted
                            // or scanned destination moves the flow on.
                            inputContent
                                .transition(AnyTransition.opacity.combined(with: .leavesInert))
                        case .amount:
                            if let block = amountlessMeltBlock {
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
            .animation(CashuMotion.reflow, value: step)
            .animation(CashuMotion.reflow, value: locked != nil)
            .animation(CashuMotion.reflow, value: amountlessMeltBlock)
            .navigationTitle(connectMintRoute?.navigationTitle ?? "Send")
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
                } else if routedPresentation, statusPhase == nil {
                    // Receive-modal chrome: X abandons to the wallet; confirm
                    // reached from the amount step gets a back arrow instead.
                    // The status faces drop the leading control — Done owns
                    // dismissal there, and a swipe stays disabled mid-melt.
                    ToolbarItem(placement: .topBarLeading) {
                        if step == .confirm && !startedAtConfirm {
                            ConnectMintBackButton { backToAmount() }
                        } else {
                            // Takes Back's spot as the amount returns; a
                            // double tap on Back must not close the payment.
                            SheetCloseButton(action: onClose)
                                .disabled(isWorking)
                                .settlesBeforeTaps()
                        }
                    }
                }
            }
            .sheet(isPresented: $showingScanner) {
                ScannerWrapperView(onScanned: handleScannedDestination)
                    .environmentObject(walletManager)
                    .canvasSheetBackground()
            }
            .sheet(isPresented: $showingMintPicker) { mintPickerSheet }
            .sheet(item: $topUpContext) { context in
                CashuTopUpInvoiceSheet(context: context, onComplete: {
                    paidByTopUp(context)
                })
                .environmentObject(walletManager)
                .flatBottomSheetSurface()
            }
            .task(id: awaitedMeltQuoteID) {
                guard let quoteID = awaitedMeltQuoteID,
                      let outcome = await walletManager.awaitMeltFinalOutcome(quoteID: quoteID)
                else { return }
                applyMeltFinalOutcome(outcome, quoteID: quoteID)
            }
            .onChange(of: destination) { handleDestinationChange() }
            .onChange(of: currentAmountMint?.id) { _, _ in
                cancelMax()
                cachedMaxMeltQuote = nil
                maxFeedback = nil
                if step == .amount { errorMessage = nil }
            }
            .onChange(of: step) { _, _ in
                cancelMax()
                maxFeedback = nil
            }
            .onChange(of: entryUnit) { oldUnit, newUnit in
                cancelMax()
                maxFeedback = nil
                errorMessage = nil
                amountString = AmountFormatter.entryConverted(raw: amountString, from: oldUnit, to: newUnit)
            }
            .onAppear {
                // Confirm-first open (destination carries its amount): the
                // quote/fee preflight that continueFromAmount would have run.
                if startedAtConfirm && !didStartInitialConfirm {
                    didStartInitialConfirm = true
                    switch locked {
                    case .melt: fetchMeltQuote()
                    case .cashuRequest: recomputeFee()
                    case nil: break
                    }
                }

                guard !didConsumeInitialDestination,
                      let initialDestination,
                      !initialDestination.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { return }
                didConsumeInitialDestination = true
                suppressedValue = initialDestination.trimmingCharacters(in: .whitespacesAndNewlines)
                destination = initialDestination
                if autoAdvanceInitialDestination {
                    advanceNow(raw: initialDestination)
                }
            }
            .onDisappear {
                autoAdvanceTask?.cancel()
                feeTask?.cancel()
                maxTask?.cancel()
                cancelMeltQuote()
            }
        }
        // A typed destination still settling waits on the close: a close that
        // finishes drops it, so no payment sheet or claim page opens after the
        // user has put Send away, and a swipe let go of routes it.
        .onSheetClosingChange { closing in
            if closing {
                guard autoAdvanceTask != nil else { return }
                autoAdvanceTask?.cancel()
                autoAdvanceTask = nil
                advanceHeldForClose = true
            } else if advanceHeldForClose {
                advanceHeldForClose = false
                handleDestinationChange()
            }
        }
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
        // A stray swipe must not tear down the flow while the melt is executing.
        .interactiveDismissDisabled(step == .sending)
        .walletSheetSurface(fillsScreen: !prefersCompactSheet)
    }

    // MARK: Input step

    @ViewBuilder
    private var inputContent: some View {
        if (walletManager.bitcoinSnapshot?.confirmed ?? 0) > 0 {
            inputForm
        } else if walletManager.mints.isEmpty {
            noMintsState
        } else if !walletManager.hasAnyBalance {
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

            if let inputHint {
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
            TextField("Address, invoice, or Cashu Request", text: $destination, axis: .vertical)
                .font(.body)
                .lineLimit(1...4)
                .textInputAutocapitalization(.never)
                .autocorrectionDisabled()
                // Everything this field takes is plain ASCII, so the keyboard
                // opens on Latin letters whatever the language keyboard in use.
                .keyboardType(.asciiCapable)
                .returnClosesKeyboard($destination)

            if destination.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                if UIPasteboard.general.hasStrings {
                    // Shown only while the clipboard holds text. Paste and
                    // Clear trade places in one spot, so each waits out the
                    // swap before it takes a tap.
                    PasteTextLink(onPaste: pasteFromClipboard)
                        .settlesBeforeTaps()
                }
            } else {
                Button {
                    HapticFeedback.selection()
                    destination = ""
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
        Button(action: editRecipient) {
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
                onChooseMint: canChangeMint ? {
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
        case .cashuRequest(let summary):
            // Mirror the Lightning row: show the opaque request string, truncated. The
            // memo still surfaces in the confirm's dedicated Memo detail row.
            return PaymentRequestDecoder.middleTruncated(summary.encoded)
        }
    }

    private func editRecipient() {
        // The recipient can change before Pay, never under a payment.
        guard step == .amount || step == .confirm else { return }
        cancelMeltQuote()
        cachedMaxMeltQuote = nil
        HapticFeedback.selection()
        if let onEditDestination {
            onEditDestination()
            return
        }
        suppressedValue = destination.trimmingCharacters(in: .whitespacesAndNewlines)
        meltQuote = nil
        feeTask?.cancel()
        feeState = .idle
        errorMessage = nil
        withAnimation(CashuMotion.reflow) { step = .input }
    }

    // MARK: Auto-advance

    private func handleDestinationChange() {
        autoAdvanceTask?.cancel()
        autoAdvanceTask = nil
        let trimmed = destination.trimmingCharacters(in: .whitespacesAndNewlines)
        // Paste, scan, and pill-edit already advanced this exact value and may
        // have left a hint; this is only their echo, so keep it and don't bounce.
        if step == .input, let suppressed = suppressedValue, trimmed == suppressed { return }
        inputHint = nil
        guard step == .input else { return }
        suppressedValue = nil                      // text genuinely changed — resume
        guard !trimmed.isEmpty else { return }
        autoAdvanceTask = Task { @MainActor in
            try? await Task.sleep(nanoseconds: 400_000_000)
            guard !Task.isCancelled, step == .input,
                  destination.trimmingCharacters(in: .whitespacesAndNewlines) == trimmed else { return }
            autoAdvanceTask = nil
            let result = PaymentRequestDecoder.decode(
                trimmed, includeCashuPaymentRequests: true, preferCashuPaymentRequests: true
            )
            // A paused keystroke is not a submit. Continue auto-routing valid
            // destinations, but do not flash a generic error while typing.
            advance(result, raw: trimmed, showUnrecognizedHint: false)
        }
    }

    /// Skip the typing debounce — used for paste, scan, and recents (discrete,
    /// high-confidence events).
    private func advanceNow(raw: String) {
        autoAdvanceTask?.cancel()
        autoAdvanceTask = nil
        let result = PaymentRequestDecoder.decode(
            raw, includeCashuPaymentRequests: true, preferCashuPaymentRequests: true
        )
        advance(result, raw: raw)
    }

    /// Lock the destination and move to the right step. Setting `step` away from
    /// `.input` makes any in-flight debounce bail on its own re-check.
    private func advance(
        _ result: PaymentRequestDecodeResult,
        raw: String,
        showUnrecognizedHint: Bool = true
    ) {
        switch result {
        case .bolt11, .bolt12:
            // An amountless invoice no mint can pay as it stands still routes:
            // the payment sheet says why in place of the keypad, so this
            // compact sheet never grows a hint (its detent can't animate).
            let request = PaymentRequestDecoder.encodedLightningRequest(from: raw)
                ?? PaymentRequestParser.normalizeLightningRequest(raw)
            lockMelt(request: request, mode: .lightning, decoded: result)
            routeToPayment()   // fixed amount opens on confirm; amountless opens the keypad
        case .lightningAddress(let address):
            lockMelt(request: address, mode: .lightning, decoded: result)
            routeToPayment()
        case .onchain:
            lockMelt(request: raw, mode: .onchain, decoded: result)
            routeToPayment()
        case .cashuPaymentRequest(let summary):
            // Prefer ecash when a held mint can pay; otherwise fall back to a
            // bundled bolt11 (BIP-321) rather than dead-ending on an unheld mint.
            switch walletManager.routeForCashuPaymentRequest(summary, rawContent: raw) {
            case .payWithEcash, .acquireThenPay:
                locked = .cashuRequest(summary)
                activeRouteExplanation = nil
                fundingFee = nil
                selectedMint = nil
                errorMessage = nil
                routeToPayment()
            case .payBolt11Fallback(let bolt11):
                lockMelt(
                    request: bolt11,
                    mode: .lightning,
                    decoded: PaymentRequestDecoder.decode(bolt11),
                    routeExplanation: CashuRequestRouteExplanation(state: .lightningFallback)
                )
                routeToPayment()
            }
        case .unrecognized:
            if let token = TokenParser.normalizedToken(from: raw) {
                HapticFeedback.selection()
                onOpenReceiveToken(token)
            } else if showUnrecognizedHint {
                inputHint = "Unrecognized — try a Lightning address, invoice, Bitcoin address, or Cashu Request"
            }
        }
    }

    private func lockMelt(
        request: String,
        mode: MeltMode,
        decoded: PaymentRequestDecodeResult,
        routeExplanation: CashuRequestRouteExplanation? = nil
    ) {
        locked = .melt(request: request, mode: mode, decoded: decoded)
        activeRouteExplanation = routeExplanation
        selectedMint = nil
        meltQuote = nil
        cachedMaxMeltQuote = nil
        errorMessage = nil
    }

    /// Hand the locked destination to the routed payment sheet. Whether that
    /// sheet opens on the amount keypad or straight on confirm is the
    /// destination's call (`carriesAmount`); the compact input never grows a
    /// later step in place.
    private func routeToPayment() {
        HapticFeedback.selection()
        guard step == .input, let locked else { return }
        // The routed sheet is a fresh view: hand it the explanation too.
        onRoutePayment(locked, activeRouteExplanation)
    }

    // MARK: Amount step

    private var amountStep: some View {
        GeometryReader { proxy in
            ScrollView {
                VStack(spacing: 0) {
                    Spacer(minLength: 0)

                    // A note takes the conversion line under the amount.
                    CurrencyAmountDisplay(
                        sats: amountSats,
                        primary: $settings.amountDisplayPrimary,
                        entryRaw: amountString,
                        isDimmed: amountExceedsMintBalance,
                        note: amountStepNote,
                        holdsNoteLine: true
                    )
                    .animation(reduceMotion ? CashuMotion.crossFade : CashuMotion.flip, value: amountStepNote)

                    Spacer(minLength: 0)

                    // Keep the source selector in the same pre-keypad slot as Receive.
                    if let mint = currentAmountMint {
                        amountMintRow(mint)
                            // Aligned to the number pad below, not the CTA.
                            .padding(.horizontal, NumberPadMetrics.gutter)
                            .padding(.bottom, 8)
                    }

                    NumberPadAmountInput(amountString: Binding(
                        get: { amountString },
                        set: { value in
                            cancelMax()
                            cachedMaxMeltQuote = nil
                            errorMessage = nil
                            maxFeedback = nil
                            amountString = value
                        }
                    ), unit: entryUnit)
                        .padding(.horizontal, NumberPadMetrics.gutter)

                    Button(action: continueFromAmount) {
                        Text("Continue")
                    }
                    // Quiet tonal fill, matching Android's gray keypad CTA —
                    // the white ink stays reserved for the pay-confirm commit.
                    .flatSheetSecondaryButton()
                    .disabled(amountSats == 0 || amountExceedsMintBalance || isFindingMax)
                    // Confirm's Pay and Change Amount take this spot, so
                    // each arriving button waits out the swap.
                    .settlesBeforeTaps()
                    .padding(.horizontal)
                    .padding(.top, 12)
                    if amountExceedsMintBalance {
                        bitcoinTopUpButton(for: currentAmountMint, required: amountSats)
                            .padding(.horizontal)
                    }
                }
                .padding(.bottom, 16)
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
        let isMelt: Bool = { if case .melt = locked { return true }; return false }()
        return AmountEntryMintSelector(
            direction: .source,
            mint: mint,
            balanceText: AmountFormatter.sats(mint.balance, useBitcoinSymbol: settings.useBitcoinSymbol),
            // Gated on a spendable balance, matching Send Ecash — this row
            // offered a Max on an empty mint that filled in zero.
            onUseMax: mint.balance > 0 ? useMax : nil,
            isFindingMax: isFindingMax,
            maxHint: isMelt
                ? "Fill the amount with the most this mint can pay after the network fee"
                : AmountEntryMintSelector.grossMaxHint,
            onChooseMint: canChangeMint ? {
                HapticFeedback.selection()
                showingMintPicker = true
            } : nil
        )
    }

    /// Lightning and on-chain payments also spend the mint's fee reserve, so
    /// Max asks the mint what fits instead of filling the gross balance (which
    /// the confirm step would then reject). Cashu requests pay ecash: gross.
    private func useMax() {
        guard let mint = currentAmountMint else { return }
        HapticFeedback.selection()
        maxTask?.cancel()
        cachedMaxMeltQuote = nil
        guard case let .melt(request, mode, decoded) = locked else {
            fillAmount(sats: mint.balance)
            return
        }
        errorMessage = nil
        maxFeedback = nil
        isFindingMax = true
        let entryBeforeMax = amountString
        maxTask = Task { @MainActor in
            defer { if !Task.isCancelled { isFindingMax = false } }
            do {
                let payable = try await largestPayableMeltAmount(balance: mint.balance) { amount in
                    do {
                        let quote = try await requestMeltQuote(
                            request: request, mode: mode, decoded: decoded,
                            amount: amount, mintURL: mint.url
                        )
                        return .quote(quote)
                    } catch NFCPaymentError.insufficientBalance(let required, _) where required > mint.balance {
                        // The quote didn't fit; its required total is what we need.
                        return .insufficientBalance(requiredTotal: required)
                    }
                }
                // Typing or leaving the keypad meanwhile wins over a late result.
                guard !Task.isCancelled, step == .amount, amountString == entryBeforeMax,
                      currentAmountMint?.id == mint.id else { return }
                if let payable {
                    fillAmount(sats: payable.amount)
                    cachedMaxMeltQuote = CachedMaxMeltQuote(
                        request: request,
                        amount: payable.amount,
                        mintURL: mint.url,
                        quote: payable.quote
                    )
                    if payable.amount < mint.balance {
                        maxFeedback = "Amount adjusted for the network fee."
                    }
                } else {
                    presentError("This mint's balance can't cover the network fee for this payment." + (canChangeMint ? " Choose another mint." : ""), severity: .caution)
                }
            } catch {
                guard !Task.isCancelled, step == .amount, amountString == entryBeforeMax,
                      currentAmountMint?.id == mint.id else { return }
                presentError(from: error)
            }
        }
    }

    private func cancelMax() {
        maxTask?.cancel()
        maxTask = nil
        isFindingMax = false
    }

    private func fillAmount(sats: UInt64) {
        amountString = AmountFormatter.maxEntryString(maxSats: sats, unit: entryUnit)
    }

    private func continueFromAmount() {
        guard amountSats > 0, !amountExceedsMintBalance, !isFindingMax else { return }
        maxTask?.cancel()
        isFindingMax = false
        HapticFeedback.selection()
        // The preflight's first state changes ride in the step's animation: a
        // change made outside it in the same update turns the cross-fade into
        // a cut.
        switch locked {
        case .melt:
            withAnimation(CashuMotion.reflow) {
                step = .confirm
                fetchMeltQuote(allowCachedMaxQuote: true)
            }
        case .cashuRequest:
            withAnimation(CashuMotion.reflow) {
                step = .confirm
                recomputeFee()
            }
        case nil:
            break
        }
    }

    /// Confirm's back arrow. The quote/fee preflight belongs to the confirm
    /// face, so it is dropped on the way out — Continue re-runs it against
    /// whatever amount the user settles on.
    private func backToAmount() {
        HapticFeedback.selection()
        feeTask?.cancel()
        // Everything this tap changes rides in the one animation: a change made
        // outside it in the same update turns the cross-fade into a cut. The
        // error goes now, since the amount screen says it too; the quote and
        // fee are cleared once the confirm face has faded out as it was.
        withAnimation(CashuMotion.reflow) {
            cancelMeltQuote()
            errorMessage = nil
            step = .amount
        } completion: {
            guard step == .amount else { return }
            feeState = .idle
            meltQuote = nil
        }
    }

    /// Live over-balance on a melt's keypad: dims the amount, says so in the
    /// conversion line and holds Continue (Send Ecash and Android parity). Fees
    /// are settled on confirm. A Cashu Request can top up the mint it pays
    /// from, so its keypad never blocks on balance.
    private var amountExceedsMintBalance: Bool {
        guard case .melt = locked, let mint = currentAmountMint else { return false }
        return amountSats > 0 && amountSats > mint.balance
    }

    private var amountStepNote: AmountNote? {
        if amountExceedsMintBalance {
            // The mint row states the available balance, so repeating it
            // here would add visual noise.
            return AmountNote(text: "Insufficient balance", severity: .caution)
        }
        return errorMessage.map { AmountNote(text: $0, severity: errorSeverity) }
            ?? maxFeedback.map { AmountNote(text: $0, severity: .info) }
    }

    // MARK: Can't-pay step

    /// Set when this amountless invoice can't be paid from the mints held.
    /// The amount step then says why instead of a keypad that can't quote;
    /// read live, so funding a mint that can pay brings the keypad back.
    private var amountlessMeltBlock: AmountlessMeltBlock? {
        guard case .melt(_, _, let decoded) = locked else { return nil }
        return decoded.amountlessMeltBlock(payableBy: availableMeltMints)
    }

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

            if case .capableMintsEmpty(_, let mintURL?) = block {
                bitcoinTopUpButton(for: walletManager.mints.first { $0.url == mintURL }, required: nil)
                    .padding(.horizontal)
                    .padding(.bottom, 16)
            }

            if let title = block.transferActionTitle,
               case .capableMintsEmpty(_, let mintURL?) = block,
               let locked, let onTransferToMint {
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
        switch locked {
        case .melt:
            meltConfirmBody
        case .cashuRequest(let summary):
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
        let displayAmount = meltQuote?.amount ?? knownMeltAmount ?? 0
        let payButtonTitle = "Pay \(AmountFormatter.sats(displayAmount, useBitcoinSymbol: settings.useBitcoinSymbol))"
        // VoiceOver reads the unit as a word, never a bare ₿.
        let payButtonSpoken = "Pay \(AmountFormatter.satsParts(displayAmount, useBitcoinSymbol: settings.useBitcoinSymbol).spoken)"
        let canPay = meltQuote.map { hasSufficientBalance(for: $0) } ?? false
        let quotePending = meltQuote == nil && errorMessage == nil
        // A quote that landed but exceeds the mint's balance is the same user
        // situation as a mint refusing the quote for balance — both wear the
        // one centered caution face, never an inline banner on one platform
        // and a face on the other.
        let shortQuote = meltQuote.flatMap { hasSufficientBalance(for: $0) ? nil : $0 }
        // Both shortfall shapes — the mint refusing the quote for balance, and
        // a landed quote the balance can't cover — share one recovery CTA.
        let shortfall = shortQuote != nil
            || (meltQuote == nil && errorMessage != nil && errorShowsMintAction)
        return VStack(spacing: 0) {
            PayFlowScaffold {
                VStack(spacing: 8) {
                    if let quote = shortQuote {
                        ConfirmCautionFace(
                            message: "Not enough balance.",
                            detail: mintInfo(for: quote).map { mint in
                                "This mint holds \(AmountFormatter.sats(mint.balance, useBitcoinSymbol: settings.useBitcoinSymbol)); the payment reserves up to \(AmountFormatter.sats(quote.totalAmount, useBitcoinSymbol: settings.useBitcoinSymbol))."
                            }
                        )
                        .transition(.opacity)
                    } else if let quote = meltQuote {
                        CurrencyAmountDisplay(sats: quote.amount, primary: $settings.amountDisplayPrimary)
                            .transition(.opacity)
                    } else if let errorMessage {
                        ConfirmCautionFace(
                            message: errorMessage,
                            detail: errorShowsMintAction ? meltInsufficientDetail : nil
                        )
                        .transition(.opacity)
                    } else {
                        SpinnerRing()
                            .transition(.opacity)
                    }
                    if !quotePending {
                        confirmMintSelector(mint: meltQuote.flatMap(mintInfo(for:)) ?? activeMeltMint)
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
                            if let errorMessage {
                                errorNotice(errorMessage)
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
                    if !startedAtConfirm {
                        // re-enter an amount that leaves room for the fee…
                        Button(action: backToAmount) { Text("Change Amount") }
                            .flatSheetSecondaryButton()
                            .settlesBeforeTaps()
                    } else if meltCompatibleMints.count > 1 {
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
                        Button(action: payMelt) { Text(payButtonTitle) }
                            .flatSheetSecondaryButton()
                            .accessibilityLabel(payButtonSpoken)
                            .disabled(true)
                    }
                } else if meltQuote == nil {
                    // Quiet secondary, kept only for transient failures
                    // (network, mint down) where retrying can actually work.
                    Button(action: { fetchMeltQuote() }) { Text("Retry Quote") }
                        .flatSheetSecondaryButton()
                } else {
                    // Quiet tonal, like the Cashu request's Pay and Transfer's
                    // commit; Android's neutral fill is the same.
                    Button(action: payMelt) { Text(payButtonTitle) }
                        .flatSheetSecondaryButton()
                        .accessibilityLabel(payButtonSpoken)
                        .disabled(isWorking || !canPay)
                        .settlesBeforeTaps()
                }
            }
            .padding(.horizontal)
            if shortfall {
                bitcoinTopUpButton(for: activeMeltMint, required: shortQuote?.totalAmount ?? meltRequiredBalance)
                    .padding(.horizontal)
            }
        }
        .padding(.bottom, 16)
        .animation(CashuMotion.reflow, value: meltQuote != nil)
        .animation(CashuMotion.reflow, value: errorMessage != nil)
    }

    private var meltCompatibleMints: [MintInfo] {
        availableMeltMints.filter { $0.canMelt(meltPaymentMethod, amountless: meltIsAmountlessBolt11) }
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
            if let explanation = activeRouteExplanation {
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
        switch step {
        case .sending: return .processing
        case .sent:    return .success
        case .failed:
            let terminal: Bool
            if case .melt = locked { terminal = meltFailureIsTerminal } else { terminal = errorIsTerminal }
            return .failure(
                message: errorMessage ?? "Payment failed",
                isCaution: errorSeverity == .caution,
                isTerminal: terminal
            )
        case .confirm: return nil
        default:
            return nil
        }
    }

    /// Full-screen processing → success → failure status, preserving the payment
    /// facts as rows. Branches on the locked destination (melt vs Cashu request).
    private func statusView(_ phase: PaymentStatusView.Phase) -> some View {
        var rows: [PaymentStatusView.DetailRow] = []
        switch locked {
        case .melt(let request, _, let decoded):
            if let quote = meltQuote {
                let summary = MeltPaymentSummary(quote: quote, result: meltResult)
                // Status rows run Method → To → Amount →
                // fee → total → Mint) so both Lightning/on-chain pay screens read alike and the
                // rows stay stable through processing.
                rows.append(.init(label: "Method", value: meltPaymentMethod.displayName))
                if quote.paymentMethod == .onchain {
                    // The fixed 8…6 cut, as on the review before it.
                    rows.append(.init(label: "To", value: PaymentRequestDecoder.displayRequest(request, result: decoded)))
                }
                rows.append(.init(
                    label: "Amount",
                    isAmount: true,
                    value: AmountFormatter.sats(summary.amount, useBitcoinSymbol: settings.useBitcoinSymbol)
                ))
                if let explanation = activeRouteExplanation {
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
                if let mint = mintInfo(for: quote) ?? activeMeltMint {
                    rows.append(.init(label: "Mint", value: mint.name))
                }
            } else if errorShowsMintAction, let mint = activeMeltMint {
                // Insufficient-balance failure (no quote to summarise): show the mint and
                // what's actually there, so the shortfall reads as a fact, not a scold.
                rows.append(.init(label: "Mint", value: mint.name))
                rows.append(.init(
                    label: "Balance",
                    value: AmountFormatter.sats(mint.balance, useBitcoinSymbol: settings.useBitcoinSymbol)
                ))
            }
        case .cashuRequest(let creq):
            // Fixed slot order (matches CashuPaymentRequestPayView) so a late-resolving
            // value (the mint in the acquire path) fills its reserved slot in place
            // instead of inserting mid-list and shoving the rows below down. A
            // payment that cost nothing has no Fees row.
            let amount = paidTopUp?.amount ?? paymentAmountForCreq
            rows.append(.init(
                label: "Amount",
                isAmount: true,
                value: amount.map {
                    AmountFormatter.sats($0, useBitcoinSymbol: settings.useBitcoinSymbol)
                } ?? "",
                isPending: amount == nil
            ))
            rows.append(creqStatusMintRow)
            if let explanation = activeRouteExplanation {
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
            successTitle: meltSettlementPending ? "Payment Processing" : "Payment Sent!",
            settlementPending: meltSettlementPending,
            awaitingMint: errorAwaitsMint,
            fundsReturned: errorFundsReturned,
            failureCTA: meltSwitchMintCTA,
            onViewHistory: onViewHistory,
            onDone: onClose,
            onRetry: {
                withAnimation(CashuMotion.reflow) { step = .confirm }
                if meltRetryNeedsFreshQuote {
                    // CDK confirmed compensation, so the prior quote is no
                    // longer reused. Fetching a new quote is part of retry.
                    meltQuote = nil
                    fetchMeltQuote()
                }
            }
        )
    }

    // MARK: Melt quote + pay

    private func fetchMeltQuote(allowCachedMaxQuote: Bool = false) {
        guard case let .melt(request, mode, decoded) = locked else {
            cancelMeltQuote()
            return
        }
        guard let mint = activeMeltMint else {
            cancelMeltQuote()
            presentError("No mint supports \(meltPaymentMethod.displayName) payments.")
            return
        }
        let amount = amountSats
        if allowCachedMaxQuote,
           let cached = cachedMaxMeltQuote,
           cached.matches(request: request, amount: amount, mintURL: mint.url) {
            cancelMeltQuote()
            errorMessage = nil
            meltQuote = cached.quote
            if let resolved = mintInfo(for: cached.quote) { selectedMint = resolved }
            return
        }
        cachedMaxMeltQuote = nil
        // Retry Quote swaps the face too, so these animate wherever they run.
        withAnimation(CashuMotion.reflow) {
            cancelMeltQuote()
            isWorking = true
            errorMessage = nil
            meltQuote = nil
        }
        meltQuoteTask = Task { @MainActor in
            defer { if !Task.isCancelled { isWorking = false } }
            do {
                // Addresses have no amount of their own; invoices and offers may.
                let isAddress: Bool = {
                    if mode == .onchain { return true }
                    if case .lightningAddress = decoded { return true }
                    return false
                }()
                guard amount > 0 || !isAddress else { return }
                let quote = try await requestMeltQuote(
                    request: request, mode: mode, decoded: decoded,
                    amount: amount, mintURL: mint.url
                )
                guard !Task.isCancelled, step == .confirm else { return }
                // The quote landing swaps the waiting face for confirm. The
                // working flag clears in the same animation; left to the
                // `defer` it would land outside it and cut the swap.
                withAnimation(CashuMotion.reflow) {
                    isWorking = false
                    meltQuote = quote
                    if let resolved = mintInfo(for: quote) { selectedMint = resolved }
                }
            } catch {
                guard !Task.isCancelled else { return }
                // Quote creation is a preflight, not a payment. Keep its failure inline
                // on confirm so it can never be presented as a failed melt.
                withAnimation(CashuMotion.reflow) {
                    isWorking = false
                    presentError(from: error)
                }
            }
        }
    }

    /// One melt quote for the locked destination at `amount` (0 lets an
    /// invoice or offer that carries its own amount use it).
    private func requestMeltQuote(
        request: String,
        mode: MeltMode,
        decoded: PaymentRequestDecodeResult,
        amount: UInt64,
        mintURL: String
    ) async throws -> MeltQuoteInfo {
        switch mode {
        case .onchain:
            return try await walletManager.createOnchainMeltQuote(
                address: request, amount: amount, preferredMintURL: mintURL
            )
        case .lightning:
            if case .lightningAddress = decoded {
                return try await walletManager.createHumanReadableMeltQuote(
                    address: request, amount: amount, preferredMintURL: mintURL
                )
            }
            return try await walletManager.createMeltQuote(
                request: request,
                amount: amount > 0 ? amount : nil,
                preferredMintURL: mintURL
            )
        }
    }

    private func cancelMeltQuote() {
        meltQuoteTask?.cancel()
        meltQuoteTask = nil
        isWorking = false
    }

    private func payMelt() {
        guard step == .confirm, !isWorking, let quote = meltQuote else { return }
        HapticFeedback.impact(.medium)
        cachedMaxMeltQuote = nil
        errorMessage = nil
        meltRetryNeedsFreshQuote = false
        meltResult = nil
        withAnimation(CashuMotion.reflow) { step = .sending }
        Task { @MainActor in
            do {
                let result = try await walletManager.meltTokens(quoteId: quote.id, mintUrl: quote.mintUrl)
                meltResult = result
                // A payment the mint is still settling is followed to its end.
                awaitedMeltQuoteID = result.settlement == .pending ? quote.id : nil
                withAnimation(CashuMotion.reflow) { step = .sent }
            } catch {
                // Keep errorMessage set so the confirm screen's notice + switch-mint
                // CTA reappear when the user taps Try Again.
                presentError(from: error)
                meltRetryNeedsFreshQuote = error.meltRetryRequiresFreshQuote
                withAnimation(CashuMotion.reflow) { step = .failed }
            }
        }
    }

    // MARK: Melt mint helpers

    /// One mint means nothing to choose between, so the row drops its chevron
    /// and stops opening a picker that would list a single row.
    private var canChangeMint: Bool {
        if case .cashuRequest = locked { return candidateMints.count > 1 }
        return availableMeltMints.count > 1
    }

    private var availableMeltMints: [MintInfo] {
        walletManager.mints.isEmpty
            ? (walletManager.activeMint.map { [$0] } ?? [])
            : walletManager.mints
    }

    private var meltPaymentMethod: PaymentMethodKind {
        guard case let .melt(_, mode, decoded) = locked else { return .bolt11 }
        if mode == .onchain { return .onchain }
        if case .bolt12 = decoded { return .bolt12 }
        return .bolt11
    }

    /// An amountless BOLT11 can only go to mints advertising NUT-05 `amountless`.
    private var meltIsAmountlessBolt11: Bool {
        guard case let .melt(_, _, decoded) = locked else { return false }
        return decoded.isAmountlessBolt11
    }

    private var meltMinAmount: UInt64? { amountSats > 0 ? amountSats : nil }

    /// Amount known before the mint quote returns — from the invoice (bolt11/bolt12) or,
    /// for a Lightning address / on-chain send, the amount entered on the amount step. Lets
    /// the confirm show its amount hero while the quote is still in flight.
    private var knownMeltAmount: UInt64? {
        guard case let .melt(_, _, decoded) = locked else { return nil }
        switch decoded {
        case .bolt11(let amount, _), .bolt12(let amount, _):
            return amount ?? (amountSats > 0 ? amountSats : nil)
        default:
            return amountSats > 0 ? amountSats : nil
        }
    }

    private var activeMeltMint: MintInfo? {
        let compatible = meltCompatibleMints
        if let selectedMint, let match = compatible.first(where: { $0.id == selectedMint.id }) {
            return match
        }
        return recommendedMeltMint(minimumAmount: meltMinAmount)
    }

    private func recommendedMeltMint(minimumAmount: UInt64?) -> MintInfo? {
        let compatible = meltCompatibleMints
        guard !compatible.isEmpty else { return nil }
        let affordable = compatible.filter { mint in
            guard let minimumAmount else { return true }
            return mint.balance >= minimumAmount
        }
        let candidates = affordable.isEmpty ? compatible : affordable
        if let active = walletManager.activeMint, candidates.contains(where: { $0.id == active.id }) {
            return active
        }
        return MintSelection.sorted(candidates).first
    }

    private func mintInfo(for quote: MeltQuoteInfo) -> MintInfo? {
        walletManager.mints.first { $0.url == quote.mintUrl }
            ?? (walletManager.activeMint?.url == quote.mintUrl ? walletManager.activeMint : nil)
    }

    private func mintDisplayName(for quote: MeltQuoteInfo) -> String {
        mintInfo(for: quote)?.name ?? URL(string: quote.mintUrl)?.host ?? quote.mintUrl
    }

    private func hasSufficientBalance(for quote: MeltQuoteInfo) -> Bool {
        guard let balance = mintInfo(for: quote)?.balance else { return true }
        return balance >= quote.totalAmount
    }

    // MARK: Shared amount-entry helpers

    private var entryUnit: AmountDisplayPrimary {
        startsWithBitcoinAmount ? .sats : priceService.entryUnit(preferred: settings.amountDisplayPrimary)
    }

    private var amountSats: UInt64 { AmountFormatter.entrySats(raw: amountString, unit: entryUnit) }

    private var currentAmountMint: MintInfo? {
        switch locked {
        case .melt: return activeMeltMint
        case .cashuRequest: return selectedPaymentMint
        case nil: return nil
        }
    }

    // MARK: Mint picker (branches on the locked destination)

    @ViewBuilder
    private var mintPickerSheet: some View {
        switch locked {
        case .melt:
            MintSelectorSheet(
                selectedMint: $selectedMint,
                paymentMethod: meltPaymentMethod,
                amountlessBolt11: meltIsAmountlessBolt11,
                minimumAmount: meltMinAmount,
                onSelect: { mint in
                    selectedMint = mint
                    cachedMaxMeltQuote = nil
                    errorMessage = nil
                    if step == .confirm { fetchMeltQuote() }
                }
            )
            .environmentObject(walletManager)
        case .cashuRequest:
            MintSelectorSheet(
                selectedMint: $selectedMint,
                mints: candidateMints,
                minimumAmount: paymentAmountForCreq,
                onSelect: { mint in
                    selectedMint = mint
                    errorMessage = nil
                    recomputeFee()
                }
            )
            .environmentObject(walletManager)
        case nil:
            EmptyView()
        }
    }

    // MARK: Cashu-request confirm (ported from CashuPaymentRequestPayView)

    private var currentCreq: CashuPaymentRequestSummary? {
        if case .cashuRequest(let summary) = locked { return summary }
        return nil
    }

    private func creqConfirmBody(_ creq: CashuPaymentRequestSummary) -> some View {
        // Shared Pay-flow scaffold so the request facts sit at the same Y as the
        // processing / success screens.
        PayFlowScaffold {
            VStack(spacing: 8) {
                CurrencyAmountDisplay(
                    sats: paymentAmountForCreq ?? 0,
                    primary: $settings.amountDisplayPrimary
                )
                confirmMintSelector(mint: creqTopMint(creq))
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

                    if let errorMessage {
                        errorNotice(errorMessage)
                    }
                }
            }
            .padding(.horizontal)
            // A fee that turns out to be zero closes its row, and the notes
            // under the box move with it.
            .animation(reduceMotion ? CashuMotion.reducedFade : CashuMotion.reflow, value: creqShowsFeesRow)
        } footer: {
            if needsAcquire {
                bitcoinTopUpButton(for: selectedPaymentMint, required: paymentAmountForCreq)
                    .padding(.horizontal)
            }
            Button(action: payCreq) {
                Text(creqPayButtonTitle)
            }
            .flatSheetSecondaryButton()
            .disabled(!creqCanPay)
            // Pay sits where Continue and Try Again were: the second tap of a
            // double tap must not pay.
            .settlesBeforeTaps()
            .padding(.horizontal)
            .padding(.bottom, 16)
            .sheet(isPresented: $addMintChooserPresented) {
                AddMintToPaySheet(mints: currentCreq?.mints ?? []) { mintURL in
                    // A cheap guard: once a payment is under way, a pick
                    // cannot change the mint the button and route name.
                    guard step == .confirm else { return }
                    selectedAddMintURL = mintURL
                    if let amount = paymentAmountForCreq, amount > 0 {
                        runCreqAcquireAndPay(targetMintURL: mintURL, amount: amount)
                    }
                }
                .environmentObject(walletManager)
            }
        }
    }

    private func bitcoinTopUpButton(for mint: MintInfo?, required: UInt64?) -> some View {
        BitcoinTopUpButton(mint: mint, required: required, onTopUp: onBitcoinTopUp)
    }

    private func payCreq() {
        // One payment at a time: a fast second tap before redraw must not start
        // a second Cashu Request payment over the first.
        guard step == .confirm else { return }
        // Can't pay from current ecash — add/fund the target mint, then pay.
        if needsAcquire {
            if acquireAddsNewMint, let creq = currentCreq, creq.mints.count > 1, selectedAddMintURL == nil {
                addMintChooserPresented = true
                return
            }
            guard let target = acquireTargetURL, let amount = paymentAmountForCreq, amount > 0 else { return }
            runCreqAcquireAndPay(targetMintURL: target, amount: amount)
            return
        }

        guard let creq = currentCreq, creqCanPay, let mint = selectedPaymentMint else { return }
        activeRouteExplanation = creqRouteExplanation
        HapticFeedback.impact(.medium)
        errorMessage = nil
        withAnimation(CashuMotion.reflow) {
            fundingFee = nil
            step = .sending
        }
        Task { @MainActor in
            do {
                try await walletManager.payCashuPaymentRequest(
                    encoded: creq.encoded,
                    customAmountSats: creq.amount == nil ? paymentAmountForCreq : nil,
                    preferredMintURL: mint.url
                )
                withAnimation(CashuMotion.reflow) { step = .sent }
            } catch {
                presentError(from: error, tracksMeltSettlement: false)
                withAnimation(CashuMotion.reflow) { step = .failed }
            }
        }
    }

    /// The top-up sheet paid the request: it slides down as the success face
    /// takes the confirm face's place, and Done closes Send as after any payment.
    private func paidByTopUp(_ context: TopUpContext) {
        // A payment started since (the sheet swiped away mid-pay, then Pay)
        // reports its own outcome.
        guard step != .sending, step != .sent else {
            topUpContext = nil
            return
        }
        // One transaction: a change made outside it in the same update would
        // turn the face swap into a cut.
        withAnimation(CashuMotion.reflow) {
            topUpContext = nil
            paidTopUp = context
            fundingFee = nil
            activeRouteExplanation = context.routeExplanation
            errorMessage = nil
            step = .sent
        }
    }

    /// Add/fund the target mint over Lightning, then pay the request. Falls back
    /// to a top-up QR (`NeedsExternalTopUp`) when no held mint can bankroll it.
    private func runCreqAcquireAndPay(targetMintURL: String, amount: UInt64) {
        // One payment at a time. Taps skip the closing chooser and land on the
        // pay screen beneath it, so a quick second Pay must not start a second
        // payment over the first.
        guard step == .confirm, let creq = currentCreq else { return }
        activeRouteExplanation = creqRouteExplanation
        HapticFeedback.impact(.medium)
        errorMessage = nil
        withAnimation(CashuMotion.reflow) {
            fundingFee = .awaiting
            step = .sending
        }
        Task { @MainActor in
            do {
                let funding = try await walletManager.addMintAndPayCashuRequest(
                    creq,
                    amount: amount,
                    targetMintURL: targetMintURL,
                    onStage: { _ in }
                )
                withAnimation(CashuMotion.reflow) {
                    fundingFee = .finished(funding)
                    step = .sent
                }
            } catch let topUp as NeedsExternalTopUp {
                // No held mint can fund it — return to confirm, then show the top-up QR.
                withAnimation(CashuMotion.reflow) {
                    fundingFee = nil
                    step = .confirm
                }
                try? await Task.sleep(nanoseconds: 300_000_000)
                // A Back, close or second Pay in that beat has moved on from
                // this confirm face, so the top-up it led to is no longer wanted.
                guard step == .confirm else { return }
                topUpContext = TopUpContext(
                    summary: creq,
                    amount: amount,
                    targetMintURL: topUp.targetMintURL,
                    quote: topUp.targetQuote
                )
            } catch let settling as MintSettling {
                presentError(
                    "Still settling — your balance will update shortly. Try again in a moment.",
                    severity: .caution
                )
                withAnimation(CashuMotion.reflow) {
                    fundingFee = .finished(settling.funding)
                    step = .failed
                }
            } catch {
                // Never track a funding melt's settlement as request success:
                // the funding melt only pays our target mint, not the recipient.
                presentError(from: error, tracksMeltSettlement: false)
                withAnimation(CashuMotion.reflow) {
                    // A failure after the funding transfer loses its result.
                    fundingFee = .finished(nil)
                    step = .failed
                }
            }
        }
    }

    private var paymentAmountForCreq: UInt64? {
        guard let creq = currentCreq else { return nil }
        return creq.amount ?? (amountSats > 0 ? amountSats : nil)
    }

    private var creqCanPay: Bool {
        guard let creq = currentCreq, creq.isSatUnit, !isWorking else { return false }
        guard let amount = paymentAmountForCreq, amount > 0 else { return false }
        if needsAcquire { return true }
        guard let mint = selectedPaymentMint else { return false }
        return mint.balance >= amount
    }

    private var candidateMints: [MintInfo] {
        guard let creq = currentCreq else { return [] }
        return MintSelection.matching(walletManager.mints, requestedURLs: creq.mints)
    }

    private var selectedPaymentMint: MintInfo? {
        if let selectedMint, let match = candidateMints.first(where: { $0.id == selectedMint.id }) {
            return match
        }
        return recommendedPaymentMint()
    }

    private func recommendedPaymentMint() -> MintInfo? {
        guard !candidateMints.isEmpty else { return nil }
        let candidates: [MintInfo]
        if let amount = paymentAmountForCreq, amount > 0 {
            let affordable = candidateMints.filter { $0.balance >= amount }
            candidates = affordable.isEmpty ? candidateMints : affordable
        } else {
            candidates = candidateMints
        }
        if let active = walletManager.activeMint, let match = candidates.first(where: { $0.id == active.id }) {
            return match
        }
        return MintSelection.sorted(candidates).first
    }



    private func extractMintHost(_ url: String) -> String { URL(string: url)?.host ?? url }

    // creq "add mint & pay" recovery

    /// The mint URL to acquire ecash at when the request can't be paid from current
    /// ecash: a held-but-underfunded required mint → that mint; nothing held → a
    /// requested mint to add. Nil when already payable or when there's nothing to
    /// target (any-mint request with nothing held).
    private var acquireTargetURL: String? {
        guard let creq = currentCreq, creq.isSatUnit,
              let amount = paymentAmountForCreq, amount > 0 else { return nil }
        if let mint = selectedPaymentMint {
            return mint.balance >= amount ? nil : mint.url
        }
        guard !creq.mints.isEmpty else { return nil }
        if creq.mints.count == 1 { return creq.mints.first }
        return selectedAddMintURL ?? creq.mints.first
    }

    /// The target mint as the wallet names it: by its held name, so the pay
    /// button and the Mint row agree, and by its host only while the wallet
    /// doesn't hold it (a payment that adds the mint picks up its name).
    private var acquireTargetName: String? {
        guard let url = acquireTargetURL else { return nil }
        let target = MintURLIdentity.normalized(url)
        if let mint = walletManager.mints.first(where: { MintURLIdentity.normalized($0.url) == target }),
           !mint.name.isEmpty {
            return mint.name
        }
        return extractMintHost(url)
    }
    private var needsAcquire: Bool { acquireTargetURL != nil }
    private var acquireAddsNewMint: Bool { selectedPaymentMint == nil }

    private var creqRouteExplanation: CashuRequestRouteExplanation? {
        guard let creq = currentCreq, creq.isSatUnit, paymentAmountForCreq != nil else {
            return CashuRequestRouteExplanation(state: .unavailable)
        }
        guard needsAcquire else {
            return CashuRequestRouteExplanation(state: .compatibleMint)
        }
        let state: CashuRequestRouteExplanation.State = acquireAddsNewMint
            ? .addRequestedMint(targetMintURL: acquireTargetURL)
            : .topUpTargetMint(targetMintURL: acquireTargetURL)
        return CashuRequestRouteExplanation(state: state)
    }

    private var creqPayButtonTitle: String {
        guard needsAcquire else { return "Pay" }
        if acquireAddsNewMint {
            if let creq = currentCreq, creq.mints.count > 1, selectedAddMintURL == nil {
                return "Add a mint & pay"
            }
            return acquireTargetName.map { "Add \($0) & pay" } ?? "Add mint & pay"
        }
        return acquireTargetName.map { "Fund \($0) & pay" } ?? "Fund mint & pay"
    }

    // creq fee

    private func recomputeFee() {
        feeTask?.cancel()
        guard let creq = currentCreq, creq.isSatUnit,
              let mint = selectedPaymentMint,
              let amount = paymentAmountForCreq, amount > 0 else {
            feeState = .idle
            return
        }
        if let ppk = feePpkByMint[mint.url], ppk == 0 {
            feeState = .free
            return
        }
        feeState = .loading
        let mintURL = mint.url
        feeTask = Task { @MainActor in
            try? await Task.sleep(nanoseconds: 250_000_000)
            if Task.isCancelled { return }
            let ppk: UInt64?
            if let cached = feePpkByMint[mintURL] {
                ppk = cached
            } else {
                ppk = await walletManager.mintInputFeePpk(mintURL: mintURL)
                if let ppk { feePpkByMint[mintURL] = ppk }
            }
            if Task.isCancelled { return }
            guard let ppk else { feeState = .unavailable; return }
            if ppk == 0 { feeState = .free; return }
            let fee = await walletManager.estimateCashuPaymentFee(amountSats: amount, mintURL: mintURL)
            if Task.isCancelled { return }
            feeState = fee.map { $0 == 0 ? .free : .amount($0) } ?? .unavailable
        }
    }

    /// The paying mint as a status detail row, always present so its slot is reserved:
    /// the held mint's name; in the acquire path the target host; a spinner only if
    /// neither is known yet.
    private var creqStatusMintRow: PaymentStatusView.DetailRow {
        if let paidTopUp {
            return .init(label: "Mint", value: paidTopUp.mintName(in: walletManager.mints))
        }
        if let mint = selectedPaymentMint {
            return .init(label: "Mint", value: mint.name)
        }
        if let host = acquireTargetName {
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
        if paidTopUp != nil {
            return .init(label: "Fees", value: "Unavailable")
        }
        if let fundingFee {
            if fundingFee.isFree { return nil }
            guard let text = fundingFee.text(format: {
                AmountFormatter.sats($0, useBitcoinSymbol: settings.useBitcoinSymbol)
            }) else {
                return .init(label: "Fees", value: "", isPending: true)
            }
            return .init(label: "Fees", value: text)
        }
        switch feeState {
        case .loading:
            return .init(label: "Fees", value: "", isPending: true)
        case .free:
            return nil
        case .amount(let fee):
            return .init(
                label: "Fees",
                value: AmountFormatter.sats(fee, useBitcoinSymbol: settings.useBitcoinSymbol)
            )
        case .idle:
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
        guard let selected = selectedPaymentMint else {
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
                if let explanation = creqRouteExplanation {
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
            if needsAcquire {
                creqActionableMintRow(host: mint.name, subtitle: "Balance too low — fund to pay")
            } else {
                mintDetailRow(label: "Mint", mint: mint, switchable: false)
            }
        case .unavailable(let hosts):
            // Recoverable: add the required mint and fund it — a neutral action, not a warning.
            if needsAcquire {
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
        if needsAcquire { return true }
        switch feeState {
        case .free: return false
        case .loading, .amount, .idle, .unavailable: return true
        }
    }

    private var creqFeesRow: some View {
        PaymentDetailPair(label: "Fees") {
            creqFeeValueText
        }
        .paymentDetailRow()
        .accessibilityElement(children: .combine)
    }

    @ViewBuilder
    private var creqFeeValueText: some View {
        if needsAcquire {
            // Funding the mint routes over Lightning, which always carries a fee;
            // the exact reserve is confirmed during the transfer and in History.
            Text("Network fee").fontWeight(.regular).foregroundStyle(.secondary)
        } else {
            switch feeState {
            case .amount(let fee):
                Text(AmountFormatter.sats(fee, useBitcoinSymbol: settings.useBitcoinSymbol))
                    .fontWeight(.regular)
            case .idle:
                Text("—").foregroundStyle(.secondary)
            case .unavailable:
                Text("Unavailable").foregroundStyle(.secondary)
            case .loading:
                ProgressView().controlSize(.mini)
            case .free:
                // No row (`creqShowsFeesRow`).
                EmptyView()
            }
        }
    }

    // MARK: Input actions

    private func openScanner() {
        HapticFeedback.selection()
        showingScanner = true
    }

    private func handleScannedDestination(_ scanned: String) {
        let trimmed = scanned.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return }
        suppressedValue = trimmed
        destination = trimmed
        advanceNow(raw: trimmed)
    }

    private func pasteFromClipboard(_ content: String) {
        let trimmed = content.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return }
        HapticFeedback.selection()
        suppressedValue = trimmed
        destination = trimmed
        advanceNow(raw: trimmed)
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
            existingURLs: Set(walletManager.mints.map(\.url)),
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

struct BitcoinSendView<MintFlow: View>: View {
    @EnvironmentObject private var walletManager: WalletManager
    @State private var source: Source?
    @State private var amount: String
    @State private var review: BitcoinWallet.SendReview?
    @State private var isReviewing = false
    @State private var isSending = false
    @State private var accepted: Bool?
    @State private var notice: String?

    private enum Source { case wallet, mint }
    private let payment: BitcoinWallet.PaymentRequest?
    private let offersMint: Bool
    private let onClose: () -> Void
    private let onViewHistory: () -> Void
    private let viaMint: (UInt64?) -> MintFlow

    init(request: String, offersMint: Bool, onClose: @escaping () -> Void,
         onViewHistory: @escaping () -> Void, @ViewBuilder viaMint: @escaping (UInt64?) -> MintFlow) {
        self.offersMint = offersMint
        self.onClose = onClose
        self.onViewHistory = onViewHistory
        self.viaMint = viaMint
        let payment = Result { try BitcoinWallet.PaymentRequest(request) }
        self.payment = try? payment.get()
        _source = State(initialValue: offersMint ? nil : .wallet)
        _amount = State(initialValue: (try? payment.get().amount).map(String.init) ?? "")
        if case .failure(let error) = payment {
            _notice = State(initialValue: BitcoinWallet.sendErrorMessage(error))
        }
    }

    var body: some View {
        if source == .mint {
            viaMint(payment?.amount)
        } else {
            NavigationStack {
                Group {
                    if let review, isSending || accepted != nil {
                        submissionStatus(review)
                    } else if let review {
                        reviewContent(review)
                    } else if let payment, source == .wallet {
                        amountContent(payment)
                    } else if let payment {
                        sourcePicker(payment)
                    } else if let notice {
                        InlineNotice(message: notice, severity: .caution).padding()
                    }
                }
                .navigationTitle("Send Bitcoin")
                .navigationBarTitleDisplayMode(.inline)
                .toolbar {
                    if !isSending && accepted == nil {
                        ToolbarItem(placement: .topBarLeading) {
                            if review != nil || (source == .wallet && offersMint) {
                                ConnectMintBackButton {
                                    if review != nil { review = nil } else { source = nil }
                                    isReviewing = false
                                    notice = nil
                                }
                            } else {
                                SheetCloseButton(action: onClose)
                            }
                        }
                    }
                }
            }
            .task(id: isReviewing) {
                guard isReviewing, let payment, let sats = UInt64(amount) else { return }
                do {
                    let draft = try await walletManager.reviewBitcoinSend(address: payment.address, amount: sats)
                    try Task.checkCancellation()
                    review = draft
                } catch is CancellationError {
                    return
                } catch {
                    notice = BitcoinWallet.sendErrorMessage(error)
                }
                isReviewing = false
            }
            .interactiveDismissDisabled(isSending)
            .walletSheetSurface(fillsScreen: true)
        }
    }

    private func sourcePicker(_ payment: BitcoinWallet.PaymentRequest) -> some View {
        ScrollView {
            VStack(spacing: 12) {
                PaymentDetailTextRow(label: "To", value: payment.address)
                MethodActionRow(icon: "bitcoinsign", title: "Bitcoin wallet", subtitle: walletManager.bitcoinChain.description,
                                accessibilityLabel: "Bitcoin wallet. \(walletManager.bitcoinChain.description)") { source = .wallet }
                MethodActionRow(icon: "banknote", title: "Via mint", subtitle: "Pay with ecash",
                                accessibilityLabel: "Via mint. Pay with ecash") { source = .mint }
            }
            .padding()
        }
    }

    private func amountContent(_ payment: BitcoinWallet.PaymentRequest) -> some View {
        AmountEntryColumn {
            Spacer(minLength: 16)
            PaymentDetailTextRow(label: "To", value: payment.address)
            Text(formatted(UInt64(amount) ?? 0))
                .cashuText(.amountConfirm)
                .padding(.top, 16)
            PaymentDetailTextRow(label: "Available Bitcoin", value: formatted(walletManager.bitcoinSnapshot?.confirmed ?? 0))
            Text(walletManager.bitcoinChain.description).foregroundStyle(.secondary)
            if let notice { InlineNotice(message: notice, severity: .caution) }
            Spacer(minLength: 16)
            if payment.amount == nil {
                NumberPadAmountInput(amountString: $amount, unit: .sats)
                    .disabled(isReviewing)
            }
            Button {
                notice = nil
                isReviewing = true
            } label: {
                LoadingButtonLabel(title: "Continue", isLoading: isReviewing)
            }
            .flatSheetSecondaryButton()
            .disabled(isReviewing || (UInt64(amount) ?? 0) == 0)
            .padding(.vertical, 16)
        }
        .padding(.horizontal)
    }

    private func reviewContent(_ review: BitcoinWallet.SendReview) -> some View {
        PayFlowScaffold {
            Text(formatted(review.amount)).cashuText(.amountConfirm)
        } details: {
            VStack(spacing: 0) {
                PaymentDetailTextRow(label: "From", value: "Bitcoin wallet · \(walletManager.bitcoinChain.label)")
                PaymentDetailTextRow(label: "To", value: review.address)
                PaymentDetailTextRow(label: "Fee rate", value: "\(review.feeRate) sat/vB")
                PaymentDetailTextRow(label: "Miner fee", value: formatted(review.fee))
                PaymentDetailTextRow(label: "Total", value: formatted(review.amount + review.fee))
                if let notice { InlineNotice(message: notice, severity: .caution) }
            }
            .padding(.horizontal)
        } footer: {
            Button("Send Bitcoin") {
                guard !isSending else { return }
                isSending = true
                Task {
                    defer { isSending = false }
                    do {
                        accepted = try await walletManager.sendBitcoin(review)
                    } catch {
                        self.review = nil
                        notice = BitcoinWallet.sendErrorMessage(error)
                    }
                }
            }
            .flatSheetSecondaryButton()
            .padding(.horizontal)
            .padding(.bottom, 16)
        }
    }

    private func submissionStatus(_ review: BitcoinWallet.SendReview) -> some View {
        PaymentStatusView(
            details: [.init(label: "Amount", value: formatted(review.amount)),
                      .init(label: "Miner fee", value: formatted(review.fee))],
            phase: accepted == nil ? .processing : .success,
            processingTitle: "Sending Bitcoin…",
            successTitle: accepted == true ? "Bitcoin sent" : "Broadcast pending",
            settlementPending: true,
            settlementMessage: accepted == true ? "Waiting for confirmation" : "Check this payment in History before sending again.",
            successCTA: accepted.map { _ in .init(title: "View in History", action: onViewHistory) },
            onDone: onClose,
            onRetry: onViewHistory
        )
    }

    private func formatted(_ sats: UInt64) -> String {
        AmountFormatter.sats(sats, useBitcoinSymbol: false)
    }
}

struct BitcoinTopUpButton: View {
    @EnvironmentObject private var walletManager: WalletManager

    let mint: MintInfo?
    let required: UInt64?
    let onTopUp: ((String, UInt64?) -> Void)?

    var body: some View {
        if let mint, mint.supportsBitcoinDeposit, let onTopUp, walletManager.canReceiveBitcoin,
           (walletManager.bitcoinSnapshot?.confirmed ?? 0) > 0 {
            Button("Top up with Bitcoin") {
                let shortfall = required.flatMap { $0 > mint.balance ? $0 - mint.balance : nil }
                onTopUp(mint.url, shortfall)
            }
            .flatSheetSecondaryButton()
        }
    }
}

struct MoveBitcoinToEcashView: View {
    @EnvironmentObject private var walletManager: WalletManager
    @State private var selectedMint: MintInfo?
    @State private var showsMintPicker = false
    @State private var amount: String
    @State private var review: BitcoinWallet.DepositReview?
    @State private var isReviewing = false
    @State private var isSending = false
    @State private var accepted: Bool?
    @State private var notice: String?

    let mintURL: String?
    let onClose: () -> Void
    let onViewHistory: () -> Void

    init(mintURL: String?, amount: UInt64?, onClose: @escaping () -> Void, onViewHistory: @escaping () -> Void) {
        self.mintURL = mintURL
        self.onClose = onClose
        self.onViewHistory = onViewHistory
        _amount = State(initialValue: amount.map(String.init) ?? "")
    }

    private var mints: [MintInfo] { walletManager.mints.filter(\.supportsBitcoinDeposit) }

    private var mint: MintInfo? {
        let url = selectedMint?.url ?? mintURL ?? walletManager.activeMint?.url
        return mints.first { $0.url == url } ?? mints.first
    }

    var body: some View {
        NavigationStack {
            Group {
                if let review, isSending || accepted != nil {
                    status(review)
                } else if let review {
                    confirmation(review)
                } else if let mint {
                    amountEntry(mint)
                } else {
                    NativeEmptyState(title: "No deposit mint", systemImage: "bitcoinsign.bank.building",
                                     description: "Add a mint on \(walletManager.bitcoinChain.label) that accepts Bitcoin deposits.")
                }
            }
            .navigationTitle("Move to ecash")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                if !isSending, accepted == nil {
                    ToolbarItem(placement: .topBarLeading) {
                        if review != nil {
                            ConnectMintBackButton { review = nil }
                        } else {
                            SheetCloseButton(action: onClose)
                        }
                    }
                }
            }
            .sheet(isPresented: $showsMintPicker) {
                MintSelectorSheet(selectedMint: $selectedMint, mints: mints)
                    .environmentObject(walletManager)
            }
        }
        .task(id: isReviewing) {
            guard isReviewing, let mint, let sats = UInt64(amount) else { return }
            defer { isReviewing = false }
            do {
                let draft = try await walletManager.reviewBitcoinDeposit(mintURL: mint.url, amount: sats)
                try Task.checkCancellation()
                review = draft
            } catch is CancellationError {
                return
            } catch {
                notice = error is WalletError ? error.userFacingWalletMessage : BitcoinWallet.sendErrorMessage(error)
            }
        }
        .interactiveDismissDisabled(isSending)
        .walletSheetSurface(fillsScreen: true)
    }

    private func amountEntry(_ mint: MintInfo) -> some View {
        AmountEntryColumn {
            Spacer(minLength: 16)
            Text(sats(UInt64(amount) ?? 0)).cashuText(.amountConfirm)
            PaymentDetailTextRow(label: "Available Bitcoin", value: sats(walletManager.bitcoinSnapshot?.confirmed ?? 0))
            AmountEntryMintSelector(direction: .destination, mint: mint,
                                    onChooseMint: mints.count > 1 ? { showsMintPicker = true } : nil)
                .disabled(isReviewing)
            Text(walletManager.bitcoinChain.description).foregroundStyle(.secondary)
            if let notice { InlineNotice(message: notice, severity: .caution) }
            Spacer(minLength: 16)
            NumberPadAmountInput(amountString: $amount, unit: .sats)
                .disabled(isReviewing)
            Button {
                notice = nil
                isReviewing = true
            } label: {
                LoadingButtonLabel(title: "Continue", isLoading: isReviewing)
            }
            .flatSheetSecondaryButton()
            .disabled(isReviewing || (UInt64(amount) ?? 0) == 0)
            .padding(.vertical, 16)
        }
        .padding(.horizontal)
    }

    private func confirmation(_ review: BitcoinWallet.DepositReview) -> some View {
        PayFlowScaffold {
            Text(sats(review.send.amount)).cashuText(.amountConfirm)
        } details: {
            VStack(spacing: 0) {
                PaymentDetailTextRow(label: "From", value: "Bitcoin wallet · \(walletManager.bitcoinChain.label)")
                PaymentDetailTextRow(label: "To", value: mintName(review))
                PaymentDetailTextRow(label: "Miner fee", value: sats(review.send.fee))
                PaymentDetailTextRow(label: "Total", value: sats(review.send.amount + review.send.fee))
                PaymentDetailTextRow(label: "Confirmations", value: review.confirmations.map(String.init) ?? "Set by the mint")
            }
            .padding(.horizontal)
        } footer: {
            Button("Move to ecash") {
                guard !isSending else { return }
                isSending = true
                Task {
                    defer { isSending = false }
                    do {
                        accepted = try await walletManager.sendBitcoin(review.send, deposit: review.deposit)
                    } catch {
                        self.review = nil
                        notice = BitcoinWallet.sendErrorMessage(error)
                    }
                }
            }
            .flatSheetSecondaryButton()
            .padding(.horizontal)
            .padding(.bottom, 16)
        }
    }

    private func status(_ review: BitcoinWallet.DepositReview) -> some View {
        let issued = walletManager.hasIssuedBitcoinDeposit(quoteID: review.deposit.quoteID)
        return PaymentStatusView(
            details: [.init(label: "Amount", isAmount: true, value: sats(review.send.amount)),
                      .init(label: "Mint", value: mintName(review)),
                      .init(label: "Miner fee", value: sats(review.send.fee))],
            phase: accepted == nil ? .processing : .success,
            processingTitle: "Sending Bitcoin…",
            successTitle: issued ? "Ecash added" : (accepted == true ? "Waiting for the mint" : "Broadcast pending"),
            settlementPending: !issued,
            settlementMessage: accepted == true ? "The mint issues ecash after its required confirmations." :
                "Check this transfer in History before sending again.",
            successCTA: accepted.map { _ in .init(title: "View in History", action: onViewHistory) },
            onDone: onClose,
            onRetry: onViewHistory
        )
        .task(id: accepted) {
            guard accepted != nil else { return }
            await walletManager.monitorDisplayedMintQuote(quoteID: review.deposit.quoteID, homeHaptic: false)
        }
    }

    private func mintName(_ review: BitcoinWallet.DepositReview) -> String {
        MintInfo.displayName(for: review.deposit.mintURL, in: walletManager.mints)
    }

    private func sats(_ amount: UInt64) -> String {
        AmountFormatter.sats(amount, useBitcoinSymbol: false)
    }
}

struct MoveEcashToBitcoinView: View {
    @EnvironmentObject private var walletManager: WalletManager
    @State private var selectedMint: MintInfo?
    @State private var showsMintPicker = false
    @State private var amount = ""
    @State private var review: BitcoinWallet.PayoutReview?
    @State private var isReviewing = false
    @State private var isSubmitting = false
    @State private var submitted = false
    @State private var notice: String?

    let onClose: () -> Void
    let onViewHistory: () -> Void

    private var mints: [MintInfo] { walletManager.bitcoinPayoutMints }
    private var mint: MintInfo? {
        let url = selectedMint?.url ?? walletManager.activeMint?.url
        return mints.first { $0.url == url } ?? mints.first
    }

    var body: some View {
        NavigationStack {
            Group {
                if let review, isSubmitting || submitted {
                    status(review)
                } else if let review {
                    confirmation(review)
                } else if let mint {
                    amountEntry(mint)
                } else {
                    NativeEmptyState(title: "No payout mint", systemImage: "bitcoinsign.bank.building",
                                     description: "Fund a mint on \(walletManager.bitcoinChain.label) that offers Bitcoin payouts.")
                }
            }
            .navigationTitle("Move to Bitcoin")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                if !isSubmitting, !submitted {
                    ToolbarItem(placement: .topBarLeading) {
                        if review != nil {
                            ConnectMintBackButton { review = nil }
                        } else {
                            SheetCloseButton(action: onClose)
                        }
                    }
                }
            }
            .sheet(isPresented: $showsMintPicker) {
                MintSelectorSheet(selectedMint: $selectedMint, mints: mints)
                    .environmentObject(walletManager)
            }
        }
        .task(id: isReviewing) {
            guard isReviewing, let mint, let sats = UInt64(amount) else { return }
            defer { isReviewing = false }
            do {
                let draft = try await walletManager.reviewBitcoinPayout(mintURL: mint.url, amount: sats)
                try Task.checkCancellation()
                review = draft
            } catch is CancellationError {
                return
            } catch {
                notice = error.userFacingWalletMessage
            }
        }
        .interactiveDismissDisabled(isSubmitting)
        .walletSheetSurface(fillsScreen: true)
    }

    private func amountEntry(_ mint: MintInfo) -> some View {
        AmountEntryColumn {
            Spacer(minLength: 16)
            Text(sats(UInt64(amount) ?? 0)).cashuText(.amountConfirm)
            PaymentDetailTextRow(label: "Available ecash", value: sats(mint.balance))
            AmountEntryMintSelector(direction: .source, mint: mint,
                                    onChooseMint: mints.count > 1 ? { showsMintPicker = true } : nil)
                .disabled(isReviewing)
            Text(walletManager.bitcoinChain.description).foregroundStyle(.secondary)
            if let notice { InlineNotice(message: notice, severity: .caution) }
            Spacer(minLength: 16)
            NumberPadAmountInput(amountString: $amount, unit: .sats)
                .disabled(isReviewing)
            Button {
                notice = nil
                isReviewing = true
            } label: {
                LoadingButtonLabel(title: "Continue", isLoading: isReviewing)
            }
            .flatSheetSecondaryButton()
            .disabled(isReviewing || (UInt64(amount) ?? 0) == 0)
            .padding(.vertical, 16)
        }
        .padding(.horizontal)
    }

    private func confirmation(_ review: BitcoinWallet.PayoutReview) -> some View {
        PayFlowScaffold {
            Text(sats(review.quote.amount)).cashuText(.amountConfirm)
        } details: {
            VStack(spacing: 0) {
                PaymentDetailTextRow(label: "From", value: mintName(review))
                PaymentDetailTextRow(label: "To", value: "Bitcoin wallet · \(walletManager.bitcoinChain.label)")
                PaymentDetailTextRow(label: "Bitcoin address", value: review.address)
                PaymentDetailTextRow(label: "Network fee reserve", value: sats(review.quote.feeReserve))
                PaymentDetailTextRow(label: "Ecash input fee", value: sats(review.fees.input))
                if review.fees.swap > 0 {
                    PaymentDetailTextRow(label: "Ecash swap fee", value: sats(review.fees.swap))
                }
                PaymentDetailTextRow(label: "Maximum debit", value: sats(review.maximumDebit))
                PaymentDetailTextRow(label: "Estimated blocks", value: review.quote.estimatedBlocks.map(String.init) ?? "Unavailable")
            }
            .padding(.horizontal)
        } footer: {
            Button("Move to Bitcoin") {
                guard !isSubmitting else { return }
                isSubmitting = true
                Task {
                    defer { isSubmitting = false }
                    do {
                        try await walletManager.moveEcashToBitcoin(review)
                        submitted = true
                    } catch {
                        self.review = nil
                        notice = error is MeltInputFeeChanged ? "The ecash fee changed. Review the transfer again." : error.userFacingWalletMessage
                    }
                }
            }
            .flatSheetSecondaryButton()
            .padding(.horizontal)
            .padding(.bottom, 16)
        }
    }

    private func status(_ review: BitcoinWallet.PayoutReview) -> some View {
        let row = walletManager.bitcoinSnapshot?.transactions.first { $0.bitcoinPayoutQuoteID == review.quote.id }
        let completed = row?.status == .completed
        let phase: PaymentStatusView.Phase = if isSubmitting {
            .processing
        } else if row?.status == .failed {
            .failure(message: "The mint couldn’t complete this transfer. Check it in History.", isTerminal: true)
        } else {
            .success
        }
        return PaymentStatusView(
            details: [.init(label: "Amount", isAmount: true, value: sats(review.quote.amount)),
                      .init(label: "Mint", value: mintName(review)),
                      .init(label: "To", value: "Bitcoin wallet · \(walletManager.bitcoinChain.label)")],
            phase: phase,
            processingTitle: "Requesting payout…",
            successTitle: completed ? "Bitcoin added" : (row?.statusNote ?? "Waiting for the mint"),
            settlementPending: !completed,
            settlementMessage: "Follow this transfer in History.",
            successCTA: .init(title: "View in History", action: onViewHistory),
            onDone: onClose,
            onRetry: onViewHistory
        )
        .task(id: submitted) {
            if submitted { await walletManager.monitorBitcoinPayout(quoteID: review.quote.id) }
        }
    }

    private func mintName(_ review: BitcoinWallet.PayoutReview) -> String {
        MintInfo.displayName(for: review.quote.mintUrl, in: walletManager.mints)
    }

    private func sats(_ amount: UInt64) -> String {
        AmountFormatter.sats(amount, useBitcoinSymbol: false)
    }
}

/// The rail a locked melt destination pays over.
enum MeltMode: String, CaseIterable {
    case lightning
    case onchain

    var displayName: String {
        switch self {
        case .lightning:
            return "Lightning"
        case .onchain:
            return "On-chain"
        }
    }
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
        mints ?? walletManager.mints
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
    SendView()
        .environmentObject(WalletManager())
}
