import Foundation
import Combine

/// What a move needs from the mints: their list, a deposit quote, and the
/// ecash rail's melt (quote, Max, pay) with its hardening unchanged.
/// `WalletSavingsMoveMints` in the app, a fake in tests.
@MainActor
protocol SavingsMoveMints: AnyObject {
    var mints: [MintInfo] { get }
    var activeMintURL: String? { get }
    /// The network read from the mint's deposit address, when known.
    func network(ofMint url: String) -> OnchainNetwork?
    /// A new on-chain mint quote at `mintURL`: its id and deposit address.
    /// `onCreated` runs before History reloads, so the quote can be claimed
    /// by a move before it could list as an address.
    func createDepositQuote(
        mintURL: String,
        onCreated: @escaping (_ quoteID: String, _ address: String) -> Void
    ) async throws -> (quoteID: String, address: String)
    func quoteMelt(_ request: RailQuoteRequest) async -> RailQuoteResult
    func maxMelt(_ request: RailQuoteRequest) async -> RailMaxResult
    func payMelt(_ quote: RailQuote) async throws -> RailPaymentResult
}

/// A priced move, as the review shows it.
struct SavingsMovePlan: Equatable {
    let direction: SavingsMoveDirection
    let mintURL: String
    /// Where the money goes: the mint's deposit address (to Spending) or
    /// Savings' own address (to Savings).
    let address: String
    /// The paying rail's own quote: the on-chain wallet's transaction (to
    /// Spending), the mint's melt (to Savings).
    let result: RailQuoteResult
    /// To Spending: the draft record holding the deposit quote.
    let recordID: String?

    var quote: RailQuote? { result.quote }
    /// The rail whose rows the review wears.
    var railID: PaymentRailID { direction == .toSpending ? .onchain : .cashu }
}

/// How a move went.
enum SavingsMoveOutcome: Equatable {
    /// The money is on its way; the record is committed.
    case moving(recordID: String)
    /// The Savings broadcast had no definite answer: it may be out. The same
    /// signed transaction is checked again, never a new one.
    case checking(recordID: String, txid: String)
    case failed(SavingsMoveFailure)
}

struct SavingsMoveFailure: Equatable, Error {
    let message: String
    var severity: ErrorSeverity = .error
    /// The money may have left: the mint hasn't confirmed either way.
    var awaitsConfirmation = false
    /// Moving again needs a new quote.
    var requiresFreshQuote = false
}

/// Moves money between Savings and Spending (onchain-wallet.md §10): picks
/// the mints that can take part, prices a move, runs it exactly once, and
/// keeps the record that ties its two legs together for History and for a
/// relaunch.
@MainActor
final class SavingsMoveService: ObservableObject {
    @Published private(set) var records: [SavingsMoveRecord]

    private let store: WalletStore
    private let onchain: OnchainPaymentRail
    private let mintSource: SavingsMoveMints
    private let now: () -> Date
    /// Moves running in this process: never started twice.
    private var inFlight: Set<String> = []
    private var cancellables: Set<AnyCancellable> = []

    init(
        store: WalletStore,
        onchain: OnchainPaymentRail,
        mints: SavingsMoveMints,
        now: @escaping () -> Date = Date.init
    ) {
        self.store = store
        self.onchain = onchain
        self.mintSource = mints
        self.now = now
        records = store.loadSavingsMoves()
        // A move's payout is the user's own money arriving: no arrival plays.
        onchain.isOwnMoneyArrival = { [weak self] transaction in
            guard let self, transaction.isIncoming else { return false }
            return self.records.isPayout(
                txid: transaction.txid,
                address: transaction.ownAddress,
                amount: transaction.amount
            )
        }
        // A Savings transaction seen for a move whose id wasn't saved yet
        // (cut off right after signing, or a payout arriving) is linked here.
        onchain.$snapshot
            .removeDuplicates()
            .sink { [weak self] _ in Task { @MainActor in self?.reconcile() } }
            .store(in: &cancellables)
    }

    /// Reads the records again (a wallet was reset or replaced).
    func reload() {
        records = store.loadSavingsMoves()
        inFlight = []
    }

    // MARK: - Who can take part

    /// The mints a move can use: on-chain minting (to Spending) or melting
    /// (to Savings), on Savings' network when the mint's is known.
    func mints(for direction: SavingsMoveDirection) -> [MintInfo] {
        guard onchain.isAvailable, let network = onchain.network else { return [] }
        return mintSource.mints.filter { mint in
            let supports = direction == .toSpending
                ? mint.supportedMintMethods.contains(.onchain)
                : mint.canMelt(.onchain)
            guard supports, mint.units.contains(where: CurrencyRegistry.isSatoshiUnit) else { return false }
            if let detected = mintSource.network(ofMint: mint.url) { return detected == network }
            return true
        }
    }

    /// The directions Settings → Savings offers: those with a mint.
    var offeredDirections: [SavingsMoveDirection] {
        SavingsMoveDirection.allCases.filter { !mints(for: $0).isEmpty }
    }

    /// Whether the source holds anything to move: Savings' spendable
    /// balance, or ecash at any mint that can pay out on-chain.
    func hasSourceFunds(_ direction: SavingsMoveDirection) -> Bool {
        switch direction {
        case .toSpending: return onchain.balance.spendableSat > 0
        case .toSavings: return mints(for: .toSavings).contains { $0.balance > 0 }
        }
    }

    /// The mint a move starts with: the active mint when it can take part
    /// (and, paying out, holds something), else the one holding the most.
    func defaultMint(for direction: SavingsMoveDirection) -> MintInfo? {
        let eligible = mints(for: direction)
        if let active = mintSource.activeMintURL,
           let match = eligible.first(where: { Self.sameMint($0.url, active) }),
           direction == .toSpending || match.balance > 0 {
            return match
        }
        switch direction {
        case .toSpending: return eligible.first
        case .toSavings: return eligible.max { $0.balance < $1.balance } ?? eligible.first
        }
    }

    func mint(_ url: String) -> MintInfo? {
        mintSource.mints.first { Self.sameMint($0.url, url) }
    }

    /// What the source can spend: Savings, or the mint's ecash.
    func availableSat(_ direction: SavingsMoveDirection, mintURL: String?) -> UInt64 {
        switch direction {
        case .toSpending: return onchain.balance.spendableSat
        case .toSavings: return mintURL.flatMap(mint)?.balance ?? 0
        }
    }

    func limits(_ direction: SavingsMoveDirection, mintURL: String?) -> SavingsMoveLimits {
        mintURL.flatMap(mint).map { SavingsMoveLimits.of($0, direction: direction) } ?? SavingsMoveLimits()
    }

    // MARK: - Pricing

    /// Prices a move of `amountSat` (or everything, with `sendMax`) through
    /// `mintURL`. To Spending creates (or reuses) the mint's deposit quote
    /// and prices the Savings transaction to it; to Savings asks the mint
    /// to pay Savings' next unused address.
    func plan(
        _ direction: SavingsMoveDirection,
        amountSat: UInt64,
        sendMax: Bool,
        mintURL: String,
        options: RailQuoteOptions
    ) async throws -> SavingsMovePlan {
        switch direction {
        case .toSpending:
            let draft = try await depositDraft(mintURL: mintURL)
            var request = RailQuoteRequest(destination: .bitcoinAddress(draft.address), amountSat: amountSat)
            request.sendMaxRailID = sendMax ? .onchain : nil
            request.options = options
            let result = await onchain.quote(request)
            return SavingsMovePlan(direction: direction, mintURL: mintURL, address: draft.address, result: result, recordID: draft.id)
        case .toSavings:
            let address = try await savingsAddress()
            var request = RailQuoteRequest(destination: .bitcoinAddress(address), amountSat: amountSat)
            request.sendMaxRailID = sendMax ? .cashu : nil
            request.options = options
            request.options.mintURL = mintURL
            let result = await mintSource.quoteMelt(request)
            if case .ecashMelt(let melt)? = result.quote?.payload,
               !Self.sameMint(melt.mintUrl, mintURL) {
                // Never paid from a mint the review didn't name.
                throw SavingsMoveFailure(message: "This mint can't pay out to Savings right now.", requiresFreshQuote: true)
            }
            return SavingsMovePlan(direction: direction, mintURL: mintURL, address: address, result: result, recordID: nil)
        }
    }

    /// The most a move can carry, fee included.
    func maxAmount(_ direction: SavingsMoveDirection, mintURL: String, options: RailQuoteOptions) async -> RailMaxResult {
        do {
            switch direction {
            case .toSpending:
                // The mint's own address when a review already asked for
                // it; else Savings' own address stands in (same kind of
                // output). The review prices Max again to the mint.
                let draft = draftAddress(mintURL: mintURL)
                let address: String
                if let draft { address = draft } else { address = try await savingsAddress() }
                var request = RailQuoteRequest(destination: .bitcoinAddress(address), amountSat: 0)
                request.sendMaxRailID = .onchain
                request.options = options
                return await onchain.maxSendable(request)
            case .toSavings:
                let address = try await savingsAddress()
                var request = RailQuoteRequest(destination: .bitcoinAddress(address), amountSat: 0)
                request.sendMaxRailID = .cashu
                request.options = options
                request.options.mintURL = mintURL
                return await mintSource.maxMelt(request)
            }
        } catch {
            return .failed(RailQuoteFailure(message: Self.message(for: error)))
        }
    }

    // MARK: - Moving

    /// Runs the reviewed move once. The record is committed before any money
    /// leaves; a second call for the same move only reports where it is.
    func move(_ plan: SavingsMovePlan) async -> SavingsMoveOutcome {
        guard let quote = plan.quote else {
            return .failed(SavingsMoveFailure(message: "Check the amount and try again.", requiresFreshQuote: true))
        }
        switch plan.direction {
        case .toSpending: return await moveToSpending(plan, quote: quote)
        case .toSavings: return await moveToSavings(plan, quote: quote)
        }
    }

    private func moveToSpending(_ plan: SavingsMovePlan, quote: RailQuote) async -> SavingsMoveOutcome {
        guard case .onchain(let sendQuote) = quote.payload,
              let recordID = plan.recordID,
              var record = record(recordID) else {
            return .failed(SavingsMoveFailure(message: "Check the amount and try again.", requiresFreshQuote: true))
        }
        // Already sent (a second tap, a retry after a relaunch): report it.
        if record.state == .committed {
            if let txid = record.txid, onchain.pendingBroadcastTxids.contains(txid) {
                return .checking(recordID: recordID, txid: txid)
            }
            return .moving(recordID: recordID)
        }
        guard inFlight.insert(recordID).inserted else { return .moving(recordID: recordID) }
        defer { inFlight.remove(recordID) }

        record.state = .committed
        record.amount = sendQuote.amountSat
        record.createdAt = now()
        save(record)
        do {
            let sent = try await onchain.send(sendQuote)
            record.txid = sent.reference
            record.amount = sent.amountSat
            save(record)
            return .moving(recordID: recordID)
        } catch OnchainWalletError.possiblySent(let txid) {
            record.txid = txid
            save(record)
            return .checking(recordID: recordID, txid: txid)
        } catch {
            // Nothing was sent: the signed transaction is kept by the
            // wallet before it is broadcast, and this one never got there.
            record.state = .draft
            record.amount = 0
            save(record)
            return .failed(SavingsMoveFailure(
                message: OnchainPaymentRail.message(for: error),
                severity: .caution,
                requiresFreshQuote: true
            ))
        }
    }

    private func moveToSavings(_ plan: SavingsMovePlan, quote: RailQuote) async -> SavingsMoveOutcome {
        guard case .ecashMelt(let melt) = quote.payload else {
            return .failed(SavingsMoveFailure(message: "Check the amount and try again.", requiresFreshQuote: true))
        }
        if let existing = records.first(where: { $0.direction == .toSavings && $0.quoteID == melt.id }),
           existing.state == .committed {
            return .moving(recordID: existing.id)
        }
        var record = SavingsMoveRecord(
            id: UUID().uuidString,
            direction: .toSavings,
            mintURL: melt.mintUrl,
            quoteID: melt.id,
            address: plan.address,
            amount: melt.amount,
            createdAt: now(),
            state: .committed
        )
        guard inFlight.insert(record.id).inserted else { return .moving(recordID: record.id) }
        defer { inFlight.remove(record.id) }
        save(record)

        let result: RailPaymentResult
        do {
            result = try await mintSource.payMelt(quote)
        } catch {
            // The melt's outcome isn't known: the record stays, and History
            // shows the move once either leg appears.
            return .failed(SavingsMoveFailure(message: error.walletMessage.text, awaitsConfirmation: true))
        }
        switch result {
        case .settled(let receipt):
            adoptMeltQuote(receipt.meltQuoteID, into: &record)
            return .moving(recordID: record.id)
        case .pending(let pending):
            adoptMeltQuote(pending.receipt?.meltQuoteID, into: &record)
            return .moving(recordID: record.id)
        case .failed(let failure):
            if failure.awaitsConfirmation {
                return .failed(SavingsMoveFailure(
                    message: failure.message,
                    severity: failure.severity,
                    awaitsConfirmation: true
                ))
            }
            // Nothing left the mint: no move to remember.
            remove(record.id)
            return .failed(SavingsMoveFailure(
                message: failure.message,
                severity: failure.severity,
                requiresFreshQuote: failure.requiresFreshQuote
            ))
        }
    }

    /// An expired melt quote is priced again when paid; the move follows the
    /// one actually paid.
    private func adoptMeltQuote(_ quoteID: String?, into record: inout SavingsMoveRecord) {
        guard let quoteID, quoteID != record.quoteID else { return }
        record.quoteID = quoteID
        save(record)
    }

    /// Checks a Savings payment whose broadcast had no definite answer.
    func checkAgain(recordID: String) async -> SavingsMoveOutcome {
        guard let record = record(recordID), let txid = record.txid else {
            return .moving(recordID: recordID)
        }
        do {
            _ = try await onchain.confirmBroadcast(txid: txid)
            return .moving(recordID: recordID)
        } catch OnchainWalletError.possiblySent {
            return .checking(recordID: recordID, txid: txid)
        } catch {
            // The network refused it: nothing was sent, the coins are free.
            var reverted = record
            reverted.state = .draft
            reverted.amount = 0
            reverted.txid = nil
            save(reverted)
            return .failed(SavingsMoveFailure(
                message: OnchainPaymentRail.message(for: error),
                severity: .caution,
                requiresFreshQuote: true
            ))
        }
    }

    // MARK: - Status

    /// Whether the move is done: the money can be spent where it went
    /// (`SavingsMoveProjection`'s rule), read from its History row.
    func status(of recordID: String, in history: [WalletTransaction]) -> WalletTransaction.TransactionStatus? {
        history.first { $0.id == SavingsMoveProjection.rowID(recordID) }?.status
    }

    // MARK: - Records

    func record(_ id: String) -> SavingsMoveRecord? {
        records.first { $0.id == id }
    }

    private func save(_ record: SavingsMoveRecord) {
        records = records.upserting(record)
        store.saveSavingsMoves(records)
    }

    private func remove(_ id: String) {
        records.removeAll { $0.id == id }
        store.saveSavingsMoves(records)
    }

    /// Links a committed move to its Savings transaction once the wallet has
    /// it: the payment a move signed but whose id wasn't saved, or the payout
    /// arriving at Savings' address.
    func reconcile() {
        guard onchain.isLoaded else { return }
        let transactions = onchain.snapshot.transactions
        var changed = false
        var updated = records
        for index in updated.indices {
            let record = updated[index]
            guard record.state == .committed, record.txid == nil, !inFlight.contains(record.id) else { continue }
            let match: OnchainTransaction?
            switch record.direction {
            case .toSpending:
                match = transactions.first {
                    !$0.isIncoming && SavingsMoveProjection.sameAddress($0.recipientAddress, record.address)
                }
            case .toSavings:
                match = transactions.first {
                    $0.isIncoming && SavingsMoveProjection.sameAddress($0.ownAddress, record.address)
                        && (record.amount == 0 || $0.amount == record.amount)
                }
            }
            guard let match else { continue }
            updated[index].txid = match.txid
            changed = true
        }
        guard changed else { return }
        records = updated
        store.saveSavingsMoves(records)
    }

    // MARK: - Addresses

    /// The deposit quote a move to Spending pays: a draft one at this mint a
    /// review left behind, else a new one, claimed before it can list.
    private func depositDraft(mintURL: String) async throws -> SavingsMoveRecord {
        if let draft = records.first(where: {
            $0.direction == .toSpending && $0.state == .draft && Self.sameMint($0.mintURL, mintURL)
                && !inFlight.contains($0.id)
        }) {
            return draft
        }
        let id = UUID().uuidString
        let created = now()
        let quote = try await mintSource.createDepositQuote(mintURL: mintURL) { [weak self] quoteID, address in
            self?.save(SavingsMoveRecord(
                id: id, direction: .toSpending, mintURL: mintURL,
                quoteID: quoteID, address: address, createdAt: created
            ))
        }
        let draft = record(id) ?? SavingsMoveRecord(
            id: id, direction: .toSpending, mintURL: mintURL,
            quoteID: quote.quoteID, address: quote.address, createdAt: created
        )
        save(draft)
        guard onchain.network?.looksLikeAddress(quote.address) == true else {
            throw SavingsMoveFailure(message: OnchainWalletError.wrongNetwork.errorDescription ?? "", requiresFreshQuote: true)
        }
        return draft
    }

    private func draftAddress(mintURL: String) -> String? {
        records.first {
            $0.direction == .toSpending && $0.state == .draft && Self.sameMint($0.mintURL, mintURL)
        }?.address
    }

    /// Savings' lowest unused receive address, revealed and kept by the
    /// wallet. The same address Receive would show until money reaches it;
    /// History tells a move's payout apart by its melt and amount.
    private func savingsAddress() async throws -> String {
        try await onchain.receiveRequest(amountSat: nil).address
    }

    // MARK: - Helpers

    static func message(for error: Error) -> String {
        if let failure = error as? SavingsMoveFailure { return failure.message }
        if error is OnchainWalletError { return OnchainPaymentRail.message(for: error) }
        return error.walletMessage.text
    }

    static func sameMint(_ lhs: String, _ rhs: String) -> Bool {
        MintURLIdentity.normalized(lhs) == MintURLIdentity.normalized(rhs)
    }
}

// MARK: - App wiring

/// The mints as the wallet holds them, and the ecash rail's melt.
@MainActor
final class WalletSavingsMoveMints: SavingsMoveMints {
    private weak var walletManager: WalletManager?
    private let cashu: CashuPaymentRail
    private let settings: OnchainRailSettings

    init(walletManager: WalletManager, cashu: CashuPaymentRail, settings: OnchainRailSettings) {
        self.walletManager = walletManager
        self.cashu = cashu
        self.settings = settings
    }

    var mints: [MintInfo] { walletManager?.mints ?? [] }
    var activeMintURL: String? { walletManager?.activeMint?.url }

    func network(ofMint url: String) -> OnchainNetwork? {
        settings.mintNetwork(for: url)
    }

    func createDepositQuote(
        mintURL: String,
        onCreated: @escaping (String, String) -> Void
    ) async throws -> (quoteID: String, address: String) {
        #if DEBUG
        // UI tests: the mint hands out this address without a live mint.
        if let address = AppRuntime.current.test.fakeMintDepositAddress {
            onCreated("uitest-move-deposit", address)
            return ("uitest-move-deposit", address)
        }
        #endif
        guard let walletManager else { throw WalletError.notInitialized }
        let quote = try await walletManager.createMintQuote(
            amount: nil,
            method: .onchain,
            targetMintURL: mintURL,
            onCreated: { onCreated($0.id, PaymentRequestParser.normalizeBitcoinRequest($0.request)) }
        )
        return (quote.id, PaymentRequestParser.normalizeBitcoinRequest(quote.request))
    }

    func quoteMelt(_ request: RailQuoteRequest) async -> RailQuoteResult {
        await cashu.quote(request)
    }

    func maxMelt(_ request: RailQuoteRequest) async -> RailMaxResult {
        await cashu.maxSendable(request)
    }

    func payMelt(_ quote: RailQuote) async throws -> RailPaymentResult {
        try await cashu.pay(quote)
    }
}
