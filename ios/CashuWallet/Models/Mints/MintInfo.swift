import Foundation

struct MintInfo: Identifiable, Equatable, Codable {
    var id: String { url }
    let url: String
    var name: String
    var description: String?
    var isActive: Bool
    var balance: UInt64
    
    /// Icon URL (if available from mint info)
    var iconUrl: String?
    
    /// Supported units — the union of the mint's mintable and meltable units.
    var units: [String] = ["sat"]

    /// Units the mint can MINT (NUT-04), a subset of `units`. Drives the Receive
    /// unit selector so we never offer a melt-only unit for minting.
    var mintUnits: [String] = ["sat"]

    /// Supported NUT-04 payment methods for receiving
    var supportedMintMethods: [PaymentMethodKind] = [.bolt11]

    /// Supported NUT-05 payment methods for sending
    var supportedMeltMethods: [PaymentMethodKind] = [.bolt11]

    /// NUT-04 bolt12 `MintMethodSettings.description`. Default false so records
    /// persisted before this landed, and mints that omit the field, fail closed
    /// (the Description row stays hidden until a live fetch advertises true).
    var supportsBolt12MintDescription: Bool = false

    /// NUT-05 bolt11 `amountless` option for the sat unit: the mint can pay an
    /// invoice that leaves the amount to the payer. Nil until a live fetch has
    /// read it — records persisted before this landed stay eligible and let the
    /// mint decide, since mint info only refreshes from the Mints list.
    var supportsAmountlessBolt11Melt: Bool? = nil

    /// Required on-chain confirmations for minting, if advertised by the mint
    var onchainMintConfirmations: Int? = nil

    /// What the mint advertises for BOLT11 in sat. Nil until a live NUT-06
    /// fetch reports it, so records persisted before this landed stay unknown
    /// rather than reading as "unsupported".
    var bolt11Sat: Bolt11SatCapability? = nil

    /// Last updated timestamp
    var lastUpdated: Date = Date()
}

/// The (bolt11, sat) pair as advertised under NUT-04 and NUT-05 — the rail a
/// transfer between two held mints runs on. The method lists on `MintInfo`
/// cannot answer this: mint methods are not unit-filtered and neither list
/// carries the NUT's `disabled` flag or its amount limits.
struct Bolt11SatCapability: Equatable, Codable {
    /// NUT-04 lists (bolt11, sat) and minting is not disabled.
    var canMint: Bool
    /// NUT-05 lists (bolt11, sat) and melting is not disabled.
    var canMelt: Bool
    var mintMin: UInt64?
    var mintMax: UInt64?
    var meltMin: UInt64?
    var meltMax: UInt64?

    typealias Advertised = (method: PaymentMethodKind?, isSat: Bool, min: UInt64?, max: UInt64?)

    /// A disabled NUT turns the direction off even when the method is listed.
    /// Limits are kept either way so the capability records what was reported.
    static func reported(
        mint: [Advertised],
        mintingDisabled: Bool,
        melt: [Advertised],
        meltingDisabled: Bool
    ) -> Bolt11SatCapability {
        let mintMethod = mint.first { $0.method == .bolt11 && $0.isSat }
        let meltMethod = melt.first { $0.method == .bolt11 && $0.isSat }
        return Bolt11SatCapability(
            canMint: mintMethod != nil && !mintingDisabled,
            canMelt: meltMethod != nil && !meltingDisabled,
            mintMin: mintMethod?.min,
            mintMax: mintMethod?.max,
            meltMin: meltMethod?.min,
            meltMax: meltMethod?.max
        )
    }
}

/// Lightweight identity + capability preview fetched for discovery / staging
/// without adding the mint to the saved wallet list.
struct MintPreviewInfo {
    let name: String?
    let iconUrl: String?
    let methods: [PaymentMethodKind]
}

struct OnchainMintTerms {
    let minimum: UInt64?
    let maximum: UInt64?
    let confirmations: Int?

    func validate(amount: UInt64, action: String = "deposit") throws {
        if let minimum, amount < minimum {
            throw WalletError.networkError("This mint requires at least \(minimum) sats per \(action).")
        }
        if let maximum, amount > maximum {
            throw WalletError.networkError("This mint accepts up to \(maximum) sats per \(action).")
        }
    }
}

extension MintInfo {
    /// Compares every persisted field except `lastUpdated`, so an unchanged
    /// NUT-06 refresh does not rewrite storage or re-emit UI state.
    func hasSameMetadata(as other: MintInfo) -> Bool {
        var comparable = self
        comparable.lastUpdated = other.lastUpdated
        return comparable == other
    }

    static func displayName(for url: String, in mints: [MintInfo]) -> String {
        func normalized(_ value: String) -> String {
            MintURLIdentity.normalized(value)
        }
        let name = mints.first { normalized($0.url) == normalized(url) }?.name
            .trimmingCharacters(in: .whitespacesAndNewlines)
        if let name, !name.isEmpty { return name }
        return URL(string: url)?.host ?? normalized(url)
    }

    /// The address to show under a mint's name in a list, only when another
    /// mint in that list has the same name, so the two can be told apart.
    /// The host is enough unless they share it too; then the port and path
    /// are added, since mints on one host differ by one or the other.
    static func distinguishingAddress(for mint: MintInfo, among mints: [MintInfo]) -> String? {
        func nameKey(_ value: String) -> String {
            value.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        }
        let twins = mints.filter {
            $0.url != mint.url && nameKey($0.name) == nameKey(mint.name)
        }
        guard !twins.isEmpty else { return nil }
        let host = URL(string: mint.url)?.host ?? MintURLIdentity.normalized(mint.url)
        let sharesHost = twins.contains { (URL(string: $0.url)?.host ?? "") == host }
        guard sharesHost else { return host }
        return mint.listAddress
    }

    /// The mint's address without its scheme: the host, plus the path when
    /// there is one, since mints served under one host differ at the end of
    /// their paths. The scheme says nothing a person needs and would use up
    /// the start of a middle-cut line.
    var listAddress: String {
        guard let url = URL(string: url), let host = url.host, !host.isEmpty else {
            return MintURLIdentity.normalized(self.url)
        }
        let port = url.port.map { ":\($0)" } ?? ""
        var path = url.path
        while path.hasSuffix("/") { path.removeLast() }
        return host + port + path
    }

    /// True when the mint advertises more than one unit, so a unit chooser is
    /// worth surfacing. Single-unit mints hide the selector entirely.
    var supportsMultipleUnits: Bool { units.count > 1 }

    /// Preferred unit for this mint: "sat" when supported, otherwise the first
    /// unit alphabetically, falling back to "sat" for a malformed empty list.
    var defaultUnit: String {
        units.contains("sat") ? "sat" : (units.sorted().first ?? "sat")
    }

    /// Returns `unit` when this mint supports it, otherwise `defaultUnit`. Used
    /// to reset a stale selection when the active mint changes.
    func resolvedUnit(_ unit: String?) -> String {
        guard let unit, units.contains(unit) else { return defaultUnit }
        return unit
    }

    // MARK: - Mintable units (NUT-04)

    /// True when the mint can mint more than one unit — gates the Receive selector.
    var supportsMultipleMintUnits: Bool { mintUnits.count > 1 }

    /// Preferred mintable unit: "sat" when mintable, else the first sorted unit.
    var defaultMintUnit: String {
        mintUnits.contains("sat") ? "sat" : (mintUnits.sorted().first ?? "sat")
    }

    var supportsBitcoinDeposit: Bool {
        mintUnits.contains("sat") && supportedMintMethods.contains(.onchain)
    }

    /// Returns `unit` when the mint can mint it, otherwise `defaultMintUnit`.
    func resolvedMintUnit(_ unit: String?) -> String {
        guard let unit, mintUnits.contains(unit) else { return defaultMintUnit }
        return unit
    }

    // MARK: - Melt capability (NUT-05)

    /// Whether this mint can pay a request of `method`. A BOLT11 invoice that
    /// leaves the amount to the payer also needs the mint's NUT-05 `amountless`
    /// option; BOLT12 offers are amountless by design and need nothing extra.
    func canMelt(_ method: PaymentMethodKind, amountless: Bool = false) -> Bool {
        guard supportedMeltMethods.contains(method) else { return false }
        return !(amountless && method == .bolt11) || supportsAmountlessBolt11Melt != false
    }

    /// True when a sat-unit NUT-05 bolt11 method advertises `amountless: true`.
    /// Null or false on every such method (or none at all) fails closed.
    static func reportsAmountlessBolt11Melt(
        methods: [(method: PaymentMethodKind?, isSatUnit: Bool, amountless: Bool?)]
    ) -> Bool {
        methods.contains { $0.method == .bolt11 && $0.isSatUnit && $0.amountless == true }
    }

    /// The confirmations a mint waits for before it credits an on-chain
    /// deposit, read from its raw `/v1/info` (NUT-04 on-chain `options`).
    /// The CDK bindings do not carry the field. nil when not advertised.
    static func onchainMintConfirmations(fromInfoJSON data: Data) -> Int? {
        guard let methods = mintSettings(from: data)?["methods"] as? [[String: Any]] else { return nil }
        let onchain = methods.filter { ($0["method"] as? String)?.lowercased() == "onchain" }
        let preferred = onchain.first { ($0["unit"] as? String)?.lowercased() == "sat" } ?? onchain.first
        guard let method = preferred else { return nil }
        return confirmations(for: method)
    }

    static func onchainMintTerms(fromInfoJSON data: Data, payout: Bool = false) -> OnchainMintTerms? {
        guard let settings = mintSettings(from: data, nut: payout ? "5" : "4"), settings["disabled"] as? Bool != true,
              let methods = settings["methods"] as? [[String: Any]],
              let method = methods.first(where: {
                  ($0["method"] as? String)?.lowercased() == "onchain" &&
                  ($0["unit"] as? String)?.lowercased() == "sat"
              }) else { return nil }
        return OnchainMintTerms(minimum: method["min_amount"] as? UInt64, maximum: method["max_amount"] as? UInt64,
                                confirmations: confirmations(for: method))
    }

    private static func mintSettings(from data: Data, nut: String = "4") -> [String: Any]? {
        let root = try? JSONSerialization.jsonObject(with: data) as? [String: Any]
        return (root?["nuts"] as? [String: Any])?[nut] as? [String: Any]
    }

    private static func confirmations(for method: [String: Any]) -> Int? {
        let value = (method["options"] as? [String: Any])?["confirmations"] ?? method["confirmations"]
        guard let count = (value as? NSNumber)?.intValue, count > 0 else { return nil }
        return count
    }

    /// Fetches `onchainMintConfirmations` for a mint. Failure returns nil so
    /// the caller keeps what it had.
    static func fetchOnchainMintConfirmations(mintURL: String) async -> Int? {
        guard let data = try? await fetchMintInfoData(mintURL: mintURL) else { return nil }
        return onchainMintConfirmations(fromInfoJSON: data)
    }

    static func fetchOnchainMintTerms(mintURL: String) async throws -> OnchainMintTerms {
        let data = try await fetchMintInfoData(mintURL: mintURL)
        guard let terms = onchainMintTerms(fromInfoJSON: data) else {
            throw WalletError.networkError("This mint doesn’t accept Bitcoin deposits in sats.")
        }
        return terms
    }

    static func fetchOnchainPayoutTerms(mintURL: String) async throws -> OnchainMintTerms {
        let data = try await fetchMintInfoData(mintURL: mintURL)
        guard let terms = onchainMintTerms(fromInfoJSON: data, payout: true) else {
            throw WalletError.networkError("This mint doesn’t offer Bitcoin payouts in sats.")
        }
        return terms
    }

    private static func fetchMintInfoData(mintURL: String) async throws -> Data {
        let base = mintURL.hasSuffix("/") ? String(mintURL.dropLast()) : mintURL
        guard let url = URL(string: base + "/v1/info") else { throw URLError(.badURL) }
        var request = URLRequest(url: url, timeoutInterval: 10)
        request.setValue("application/json", forHTTPHeaderField: "Accept")
        let (data, response) = try await URLSession.shared.data(for: request)
        guard (response as? HTTPURLResponse)?.statusCode == 200 else { throw URLError(.badServerResponse) }
        return data
    }
}

extension MintInfo {
    private enum CodingKeys: String, CodingKey {
        case url
        case name
        case description
        case isActive
        case balance
        case iconUrl
        case units
        case mintUnits
        case supportedMintMethods
        case supportedMeltMethods
        case supportsBolt12MintDescription
        case supportsAmountlessBolt11Melt
        case onchainMintConfirmations
        case bolt11Sat
        case lastUpdated
    }

    init(from decoder: Decoder) throws {
        let container = try decoder.container(keyedBy: CodingKeys.self)
        url = try container.decode(String.self, forKey: .url)
        name = try container.decodeIfPresent(String.self, forKey: .name) ?? "Unknown Mint"
        description = try container.decodeIfPresent(String.self, forKey: .description)
        isActive = try container.decodeIfPresent(Bool.self, forKey: .isActive) ?? true
        balance = try container.decodeIfPresent(UInt64.self, forKey: .balance) ?? 0
        iconUrl = try container.decodeIfPresent(String.self, forKey: .iconUrl)
        units = try container.decodeIfPresent([String].self, forKey: .units) ?? ["sat"]
        // Older records predate mintUnits — fall back to the full unit set so a
        // multi-unit mint keeps offering units until its next refresh repopulates.
        mintUnits = try container.decodeIfPresent([String].self, forKey: .mintUnits) ?? units
        supportedMintMethods = try container.decodeIfPresent([PaymentMethodKind].self, forKey: .supportedMintMethods) ?? [.bolt11]
        supportedMeltMethods = try container.decodeIfPresent([PaymentMethodKind].self, forKey: .supportedMeltMethods) ?? [.bolt11]
        supportsBolt12MintDescription = try container.decodeIfPresent(Bool.self, forKey: .supportsBolt12MintDescription) ?? false
        supportsAmountlessBolt11Melt = try container.decodeIfPresent(Bool.self, forKey: .supportsAmountlessBolt11Melt)
        onchainMintConfirmations = try container.decodeIfPresent(Int.self, forKey: .onchainMintConfirmations)
        bolt11Sat = try container.decodeIfPresent(Bolt11SatCapability.self, forKey: .bolt11Sat)
        lastUpdated = try container.decodeIfPresent(Date.self, forKey: .lastUpdated) ?? Date()
    }

    func encode(to encoder: Encoder) throws {
        var container = encoder.container(keyedBy: CodingKeys.self)
        try container.encode(url, forKey: .url)
        try container.encode(name, forKey: .name)
        try container.encodeIfPresent(description, forKey: .description)
        try container.encode(isActive, forKey: .isActive)
        try container.encode(balance, forKey: .balance)
        try container.encodeIfPresent(iconUrl, forKey: .iconUrl)
        try container.encode(units, forKey: .units)
        try container.encode(mintUnits, forKey: .mintUnits)
        try container.encode(supportedMintMethods, forKey: .supportedMintMethods)
        try container.encode(supportedMeltMethods, forKey: .supportedMeltMethods)
        try container.encode(supportsBolt12MintDescription, forKey: .supportsBolt12MintDescription)
        try container.encodeIfPresent(supportsAmountlessBolt11Melt, forKey: .supportsAmountlessBolt11Melt)
        try container.encodeIfPresent(onchainMintConfirmations, forKey: .onchainMintConfirmations)
        try container.encodeIfPresent(bolt11Sat, forKey: .bolt11Sat)
        try container.encode(lastUpdated, forKey: .lastUpdated)
    }
}


/// Shared mint identity filtering and payment selection. Callers choose whether
/// an explicit preference is binding; NFC may fall back, while send confirms it.
enum MintSelection {
    static func matching(_ mints: [MintInfo], requestedURLs: [String]) -> [MintInfo] {
        guard !requestedURLs.isEmpty else { return mints }
        let identities = Set(requestedURLs.map(MintURLIdentity.normalized))
        return mints.filter { identities.contains(MintURLIdentity.normalized($0.url)) }
    }

    static func select(
        from mints: [MintInfo], requestedURLs: [String], amount: UInt64,
        preferredURL: String?, activeURL: String? = nil,
        requiresPreferredBalance: Bool = false
    ) throws -> MintInfo {
        let candidates = matching(mints, requestedURLs: requestedURLs)
        guard !candidates.isEmpty else { throw NFCPaymentError.noMatchingMint(requestedMints: requestedURLs) }
        if let preferredURL,
           let mint = candidates.first(where: { MintURLIdentity.normalized($0.url) == MintURLIdentity.normalized(preferredURL) }) {
            if mint.balance >= amount { return mint }
            if requiresPreferredBalance { throw NFCPaymentError.insufficientBalance(required: amount, available: mint.balance) }
        }
        if let activeURL,
           let mint = candidates.first(where: { MintURLIdentity.normalized($0.url) == MintURLIdentity.normalized(activeURL) }),
           mint.balance >= amount { return mint }
        guard let mint = candidates.first(where: { $0.balance >= amount }) else {
            throw NFCPaymentError.insufficientBalance(required: amount, available: candidates.map(\.balance).max() ?? 0)
        }
        return mint
    }

    /// Selected first, then mints `isAvailable` accepts, then those that cover
    /// `minimumAmount`, then by balance and name.
    static func sorted(
        _ mints: [MintInfo], selectedID: String? = nil,
        isAvailable: ((MintInfo) -> Bool)? = nil, minimumAmount: UInt64? = nil
    ) -> [MintInfo] {
        mints.sorted { lhs, rhs in
            let lhsSelected = lhs.id == selectedID
            let rhsSelected = rhs.id == selectedID
            if lhsSelected != rhsSelected { return lhsSelected }
            if let isAvailable {
                let lhsAvailable = isAvailable(lhs)
                let rhsAvailable = isAvailable(rhs)
                if lhsAvailable != rhsAvailable { return lhsAvailable }
            }
            if let minimumAmount {
                let lhsCanPay = lhs.balance >= minimumAmount
                let rhsCanPay = rhs.balance >= minimumAmount
                if lhsCanPay != rhsCanPay { return lhsCanPay }
            }
            if lhs.balance == rhs.balance { return lhs.name.localizedCaseInsensitiveCompare(rhs.name) == .orderedAscending }
            return lhs.balance > rhs.balance
        }
    }
}
