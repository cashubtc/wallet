import SwiftUI

enum NearbyPayStep: Equatable {
    case amount
    case confirm
}

/// Paying the receiver the Bluetooth session reached, using Send's own faces:
/// the pinned To row (with the safety code while the key is unverified), then
/// Send's amount keypad when the request leaves the amount open, then Send's
/// review with "Remember {name}" under its rows and the Pay button pinned.
struct NearbyPayView: View {
    let offer: NearbyPaymentRequest
    @Binding var step: NearbyPayStep
    @Binding var amountString: String
    @Binding var selectedMint: MintInfo?
    @Binding var rememberReceiver: Bool
    let submitting: Bool
    let onPay: (UInt64, String, String?) -> Void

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
                .padding(.horizontal, 16)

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
            if !shortfall {
                VStack(spacing: 0) {
                    PaymentMetadataRow(label: NearbyCopy.amount, value: amountLabel)
                    if let payingMint {
                        PaymentMetadataRow(label: NearbyCopy.mint, value: payingMint.name)
                    }
                    if let memo = offer.description?.trimmingCharacters(in: .whitespacesAndNewlines), !memo.isEmpty {
                        PaymentMetadataRow(label: NearbyCopy.memo, value: memo)
                    }
                    if NearbyPresentation.offersRemember(for: offer.trustState) {
                        NearbyRememberRow(
                            name: offer.advertisedNickname,
                            isOn: $rememberReceiver,
                            disabled: submitting
                        )
                    }
                }
                .padding(.horizontal, 4)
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
                        let label: String? = (NearbyPresentation.offersRemember(for: offer.trustState) && rememberReceiver)
                            ? offer.advertisedNickname
                            : nil
                        onPay(sats, mint.url, label)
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

private struct NearbyRememberRow: View {
    let name: String
    @Binding var isOn: Bool
    let disabled: Bool

    var body: some View {
        Button {
            HapticFeedback.selection()
            isOn.toggle()
        } label: {
            HStack(spacing: 12) {
                Image(systemName: isOn ? "checkmark.square.fill" : "square")
                    .font(.title3)
                    .foregroundStyle(isOn ? Color.primary : Color.secondary)
                    .accessibilityHidden(true)

                Text(NearbyCopy.remember(name))
                    .cashuText(.body)
                    .foregroundStyle(.primary)
                    .lineLimit(2)
                    .multilineTextAlignment(.leading)

                Spacer(minLength: 0)
            }
            .padding(.horizontal, 16)
            .padding(.vertical, 12)
            .frame(maxWidth: 320, minHeight: 52, alignment: .leading)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .disabled(disabled)
        .frame(maxWidth: .infinity)
        .accessibilityAddTraits(isOn ? .isSelected : [])
        .accessibilityLabel(NearbyCopy.remember(name))
        .accessibilityValue(isOn ? "On" : "Off")
        .accessibilityIdentifier("bitchatRememberReceiver")
    }
}
