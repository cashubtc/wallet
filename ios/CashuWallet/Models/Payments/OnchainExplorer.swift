import Foundation

struct OnchainPaymentObservation: Codable, Equatable {
    let txid: String
    let amount: UInt64
    let confirmed: Bool
    let confirmations: Int?
}

/// Where an on-chain deposit address stands, from waiting through the ecash
/// landing. The receive sheet, the History row and the receipt all read it,
/// so a deposit says the same thing everywhere (DESIGN.md → On-chain receive
/// status). The mint's counters outrank the block explorer, and a sighting
/// outranks the quote's expiry: a late deposit is still a deposit.
enum OnchainDepositStatus: Equatable {
    case waiting
    case expired
    case inMempool(amount: UInt64)
    case confirming(amount: UInt64, confirmations: Int)
    case adding(amount: UInt64)
    case retrying(amount: UInt64, needsAttention: Bool)
    case received(amount: UInt64)

    static func resolve(
        amountPaid: UInt64,
        amountIssued: UInt64,
        observation: OnchainPaymentObservation?,
        retryState: MintQuoteRetryState,
        isPastExpiry: Bool
    ) -> OnchainDepositStatus {
        if amountPaid > 0, amountIssued >= amountPaid {
            return .received(amount: amountPaid)
        }
        if amountPaid > amountIssued {
            let outstanding = amountPaid - amountIssued
            switch retryState {
            case .none: return .adding(amount: outstanding)
            case .retryScheduled: return .retrying(amount: outstanding, needsAttention: false)
            case .needsAttention: return .retrying(amount: outstanding, needsAttention: true)
            }
        }
        if let observation {
            if let confirmations = observation.confirmations, confirmations > 0 {
                return .confirming(amount: observation.amount, confirmations: confirmations)
            }
            return observation.confirmed
                ? .confirming(amount: observation.amount, confirmations: 1)
                : .inMempool(amount: observation.amount)
        }
        return isPastExpiry ? .expired : .waiting
    }

    /// The receive sheet's Status value. The amount rides inside it once it is
    /// known, so nothing above or below the row appears with the deposit.
    func sheetValue(amount format: (UInt64) -> AmountParts) -> (text: String, spoken: String) {
        switch self {
        case .waiting:
            return ("Waiting for deposit", "Waiting for deposit")
        case .expired:
            return ("Expired", "Expired")
        case .inMempool(let amount):
            let parts = format(amount)
            return ("\(parts.joined), in mempool", "\(parts.spoken), in mempool")
        case .confirming(let amount, let confirmations):
            let parts = format(amount)
            let count = Self.confirmationText(confirmations)
            return ("\(parts.joined), \(count)", "\(parts.spoken), \(count)")
        case .adding(let amount):
            let parts = format(amount)
            return ("Adding \(parts.joined) to wallet…", "Adding \(parts.spoken) to wallet")
        case .retrying(let amount, false):
            let parts = format(amount)
            return ("\(parts.joined), retrying", "\(parts.spoken), retrying")
        case .retrying(let amount, true):
            // Repeated failures: say where the money is, not that we're stuck.
            // The reassurance is spoken; on screen the row's retry glyph carries it.
            let parts = format(amount)
            return ("\(parts.joined), not added yet",
                    "\(parts.spoken), not added to your wallet yet. It's safe and we'll keep trying.")
        case .received(let amount):
            let parts = format(amount)
            return ("\(parts.joined) received", "\(parts.spoken) received")
        }
    }

    /// The Home and History row note, where the time usually sits. Until the
    /// ecash is in the wallet a seen deposit is only "Pending": a block
    /// confirmation is not the mint's acceptance. nil leaves the row's own
    /// lifecycle word (Expired, Confirmed) in place.
    var historyText: String? {
        switch self {
        case .waiting: return "Waiting for deposit"
        case .inMempool, .confirming, .adding, .retrying(_, false): return "Pending"
        case .retrying(_, true): return "Couldn’t add it yet"
        case .expired, .received: return nil
        }
    }

    /// A deposit has been seen, so the sheet and the receipt show its amount
    /// instead of the address's QR.
    var isSeen: Bool {
        switch self {
        case .waiting, .expired: return false
        default: return true
        }
    }

    /// The line under the amount once a deposit is seen.
    var progressLine: String? {
        switch self {
        case .waiting, .expired: return nil
        case .inMempool, .confirming: return "Pending"
        case .adding: return "Adding to wallet…"
        case .retrying(_, false): return "Retrying"
        case .retrying(_, true): return "Couldn’t add it yet"
        case .received: return "Received"
        }
    }

    /// Spins while the wallet is waiting on something; still once the person
    /// has to act.
    var showsProgress: Bool {
        switch self {
        case .inMempool, .confirming, .adding, .retrying(_, false): return true
        default: return false
        }
    }

    /// The count under the progress line, measured against what the mint
    /// asks for when the mint publishes it (NUT-04 on-chain `confirmations`).
    /// The explorer's count alone never says when the ecash will arrive.
    func confirmationLine(required: Int?) -> String? {
        let required = required.flatMap { $0 > 0 ? $0 : nil }
        switch self {
        case .inMempool:
            return required.map { Self.confirmationText(0, of: $0) }
        case .confirming(_, let confirmations):
            return required.map { Self.confirmationText(min(confirmations, $0), of: $0) }
                ?? Self.confirmationText(confirmations)
        default:
            return nil
        }
    }

    var depositAmount: UInt64? {
        switch self {
        case .waiting, .expired: return nil
        case .inMempool(let amount), .confirming(let amount, _), .adding(let amount),
             .retrying(let amount, _), .received(let amount):
            return amount
        }
    }

    var needsAttention: Bool {
        if case .retrying(_, true) = self { return true }
        return false
    }

    private static func confirmationText(_ confirmations: Int) -> String {
        confirmations == 1 ? "1 confirmation" : "\(confirmations) confirmations"
    }

    private static func confirmationText(_ confirmations: Int, of required: Int) -> String {
        "\(confirmations) of \(required) \(required == 1 ? "confirmation" : "confirmations")"
    }
}

enum OnchainExplorer {
    private struct ExplorerDescriptor {
        let webBaseURL: String
        let apiBaseURL: String
    }

    private struct ExplorerTransaction: Decodable {
        let txid: String
        let status: ExplorerTransactionStatus
        let vout: [ExplorerTransactionOutput]
    }

    private struct ExplorerBlock: Decodable {
        let height: Int
    }

    private struct ExplorerTransactionStatus: Decodable {
        let confirmed: Bool
        let blockHeight: Int?
        let blockTime: Int?

        private enum CodingKeys: String, CodingKey {
            case confirmed
            case blockHeight = "block_height"
            case blockTime = "block_time"
        }
    }

    private struct ExplorerTransactionOutput: Decodable {
        let scriptpubkeyAddress: String?
        let value: UInt64

        private enum CodingKeys: String, CodingKey {
            case scriptpubkeyAddress = "scriptpubkey_address"
            case value
        }
    }

    static func addressWebURL(for address: String, mintURL: String?) -> URL? {
        guard let descriptor = descriptor(for: address, mintURL: mintURL) else {
            return nil
        }

        let normalizedAddress = PaymentRequestParser.normalizeBitcoinRequest(address)
        return URL(string: "\(descriptor.webBaseURL)/address/\(normalizedAddress)")
    }

    static func transactionWebURL(for txid: String, address: String? = nil, mintURL: String?) -> URL? {
        guard let descriptor = descriptor(for: address, mintURL: mintURL) else {
            return nil
        }

        return URL(string: "\(descriptor.webBaseURL)/tx/\(txid)")
    }

    private struct CachedTipHeight {
        let height: Int
        let fetchedAt: Date
    }

    private static let tipHeightCacheTTL: TimeInterval = 30
    private static let tipHeightCacheLock = NSLock()
    private static var tipHeightCache: [String: CachedTipHeight] = [:]

    static func clearTipHeightCacheForTesting() {
        tipHeightCacheLock.withLock {
            tipHeightCache.removeAll()
        }
    }

    static func observePayment(
        for address: String,
        mintURL: String?,
        expectedAmount: UInt64,
        createdAfter: Date
    ) async -> OnchainPaymentObservation? {
        await observePayment(
            for: address,
            mintURL: mintURL,
            expectedAmount: expectedAmount,
            createdAfter: createdAfter,
            now: Date.init,
            fetch: { url in
                let (data, response) = try await URLSession.shared.data(for: explorerAPIRequest(url: url))
                if let httpResponse = response as? HTTPURLResponse,
                   !(200...299).contains(httpResponse.statusCode) {
                    AppLogger.wallet.error("Failed to inspect on-chain address activity: HTTP \(httpResponse.statusCode)")
                    return nil
                }
                return data
            }
        )
    }

    static func observePayment(
        for address: String,
        mintURL: String?,
        expectedAmount: UInt64,
        createdAfter: Date,
        now: () -> Date,
        fetch: (URL) async throws -> Data?
    ) async -> OnchainPaymentObservation? {
        guard let descriptor = descriptor(for: address, mintURL: mintURL) else {
            return nil
        }

        let normalizedAddress = PaymentRequestParser.normalizeBitcoinRequest(address)
        guard let url = URL(string: "\(descriptor.apiBaseURL)/address/\(normalizedAddress)/txs") else {
            return nil
        }

        do {
            guard let data = try await fetch(url) else {
                return nil
            }

            let transactions = try JSONDecoder().decode([ExplorerTransaction].self, from: data)
            // Short-circuit before fetching tip height: an unfunded address has
            // no transactions and needs no block-height lookup.
            guard !transactions.isEmpty else {
                return nil
            }

            let earliestBlockTime = Int(createdAfter.timeIntervalSince1970)
            let normalizedAddressLowercased = normalizedAddress.lowercased()

            for transaction in transactions {
                let matchingAmount = transaction.vout
                    .filter { $0.scriptpubkeyAddress?.lowercased() == normalizedAddressLowercased }
                    .map(\.value)
                    .max() ?? 0

                guard matchingAmount >= expectedAmount else {
                    continue
                }

                let status = await freshStatusIfNeeded(for: transaction, using: descriptor, fetch: fetch)

                if let blockTime = status.blockTime, blockTime < earliestBlockTime {
                    continue
                }

                // Only confirmed transactions compute confirmation counts from tip height.
                let tipHeight = status.confirmed
                    ? await currentTipHeight(using: descriptor, now: now, fetch: fetch)
                    : nil

                return OnchainPaymentObservation(
                    txid: transaction.txid,
                    amount: matchingAmount,
                    confirmed: status.confirmed,
                    confirmations: confirmations(
                        for: status,
                        tipHeight: tipHeight
                    )
                )
            }
        } catch {
            AppLogger.wallet.error("Failed to inspect on-chain address activity: \(error)")
        }

        return nil
    }

    private static func descriptor(for address: String?, mintURL: String?) -> ExplorerDescriptor? {
        // A mint whose network was read from its deposit address uses that
        // network's explorer; the address and host below are only a guess.
        if let mintURL, let network = OnchainRailSettings.shared.mintNetwork(for: mintURL) {
            guard let web = network.explorerBaseURL, let api = network.defaultEsploraURL else { return nil }
            return ExplorerDescriptor(webBaseURL: web, apiBaseURL: api)
        }
        let mintHost = mintURL.flatMap { URL(string: $0)?.host?.lowercased() }
        if mintHost == "onchain.cashudevkit.org" {
            return ExplorerDescriptor(
                webBaseURL: "https://mutinynet.com",
                apiBaseURL: "https://mutinynet.com/api"
            )
        }

        let normalizedAddress = address.map(PaymentRequestParser.normalizeBitcoinRequest)?.lowercased() ?? ""

        // Regtest has no public explorer; asking signet would only fail.
        if normalizedAddress.hasPrefix("bcrt1") {
            return nil
        }

        if normalizedAddress.hasPrefix("bc1")
            || normalizedAddress.hasPrefix("1")
            || normalizedAddress.hasPrefix("3") {
            return ExplorerDescriptor(
                webBaseURL: "https://mempool.space",
                apiBaseURL: "https://mempool.space/api"
            )
        }

        if normalizedAddress.hasPrefix("tb1")
            || normalizedAddress.hasPrefix("m")
            || normalizedAddress.hasPrefix("n")
            || normalizedAddress.hasPrefix("2") {
            return ExplorerDescriptor(
                webBaseURL: "https://mempool.space/signet",
                apiBaseURL: "https://mempool.space/signet/api"
            )
        }

        guard mintHost != nil else {
            return nil
        }

        return ExplorerDescriptor(
            webBaseURL: "https://mempool.space/signet",
            apiBaseURL: "https://mempool.space/signet/api"
        )
    }

    private static func currentTipHeight(
        using descriptor: ExplorerDescriptor,
        now: () -> Date,
        fetch: (URL) async throws -> Data?
    ) async -> Int? {
        let currentDate = now()
        if let cachedHeight = tipHeightCacheLock.withLock({ () -> Int? in
            guard let cached = tipHeightCache[descriptor.apiBaseURL],
                  currentDate.timeIntervalSince(cached.fetchedAt) < tipHeightCacheTTL else {
                return nil
            }
            return cached.height
        }) {
            return cachedHeight
        }

        var resolvedHeight: Int?
        if let url = URL(string: "\(descriptor.apiBaseURL)/blocks/tip/height"),
           let tipHeight = await tipHeight(from: url, fetch: fetch) {
            resolvedHeight = tipHeight
        } else if let url = URL(string: "\(descriptor.apiBaseURL)/blocks") {
            do {
                if let data = try await fetch(url) {
                    let blocks = try JSONDecoder().decode([ExplorerBlock].self, from: data)
                    resolvedHeight = blocks.map(\.height).max()
                }
            } catch {
                AppLogger.wallet.error("Failed to inspect on-chain tip height: \(error)")
            }
        }

        if let resolvedHeight {
            tipHeightCacheLock.withLock {
                tipHeightCache[descriptor.apiBaseURL] = CachedTipHeight(height: resolvedHeight, fetchedAt: currentDate)
            }
        }
        return resolvedHeight
    }

    private static func tipHeight(
        from url: URL,
        fetch: (URL) async throws -> Data?
    ) async -> Int? {
        do {
            guard let data = try await fetch(url) else {
                return nil
            }

            return String(data: data, encoding: .utf8)
                .map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }
                .flatMap(Int.init)
        } catch {
            return nil
        }
    }

    private static func freshStatusIfNeeded(
        for transaction: ExplorerTransaction,
        using descriptor: ExplorerDescriptor,
        fetch: (URL) async throws -> Data?
    ) async -> ExplorerTransactionStatus {
        guard transaction.status.confirmed,
              transaction.status.blockHeight == nil,
              let url = URL(string: "\(descriptor.apiBaseURL)/tx/\(transaction.txid)/status") else {
            return transaction.status
        }

        do {
            guard let data = try await fetch(url) else {
                return transaction.status
            }

            return try JSONDecoder().decode(ExplorerTransactionStatus.self, from: data)
        } catch {
            return transaction.status
        }
    }

    private static func explorerAPIRequest(url: URL) -> URLRequest {
        var request = URLRequest(
            url: cacheBustedURL(url),
            cachePolicy: .reloadIgnoringLocalAndRemoteCacheData,
            timeoutInterval: 10
        )
        request.setValue("no-cache", forHTTPHeaderField: "Cache-Control")
        request.setValue("no-cache", forHTTPHeaderField: "Pragma")
        return request
    }

    private static func cacheBustedURL(_ url: URL) -> URL {
        guard var components = URLComponents(url: url, resolvingAgainstBaseURL: false) else {
            return url
        }

        var queryItems = components.queryItems ?? []
        queryItems.append(
            URLQueryItem(
                name: "_",
                value: String(Int(Date().timeIntervalSince1970 * 1_000))
            )
        )
        components.queryItems = queryItems

        return components.url ?? url
    }

    private static func confirmations(
        for status: ExplorerTransactionStatus,
        tipHeight: Int?
    ) -> Int? {
        guard status.confirmed else {
            return nil
        }

        guard let blockHeight = status.blockHeight,
              let tipHeight,
              tipHeight >= blockHeight else {
            return 1
        }

        return tipHeight - blockHeight + 1
    }
}
