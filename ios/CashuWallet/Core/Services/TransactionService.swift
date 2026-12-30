import Foundation
import Observation
import Cdk

// MARK: - Transaction Service

/// The wallet's activity as the screens show it. Only `TransactionService`
/// changes it.
@MainActor
@Observable
final class WalletHistory {
    /// All wallet transactions (incoming/outgoing)
    fileprivate(set) var transactions: [WalletTransaction] = []

    /// Pending tokens that have been received but not yet claimed by user
    fileprivate(set) var pendingReceiveTokens: [PendingReceiveToken] = []

    /// False until the first load publishes `transactions`, and again after a
    /// reset, so an empty list can be told apart from one not read yet.
    fileprivate(set) var hasLoaded = false
}

/// Service responsible for transaction history and token persistence.
///
/// CDK 0.18 tracks the full transaction lifecycle (pending / completed /
/// failed) in its own store, including in-flight sends, melts, and mints, so
/// history is a thin projection over `wallet.listTransactions()`. The only
/// rows still synthesized app-side are unpaid/expired Lightning invoices and
/// on-chain quotes (a quote exists before any transaction does) and incoming
/// ecash held for user approval ("Receive Later" / NUT-18).
@MainActor
class TransactionService {

    // MARK: - What the Screens Show

    let observable = WalletHistory()

    var transactions: [WalletTransaction] {
        get { observable.transactions }
        set { observable.transactions = newValue }
    }

    var pendingReceiveTokens: [PendingReceiveToken] {
        get { observable.pendingReceiveTokens }
        set { observable.pendingReceiveTokens = newValue }
    }

    private(set) var hasLoadedTransactions: Bool {
        get { observable.hasLoaded }
        set { observable.hasLoaded = newValue }
    }

    #if DEBUG
    /// Publishes fixture rows as a finished load, for the debug component
    /// catalog: with no wallet behind it, an empty list must still read as
    /// loaded so the empty states show.
    func publishCatalogTransactions(_ rows: [WalletTransaction]) {
        transactions = rows
        hasLoadedTransactions = true
    }
    #endif

    // MARK: - Private Properties

    private let walletRepository: () -> WalletRepository?
    private let walletDatabase: () -> WalletSqliteDatabase?
    private let getTrackedMintUrls: () -> [String]
    private let walletStore: WalletStore
    private let observeOnchainPayment: (String, String?, UInt64, Date) async -> OnchainPaymentObservation?

    // MARK: - Initialization

    init(
        walletRepository: @escaping () -> WalletRepository?,
        walletDatabase: @escaping () -> WalletSqliteDatabase?,
        getTrackedMintUrls: @escaping () -> [String],
        walletStore: WalletStore = WalletStore(),
        observeOnchainPayment: @escaping (String, String?, UInt64, Date) async -> OnchainPaymentObservation? = {
            await OnchainExplorer.observePayment(for: $0, mintURL: $1, expectedAmount: $2, createdAfter: $3)
        }
    ) {
        self.walletRepository = walletRepository
        self.walletDatabase = walletDatabase
        self.getTrackedMintUrls = getTrackedMintUrls
        self.walletStore = walletStore
        self.observeOnchainPayment = observeOnchainPayment
    }

    // MARK: - Transaction Loading

    /// Load transaction history from all mints
    func loadTransactions(includeRemoteObservations: Bool = true) async {
        guard let repo = walletRepository(), let database = walletDatabase() else { return }

        loadPendingReceiveTokens()
        let initialMintQuoteTimestamps = loadMintQuoteTimestamps()
        var mintQuoteTimestamps = initialMintQuoteTimestamps

        // Get transactions from tracked wallets. CDK persists every send,
        // receive, mint, and melt with a stable saga-derived id and a native
        // lifecycle status. BOLT11 retries project to one receipt below;
        // CDK retains the individual attempts for recovery and diagnostics.
        var allTransactions: [WalletTransaction] = []
        var quoteIdsWithTransactions: Set<String> = []
        var savedTokens = walletStore.loadSavedTokens()
        var savedTokensDirty = false
        let mintTransfers = walletStore.loadMintTransfers()
        let retryStates = onchainRetryStates()
        let trackedMintUrls = Set(getTrackedMintUrls().filter { !$0.isEmpty }.map(MintURLIdentity.normalized))
        let previous = transactions.filter {
            !$0.isPendingReceiveToken && $0.mintUrl.map { trackedMintUrls.contains(MintURLIdentity.normalized($0)) } == true
        }
        // Synthesized invoice rows use their quote id as the row id. They must
        // not suppress fresh quote reads when a CDK account read fails.
        let previousAccountTransactions = previous.filter { $0.id != $0.quoteId }

        let accounts: [StoredWalletAccount]
        do {
            accounts = try await StoredWalletAccount.discover(database: database, repository: repo)
                .filter { trackedMintUrls.contains(MintURLIdentity.normalized($0.mintURL)) }
        } catch is CancellationError {
            return
        } catch {
            // Preserve CDK rows, but still refresh quotes and locally parked
            // tokens, whose stores may be available even when discovery fails.
            accounts = []
            allTransactions = previousAccountTransactions
            quoteIdsWithTransactions.formUnion(previousAccountTransactions.compactMap(\.quoteId))
            AppLogger.wallet.error("Unable to discover stored transaction accounts")
        }
        for account in accounts {
                let mintUrlString = account.mintURL
                let currencyUnit = account.unit
                let unitString = account.unitName
                do {
                    let txs = try await database.listTransactions(mintUrl: MintUrl(url: mintUrlString), direction: nil, unit: currencyUnit)
                    var walletTxs: [WalletTransaction] = txs.map { tx in
                        if let quoteId = tx.quoteId {
                            quoteIdsWithTransactions.insert(quoteId)
                        }

                        let paymentMethod = tx.paymentMethod.flatMap(PaymentMethodKind.from)
                        let kind: WalletTransaction.TransactionKind

                        switch paymentMethod {
                        case .onchain:
                            kind = .onchain
                        case .bolt11, .bolt12:
                            kind = .lightning
                        case nil:
                            kind = tx.paymentRequest != nil ? .lightning : .ecash
                        }

                        let storedToken = kind == .ecash ? savedTokens[tx.id.hex] : nil

                        var walletTransaction = WalletTransaction(
                            id: tx.id.hex,
                            amount: tx.amount.value,
                            type: tx.direction == .incoming ? .incoming : .outgoing,
                            kind: kind,
                            date: Date(timeIntervalSince1970: TimeInterval(tx.timestamp)),
                            memo: tx.memo,
                            status: WalletTransaction.TransactionStatus(tx.status),
                            mintUrl: tx.mintUrl.url,
                            preimage: tx.paymentProof,
                            token: storedToken,
                            invoice: tx.paymentRequest
                        )

                        walletTransaction.fee = tx.fee.value
                        walletTransaction.quoteId = tx.quoteId
                        walletTransaction.sagaId = tx.sagaId
                        walletTransaction.paymentMethod = paymentMethod
                        walletTransaction.unit = PaymentRequestDecoder.unitDescription(tx.unit)
                        // CDK records a deposit's mint while it is in flight:
                        // the mint has credited it and the ecash is landing.
                        if kind == .onchain, walletTransaction.type == .incoming,
                           walletTransaction.status == .pending {
                            let retryState = tx.quoteId.flatMap { retryStates[$0] } ?? .none
                            let deposit = OnchainDepositStatus.resolve(
                                amountPaid: tx.amount.value,
                                amountIssued: 0,
                                observation: nil,
                                retryState: retryState,
                                isPastExpiry: false
                            )
                            walletTransaction.onchainDeposit = deposit
                            walletTransaction.statusNote = deposit.historyText
                        }
                        return walletTransaction
                    }
                    // A sent token's string survives in the send saga until the
                    // token is claimed. Backfill rows that predate the
                    // transaction-id-keyed token store (e.g. sends recorded by
                    // an older app version) straight from the saga.
                    for index in walletTxs.indices
                        where walletTxs[index].kind == .ecash
                            && walletTxs[index].type == .outgoing
                            && walletTxs[index].status == .pending
                            && walletTxs[index].token == nil {
                        guard let sagaId = walletTxs[index].sagaId,
                              let token = await self.sendTokenFromSaga(operationId: sagaId) else { continue }
                        walletTxs[index].token = token
                        savedTokens[walletTxs[index].id] = token
                        savedTokensDirty = true
                    }
                    allTransactions.append(contentsOf: walletTxs)
                } catch is CancellationError {
                    return
                } catch {
                    let retained = previousAccountTransactions.filter {
                        $0.unit == unitString && $0.mintUrl == mintUrlString
                    }
                    allTransactions.append(contentsOf: retained)
                    quoteIdsWithTransactions.formUnion(retained.compactMap(\.quoteId))
                    AppLogger.wallet.error(
                        "Failed to load transactions for mint \(mintUrlString), unit \(unitString): \(error)"
                    )
                }
        }
        if savedTokensDirty {
            walletStore.saveSavedTokens(savedTokens)
        }

        if let walletDatabase = walletDatabase() {
            do {
                // A Lightning invoice / on-chain quote exists before CDK creates
                // any transaction for it (that happens once minting starts), so
                // unpaid and paid-not-yet-minted quotes still get synthesized
                // rows. Quotes that already have a transaction are skipped.
                // A transfer's destination quote is paid by the wallet itself,
                // so it is never an invoice the user is waiting on.
                let transferQuoteIDs = mintTransfers.ownedMintQuoteIDs
                let pendingMintQuotes = try await walletDatabase.getUnissuedMintQuotes()
                    .filter { !transferQuoteIDs.contains($0.id) }
                let pendingQuoteTransactions = await pendingTransactions(
                    from: pendingMintQuotes,
                    trackedMintUrls: trackedMintUrls,
                    quoteIdsWithTransactions: quoteIdsWithTransactions,
                    timestamps: &mintQuoteTimestamps,
                    includeRemoteObservations: includeRemoteObservations,
                    retryStates: retryStates
                )
                allTransactions.append(contentsOf: pendingQuoteTransactions)
            } catch is CancellationError {
                return
            } catch {
                allTransactions.append(contentsOf: previous.filter {
                    $0.id == $0.quoteId && !quoteIdsWithTransactions.contains($0.id)
                })
                AppLogger.wallet.error("Failed to load stored payment quotes: \(error)")
            }
        }

        // Unclaimed incoming ecash ("Receive Later" tokens and NUT-18 payments
        // held for approval) has no CDK counterpart until it's claimed, so each
        // entry is its own pending incoming row. Tapping the row opens the
        // claim flow (see TransactionDetailView).
        allTransactions.append(contentsOf: pendingReceiveTokens.map { pending in
            var tx = WalletTransaction(
                id: pending.tokenId,
                amount: pending.amount,
                type: .incoming,
                kind: .ecash,
                date: pending.date,
                memo: pending.memo,
                status: .pending,
                mintUrl: pending.mintUrl,
                token: pending.token
            )
            tx.statusNote = "Not claimed yet"
            tx.isPendingReceiveToken = true
            tx.cashuRequestId = pending.cashuRequestId
            tx.unit = pending.unit
            return tx
        })

        guard !Task.isCancelled else { return }
        persistMintQuoteTimestamps(
            for: allTransactions,
            using: mintQuoteTimestamps,
            initial: initialMintQuoteTimestamps
        )

        // Restore from durable request metadata each load, even after payment/relaunch.
        let requests = walletStore.loadCashuRequests()
        // Deduplicate before receipt and transfer projection, so every consumer
        // (including request totals) sees the same unique history.
        var seenIDs = Set<String>()
        let uniqueTransactions = allTransactions.filter { seenIDs.insert($0.id).inserted }
        let rows = MintReceiptProjection.project(uniqueTransactions).map { $0.restoringDescription(from: requests) }
            .sorted { $0.date > $1.date }
        // Rows retained from a failed read may already be folded. The
        // projection leaves those as they are, so nothing is folded twice.
        let mints = walletStore.loadMints()
        transactions = MintTransferProjection.project(
            rows,
            records: mintTransfers,
            mintName: { MintInfo.displayName(for: $0, in: mints) }
        )
        if !hasLoadedTransactions { hasLoadedTransactions = true }

        // Post notification that transactions were updated
        NotificationCenter.default.post(name: .cashuTransactionsUpdated, object: nil)
    }

    func loadCachedState() {
        loadPendingReceiveTokens()
    }

    func clearState() {
        transactions = []
        pendingReceiveTokens = []
        hasLoadedTransactions = false
        NotificationCenter.default.post(name: .cashuTransactionsUpdated, object: nil)
    }

    // MARK: - Token Persistence

    /// Save a token string for later retrieval (re-displaying a sent token,
    /// reclaiming it, or the receive-side receipt copy).
    func saveToken(txId: String, token: String) {
        var tokens = walletStore.loadSavedTokens()
        tokens[txId] = token
        walletStore.saveSavedTokens(tokens)
    }

    /// Look up the transaction id under which a token string was stored.
    func transactionId(forToken token: String) -> String? {
        walletStore.loadSavedTokens().first(where: { $0.value == token })?.key
    }

    /// Extract the encoded token from a send saga's persisted JSON
    /// (`data.kind == "send"` sagas carry the token until claim).
    private func sendTokenFromSaga(operationId: String) async -> String? {
        guard let sagaJSON = try? await walletDatabase()?.getSaga(id: operationId),
              let data = sagaJSON.data(using: .utf8),
              let saga = try? JSONDecoder().decode(SagaTokenPayload.self, from: data),
              saga.data.kind == "send" else {
            return nil
        }
        return saga.data.data.token
    }

    private struct SagaTokenPayload: Decodable {
        struct OperationData: Decodable {
            struct Body: Decodable { let token: String? }
            let kind: String
            let data: Body
        }
        let data: OperationData
    }

    // MARK: - Preimage Persistence (on-chain observations)

    /// Save a Lightning payment preimage or on-chain txid (proof of payment).
    /// Lightning preimages come from CDK transactions directly; this store now
    /// only carries on-chain explorer observations for quotes without a CDK
    /// transaction yet.
    func savePreimage(quoteId: String, preimage: String) {
        var preimages = walletStore.loadPaymentPreimages()
        preimages[quoteId] = preimage
        walletStore.savePaymentPreimages(preimages)
    }

    /// Get a stored preimage by quote ID
    func getPreimage(quoteId: String) -> String? {
        walletStore.loadPaymentPreimages()[quoteId]
    }

    // MARK: - Pending Receive Token Management (Incoming)

    /// Save a token for later claiming.
    /// Uses index-based replacement to avoid non-atomic removeAll+append, and
    /// de-duplicates by token string so parking the same ecash repeatedly
    /// doesn't create redundant History rows.
    func savePendingReceiveToken(_ token: PendingReceiveToken) {
        if let existingIndex = pendingReceiveTokens.firstIndex(where: { $0.tokenId == token.tokenId }) {
            pendingReceiveTokens[existingIndex] = token
        } else if let existingIndex = pendingReceiveTokens.firstIndex(where: { $0.token == token.token }) {
            let existing = pendingReceiveTokens[existingIndex]
            pendingReceiveTokens[existingIndex] = PendingReceiveToken(
                tokenId: existing.tokenId,
                token: token.token,
                amount: token.amount,
                unit: token.unit,
                date: existing.date,
                mintUrl: token.mintUrl,
                cashuRequestId: existing.cashuRequestId ?? token.cashuRequestId,
                memo: token.memo ?? existing.memo
            )
        } else {
            pendingReceiveTokens.append(token)
        }
        persistPendingReceiveTokens()
    }

    /// Load pending receive tokens from storage
    func loadPendingReceiveTokens() {
        pendingReceiveTokens = walletStore.loadPendingReceiveTokens()
    }

    /// Persist pending receive tokens to storage
    private func persistPendingReceiveTokens() {
        walletStore.savePendingReceiveTokens(pendingReceiveTokens)
    }

    /// Remove a pending receive token (after claiming)
    func removePendingReceiveToken(tokenId: String) {
        pendingReceiveTokens.removeAll { $0.tokenId == tokenId }
        persistPendingReceiveTokens()
    }

    func pendingTransactions(
        from quotes: [MintQuote],
        trackedMintUrls: Set<String>,
        quoteIdsWithTransactions: Set<String>,
        timestamps: inout [String: TimeInterval],
        includeRemoteObservations: Bool,
        retryStates: [String: MintQuoteRetryState]? = nil
    ) async -> [WalletTransaction] {
        var transactions: [WalletTransaction] = []
        let savedObservations = walletStore.loadOnchainPaymentObservations()
        let networkProbeQuoteIDs = walletStore.loadOnchainNetworkProbeQuoteIDs()
        let retryStates = retryStates ?? onchainRetryStates()
        var savedPreimages = walletStore.loadPaymentPreimages()
        var savedPreimagesDirty = false
        let onchainQuoteIDs = Set(quotes.filter {
            PaymentMethodKind.from($0.paymentMethod) == .onchain
        }.map(\.id))
        // The quote read succeeded, so evidence for quotes no longer awaiting
        // issuance can be discarded. CDK remains authoritative after settlement.
        var retainedObservations = savedObservations.filter { onchainQuoteIDs.contains($0.key) }

        for quote in quotes {
            guard trackedMintUrls.contains(MintURLIdentity.normalized(quote.mintUrl.url)) else {
                continue
            }

            let paymentMethod = PaymentMethodKind.from(quote.paymentMethod)
            guard let paymentMethod else {
                continue
            }

            // Once CDK has a transaction for this quote — pending while a mint
            // is in flight, completed afterwards — the CDK row is authoritative
            // and the quote-backed row would only duplicate it. (BOLT12 offers
            // always stay in `getUnissuedMintQuotes()` because the SQL filter is
            // `amount_issued = 0 OR payment_method = 'bolt12'`.)
            if quoteIdsWithTransactions.contains(quote.id) {
                continue
            }

            // CDK 0.18 quotes carry `updatedAt` (creation time for an untouched
            // quote). The local first-seen map only backfills legacy rows that
            // predate the column.
            let timestamp: TimeInterval
            if quote.updatedAt > 0 {
                timestamp = TimeInterval(quote.updatedAt)
            } else {
                let firstSeen = timestamps[quote.id] ?? Date().timeIntervalSince1970
                timestamps[quote.id] = firstSeen
                timestamp = firstSeen
            }
            let createdAt = Date(timeIntervalSince1970: timestamp)
            let isUnfundedProbe = networkProbeQuoteIDs.contains(quote.id)
                && quote.amountPaid.value == 0
                && quote.amountIssued.value == 0
                && quote.state != .paid
                && quote.state != .issued
            // Inspect amountless addresses before requiring a mint-reported
            // amount, which can remain zero until enough confirmations arrive.
            // Never query external explorers for hidden network-detection probes.
            let observation: OnchainPaymentObservation?
            if includeRemoteObservations, paymentMethod == .onchain, !isUnfundedProbe {
                observation = await observeOnchainPayment(quote.request, quote.mintUrl.url, 1, createdAt)
            } else {
                observation = nil
            }
            if let observation {
                retainedObservations[quote.id] = observation
            }
            // Persist both the observed amount and txid: a txid alone cannot
            // reconstruct an amountless deposit after relaunch while offline.
            let lastOnchainObservation = retainedObservations[quote.id]

            // BOLT12 offers are reusable and long-lived, so a created-but-unpaid
            // offer must stay out of history entirely. Surface a BOLT12 quote
            // only once a payment has actually arrived (amountPaid/amountIssued),
            // ignoring the offer's nominal amount. Other methods keep showing
            // their pending quote (e.g. an unpaid BOLT11 invoice you generated).
            let amount: UInt64?
            var isUnfundedAddress = false
            if paymentMethod == .onchain {
                // A requested amount is not evidence that an address was funded.
                let fundedAmount = (quote.amountPaid.value > 0 ? quote.amountPaid.value : nil)
                    ?? (quote.amountIssued.value > 0 ? quote.amountIssued.value : nil)
                    ?? lastOnchainObservation?.amount
                // An address nothing has reached yet still lists, amountless,
                // like an unpaid Lightning invoice.
                isUnfundedAddress = fundedAmount == nil
                amount = fundedAmount ?? 0
            } else if paymentMethod == .bolt12 {
                amount = quote.amountPaid.value > 0
                    ? quote.amountPaid.value
                    : (quote.amountIssued.value > 0 ? quote.amountIssued.value : nil)
            } else {
                amount = quote.amount.flatMap { $0.value > 0 ? $0.value : nil }
                    ?? (quote.amountPaid.value > 0 ? quote.amountPaid.value : nil)
                    ?? (quote.amountIssued.value > 0 ? quote.amountIssued.value : nil)
            }

            guard let amount, amount > 0 || isUnfundedAddress else {
                continue
            }
            // An address made only to read the mint's network (on-chain rail
            // activation) isn't a request the user made: it lists once
            // Receive shows it or money reaches it.
            if isUnfundedAddress, networkProbeQuoteIDs.contains(quote.id) {
                continue
            }

            // A paid-but-unissued quote stays Pending even past expiry: the
            // invoice settled, and NUT-04 lets the wallet mint it afterwards.
            let isPaid = quote.state == .paid || quote.state == .issued || quote.amountPaid.value > 0
            let isUnpaidBolt11 = paymentMethod == .bolt11 && !isPaid
            let isPastExpiry = quote.expiry > 0 && Date().timeIntervalSince1970 > Double(quote.expiry)
            let isExpiredUnpaidRequest = (isUnpaidBolt11 || isUnfundedAddress) && isPastExpiry
            let status: WalletTransaction.TransactionStatus =
                isExpiredUnpaidRequest ? .expired
                : isUnfundedAddress ? .pending
                : quote.state == .issued || quote.amountIssued.value >= amount ? .completed
                : .pending

            var storedPaymentProof = lastOnchainObservation?.txid ?? savedPreimages[quote.id]
            if let observation {
                storedPaymentProof = observation.txid
                if savedPreimages[quote.id] != observation.txid {
                    savedPreimages[quote.id] = observation.txid
                    savedPreimagesDirty = true
                }
            }
            // One vocabulary with the receive sheet and the receipt.
            let deposit = paymentMethod == .onchain
                ? OnchainDepositStatus.resolve(
                    amountPaid: quote.amountPaid.value,
                    amountIssued: quote.amountIssued.value,
                    observation: lastOnchainObservation,
                    retryState: retryStates[quote.id] ?? .none,
                    isPastExpiry: isPastExpiry
                )
                : nil
            let statusNote = deposit?.historyText

            var transaction = WalletTransaction(
                id: quote.id,
                amount: amount,
                type: .incoming,
                kind: paymentMethod == .onchain ? .onchain : .lightning,
                date: createdAt,
                memo: nil,
                status: status,
                statusNote: statusNote,
                mintUrl: quote.mintUrl.url,
                preimage: storedPaymentProof,
                token: nil,
                invoice: quote.request,
                quoteId: quote.id
            )
            transaction.unit = PaymentRequestDecoder.unitDescription(quote.unit)
            transaction.isUnpaidInvoice = isUnpaidBolt11
            transaction.isUnfundedAddress = isUnfundedAddress
            transaction.onchainDeposit = deposit
            transactions.append(transaction)
        }

        if retainedObservations != savedObservations {
            walletStore.saveOnchainPaymentObservations(retainedObservations)
        }
        if savedPreimagesDirty {
            walletStore.savePaymentPreimages(savedPreimages)
        }
        return transactions
    }

    /// Candidate unissued on-chain deposit quote awaiting block-explorer observation.
    struct OnchainObservationCandidate: Equatable, Sendable {
        let id: String
        let address: String
        let mintURL: String
        let createdAt: Date
    }

    /// Snapshot unissued on-chain quotes from local SQLite so explorer HTTP
    /// calls can run without holding the wallet operation coordinator.
    func unissuedOnchainQuoteCandidates() async -> [OnchainObservationCandidate] {
        guard let database = walletDatabase() else { return [] }
        let trackedMintUrls = Set(
            getTrackedMintUrls()
                .filter { !$0.isEmpty }
                .map(MintURLIdentity.normalized)
        )
        guard !trackedMintUrls.isEmpty else { return [] }

        let transferQuoteIDs = walletStore.loadMintTransfers().ownedMintQuoteIDs
        let quoteIdsWithTransactions = Set(
            transactions
                .filter { !$0.isPendingReceiveToken && $0.id != $0.quoteId }
                .compactMap(\.quoteId)
        )
        let pendingQuotes: [MintQuote]
        do {
            pendingQuotes = try await database.getUnissuedMintQuotes()
        } catch {
            return []
        }

        let timestamps = loadMintQuoteTimestamps()
        let now = Date().timeIntervalSince1970
        var candidates: [OnchainObservationCandidate] = []

        for quote in pendingQuotes {
            guard !transferQuoteIDs.contains(quote.id),
                  !quoteIdsWithTransactions.contains(quote.id),
                  PaymentMethodKind.from(quote.paymentMethod) == .onchain,
                  trackedMintUrls.contains(MintURLIdentity.normalized(quote.mintUrl.url)) else {
                continue
            }
            let timestamp: TimeInterval = quote.updatedAt > 0
                ? TimeInterval(quote.updatedAt)
                : (timestamps[quote.id] ?? now)
            candidates.append(
                OnchainObservationCandidate(
                    id: quote.id,
                    address: quote.request,
                    mintURL: quote.mintUrl.url,
                    createdAt: Date(timeIntervalSince1970: timestamp)
                )
            )
        }
        return candidates
    }

    /// Observe unissued on-chain deposit addresses concurrently without holding
    /// the CDK operation lane. Persists any newly observed deposit details and
    /// returns `true` only when stored observations or preimages changed.
    func observeOnchainCandidates(
        _ candidates: [OnchainObservationCandidate]
    ) async -> Bool {
        guard !candidates.isEmpty else { return false }

        var scheduledTasks: [(String, Task<OnchainPaymentObservation?, Never>)] = []
        scheduledTasks.reserveCapacity(candidates.count)
        for candidate in candidates {
            let task = Task { @MainActor in
                await self.observeOnchainPayment(
                    candidate.address,
                    candidate.mintURL,
                    1,
                    candidate.createdAt
                )
            }
            scheduledTasks.append((candidate.id, task))
        }
        let tasks = scheduledTasks

        return await withTaskCancellationHandler {
            var fetched: [(String, OnchainPaymentObservation)] = []
            for (quoteID, task) in tasks {
                guard let observation = await task.value else { continue }
                fetched.append((quoteID, observation))
            }

            guard !Task.isCancelled, walletDatabase() != nil, !fetched.isEmpty else { return false }

            var observations = walletStore.loadOnchainPaymentObservations()
            var preimages = walletStore.loadPaymentPreimages()
            var observationsDirty = false
            var preimagesDirty = false

            for (quoteID, observation) in fetched {
                if observations[quoteID] != observation {
                    observations[quoteID] = observation
                    observationsDirty = true
                }
                if preimages[quoteID] != observation.txid {
                    preimages[quoteID] = observation.txid
                    preimagesDirty = true
                }
            }

            if observationsDirty {
                walletStore.saveOnchainPaymentObservations(observations)
            }
            if preimagesDirty {
                walletStore.savePaymentPreimages(preimages)
            }
            return observationsDirty || preimagesDirty
        } onCancel: {
            for (_, task) in tasks {
                task.cancel()
            }
        }
    }

    /// The last sighting stored for a deposit address, so a reopened sheet
    /// starts where History already is instead of at "Waiting for deposit".
    func storedOnchainObservation(quoteId: String) -> OnchainPaymentObservation? {
        walletStore.loadOnchainPaymentObservations()[quoteId]
    }

    /// The explorer check for one address on screen. The
    /// sighting is stored exactly as a History load stores it, so the sheet,
    /// the row and the receipt agree, and it survives a relaunch offline.
    func observeOnchainDeposit(
        quoteId: String,
        address: String,
        mintURL: String?,
        createdAt: Date
    ) async -> OnchainPaymentObservation? {
        guard let observation = await observeOnchainPayment(address, mintURL, 1, createdAt) else {
            return nil
        }
        var observations = walletStore.loadOnchainPaymentObservations()
        if observations[quoteId] != observation {
            observations[quoteId] = observation
            walletStore.saveOnchainPaymentObservations(observations)
        }
        if getPreimage(quoteId: quoteId) != observation.txid {
            savePreimage(quoteId: quoteId, preimage: observation.txid)
        }
        return observation
    }

    /// Retry state per quote, so a credited deposit whose ecash keeps failing
    /// reads "Retrying" rather than "Adding to wallet…".
    private func onchainRetryStates() -> [String: MintQuoteRetryState] {
        walletStore.loadMintQuoteSchedules().mapValues { MintQuoteSchedulePolicy.retryStatus(for: $0).state }
    }

    private func loadMintQuoteTimestamps() -> [String: TimeInterval] {
        walletStore.loadMintQuoteTimestamps()
    }

    private func persistMintQuoteTimestamps(
        for transactions: [WalletTransaction],
        using timestamps: [String: TimeInterval],
        initial: [String: TimeInterval]
    ) {
        let pendingQuoteIDs = Set(
            transactions
                .filter { $0.invoice != nil && ($0.kind == .lightning || $0.kind == .onchain) }
                .map(\.id)
        )

        let prunedTimestamps = timestamps.filter { pendingQuoteIDs.contains($0.key) }

        if prunedTimestamps != initial {
            walletStore.saveMintQuoteTimestamps(prunedTimestamps)
        }
    }
}

extension WalletTransaction.TransactionStatus {
    /// Project CDK's native transaction lifecycle onto the app's row status.
    /// `.expired` has no CDK counterpart; it is synthesized for unpaid invoices
    /// past their expiry.
    init(_ status: Cdk.TransactionStatus) {
        switch status {
        case .pending: self = .pending
        case .completed: self = .completed
        case .failed: self = .failed
        }
    }
}
