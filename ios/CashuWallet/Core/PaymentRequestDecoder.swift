import Foundation
import Cdk

/// Display-safe summary of a NUT-18/NUT-26 Cashu payment request.
struct CashuPaymentRequestSummary: Equatable, Sendable {
    let encoded: String
    let amount: UInt64?
    let unit: String?
    let description: String?
    let mints: [String]

    var isSatUnit: Bool {
        guard let unit else { return true }
        return unit.lowercased() == "sat"
    }
}

struct LightningRequestMetadata: Equatable, Sendable {
    let normalizedRequest: String
    let paymentMethod: PaymentMethodKind
    let amountSats: UInt64?
    let amountMsat: UInt64?
}

struct TokenPreview: Equatable, Sendable {
    let amount: UInt64
    let mintUrl: String
    let p2pkPubkeys: [String]
}

/// Non-main CDK boundary for synchronous FFI helpers.
///
/// CDK's wallet operations are mostly exposed as real async UniFFI futures, but
/// parsing helpers like `decodeInvoice`, `decodePaymentRequest`, and
/// `Token.decode` are synchronous. Keeping those behind this actor prevents
/// SwiftUI body recomputation and input handling from doing FFI work on the main
/// actor while still returning plain app values to views.
actor CdkRuntime {
    static let shared = CdkRuntime()

    private init() {}

    func decodePaymentRequest(
        _ raw: String,
        includeCashuPaymentRequests: Bool = false,
        preferCashuPaymentRequests: Bool = false
    ) -> PaymentRequestDecodeResult {
        PaymentRequestDecoder.decode(
            raw,
            includeCashuPaymentRequests: includeCashuPaymentRequests,
            preferCashuPaymentRequests: preferCashuPaymentRequests
        )
    }

    func normalizedLightningRequest(from raw: String) -> String? {
        PaymentRequestDecoder.encodedLightningRequest(from: raw)
    }

    func lightningMetadata(from raw: String) -> LightningRequestMetadata? {
        PaymentRequestDecoder.lightningMetadata(from: raw)
    }

    func tokenPreview(from tokenString: String) throws -> TokenPreview {
        let token = try Token.decode(encodedToken: tokenString)
        return TokenPreview(
            amount: try token.value().value,
            mintUrl: try token.mintUrl().url,
            p2pkPubkeys: token.p2pkPubkeys()
        )
    }
}

/// Typed result of decoding a raw payment request string.
enum PaymentRequestDecodeResult: Equatable, Sendable {
    case lightningAddress(String)
    case bolt11(amountSats: UInt64?, description: String?)
    case bolt12(amountSats: UInt64?, description: String?)
    case onchain(String)
    case cashuPaymentRequest(CashuPaymentRequestSummary)
    case unrecognized
}

extension PaymentRequestDecodeResult {
    /// True for a BOLT11 invoice that leaves the amount to the payer. Send
    /// collects the amount and passes it through CDK's amountless melt option,
    /// exactly like an amountless BOLT12 offer.
    var isAmountlessBolt11: Bool {
        if case .bolt11(nil, _) = self { return true }
        return false
    }

    /// Why this amountless BOLT11 invoice can't be paid from `mints`, or nil
    /// when a mint that can pay it (NUT-05 `amountless`) holds a balance.
    func amountlessMeltBlock(payableBy mints: [MintInfo]) -> AmountlessMeltBlock? {
        guard isAmountlessBolt11 else { return nil }
        let capable = mints.filter { $0.canMelt(.bolt11, amountless: true) }
        guard !capable.isEmpty else { return .noCapableMint }
        guard !capable.contains(where: { $0.balance > 0 }) else { return nil }
        // A Transfer can fund a capable mint when a funded mint can send to it.
        let destination = capable.first { candidate in
            MintTransferEligibility.canReceive(candidate) && mints.contains { source in
                source.balance > 0 && MintTransferEligibility.eligible(source: source, destination: candidate)
            }
        }
        return .capableMintsEmpty(
            capableMintNames: capable.map(\.name),
            transferDestinationURL: destination?.url
        )
    }
}

/// An amountless BOLT11 invoice the wallet can't pay as it stands (Android
/// `AmountlessMeltBlock` parity). The payment sheet says so in place of the
/// keypad, never inline under the destination field.
enum AmountlessMeltBlock: Equatable {
    /// No held mint advertises NUT-05 `amountless`.
    case noCapableMint
    /// The mints that can pay it hold nothing. `transferDestinationURL` is the
    /// one a Transfer can fund, nil when no funded mint can send to any of them.
    case capableMintsEmpty(capableMintNames: [String], transferDestinationURL: String?)

    static let headline = "Can't pay this invoice."
    private static let askForAmount = "Ask for one with the amount set."

    /// `zero` is the wallet's own rendering of 0 sat (₿0 or 0 sat).
    func detail(zero: String) -> String {
        switch self {
        case .noCapableMint:
            return "None of your mints can pay invoices without an amount. \(Self.askForAmount)"
        case .capableMintsEmpty(let names, let destination):
            let fact = names.count == 1
                ? "Only \(names[0]) can pay invoices without an amount, and it holds \(zero)."
                : "The mints that can pay invoices without an amount are empty."
            return destination == nil ? "\(fact) \(Self.askForAmount)" : fact
        }
    }

    /// The Transfer button's title, or nil when no Transfer can help.
    var transferActionTitle: String? {
        guard case .capableMintsEmpty(let names, let destination) = self, destination != nil else {
            return nil
        }
        return names.count == 1 ? "Transfer to \(names[0])" : "Transfer ecash"
    }
}

enum PaymentRequestMode: String, Equatable, Sendable {
    case lightning
    case onchain
}

struct DecodedInvoiceSnapshot: Equatable, Sendable {
    let paymentMethod: PaymentMethodKind
    let amountMsat: UInt64?
    let description: String?
}

/// Bounded thread-safe LRU cache for synchronous `decodeInvoice` FFI calls.
/// Caches both decoded invoices and negative lookups so repeated History search
/// and receipt renders do not re-enter Rust FFI for the same request string.
private final class DecodedInvoiceCache: @unchecked Sendable {
    typealias RawDecoder = @Sendable (String) -> DecodedInvoiceSnapshot?

    private enum Entry: Sendable {
        case decoded(DecodedInvoiceSnapshot)
        case invalid
    }

    private final class Node {
        let key: String
        var entry: Entry
        var prev: Node?
        var next: Node?

        init(key: String, entry: Entry) {
            self.key = key
            self.entry = entry
        }
    }

    private let lock = NSLock()
    private let capacity: Int
    private var nodes: [String: Node] = [:]
    private var head: Node? // Most recently used
    private var tail: Node? // Least recently used
    private var generation: UInt64 = 0
    private var decoder: RawDecoder = DecodedInvoiceCache.defaultDecode

    init(capacity: Int = 2048) {
        self.capacity = capacity
    }

    func decode(_ normalized: String) -> DecodedInvoiceSnapshot? {
        enum Lookup {
            case hit(Entry)
            case miss(generation: UInt64, decoder: RawDecoder)
        }

        let lookup: Lookup = lock.withLock {
            if let node = nodes[normalized] {
                moveToHeadLocked(node)
                return .hit(node.entry)
            }
            return .miss(generation: generation, decoder: decoder)
        }

        switch lookup {
        case .hit(.decoded(let snapshot)):
            return snapshot
        case .hit(.invalid):
            return nil
        case .miss(let lookupGeneration, let activeDecoder):
            // Invoke FFI outside the lock so concurrent decodes never serialize.
            let snapshot = activeDecoder(normalized)
            let entry: Entry = snapshot.map(Entry.decoded) ?? .invalid
            lock.withLock {
                guard generation == lookupGeneration else { return }
                if let existing = nodes[normalized] {
                    existing.entry = entry
                    moveToHeadLocked(existing)
                } else {
                    let node = Node(key: normalized, entry: entry)
                    nodes[normalized] = node
                    insertAtHeadLocked(node)
                    if nodes.count > capacity, let lru = tail {
                        removeNodeLocked(lru)
                        nodes.removeValue(forKey: lru.key)
                    }
                }
            }
            return snapshot
        }
    }

    func hasCached(_ normalized: String) -> Bool {
        lock.withLock { nodes[normalized] != nil }
    }

    private func insertAtHeadLocked(_ node: Node) {
        node.prev = nil
        node.next = head
        head?.prev = node
        head = node
        if tail == nil {
            tail = node
        }
    }

    private func removeNodeLocked(_ node: Node) {
        let prev = node.prev
        let next = node.next
        if let prev {
            prev.next = next
        } else {
            head = next
        }
        if let next {
            next.prev = prev
        } else {
            tail = prev
        }
        node.prev = nil
        node.next = nil
    }

    private func moveToHeadLocked(_ node: Node) {
        guard head !== node else { return }
        removeNodeLocked(node)
        insertAtHeadLocked(node)
    }

    func reset() {
        lock.withLock {
            nodes.removeAll()
            head = nil
            tail = nil
            generation &+= 1
        }
    }

    func setDecoder(_ override: RawDecoder?) {
        lock.withLock {
            nodes.removeAll()
            head = nil
            tail = nil
            generation &+= 1
            decoder = override ?? Self.defaultDecode
        }
    }

    static func defaultDecode(_ normalized: String) -> DecodedInvoiceSnapshot? {
        guard let decoded = try? decodeInvoice(invoiceStr: normalized) else {
            return nil
        }
        let method: PaymentMethodKind
        switch decoded.paymentType {
        case .bolt11:
            method = .bolt11
        case .bolt12:
            method = .bolt12
        }
        return DecodedInvoiceSnapshot(
            paymentMethod: method,
            amountMsat: decoded.amountMsat,
            description: decoded.description
        )
    }
}

/// Centralized payment-request decoder. Wraps `PaymentRequestParser` +
/// CashuDevKit's `decodeInvoice`, with a BOLT12 envelope/TLV fallback for
/// valid amountless offers that CDK's stricter decoder rejects. The chip
/// preview, recents tap, scan callback, and live decode feedback all share this
/// single classification path.
enum PaymentRequestDecoder {
    private static let invoiceCache = DecodedInvoiceCache(capacity: 2048)

    /// Pre-warms uncached invoice descriptions off the main actor so subsequent
    /// History rendering and search never block the UI thread in Rust FFI.
    nonisolated static func prewarmDescriptions(for invoices: [String]) async {
        var uncached: [String] = []
        var seen = Set<String>()
        for raw in invoices {
            let normalized = raw.trimmingCharacters(in: .whitespacesAndNewlines)
            guard !normalized.isEmpty, seen.insert(normalized).inserted else { continue }
            if !invoiceCache.hasCached(normalized) {
                uncached.append(normalized)
            }
        }
        guard !uncached.isEmpty else { return }
        await Task.detached(priority: .utility) {
            for invoice in uncached {
                if Task.isCancelled { break }
                _ = description(from: invoice)
            }
        }.value
    }

    static let invoiceCacheCapacity = 256

    static func resetInvoiceCacheForTesting() {
        invoiceCache.reset()
    }

    static func setInvoiceDecoderForTesting(
        _ override: (@Sendable (String) -> DecodedInvoiceSnapshot?)?
    ) {
        invoiceCache.setDecoder(override)
    }

    static func defaultDecodeInvoiceForTesting(_ normalized: String) -> DecodedInvoiceSnapshot? {
        DecodedInvoiceCache.defaultDecode(normalized)
    }

    /// Recover immutable descriptions from persisted invoices, including older history.
    static func description(from raw: String?) -> String? {
        guard let raw, !raw.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { return nil }
        let description: String?
        if let offer = PaymentRequestParser.bolt12OfferMetadata(from: raw) {
            description = offer.description
        } else {
            switch decode(raw, includeCashuPaymentRequests: true) {
            case .bolt11(_, let value), .bolt12(_, let value): description = value
            case .cashuPaymentRequest(let summary): description = summary.description
            default: description = nil
            }
        }
        return description.flatMap { $0.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? nil : $0 }
    }

    static func decode(
        _ raw: String,
        includeCashuPaymentRequests: Bool = false,
        preferCashuPaymentRequests: Bool = false
    ) -> PaymentRequestDecodeResult {
        let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return .unrecognized }

        if includeCashuPaymentRequests,
           preferCashuPaymentRequests,
           let summary = cashuPaymentRequestSummary(from: trimmed) {
            return .cashuPaymentRequest(summary)
        }

        if let decoded = decodedLightningRequest(from: trimmed) {
            return decoded
        }

        if PaymentRequestParser.isHumanReadableLightningAddress(trimmed) {
            return .lightningAddress(trimmed)
        }

        if PaymentRequestParser.isBitcoinAddress(trimmed) {
            return .onchain(PaymentRequestParser.normalizeBitcoinRequest(trimmed))
        }

        if includeCashuPaymentRequests,
           let summary = cashuPaymentRequestSummary(from: trimmed) {
            return .cashuPaymentRequest(summary)
        }

        return .unrecognized
    }

    static func encodedLightningRequest(from raw: String) -> String? {
        guard let normalized = normalizedLightningCandidate(from: raw) else { return nil }

        if let offer = PaymentRequestParser.bolt12OfferMetadata(from: normalized) {
            return offer.normalizedRequest
        }

        guard invoiceCache.decode(normalized) != nil else {
            return nil
        }

        return normalized
    }

    static func encodedCashuPaymentRequest(from raw: String) -> String? {
        let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return nil }

        if let bitcoinURI = bitcoinPaymentURI(from: trimmed),
           let creq = bitcoinURI.creq {
            return creq
        }

        let withoutCashuScheme = stripSchemePrefixes(["cashu://", "cashu:"], from: trimmed)
        let lowercased = withoutCashuScheme.lowercased()
        guard lowercased.hasPrefix("creqa") || lowercased.hasPrefix("creqb1") else {
            return nil
        }

        return withoutCashuScheme
    }

    static func parseCashuPaymentRequest(_ raw: String) throws -> Cdk.PaymentRequest {
        guard let encoded = encodedCashuPaymentRequest(from: raw) else {
            throw PaymentRequestDecodeError.noCashuPaymentRequest
        }

        return try decodePaymentRequest(encoded: encoded)
    }

    static func cashuPaymentRequestSummary(from raw: String) -> CashuPaymentRequestSummary? {
        guard let encoded = encodedCashuPaymentRequest(from: raw),
              let request = try? decodePaymentRequest(encoded: encoded) else {
            return nil
        }

        return CashuPaymentRequestSummary(
            encoded: encoded,
            amount: request.amount()?.value,
            unit: request.unit().map(unitDescription),
            description: request.description(),
            mints: request.mints()
        )
    }

    static func lightningPaymentMethod(from raw: String) -> PaymentMethodKind? {
        guard let normalized = normalizedLightningCandidate(from: raw) else { return nil }
        let offer = PaymentRequestParser.bolt12OfferMetadata(from: normalized)
        let lookupKey = offer?.normalizedRequest ?? normalized

        if let decoded = invoiceCache.decode(lookupKey) {
            return decoded.paymentMethod
        }

        return offer != nil ? .bolt12 : nil
    }

    fileprivate static func lightningMetadata(from raw: String) -> LightningRequestMetadata? {
        guard let normalized = normalizedLightningCandidate(from: raw) else { return nil }
        let offer = PaymentRequestParser.bolt12OfferMetadata(from: normalized)
        let lookupKey = offer?.normalizedRequest ?? normalized

        if let decoded = invoiceCache.decode(lookupKey) {
            return LightningRequestMetadata(
                normalizedRequest: lookupKey,
                paymentMethod: decoded.paymentMethod,
                amountSats: decoded.amountMsat.map(satsCeiling(from:)),
                amountMsat: decoded.amountMsat
            )
        }

        guard let offer else { return nil }
        return LightningRequestMetadata(
            normalizedRequest: offer.normalizedRequest,
            paymentMethod: .bolt12,
            amountSats: offer.amountMsat.map(satsCeiling(from:)),
            amountMsat: offer.amountMsat
        )
    }

    private static func normalizedLightningCandidate(from raw: String) -> String? {
        let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return nil }

        let normalized: String
        if let bitcoinURI = bitcoinPaymentURI(from: trimmed),
           let lightning = bitcoinURI.lightning {
            normalized = PaymentRequestParser.normalizeLightningRequest(lightning)
        } else {
            normalized = PaymentRequestParser.normalizeLightningRequest(trimmed)
        }
        return normalized.isEmpty ? nil : normalized
    }

    private static func decodedLightningRequest(from raw: String) -> PaymentRequestDecodeResult? {
        guard let normalized = normalizedLightningCandidate(from: raw) else { return nil }
        let offer = PaymentRequestParser.bolt12OfferMetadata(from: normalized)
        let lookupKey = offer?.normalizedRequest ?? normalized

        if let decoded = invoiceCache.decode(lookupKey) {
            let amountSats: UInt64? = decoded.amountMsat.map(satsCeiling(from:))
            switch decoded.paymentMethod {
            case .bolt11:
                return .bolt11(amountSats: amountSats, description: decoded.description)
            case .bolt12:
                return .bolt12(amountSats: amountSats, description: decoded.description)
            case .onchain:
                return nil
            }
        }

        guard let offer else { return nil }
        return .bolt12(
            amountSats: offer.amountMsat.map(satsCeiling(from:)),
            description: offer.description
        )
    }

    fileprivate static func satsCeiling(from amountMsat: UInt64) -> UInt64 {
        amountMsat / 1000 + (amountMsat % 1000 == 0 ? 0 : 1)
    }

    /// SF Symbol for the result type. Used by chip + live feedback.
    static func iconName(_ result: PaymentRequestDecodeResult) -> String {
        switch result {
        case .lightningAddress: return "at"
        case .bolt11, .bolt12: return "bolt.fill"
        case .onchain: return "bitcoinsign.circle"
        case .cashuPaymentRequest: return "banknote"
        case .unrecognized: return "questionmark.circle"
        }
    }

    /// Short human label for the type.
    static func typeLabel(_ result: PaymentRequestDecodeResult) -> String {
        switch result {
        case .lightningAddress: return "Lightning address"
        case .bolt11: return "BOLT11 invoice"
        case .bolt12: return "BOLT12 offer"
        case .onchain: return "Bitcoin address"
        case .cashuPaymentRequest: return "Cashu request"
        case .unrecognized: return "Unrecognized"
        }
    }

    /// `prefix(8)…suffix(6)` middle-truncation for opaque destination blobs (invoices,
    /// on-chain addresses, encoded Cashu requests). Short strings are returned in full.
    static func middleTruncated(_ raw: String) -> String {
        let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard trimmed.count > 16 else { return trimmed }
        return "\(trimmed.prefix(8))…\(trimmed.suffix(6))"
    }

    /// How a request reads in the Send "To" row: the fixed `prefix(8)…suffix(6)`
    /// cut, with Lightning addresses whole. BOLT11, BOLT12 and bech32 addresses
    /// are case-insensitive and QR codes carry them uppercase, so they show
    /// lowercase; case-sensitive formats (base58 addresses, Cashu requests)
    /// keep their case.
    static func displayRequest(_ raw: String, result: PaymentRequestDecodeResult) -> String {
        let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        switch result {
        case .lightningAddress(let address):
            return address
        case .bolt11, .bolt12:
            return middleTruncated(trimmed.lowercased())
        case .onchain:
            let lowered = trimmed.lowercased()
            let isBech32 = ["bc1", "tb1", "bcrt1"].contains { lowered.hasPrefix($0) }
            return middleTruncated(isBech32 ? lowered : trimmed)
        case .cashuPaymentRequest, .unrecognized:
            return middleTruncated(trimmed)
        }
    }

    /// Short representation for invoices and addresses; human-readable addresses are
    /// returned in full.
    static func shortRepresentation(_ raw: String, result: PaymentRequestDecodeResult) -> String {
        switch result {
        case .lightningAddress(let address):
            return address
        case .cashuPaymentRequest(let summary):
            return summary.description ?? amountLabel(for: summary) ?? "Cashu payment request"
        case .bolt11, .bolt12, .onchain, .unrecognized:
            return middleTruncated(raw)
        }
    }

    static func amountLabel(for summary: CashuPaymentRequestSummary) -> String? {
        guard let amount = summary.amount else { return nil }
        return "\(amount) \(summary.unit ?? "sat")"
    }


    static func unitDescription(_ unit: Cdk.CurrencyUnit) -> String {
        switch unit {
        case .sat:
            return "sat"
        case .msat:
            return "msat"
        case .usd:
            return "usd"
        case .eur:
            return "eur"
        case .auth:
            return "auth"
        case .custom(let unit):
            return unit
        }
    }

    /// Inverse of `unitDescription`: maps a mint's unit string to a CDK
    /// `CurrencyUnit`. Unknown strings pass through as `.custom(unit:)` so
    /// arbitrary mint units are supported, not just sat/usd/eur.
    static func currencyUnit(from unit: String) -> Cdk.CurrencyUnit {
        switch unit.lowercased() {
        case "sat":
            return .sat
        case "msat":
            return .msat
        case "usd":
            return .usd
        case "eur":
            return .eur
        case "auth":
            return .auth
        default:
            return .custom(unit: unit)
        }
    }

    private static func bitcoinPaymentURI(from raw: String) -> BitcoinPaymentURI? {
        let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard let components = URLComponents(string: trimmed),
              components.scheme?.lowercased() == "bitcoin" else {
            return nil
        }

        let queryItems = components.queryItems ?? []
        let creq = queryValue(named: ["creq"], in: queryItems)
        let lightning = queryValue(named: ["lightning", "lightninginvoice"], in: queryItems)

        return BitcoinPaymentURI(creq: creq, lightning: lightning)
    }

    private static func queryValue(named names: Set<String>, in queryItems: [URLQueryItem]) -> String? {
        queryItems.first { names.contains($0.name.lowercased()) }?
            .value?
            .trimmingCharacters(in: .whitespacesAndNewlines)
    }

    private static func stripSchemePrefixes(_ prefixes: [String], from input: String) -> String {
        for prefix in prefixes where input.lowercased().hasPrefix(prefix) {
            return String(input.dropFirst(prefix.count))
        }
        return input
    }

    private struct BitcoinPaymentURI {
        let creq: String?
        let lightning: String?
    }

    private enum PaymentRequestDecodeError: Error {
        case noCashuPaymentRequest
    }
}
