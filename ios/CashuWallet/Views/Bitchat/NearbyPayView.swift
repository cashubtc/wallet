import SwiftUI

enum NearbyPayStep: Equatable {
    case amount
    case confirm
}

/// Paying the receiver the Bluetooth session reached, using Send's own faces:
/// Send's amount keypad under a pinned To row when the request leaves the
/// amount open, then Send's review, with the receiver at its top and the Pay
/// button pinned. Remembering happened at the emoji check, so review asks
/// nothing more.
struct NearbyPayView: View {
    let offer: NearbyPaymentRequest
    @Binding var step: NearbyPayStep
    @Binding var amountString: String
    @Binding var selectedMint: MintInfo?
    let submitting: Bool
    let onPay: (UInt64, String) -> Void

    @EnvironmentObject private var walletManager: WalletManager
    @ObservedObject private var settings = SettingsManager.shared
    @ObservedObject private var priceService = PriceService.shared
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    @State private var showMintPicker = false

    private var summary: CashuPaymentRequestSummary {
        NearbyPresentation.summary(of: offer)
    }

    private var compatibleMints: [MintInfo] {
        MintSelection.matching(walletManager.mints, requestedURLs: summary.mints)
    }

    private var block: NearbyPayBlock? {
        NearbyPresentation.payBlock(for: offer, compatibleMintCount: compatibleMints.count)
    }

    private var entryUnit: AmountDisplayPrimary {
        priceService.entryUnit(preferred: settings.amountDisplayPrimary)
    }

    private var fixedAmountSats: UInt64? {
        guard let amt = offer.amount, amt > 0 else { return nil }
        return UInt64(amt)
    }

    private var enteredSats: UInt64 {
        AmountFormatter.entrySats(raw: amountString, unit: entryUnit)
    }

    private var amountSats: UInt64? {
        fixedAmountSats ?? (enteredSats > 0 ? enteredSats : nil)
    }

    private var shownMint: MintInfo? {
        if let selectedMint,
           let match = compatibleMints.first(where: { MintURLIdentity.normalized($0.url) == MintURLIdentity.normalized(selectedMint.url) }) {
            return match
        }
        if let activeURL = walletManager.activeMint?.url,
           let activeMatch = compatibleMints.first(where: { MintURLIdentity.normalized($0.url) == MintURLIdentity.normalized(activeURL) }) {
            return activeMatch
        }
        return MintSelection.sorted(compatibleMints).first
    }

    private var payingMint: MintInfo? {
        guard let amountSats, amountSats > 0 else { return nil }
        if let selectedMint,
           let match = compatibleMints.first(where: { MintURLIdentity.normalized($0.url) == MintURLIdentity.normalized(selectedMint.url) }),
           match.balance >= amountSats {
            return match
        }
        if let activeURL = walletManager.activeMint?.url,
           let activeMatch = compatibleMints.first(where: { MintURLIdentity.normalized($0.url) == MintURLIdentity.normalized(activeURL) }),
           activeMatch.balance >= amountSats {
            return activeMatch
        }
        return MintSelection.sorted(compatibleMints, minimumAmount: amountSats)
            .first(where: { $0.balance >= amountSats })
    }

    private var canPickMint: Bool {
        compatibleMints.count > 1 && !submitting
    }

    var body: some View {
        Group {
            if let block {
                blockedFace(block)
            } else if step == .amount {
                amountStep
                    .transition(.opacity)
            } else {
                confirmFace
                    .transition(.opacity)
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .animation(reduceMotion ? CashuMotion.reducedFade : CashuMotion.crossFade, value: step)
        .onChange(of: entryUnit) { oldUnit, newUnit in
            amountString = AmountFormatter.entryConverted(raw: amountString, from: oldUnit, to: newUnit)
        }
        .sheet(isPresented: $showMintPicker) {
            MintSelectorSheet(
                selectedMint: Binding(
                    get: { shownMint },
                    set: { selectedMint = $0 }
                ),
                mints: compatibleMints,
                minimumAmount: amountSats,
                unavailableReason: { mint in
                    guard let amountSats, mint.balance < amountSats else { return nil }
                    return NearbyCopy.notEnoughBalance
                },
                onSelect: { mint in
                    selectedMint = mint
                }
            )
            .environmentObject(walletManager)
            .presentationDetents([.medium])
        }
    }

    // MARK: - Blocked Face

    /// The review of a request this wallet can't pay: who asks, and why not
    /// where the amount would be.
    private func blockedFace(_ block: NearbyPayBlock) -> some View {
        PayFlowScaffold {
            PayReviewHero {
                switch block {
                case .unsupportedUnit:
                    ConfirmCautionFace(message: NearbyCopy.cantPay, detail: NearbyCopy.unsupportedUnit)
                case .noAcceptedMint:
                    ConfirmCautionFace(message: NearbyCopy.noAcceptedMint, detail: NearbyCopy.noAcceptedMintDetail)
                }
            }
        } footer: {
            EmptyView()
        } topAccessory: {
            NearbyRecipientHero(offer: offer)
        }
    }

    // MARK: - Amount Entry Face

    /// The keypad under Send's To row, which leaves it the most room.
    private var amountStep: some View {
        VStack(spacing: 0) {
            NearbyRecipientView(offer: offer)
                .padding(.horizontal, 16)
            amountFace
                .frame(maxWidth: .infinity, maxHeight: .infinity)
        }
    }

    private var amountFace: some View {
        let isInsufficient = (shownMint?.balance ?? 0) < enteredSats && enteredSats > 0
        let note: AmountNote? = isInsufficient ? AmountNote(text: NearbyCopy.notEnoughBalance, severity: .caution) : nil

        return AmountEntryColumn {
            CurrencyAmountDisplay(
                sats: enteredSats,
                primary: $settings.amountDisplayPrimary,
                entryRaw: amountString,
                isDimmed: isInsufficient,
                note: note,
                holdsNoteLine: true
            )
            .frame(maxWidth: .infinity, maxHeight: .infinity)

            if let mint = shownMint {
                AmountEntryMintSelector(
                    direction: .source,
                    mint: mint,
                    balanceText: AmountFormatter.sats(mint.balance, useBitcoinSymbol: settings.useBitcoinSymbol),
                    onUseMax: mint.balance > 0 ? {
                        HapticFeedback.selection()
                        amountString = AmountFormatter.maxEntryString(maxSats: mint.balance, unit: entryUnit)
                    } : nil,
                    onChooseMint: canPickMint ? {
                        HapticFeedback.selection()
                        showMintPicker = true
                    } : nil
                )
                .padding(.horizontal, NumberPadMetrics.gutter)
                .padding(.bottom, 8)
            }

            NumberPadAmountInput(amountString: $amountString, unit: entryUnit)
                .padding(.horizontal, NumberPadMetrics.gutter)

            Button {
                HapticFeedback.selection()
                step = .confirm
            } label: {
                Text(NearbyCopy.continueLabel)
            }
            .flatSheetSecondaryButton()
            .disabled(enteredSats == 0 || isInsufficient)
            .padding(.horizontal)
            .padding(.top, 16)
            .padding(.bottom, 16)
        }
    }

    // MARK: - Review / Confirm Face

    private var confirmFace: some View {
        let sats = amountSats ?? 0
        let amountLabel = NearbyPresentation.formatAmount(
            Int64(sats),
            unit: offer.unit,
            useBitcoinSymbol: settings.useBitcoinSymbol
        )
        let shortfall = payingMint == nil
        let activeMint = payingMint ?? shownMint
        let memo = offer.description?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""

        return PayFlowScaffold {
            PayReviewHero {
                if shortfall {
                    ConfirmCautionFace(
                        message: NearbyCopy.notEnoughBalance,
                        detail: shownMint.map {
                            NearbyCopy.mintHolds(
                                AmountFormatter.sats($0.balance, useBitcoinSymbol: settings.useBitcoinSymbol)
                            )
                        }
                    )
                } else {
                    CurrencyAmountDisplay(
                        sats: sats,
                        primary: $settings.amountDisplayPrimary,
                        role: .amountHero
                    )
                    .padding(.horizontal, PayReviewHeroMetrics.amountMargin)
                }

                if let activeMint {
                    AmountEntryMintSelector(
                        direction: .source,
                        mint: activeMint,
                        onChooseMint: canPickMint ? {
                            HapticFeedback.selection()
                            showMintPicker = true
                        } : nil
                    )
                    .padding(.horizontal)
                }

                if !shortfall, !memo.isEmpty {
                    DetailLines { DetailQuote(memo, label: NearbyCopy.memo) }
                }
            }
        } footer: {
            VStack(spacing: 0) {
                if shortfall {
                    if fixedAmountSats == nil {
                        Button {
                            HapticFeedback.selection()
                            step = .amount
                        } label: {
                            Text(NearbyCopy.changeAmount)
                        }
                        .flatSheetSecondaryButton()
                        .settlesBeforeTaps()
                        .padding(.horizontal)
                        .padding(.bottom, 16)
                    }
                } else {
                    Button {
                        guard let mint = payingMint, sats > 0 else { return }
                        HapticFeedback.impact(.light)
                        onPay(sats, mint.url)
                    } label: {
                        LoadingButtonLabel(title: NearbyCopy.pay(amountLabel), isLoading: submitting)
                    }
                    .flatSheetSecondaryButton()
                    .disabled(submitting || sats == 0)
                    .settlesBeforeTaps()
                    .accessibilityLabel(NearbyCopy.pay(amountLabel))
                    .accessibilityIdentifier("bitchatSend")
                    .padding(.horizontal)
                    .padding(.bottom, 16)
                }
            }
        } topAccessory: {
            NearbyRecipientHero(offer: offer)
        }
    }
}
