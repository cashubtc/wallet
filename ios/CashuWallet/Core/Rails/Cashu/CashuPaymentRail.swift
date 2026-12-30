import Foundation

/// The ecash rail, as an adapter over the existing `WalletManager`. It exposes
/// balance, activity and availability so the registry can aggregate, answers
/// `canPay` for routing, and prices and pays melts (Lightning invoices,
/// offers and addresses, Bitcoin addresses) with today's mint code unchanged:
/// mint selection, the fee reserve ("Up to"), Max, NUT-05 async settlement
/// and melt recovery all stay in `WalletManager` / `LightningService`.
@MainActor
final class CashuPaymentRail: SendingRail {
    let id = PaymentRailID.cashu
    let privacy = PaymentPrivacy.private
    /// A melt quote tells the mint where the money goes.
    let revealsDestination = true

    private weak var walletManager: WalletManager?
    private let mintNetwork: (String) -> OnchainNetwork?
    /// The amount step's winning Max quote, reused once when Continue asks
    /// for exactly that amount at that mint (no second round-trip).
    private var cachedMaxQuote: CachedMaxMeltQuote?

    init(
        walletManager: WalletManager,
        mintNetwork: @escaping (String) -> OnchainNetwork? = { OnchainRailSettings.shared.mintNetwork(for: $0) }
    ) {
        self.walletManager = walletManager
        self.mintNetwork = mintNetwork
    }

    private var mints: [MintInfo] { walletManager?.mints ?? [] }

    /// The mints a melt can come from: every mint, or the active one alone
    /// when the list hasn't loaded.
    private var meltMints: [MintInfo] {
        mints.isEmpty ? (walletManager?.activeMint.map { [$0] } ?? []) : mints
    }

    var isAvailable: Bool { !mints.isEmpty }

    var balance: RailBalance {
        RailBalance(
            spendableSat: walletManager?.balance ?? 0,
            pendingIncomingSat: 0,
            pendingOutgoingSat: 0
        )
    }

    var activity: [RailActivity] {
        (walletManager?.transactions ?? [])
            .filter { CurrencyRegistry.isSatoshiUnit($0.unit) }
            .map { transaction in
                RailActivity(
                    id: transaction.id,
                    railID: id,
                    direction: transaction.type == .incoming ? .incoming : .outgoing,
                    amountSat: transaction.amount,
                    feeSat: transaction.fee > 0 ? transaction.fee : nil,
                    feeRateSatPerVb: nil,
                    date: transaction.date,
                    confirmations: transaction.status == .pending ? 0 : 1,
                    blockHeight: nil,
                    counterparty: nil,
                    ownAddress: nil,
                    reference: transaction.preimage,
                    canSpeedUp: false
                )
            }
    }

    func canPay(_ destination: PaymentDestination) -> Bool {
        switch destination.kind {
        case .bitcoinAddress:
            guard destination.isSatUnit else { return false }
            return !compatibleMints(for: destination).isEmpty
        case .lightningInvoice:
            return mints.contains { $0.canMelt(.bolt11, amountless: destination.isAmountless) }
        case .lightningOffer:
            return mints.contains { $0.supportedMeltMethods.contains(.bolt12) }
        case .lightningAddress:
            return mints.contains {
                $0.supportedMeltMethods.contains(.bolt11) || $0.supportedMeltMethods.contains(.bolt12)
            }
        case .cashuToken, .cashuRequest:
            return isAvailable
        }
    }

    /// Receive uses the active mint, as the Receive screen does.
    func canReceive(_ kind: ReceiveKind) -> Bool {
        let methods = walletManager?.activeMint?.supportedMintMethods ?? []
        switch kind {
        case .onchainAddress: return methods.contains(.onchain)
        case .lightningInvoice: return methods.contains(.bolt11)
        case .reusableOffer: return methods.contains(.bolt12)
        case .ecash: return isAvailable
        }
    }

    func refresh() async {
        guard let walletManager else { return }
        await walletManager.syncPendingMintQuotes(force: true)
        await walletManager.checkAllPendingTokens()
    }

    // MARK: - Mint selection (as Send always chose)

    static func meltMethod(for destination: PaymentDestination) -> PaymentMethodKind? {
        switch destination.kind {
        case .bitcoinAddress: return .onchain
        case .lightningInvoice: return .bolt11
        case .lightningOffer: return .bolt12
        case .lightningAddress: return .bolt11
        case .cashuToken, .cashuRequest: return nil
        }
    }

    /// Mints that can melt to this destination.
    func compatibleMints(for destination: PaymentDestination) -> [MintInfo] {
        switch destination.kind {
        case .lightningAddress:
            // Lightning addresses may resolve via LNURL (BOLT11) or BIP-353 (BOLT12).
            return meltMints.filter {
                $0.supportedMeltMethods.contains(.bolt11) || $0.supportedMeltMethods.contains(.bolt12)
            }
        case .bitcoinAddress:
            let target = destination.target
            return meltMints.filter { mint in
                guard mint.canMelt(.onchain, amountless: false) else { return false }
                if let target, let detected = mintNetwork(mint.url) {
                    return detected.looksLikeAddress(target)
                }
                return true
            }
        default:
            guard let method = Self.meltMethod(for: destination) else { return [] }
            return meltMints.filter { $0.canMelt(method, amountless: destination.isAmountless) }
        }
    }

    /// The mint a melt pays from: the one asked for, else the active mint
    /// when it can cover the amount, else the first that can (sorted), else
    /// any compatible mint. When `strictPreferred` is true, returns nil if the
    /// requested mint is unavailable rather than switching mints.
    func payingMint(
        for destination: PaymentDestination,
        amountSat: UInt64,
        preferredURL: String?,
        strictPreferred: Bool = false
    ) -> MintInfo? {
        let compatible = compatibleMints(for: destination)
        if let preferredURL {
            let normalizedPreferred = MintURLIdentity.normalized(preferredURL)
            if let match = compatible.first(where: { MintURLIdentity.normalized($0.url) == normalizedPreferred }) {
                return match
            }
            if strictPreferred { return nil }
        }
        guard !compatible.isEmpty else { return nil }
        let affordable = amountSat > 0 ? compatible.filter { $0.balance >= amountSat } : compatible
        let candidates = affordable.isEmpty ? compatible : affordable
        if let active = walletManager?.activeMint, candidates.contains(where: { $0.id == active.id }) {
            return active
        }
        return MintSelection.sorted(candidates).first
    }

    private func mint(url: String) -> MintInfo? {
        let normalized = MintURLIdentity.normalized(url)
        return mints.first { MintURLIdentity.normalized($0.url) == normalized }
            ?? (walletManager?.activeMint.map { MintURLIdentity.normalized($0.url) == normalized } == true ? walletManager?.activeMint : nil)
    }

    // MARK: - SendingRail

    func spendableSat(for destination: PaymentDestination, options: RailQuoteOptions) -> UInt64 {
        let compatible = compatibleMints(for: destination)
        if let url = options.mintURL {
            let normalized = MintURLIdentity.normalized(url)
            if let chosen = compatible.first(where: { MintURLIdentity.normalized($0.url) == normalized }) {
                return chosen.balance
            }
        }
        return compatible.map(\.balance).max() ?? 0
    }

    func quote(_ request: RailQuoteRequest) async -> RailQuoteResult {
        await quote(request, strictPreferredMint: false)
    }

    private func quote(_ request: RailQuoteRequest, strictPreferredMint: Bool) async -> RailQuoteResult {
        guard walletManager != nil, let target = request.destination.target else {
            return .failed(message: "No mint supports \(methodName(request.destination)) payments.")
        }
        guard let mint = payingMint(
            for: request.destination,
            amountSat: request.amountSat,
            preferredURL: request.options.mintURL,
            strictPreferred: strictPreferredMint
        ) else {
            return .failed(message: "No mint supports \(methodName(request.destination)) payments.")
        }
        // The amount step's Max already priced exactly this.
        if request.sendsMax(on: id), let cached = cachedMaxQuote,
           cached.matches(request: target, amount: request.amountSat, mintURL: mint.url),
           request.options.mintFeeTier == nil
            || cached.quote.estimatedBlocks.map(FeeTier.init(estimatedBlocks:)) == request.options.mintFeeTier {
            cachedMaxQuote = nil
            return await result(for: cached.quote, request: request)
        }
        do {
            let quote = try await meltQuote(
                destination: request.destination,
                target: target,
                amount: request.amountSat,
                mintURL: mint.url,
                feeTier: request.options.mintFeeTier
            )
            return await result(for: quote, request: request)
        } catch {
            if error.isInsufficientBalanceError {
                // The mint refused the quote for balance: the same shortfall
                // as a quote the balance can't cover, in the mint's words.
                return .unaffordable(
                    availableSat: mint.balance,
                    neededSat: request.amountSat,
                    detail: RailShortfallDetail(message: error.walletMessage.text)
                )
            }
            return .failed(RailQuoteFailure(error: error))
        }
    }

    /// A landed quote the paying mint can't cover is a shortfall, not a price.
    /// An on-chain melt is prepared once for review, so the fee shown includes
    /// the input and swap fees of the proofs it will spend, and paying can
    /// check that they haven't changed.
    private func result(for quote: MeltQuoteInfo, request: RailQuoteRequest) async -> RailQuoteResult {
        let balance = mint(url: quote.mintUrl)?.balance
        if let balance, balance < quote.totalAmount {
            return .unaffordable(
                availableSat: balance,
                neededSat: quote.totalAmount,
                detail: RailShortfallDetail(payload: .ecashMelt(quote))
            )
        }
        var reviewed = quote
        if quote.paymentMethod == .onchain {
            do {
                guard let walletManager else { throw WalletError.notInitialized }
                reviewed.preparationFees = try await walletManager.reviewMeltPreparation(
                    quoteId: quote.id,
                    mintUrl: quote.mintUrl
                )
            } catch {
                if error.isInsufficientBalanceError {
                    return .unaffordable(
                        availableSat: balance ?? 0,
                        neededSat: quote.totalAmount,
                        detail: RailShortfallDetail(message: error.walletMessage.text)
                    )
                }
                return .failed(RailQuoteFailure(error: error))
            }
        }
        let maximumTotal = reviewed.amount.saturatingAdd(reviewed.maximumFee)
        if let balance, balance < maximumTotal {
            return .unaffordable(
                availableSat: balance,
                neededSat: maximumTotal,
                detail: RailShortfallDetail(payload: .ecashMelt(reviewed))
            )
        }
        return .quoted(RailQuote(
            railID: id,
            privacy: privacy,
            request: request,
            amountSat: reviewed.amount,
            feeSat: reviewed.maximumFee,
            feeKind: .upTo,
            payload: .ecashMelt(reviewed)
        ))
    }

    /// Lightning and on-chain payments also spend the mint's fee reserve, so
    /// Max asks the mint what fits instead of filling the gross balance.
    func maxSendable(_ request: RailQuoteRequest) async -> RailMaxResult {
        guard let target = request.destination.target,
              let mint = payingMint(for: request.destination, amountSat: 0, preferredURL: request.options.mintURL) else {
            return .unavailable
        }
        cachedMaxQuote = nil
        // An on-chain melt's review adds the input and swap fees of the
        // proofs it spends, so its Max is sized with them too.
        let reviewsPreparation = request.destination.kind == .bitcoinAddress
        do {
            let payable = try await largestPayableMeltAmount(
                balance: mint.balance,
                rounds: reviewsPreparation ? reviewedMeltMaxRounds : 4,
                probe: { amount in
                    do {
                        let quote = try await self.meltQuote(
                            destination: request.destination,
                            target: target,
                            amount: amount,
                            mintURL: mint.url,
                            feeTier: request.options.mintFeeTier
                        )
                        return .quote(quote)
                    } catch NFCPaymentError.insufficientBalance(let required, _) where required > mint.balance {
                        // The quote didn't fit; its required total is what we need.
                        return .insufficientBalance(requiredTotal: required)
                    }
                },
                review: reviewsPreparation ? { quote in try await self.preparationProbe(quote) } : nil
            )
            guard let payable else {
                let canChooseAnother = meltMints.count > 1
                return .unaffordable(
                    message: "This mint's balance can't cover the network fee for this payment."
                        + (canChooseAnother ? " Choose another mint." : "")
                )
            }
            cachedMaxQuote = CachedMaxMeltQuote(
                request: target,
                amount: payable.amount,
                mintURL: mint.url,
                quote: payable.quote
            )
            return .amount(payable.amount, adjustedForFee: payable.amount < mint.balance)
        } catch {
            return .failed(RailQuoteFailure(error: error))
        }
    }

    /// Max's look at a candidate melt's preparation: proofs that can't cover
    /// their own fees are a smaller Max, not an error.
    private func preparationProbe(_ quote: MeltQuoteInfo) async throws -> MeltPreparationProbe {
        guard let walletManager else { throw WalletError.notInitialized }
        do {
            return .fees(try await walletManager.reviewMeltPreparation(quoteId: quote.id, mintUrl: quote.mintUrl))
        } catch where error.isInsufficientBalanceError {
            return .unaffordable
        }
    }

    func pay(_ quote: RailQuote) async throws -> RailPaymentResult {
        cachedMaxQuote = nil
        guard case .ecashMelt(var melt) = quote.payload, let walletManager else {
            let error = WalletError.networkError("This payment can't be made through a mint.")
            return .failed(RailPaymentFailure(error: error, message: error.walletMessage.text))
        }
        // Mints keep melt quotes briefly (often a minute). A quote that ran
        // out while the user read the review is priced again at the same
        // mint and speed (and prepared again when the review was); it is paid
        // only if it costs no more than what was reviewed, otherwise the
        // review shows the new price.
        if Self.needsFreshQuote(melt) {
            var pinnedRequest = quote.request.pinningMint(melt.mintUrl)
            if melt.paymentMethod == .onchain,
               pinnedRequest.options.mintFeeTier == nil,
               let blocks = melt.estimatedBlocks {
                pinnedRequest.options.mintFeeTier = FeeTier(estimatedBlocks: blocks)
            }
            switch await self.quote(pinnedRequest, strictPreferredMint: true) {
            case .quoted(let fresh):
                guard case .ecashMelt(let freshMelt) = fresh.payload,
                      MintURLIdentity.normalized(freshMelt.mintUrl) == MintURLIdentity.normalized(melt.mintUrl),
                      freshMelt.paymentMethod == melt.paymentMethod,
                      freshMelt.amount == melt.amount,
                      (freshMelt.preparationFees == nil) == (melt.preparationFees == nil),
                      freshMelt.maximumFee <= melt.maximumFee else {
                    return .failed(RailPaymentFailure(
                        error: WalletError.networkError(Self.priceChangedMessage),
                        message: Self.priceChangedMessage,
                        severity: .caution,
                        requiresFreshQuote: true
                    ))
                }
                melt = freshMelt
            case .unaffordable, .failed:
                return .failed(RailPaymentFailure(
                    error: WalletError.networkError(Self.priceChangedMessage),
                    message: Self.priceChangedMessage,
                    severity: .caution,
                    requiresFreshQuote: true
                ))
            }
        }
        do {
            let result = try await walletManager.meltTokens(
                quoteId: melt.id,
                mintUrl: melt.mintUrl,
                selection: melt.preparationFees.map { .reviewed($0) } ?? .automatic
            )
            let receipt = RailPaymentReceipt(
                railID: id,
                reference: result.preimage,
                amountSat: result.amount,
                feeSat: result.feePaid,
                explorerURL: nil,
                payload: .ecashMelt(result),
                meltQuoteID: melt.id
            )
            if result.settlement == .pending {
                // The mint took it and pays out in the background (NUT-05).
                return .pending(RailPendingPayment(kind: .processing, railID: id, reference: nil, receipt: receipt))
            }
            return .settled(receipt)
        } catch let change as MeltInputFeeChanged {
            // Nothing was sent: the review asks for the payment again at the new fee.
            return .failed(RailPaymentFailure(
                error: change,
                message: Self.feeChangedMessage,
                severity: .caution,
                requiresFreshQuote: true
            ))
        } catch {
            let message = error.walletMessage
            return .failed(RailPaymentFailure(
                error: error,
                message: message.text,
                severity: message.severity,
                isTerminal: message.recoverability == .terminal,
                isInsufficientBalance: error.isInsufficientBalanceError,
                awaitsConfirmation: message.awaitsMintConfirmation,
                requiresFreshQuote: error.meltRetryRequiresFreshQuote
            ))
        }
    }

    /// An accepted melt settles in the background (the foreground poll and
    /// startup recovery reconcile it): nothing to ask here.
    func recheck(_ pending: RailPendingPayment) async -> RailPaymentResult {
        .pending(pending)
    }

    // MARK: - Melt quotes (unchanged mint calls)

    /// One melt quote for the destination at `amount` (0 lets an invoice or
    /// offer that carries its own amount use it).
    private func meltQuote(
        destination: PaymentDestination,
        target: String,
        amount: UInt64,
        mintURL: String,
        feeTier: FeeTier? = nil
    ) async throws -> MeltQuoteInfo {
        guard let walletManager else { throw WalletError.notInitialized }
        switch destination.kind {
        case .bitcoinAddress:
            return try await walletManager.createOnchainMeltQuote(
                address: target, amount: amount, preferredMintURL: mintURL, feeTier: feeTier
            )
        case .lightningAddress:
            return try await walletManager.createHumanReadableMeltQuote(
                address: target, amount: amount, preferredMintURL: mintURL
            )
        case .lightningInvoice, .lightningOffer:
            return try await walletManager.createMeltQuote(
                request: target,
                amount: amount > 0 ? amount : nil,
                preferredMintURL: mintURL
            )
        case .cashuToken, .cashuRequest:
            throw WalletError.networkError("This payment can't be made through a mint.")
        }
    }

    private func methodName(_ destination: PaymentDestination) -> String {
        Self.meltMethod(for: destination).map { method in
            if destination.kind == .lightningAddress { return PaymentMethodKind.bolt11.displayName }
            return method.displayName
        } ?? "this"
    }
}

// MARK: - Expired melt quotes

extension CashuPaymentRail {
    /// What the review shows when a quote ran out and the mint's new price is
    /// higher than the one reviewed (or the mint couldn't price it again).
    nonisolated static let priceChangedMessage = "The mint's fee changed. Check it and send again."

    /// What the review shows when the proofs a reviewed melt spends would now
    /// cost other input or swap fees. Nothing was sent.
    /// Same words as `priceChangedMessage`: to the user both are a changed fee.
    nonisolated static let feeChangedMessage = priceChangedMessage

    /// A melt quote that has expired, or will within a few seconds (the time a
    /// melt request takes to reach the mint).
    nonisolated static func needsFreshQuote(_ melt: MeltQuoteInfo, now: Date = Date()) -> Bool {
        guard let expiry = melt.expiry, expiry > 0 else { return false }
        return now.timeIntervalSince1970 + 5 >= Double(expiry)
    }
}

extension RailQuoteRequest {
    /// The same request, priced at `mintURL` (the mint the reviewed quote came from).
    func pinningMint(_ mintURL: String) -> RailQuoteRequest {
        var copy = self
        copy.options.mintURL = mintURL
        return copy
    }
}
