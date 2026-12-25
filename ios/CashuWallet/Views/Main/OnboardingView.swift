import SwiftUI

struct OnboardingView: View {
    @EnvironmentObject var walletManager: WalletManager
    @EnvironmentObject var handoff: OnboardingHandoffCoordinator
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    /// The seed restore, shared with Settings. The restore stages add their
    /// layout and the navigation between them.
    @State private var restore = RestoreFlowModel(wording: .onboarding)
    @State private var currentStep: OnboardingStep = .welcome
    /// Stamped on every step change; the chassis checks it when a button fires.
    @State private var chassisGate = StepTapGate()
    @State private var isCreating = false
    /// Why the wallet was not created. The iCloud restore and the seed restore
    /// keep their own failures, so each shows only on its own steps.
    @State private var createError: String?

    // Restore mints state
    @State private var showMintBackupSheet = false
    /// Measured height of `OnboardingMintBackupSheet` — same content-fit pair as
    /// `OnboardingConceptSheet`, so the sheet hugs its copy instead of sitting at
    /// `.medium`.
    @State private var mintBackupSheetHeight: CGFloat = 0
    @FocusState private var mintFieldFocused: Bool

    /// Arms the seed step's primary, so it lives here and not in the stage.
    @State private var seedAcknowledged = false

    // First-mint state (create path)
    @State private var firstMint = OnboardingFirstMintModel()
    @State private var showConceptSheet = false
    /// Measured height of `OnboardingConceptSheet`, so the sheet hugs its content instead
    /// of sitting at a fixed `.medium` detent.
    @State private var conceptSheetHeight: CGFloat = 0

    @State private var iCloud = OnboardingICloudRestoreModel()

    // ASCII terrain band entrance (first launch of onboarding only): the title
    // y-rise settles at ~400ms, then this flips at 450ms under a 900ms easeOut
    // so the field comes up like light in a room — a slow plain fade, not a
    // materialize. It's a texture, not an object; a blur on already-soft 12pt
    // glyphs behind a gradient mask reads as nothing while costing a full
    // offscreen pass. Mirrors the web's `<Reveal immediate variant="fade" slow
    // delay={480}>`.
    @State private var asciiFieldEntered = false
    /// The field's material morph: 0 on welcome (the tall terrain), 1 on
    /// restoreMethod (the vault door — restoring is opening your vault). Each
    /// cell's brightness lerps between the two fields through the shared
    /// glyph ramp, riding the step transaction, so the landscape deforms into
    /// the vault instead of crossfading. Steps outside the pair leave it
    /// untouched — the exit is opacity-only, and the field must not morph
    /// mid-fade. Welcome is the first step.
    @State private var asciiFieldVaultMix: CGFloat = 0
    /// The last healthy field layout captured while the pair was on screen.
    /// Leaving the pair drops a chassis capsule (and on the seed path raises
    /// the keyboard), and the chassis inset feeds `vaultCenterY` — so a live
    /// layout translates the vault door mid-fade, the "push" jank on the
    /// restore exits. Held, the exit stays the documented opacity-only fade.
    @State private var asciiFieldHeldLayout: AsciiFieldLayout.Resolution?

    enum OnboardingStep {
        case welcome
        case showMnemonic
        case firstMint
        case restoreMethod
        case restoreInput
        case restoreMints
        case restoreProgress
        case iCloudRestore
    }

    var body: some View {
        ZStack {
            switch currentStep {
            case .welcome:
                OnboardingWelcomeStage(createError: createError, onInfo: { showConceptSheet = true })
                    .transition(stepTransition)
            case .showMnemonic:
                OnboardingSeedPhraseStage(seedAcknowledged: $seedAcknowledged, onBack: { retreat(to: .welcome) })
                    .transition(stepTransition)
            case .firstMint:
                OnboardingFirstMintStage(firstMint: firstMint, restore: restore, onBack: { retreat(to: .showMnemonic) })
                    .transition(stepTransition)
            case .restoreMethod:
                OnboardingRestoreMethodStage(onBack: { retreat(to: .welcome) })
                    .transition(stepTransition)
            case .restoreInput:
                OnboardingRestoreInputStage(restore: restore, onBack: { retreat(to: .restoreMethod) })
                    .transition(stepTransition)
            case .restoreMints:
                OnboardingRestoreMintsStage(
                    restore: restore,
                    mintFieldFocused: $mintFieldFocused,
                    onInfo: { showMintBackupSheet = true },
                    onBack: { retreat(to: .restoreInput) }
                )
                .transition(stepTransition)
            case .restoreProgress:
                OnboardingRestoreProgressStage(restore: restore)
                    .transition(stepTransition)
            case .iCloudRestore:
                OnboardingICloudRestoreStage(iCloud: iCloud, onBack: { retreat(to: .restoreMethod) })
                    .transition(stepTransition)
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        // Behind the stage switch, in front of the window ground — error
        // banners and stage content render over it.
        .background { asciiFieldLayer }
        .safeAreaInset(edge: .bottom) {
            // The chassis container never animates (brief §3) — only its text
            // and labels cross-fade in place, choreographed inside
            // OnboardingChassisView with value-scoped animations.
            OnboardingChassisView(model: chassisModel, step: currentStep, gate: chassisGate) {
                chassisAccessory
            }
            // The chassis ground: solid on scrolling steps (content must not
            // bleed under the CTAs), clear on the ASCII-field pair so the
            // terrain's bottom fade continues faintly behind the glass
            // buttons. Driven by opacity, not a style swap, so it dissolves
            // inside the same 0.28s transaction as the field itself when the
            // pair is entered or left.
            .background {
                Rectangle()
                    .fill(.background)
                    .opacity(stepShowsAsciiField ? 0 : 1)
                    .ignoresSafeArea()
            }
        }
        .sheet(isPresented: $showConceptSheet) {
            OnboardingConceptSheet(isPresented: $showConceptSheet, height: $conceptSheetHeight)
                .compactBottomSheetSurface()
        }
        // A second sibling sheet rather than an enum-driven one: the two belong
        // to different steps and are never both true.
        .sheet(isPresented: $showMintBackupSheet) {
            OnboardingMintBackupSheet(isPresented: $showMintBackupSheet, height: $mintBackupSheetHeight)
                .compactBottomSheetSurface()
        }
        .onAppear {
            startAsciiFieldEntrance()
            guard walletManager.hasIncompleteICloudRestore else { return }
            currentStep = .iCloudRestore
            iCloud.reset()
        }
    }

    // MARK: - Ascii Field Layer

    /// The two adjacent steps that share the terrain. Nothing else gets it —
    /// not seed, not first-mint, not the restore substeps.
    private var stepShowsAsciiField: Bool {
        currentStep == .welcome || currentStep == .restoreMethod
    }

    /// Deterministic-evidence hook: launching with
    /// `ASCII_FIELD_STATIC_TIME=2.5` freezes the band at that moment (the
    /// docs/screenshots strips). Absent in normal launches.
    private static let asciiFieldStaticTime: Double? =
        ProcessInfo.processInfo.environment["ASCII_FIELD_STATIC_TIME"].flatMap(Double.init)

    /// The field layer, mounted once here at the root rather than inside
    /// the stages. Welcome and Restore Wallet are *adjacent* steps; mounted
    /// per-stage the field would unmount and materialize-blur on that swap,
    /// and the two screens would read as two separate wallpapers that happen
    /// to match. Hoisted, the field keeps its clock and its glyph grid while
    /// its *material* morphs between the pair — welcome's tall terrain
    /// deforms into restoreMethod's vault door and back, one continuous
    /// space whose substance is the cue that the screen changed. Visibility
    /// is opacity only: leaving the pair fades over the existing 0.28s step
    /// transition (the clock pauses); returning fades back in and resumes
    /// from wall-clock.
    ///
    /// The layer ignores the keyboard's safe area, and that is load-bearing:
    /// with the keyboard's inset in play, a raised keyboard collapses
    /// `available` in `AsciiFieldLayout.resolve` to nil, so on the seed-entry
    /// retreat the terrain sat suppressed through the whole cross-fade and
    /// then popped to full opacity the frame the keyboard finished — outside
    /// any transaction. Keyboard-blind, the floor is laid out in its resting
    /// position at all times; a dismissing keyboard merely uncovers it while
    /// its opacity rides the step transition like everything else.
    private var asciiFieldLayer: some View {
        asciiFieldLayerContent
            .ignoresSafeArea(.keyboard)
    }

    private var asciiFieldLayerContent: some View {
        GeometryReader { geo in
            // `safeAreaInset` extends the bottom safe area by the chassis
            // height, so the inset read here is chassis + home indicator —
            // exactly the underlap the layer needs to run beneath the
            // chassis' opaque background and terminate with no visible edge.
            let chassisInset = geo.safeAreaInsets.bottom
            let windowHeight = geo.size.height + geo.safeAreaInsets.top + chassisInset
            let resolved = AsciiFieldLayout.resolve(
                windowHeight: windowHeight,
                topInset: geo.safeAreaInsets.top,
                chassisInset: chassisInset,
                headerClearance: AsciiFieldLayout.headerClearance()
            )
            // Suppression (tight vertical space) hides rather than unmounts:
            // the view's identity — and with it the wall clock — must survive,
            // or a pass through a suppressed layout would replay from t=0.
            let liveLayout = resolved ?? AsciiFieldLayout.fallback(
                windowHeight: windowHeight,
                topInset: geo.safeAreaInsets.top,
                chassisInset: chassisInset,
                headerClearance: AsciiFieldLayout.headerClearance()
            )
            // Off the pair, hold the last on-screen layout: the step change
            // that hides the field also shrinks the chassis (and raises the
            // seed keyboard), and a live read would slide the vault and its
            // mask through the exit fade. On the pair the live layout rules —
            // the swap back to it happens at opacity 0, so it is invisible.
            let layout = stepShowsAsciiField ? liveLayout : (asciiFieldHeldLayout ?? liveLayout)
            let fieldHealthy = stepShowsAsciiField
                ? (resolved != nil)
                : (asciiFieldHeldLayout != nil || resolved != nil)
            let visible = fieldHealthy && stepShowsAsciiField && asciiFieldEntered
            // The driver interpolates the morph through the step transaction
            // (SwiftUI can't animate gradient stops or the renderer's
            // brightness lerp itself), rebuilding the mask and the
            // terrain→vault mix with each frame. The layer's frame never
            // changes; the mask's clear line never moves (both modes are
            // transparent through the header block), so the cull is constant.
            AsciiFieldMorphDriver(vaultMix: asciiFieldVaultMix) { vaultMix in
                AsciiFieldView(
                    staticTime: Self.asciiFieldStaticTime,
                    active: stepShowsAsciiField && !showConceptSheet && resolved != nil,
                    topCull: layout.transparentStart(extent: 1),
                    vaultMix: Double(vaultMix),
                    vaultCenterY: Double(layout.vaultCenterY)
                )
                // Clear behind the header block on both steps, ramping to
                // opaque — the long welcome ramp shortening to end at the
                // vault's top edge as the morph settles; then opaque → floor
                // across the chassis edge, so the field dims toward the
                // buttons and keeps running — very subtle — behind their
                // glass all the way to the window bottom. Continuous
                // gradients, never stepped, so neither fade bands.
                .mask {
                    let stops = layout.morphedMaskStops(vaultMix: vaultMix)
                    LinearGradient(
                        stops: [
                            .init(color: .clear, location: 0),
                            .init(color: .clear, location: stops.clearEnd),
                            .init(color: .black, location: stops.opaqueEnd),
                            .init(color: .black, location: layout.bottomFadeStart),
                            .init(
                                color: .black.opacity(AsciiFieldLayout.bottomFloorAlpha),
                                location: layout.bottomFadeEnd
                            ),
                            .init(
                                color: .black.opacity(AsciiFieldLayout.bottomFloorAlpha),
                                location: 1
                            ),
                        ],
                        startPoint: .top,
                        endPoint: .bottom
                    )
                }
            }
            // Reduce Motion snaps the morph between its end states (the pair
            // still reads differently — terrain vs vault); UI-test and
            // static-evidence launches must never animate it.
            .transaction { t in
                if reduceMotion || IntegrationTestConfig.shouldDisableAnimations
                    || Self.asciiFieldStaticTime != nil {
                    t.animation = nil
                }
            }
            // The layer spans the whole window through the extended safe
            // area (this offset is exactly -topInset), so the terrain's
            // glyph grid is a function of window size alone — never of
            // header height, stage content, or current step.
            .frame(width: geo.size.width, height: layout.layerHeight)
            .offset(y: geo.size.height + chassisInset - layout.layerHeight)
            .opacity(visible ? 1 : 0)
            .onAppear { holdAsciiFieldLayout(liveLayout) }
            .onChange(of: liveLayout) { _, new in holdAsciiFieldLayout(new) }
        }
    }

    /// Keeps `asciiFieldHeldLayout` current while the pair is showing. Off the
    /// pair the hold is deliberately left untouched — that freeze is what keeps
    /// the exit fade opacity-only.
    private func holdAsciiFieldLayout(_ layout: AsciiFieldLayout.Resolution) {
        guard stepShowsAsciiField else { return }
        asciiFieldHeldLayout = layout
    }

    /// First-launch entrance: title y-rise settles (~400ms), then a 450ms
    /// delay and a 900ms easeOut fade. Under Reduce Motion the field is
    /// simply present — full opacity, no fade.
    private func startAsciiFieldEntrance() {
        guard !asciiFieldEntered else { return }
        if reduceMotion || Self.asciiFieldStaticTime != nil {
            asciiFieldEntered = true
            return
        }
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.45) {
            withAnimation(.easeOut(duration: 0.9)) {
                asciiFieldEntered = true
            }
        }
    }

    // Quiet materialize between steps — no lateral slide. A horizontal push
    // read as jarring here; the incoming stage scales 0.96 → 1 while resolving
    // from blur (onboarding-restyle-brief §5), the outgoing stage just blurs
    // and fades (exits subtler than entrances). The entrance overlaps the tail
    // of the exit by ~80 ms. Reduce Motion is a plain crossfade. The outgoing
    // stage stops taking touches as it starts to go, so a quick tap cannot
    // focus its seed field and raise the keyboard over the arriving step.
    private var stepTransition: AnyTransition {
        guard !reduceMotion else { return AnyTransition.opacity.combined(with: .leavesInert) }
        return .asymmetric(
            insertion: AnyTransition.scale(scale: 0.96)
                .combined(with: .materializeBlur(radius: 6))
                .combined(with: .opacity)
                .animation(.smooth(duration: 0.28).delay(0.10)),
            removal: AnyTransition.materializeBlur(radius: 6)
                .combined(with: .opacity)
                .combined(with: .leavesInert)
                .animation(.easeOut(duration: 0.18))
        )
    }

    private func advance(to step: OnboardingStep) {
        chassisGate.stepChanged()
        withAnimation(CashuMotion.stepSwap) {
            currentStep = step
            applyAsciiFieldMorph(for: step)
        }
    }

    private func retreat(to step: OnboardingStep) {
        chassisGate.stepChanged()
        withAnimation(CashuMotion.stepSwap) {
            currentStep = step
            applyAsciiFieldMorph(for: step)
        }
    }

    /// The field's morph rides the same transaction as the step change:
    /// terrain on welcome, the vault on restoreMethod — the one large motion
    /// that makes the swap between the pair's otherwise identical skeletons
    /// unmistakable.
    private func applyAsciiFieldMorph(for step: OnboardingStep) {
        switch step {
        case .welcome: asciiFieldVaultMix = 0
        case .restoreMethod: asciiFieldVaultMix = 1
        default: break
        }
    }

    // MARK: - Chassis

    /// Per-step chassis content. Every button, label, disabled rule, and
    /// accessibility identifier moved here verbatim from the old inline CTA
    /// stacks — the chassis changes where actions live, never what they do.
    private var chassisModel: OnboardingChassisModel {
        switch currentStep {
        case .welcome:
            return OnboardingChassisModel(
                primary: OnboardingChassisAction(
                    label: "Create Wallet",
                    isLoading: isCreating,
                    isDisabled: isCreating,
                    accessibilityIdentifier: "onboarding-create-wallet",
                    action: createWallet
                ),
                secondary: OnboardingChassisAction(
                    label: "Restore Wallet",
                    isDisabled: isCreating,
                    action: {
                        HapticFeedback.selection()
                        advance(to: .restoreMethod)
                    }
                )
            )

        case .showMnemonic:
            return OnboardingChassisModel(
                primary: OnboardingChassisAction(
                    label: "I've Saved My Seed Phrase",
                    isDisabled: !seedAcknowledged,
                    accessibilityIdentifier: "onboarding-saved-seed",
                    action: {
                        HapticFeedback.selection()
                        advance(to: .firstMint)
                    }
                )
            )

        case .firstMint:
            return OnboardingChassisModel(
                primary: OnboardingChassisAction(
                    label: firstMint.customMintInput.isEmpty ? "Continue" : "Add mint",
                    isLoading: firstMint.isAddingFirstMints,
                    isDisabled: (firstMint.selectedMintUrls.isEmpty && firstMint.customMintInput.isEmpty) || firstMint.isAddingFirstMints,
                    accessibilityIdentifier: "onboarding-continue",
                    action: continueFromFirstMint
                ),
                tertiary: OnboardingChassisAction(
                    label: "Skip for now",
                    isDisabled: firstMint.isAddingFirstMints,
                    accessibilityIdentifier: "onboarding-skip-mint",
                    action: skipFirstMint
                )
            )

        case .restoreMethod:
            return OnboardingChassisModel(
                primary: OnboardingChassisAction(
                    label: "Restore from iCloud",
                    action: {
                        HapticFeedback.selection()
                        iCloud.reset()
                        advance(to: .iCloudRestore)
                    }
                ),
                secondary: OnboardingChassisAction(
                    label: "Use Seed Phrase",
                    action: {
                        HapticFeedback.selection()
                        advance(to: .restoreInput)
                    }
                )
            )

        case .restoreInput:
            return OnboardingChassisModel(
                primary: OnboardingChassisAction(
                    label: "Continue",
                    isLoading: restore.isInstalling,
                    isDisabled: !restore.seedEntry.isComplete || restore.seedEntry.isReviewing || restore.isInstalling,
                    // The seed keyboard's return key is also labelled
                    // "Continue", so a label-only query matches two elements.
                    accessibilityIdentifier: "onboarding-restore-continue",
                    action: initializeAndProceed
                )
                // Paste lives in the stage's chip row, not here: as a chassis
                // tertiary it vanished on the first keystroke and shifted
                // Continue (device review 2026-08-08), and it buried the most
                // common restore path under a disabled CTA.
            )

        case .restoreMints:
            return OnboardingChassisModel(
                primary: OnboardingChassisAction(
                    label: restore.mintsToRestore.isEmpty
                        ? "Restore"
                        : "Restore from \(restore.mintsToRestore.count) mint\(restore.mintsToRestore.count == 1 ? "" : "s")",
                    isDisabled: restore.mintsToRestore.isEmpty,
                    // Stable handle for the label, which is the only readout of
                    // how many mints got staged.
                    accessibilityIdentifier: "onboarding-restore-mints",
                    action: startRestoreFlow
                )
            )

        case .restoreProgress:
            // Forward-only — Continue enables once every mint has settled.
            return OnboardingChassisModel(
                primary: OnboardingChassisAction(
                    label: "Continue",
                    isDisabled: !restore.allSettled,
                    action: finishRestore
                )
            )

        case .iCloudRestore:
            switch iCloud.phase {
            case .preview:
                // No backup is not a dead end. The seed phrase is the way
                // through, so the primary becomes that route rather than a
                // permanently disabled "Restore Wallet".
                if case .notFound = iCloud.previewState {
                    return OnboardingChassisModel(
                        primary: OnboardingChassisAction(
                            label: "Use Seed Phrase Instead",
                            action: {
                                HapticFeedback.selection()
                                advance(to: .restoreInput)
                            }
                        )
                    )
                }
                return OnboardingChassisModel(
                    primary: OnboardingChassisAction(
                        label: "Restore Wallet",
                        isDisabled: iCloud.isDetecting || iCloud.detectedBackup == nil,
                        action: { iCloud.restore(using: walletManager, reduceMotion: reduceMotion) }
                    )
                )
            case .restoring:
                // No actions while restoring — the stage's spinner carries it.
                return OnboardingChassisModel()
            case .success:
                return OnboardingChassisModel(
                    primary: OnboardingChassisAction(
                        label: "Open Wallet",
                        isDisabled: iCloud.isCompleting,
                        action: {
                            iCloud.openRestoredWallet(using: walletManager, handoff: handoff, reduceMotion: reduceMotion)
                        }
                    ),
                    contentOpacity: iCloud.isCompleting ? 0 : 1
                )
            }
        }
    }

    @ViewBuilder
    private var chassisAccessory: some View {
        if currentStep == .showMnemonic {
            OnboardingSeedAccessory(seedAcknowledged: $seedAcknowledged)
        }
    }

    // MARK: - Actions

    private func createWallet() {
        // An interrupted onboarding may have already created and persisted a
        // wallet. Never regenerate its seed — the user may have written those
        // words down. Re-show the existing phrase instead.
        if walletManager.mnemonic != nil {
            advance(to: .showMnemonic)
            return
        }

        isCreating = true
        createError = nil

        Task { @MainActor in
            do {
                try await walletManager.createNewWallet()
                advance(to: .showMnemonic)
            } catch {
                createError = "Couldn't create the wallet. \(error.userFacingWalletMessage)"
                AppLogger.wallet.error("Create wallet error: \(error)")
            }
            isCreating = false
        }
    }

    private func continueFromFirstMint() {
        firstMint.continueFromFirstMint(restore: restore, using: walletManager, onFinished: finishOnboarding)
    }

    private func skipFirstMint() {
        HapticFeedback.selection()
        finishOnboarding()
    }

    private func initializeAndProceed() {
        restore.install(using: walletManager) { advance(to: .restoreMints) }
    }

    /// Move to the dedicated restore screen, which shows per-mint progress +
    /// results.
    private func startRestoreFlow() {
        mintFieldFocused = false
        restore.startRestore(using: walletManager)
        advance(to: .restoreProgress)
    }

    private func finishRestore() {
        handoff.begin(reduceMotion: reduceMotion) {
            await restore.finish(using: walletManager)
        }
    }

    private func finishOnboarding() {
        // Onboarding complete — the handoff curtain flips the gate at full cover.
        handoff.begin(reduceMotion: reduceMotion) {
            walletManager.completeOnboarding()
        }
    }
}

#Preview {
    OnboardingView()
        .environmentObject(WalletManager())
        .environmentObject(OnboardingHandoffCoordinator())
}
