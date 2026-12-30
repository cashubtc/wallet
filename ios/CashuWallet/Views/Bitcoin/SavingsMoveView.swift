import SwiftUI

/// Settings → Savings → Move: money between Savings and Spending
/// (onchain-wallet.md §10). Send's own parts, in Send's order: the amount
/// with "N available · Max", the review's quiet rows (From, To, Arrives,
/// Network fee, Total) with the mint named on the Spending side, and the
/// payment status face.
struct SavingsMoveView: View {
    @Environment(\.dismiss) private var dismiss
    @Environment(\.openHistory) private var openHistory
    @EnvironmentObject private var rails: PaymentRailRegistry
    @EnvironmentObject private var walletManager: WalletManager
    @Environment(WalletHistory.self) private var walletHistory
    @ObservedObject private var settings = SettingsManager.shared

    @State private var flow: SavingsMoveFlow
    @State private var showingMints = false

    init(direction: SavingsMoveDirection, service: SavingsMoveService) {
        _flow = State(initialValue: SavingsMoveFlow(direction: direction, service: service))
    }

    private var faceTransition: AnyTransition {
        AnyTransition.opacity.combined(with: .leavesInert)
    }

    var body: some View {
        NavigationStack {
            Group {
                switch flow.step {
                case .entry:
                    entryFace.transition(faceTransition)
                case .review:
                    reviewFace.transition(faceTransition)
                case .status:
                    statusFace.transition(faceTransition)
                }
            }
            .animation(CashuMotion.reflow, value: flow.step)
            .navigationBarTitleDisplayMode(.inline)
            .navigationTitle(flow.direction.actionTitle)
            .toolbarBackground(.hidden, for: .navigationBar)
            .toolbar {
                ToolbarItem(placement: .topBarLeading) {
                    switch flow.step {
                    case .entry:
                        SheetCloseButton()
                            .settlesBeforeTaps()
                    case .review:
                        ConnectMintBackButton(action: flow.backToEntry)
                    case .status:
                        EmptyView()
                    }
                }
            }
            .sheet(isPresented: $showingMints) { mintSheet }
            .keepsAmountEntry($flow.typedAmount, as: flow.amount, exact: flow.maxAmount)
        }
        .accessibilityIdentifier("savings-move-screen")
        // A stray swipe must not hide a move while money is moving.
        .interactiveDismissDisabled(flow.isMoving)
        .walletSheetSurface(fillsScreen: true)
        .onAppear { flow.open() }
        .onDisappear { flow.abandon() }
    }

    private func sats(_ value: UInt64) -> String {
        AmountFormatter.sats(value, useBitcoinSymbol: settings.useBitcoinSymbol)
    }

    // MARK: - Amount

    private var entryFace: some View {
        AmountEntryColumn {
            Spacer(minLength: 0)
            CurrencyAmountDisplay(
                entry: flow.amount,
                amount: flow.amountSats,
                primary: $settings.amountDisplayPrimary,
                isDimmed: flow.exceedsAvailable,
                note: flow.amountNote,
                holdsNoteLine: true
            )
            .animation(CashuMotion.flip, value: flow.amountNote)
            Spacer(minLength: 0)

            // Send's line for a Bitcoin address: what the source can move.
            AvailableBalanceLine(
                balance: flow.availableSat,
                isFindingMax: flow.isFindingMax,
                onUseMax: flow.availableSat > 0 ? { flow.useMax() } : nil
            )
            .padding(.horizontal, NumberPadMetrics.gutter)
            .padding(.bottom, 8)

            NumberPadAmountInput(entry: Binding(get: { flow.amount }, set: { flow.type($0) }))
                .padding(.horizontal, NumberPadMetrics.gutter)

            Button(action: { flow.continueToReview() }) {
                Text("Continue")
            }
            .flatSheetSecondaryButton()
            .disabled(!flow.canContinue)
            .accessibilityIdentifier("savings-move-continue")
            .settlesBeforeTaps()
            .padding(.horizontal)
            .padding(.top, 12)
            .padding(.bottom, 16)
        }
    }

    // MARK: - Review

    private var reviewContext: RailReviewContext {
        RailReviewContext(
            requestedAmount: flow.amountSats,
            sendMaxRailID: flow.maxAmount == nil ? nil : (flow.plan?.railID ?? railID),
            options: flow.options,
            isWorking: flow.isMoving,
            isRefreshing: flow.isPlanning,
            noteExplainsShortfall: false,
            fallbackMint: flow.mint,
            mintForURL: { flow.service.mint($0) },
            canChangeMint: false,
            onChooseMint: {},
            updateOptions: { change in flow.updateOptions(change) },
            railKind: RailReviewKind(railID: railID),
            mintChosenInSourceList: true
        )
    }

    /// The rail that pays: Savings' wallet (to Spending), the mint (to Savings).
    private var railID: PaymentRailID {
        flow.direction == .toSpending ? .onchain : .cashu
    }

    private var reviewFace: some View {
        let context = reviewContext
        let candidate = flow.plan.map {
            RouteCandidate(railID: $0.railID, privacy: $0.railID == .onchain ? .standard : .private, result: $0.result)
        }
        let rows = BitcoinReviewRows.make(
            candidate: candidate,
            pendingRailID: railID,
            context: context,
            rails: rails
        )
        let amount = flow.reviewAmount
        let note: (text: String, severity: ErrorSeverity)? = flow.limitProblem.map { ($0, .caution) }
            ?? flow.planFailure.map { ($0.message, $0.severity) }
            ?? rows.problem.map { ($0, candidate?.result.failure != nil ? .error : .caution) }
        let needsRetry = flow.planFailure != nil || candidate?.result.failure != nil
        let commit: BitcoinAddressReviewBody<AnyView>.Commit = needsRetry
            ? .init(title: "Try Again", spokenTitle: "Try again", isEnabled: !flow.isPlanning, action: { flow.requestPlan() })
            : .init(title: "Move", spokenTitle: "Move \(AmountFormatter.satsParts(amount, useBitcoinSymbol: settings.useBitcoinSymbol).spoken)",
                    isEnabled: flow.canMove, action: { flow.move() })
        return BitcoinAddressReviewBody(
            rows: rows,
            amount: amount,
            amountIsDimmed: flow.plan != nil && !flow.isPlanning && (flow.plan?.quote == nil || flow.limitProblem != nil),
            isPending: flow.plan == nil || flow.isPlanning,
            isWorking: flow.isMoving,
            note: note,
            commit: commit,
            context: context,
            commitIdentifier: "savings-move-commit"
        ) {
            AnyView(routeRows)
        }
    }

    /// From and To: Savings on one side, "Spending · <mint>" on the other,
    /// with a chevron to another mint when there is one.
    @ViewBuilder
    private var routeRows: some View {
        let spending = PaymentSourceCopy.spendingTitle(flow.mint?.name)
        let chooseMint: (() -> Void)? = flow.canChooseMint ? { showingMints = true } : nil
        switch flow.direction {
        case .toSpending:
            PaymentSourceDetailRow(label: "From", value: PaymentSourceCopy.savings, action: nil)
                .accessibilityIdentifier("savings-move-from")
            PaymentSourceDetailRow(
                label: "To",
                value: spending,
                accessibilityLabel: "To, \(spending.replacingOccurrences(of: " · ", with: ", "))",
                accessibilityHint: chooseMint == nil ? nil : "Chooses the mint that receives it",
                action: chooseMint
            )
            .accessibilityIdentifier("savings-move-to")
        case .toSavings:
            PaymentSourceDetailRow(
                label: "From",
                value: spending,
                accessibilityLabel: "From, \(spending.replacingOccurrences(of: " · ", with: ", "))",
                accessibilityHint: chooseMint == nil ? nil : "Chooses the mint that pays it out",
                action: chooseMint
            )
            .accessibilityIdentifier("savings-move-from")
            PaymentSourceDetailRow(label: "To", value: PaymentSourceCopy.savings, action: nil)
                .accessibilityIdentifier("savings-move-to")
        }
    }

    /// The mints a move can use, as the source list shows sources.
    private var mintSheet: some View {
        let mints = flow.eligibleMints
        return PaymentChoiceSheet(
            title: flow.direction == .toSpending ? "Move to" : "Move from",
            rows: mints.enumerated().map { index, mint in
                let title = PaymentSourceCopy.spendingTitle(mint.name)
                return PaymentChoiceRow(
                    id: mint.url,
                    title: title,
                    supporting: flow.direction == .toSavings
                        ? "\(sats(mint.balance)) available"
                        : "Arrives at your mint",
                    isSelected: SavingsMoveService.sameMint(mint.url, flow.mintURL ?? ""),
                    isEnabled: flow.direction == .toSpending || mint.balance > 0,
                    spokenTitle: title.replacingOccurrences(of: " · ", with: ", "),
                    inputLabels: [mint.name],
                    identifier: "savings-move-mint.\(index)"
                )
            },
            identifier: "savings-move-mints",
            onPick: { flow.chooseMint($0) }
        )
    }

    // MARK: - Status

    /// The move's row in History: whether it is done yet.
    private var moveStatus: WalletTransaction.TransactionStatus? {
        guard let recordID = flow.recordID else { return nil }
        return flow.service.status(of: recordID, in: rails.mergedTransactions(walletHistory.transactions))
    }

    private var phase: PaymentStatusView.Phase {
        switch flow.outcome {
        case nil:
            return .processing
        case .moving?:
            return .success
        case .checking?:
            return .failure(message: OnchainWalletError.possiblySent(txid: "").errorDescription ?? "", isCaution: true)
        case .failed(let failure)?:
            return .failure(message: failure.message, isCaution: failure.severity != .error)
        }
    }

    private var isDone: Bool { moveStatus == .completed }

    private var awaitsAnswer: Bool {
        switch flow.outcome {
        case .checking?: return true
        case .failed(let failure)?: return failure.awaitsConfirmation
        default: return false
        }
    }

    private var statusFace: some View {
        PaymentStatusView(
            details: statusRows,
            phase: phase,
            processingTitle: "Moving…",
            successTitle: isDone ? flow.direction.doneTitle : flow.direction.pendingTitle,
            failureTitle: "Move Failed",
            settlementPending: !isDone,
            settlementMessage: pendingMessage,
            quietRetry: true,
            awaitingMint: awaitsAnswer,
            awaitingTitle: {
                if case .checking? = flow.outcome { return OnchainSendCopy.checkingTitle }
                return nil
            }(),
            awaitingCTA: {
                guard case .checking? = flow.outcome else { return nil }
                // As on Send: the same words, and "Checking…" while it asks.
                return .init(title: flow.isMoving ? OnchainSendCopy.checkingAction : OnchainSendCopy.checkAgainAction) {
                    HapticFeedback.selection()
                    flow.checkAgain()
                }
            }(),
            fundsReturned: true,
            successCTA: openHistory.map { open in
                .init(title: "View in History") {
                    dismiss()
                    open()
                }
            },
            onViewHistory: openHistory.map { open in { dismiss(); open() } },
            onDone: { dismiss() },
            onRetry: { flow.retry() }
        )
    }

    /// What is still happening while the money is on its way.
    private var pendingMessage: String {
        switch flow.direction {
        case .toSpending:
            return "Your ecash arrives once the Bitcoin network confirms the payment."
        case .toSavings:
            return "Your Bitcoin is in Savings once the network confirms it."
        }
    }

    private var statusRows: [PaymentStatusView.DetailRow] {
        guard let plan = flow.plan, let quote = plan.quote else { return [] }
        let spending = PaymentSourceCopy.spendingTitle(flow.service.mint(plan.mintURL)?.name)
        let fee: String
        switch quote.feeKind {
        case .upTo: fee = "Up to \(sats(quote.feeSat))"
        case .exact, .unknown: fee = sats(quote.feeSat)
        }
        return [
            .init(label: "Amount", isAmount: true, value: sats(quote.amountSat)),
            .init(label: "From", value: plan.direction == .toSpending ? PaymentSourceCopy.savings : spending),
            .init(label: "To", value: plan.direction == .toSpending ? spending : PaymentSourceCopy.savings),
            .init(label: "Network fee", value: fee),
            .init(label: "Total", value: sats(quote.totalSat)),
        ]
    }
}

extension EnvironmentValues {
    /// Opens the History tab, from a sheet that offers "View in History".
    @Entry var openHistory: (() -> Void)? = nil
}
