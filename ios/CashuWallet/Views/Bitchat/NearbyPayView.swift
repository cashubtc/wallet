import SwiftUI

enum NearbyPayStep: Equatable {
    case amount
    case confirm
}

/// Paying the receiver the Bluetooth session reached, using Send's own faces:
/// the pinned To row, then Send's amount keypad when the request leaves the
/// amount open, then Send's review with the Pay button pinned. Remembering
/// happened at the emoji check, so review asks nothing more.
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
        VStack(spacing: 0) {
            NearbyRecipientView(offer: offer)
                // On the detail rows' edge, as Send's To line.
                .paymentDetailColumn()
                .padding(.horizontal)

            Group {
                if let block {
                    blockedFace(block)
                } else if step == .amount {
                    amountFace
                        .transition(.opacity)
                } else {
                    confirmFace
                        .transition(.opacity)
                }
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            .animation(reduceMotion ? CashuMotion.reducedFade : CashuMotion.crossFade, value: step)
        }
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

    private func blockedFace(_ block: NearbyPayBlock) -> some View {
        PayFlowScaffold {
            switch block {
            case .unsupportedUnit:
                ConfirmCautionFace(message: NearbyCopy.cantPay, detail: NearbyCopy.unsupportedUnit)
            case .noAcceptedMint:
                ConfirmCautionFace(message: NearbyCopy.noAcceptedMint, detail: NearbyCopy.noAcceptedMintDetail)
            }
        } details: {
            EmptyView()
        } footer: {
            EmptyView()
        }
    }

    // MARK: - Amount Entry Face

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
            VStack(spacing: 8) {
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
            }
        } details: {
            // The amount and the mint it comes from are already set large
            // above, so the memo is the only fact left for a row, as in Send's
            // Cashu Request review.
            if !shortfall, !memo.isEmpty {
                DetailRowGroup {
                    PaymentMetadataRow(label: NearbyCopy.memo, value: memo)
                }
                // The page's margin, as the footer's.
                .padding(.horizontal)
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
        }
    }
}
