import Foundation

// MARK: - Rating

/// Community rating from NIP-87 reviews, as aggregated by the Internet Mint Finder.
struct MintRating: Hashable, Sendable {
    let average: Double
    let count: Int

    /// Bayesian average. A handful of reviews is pulled toward the prior, so a
    /// single 5★ review does not outrank thirty reviews averaging 4.8.
    var score: Double {
        (average * Double(count) + Self.priorMean * Self.priorWeight) / (Double(count) + Self.priorWeight)
    }

    static let priorMean = 3.5
    static let priorWeight = 3.0
}

// MARK: - Parsing

enum MintDirectoryParser {
    struct Page: Decodable {
        let mints: [Entry]
        let total: Int
    }

    struct Entry: Decodable {
        let url: String
        let info: String?
        let updatedAt: Date
        let reviewCount: Int
        let reviewAvg: Double?

        private enum CodingKeys: String, CodingKey {
            case url, info
            case updatedAt = "updated_at"
            case reviewCount = "review_count"
            case reviewAvg = "review_avg"
        }
    }

    private struct AuditEntry: Decodable {
        let url: String
        let state: String
    }

    /// Info older than this, relative to the freshest entry, means the directory
    /// has stopped reaching the mint.
    static let staleAfter: TimeInterval = 3 * 24 * 60 * 60

    static func page(_ data: Data) throws -> Page {
        let decoder = JSONDecoder()
        decoder.dateDecodingStrategy = .iso8601
        return try decoder.decode(Page.self, from: data)
    }

    /// Mints whose most recent audit swap failed.
    static func failingAudits(_ data: Data) -> Set<String> {
        guard let entries = try? JSONDecoder().decode([AuditEntry].self, from: data) else { return [] }
        return Set(entries.filter { $0.state == "ERROR" }.compactMap { canonicalDiscoveredMintURL($0.url) })
    }

    /// Reachable HTTPS mints that advertise at least one payment method, best rated first.
    static func mints(from entries: [Entry], failingAudits: Set<String> = []) -> [DiscoveredMint] {
        guard let newest = entries.map(\.updatedAt).max() else { return [] }
        var seen = Set<String>()
        let mints = entries.compactMap { entry -> DiscoveredMint? in
            guard newest.timeIntervalSince(entry.updatedAt) <= staleAfter,
                  let url = canonicalDiscoveredMintURL(entry.url),
                  let info = entry.info?.data(using: .utf8),
                  let preview = MintDiscoveryPreviewParser.parse(info),
                  !preview.methods.isEmpty,
                  seen.insert(url).inserted else {
                return nil
            }
            var mint = DiscoveredMint(
                url: url,
                name: preview.name,
                iconUrl: preview.iconUrl,
                pubkey: nil,
                description: preview.description,
                methods: preview.methods
            )
            if entry.reviewCount > 0, let average = entry.reviewAvg {
                mint.rating = MintRating(average: average, count: entry.reviewCount)
            }
            mint.auditFailing = failingAudits.contains(url)
            return mint
        }
        return mints.sorted { lhs, rhs in
            let left = lhs.rating?.score ?? MintRating.priorMean
            let right = rhs.rating?.score ?? MintRating.priorMean
            if left != right { return left > right }
            return lhs.displayName.localizedCaseInsensitiveCompare(rhs.displayName) == .orderedAscending
        }
    }

    /// Well reviewed mints that pass their audits and take Lightning deposits.
    static func recommendations(from mints: [DiscoveredMint], limit: Int = 5) -> [DiscoveredMint] {
        Array(
            mints.filter { mint in
                guard let rating = mint.rating else { return false }
                return rating.count >= 3
                    && rating.average >= 4
                    && !mint.auditFailing
                    && mint.methods.contains(.bolt11)
            }
            .prefix(limit)
        )
    }
}

// MARK: - Fetching

protocol MintDirectoryFetching: Sendable {
    func fetchMints() async throws -> [DiscoveredMint]
}

/// Used by UI tests, which must not depend on imf.gg: the shortlist falls back
/// to the built-in mints at once and Discover to Nostr.
struct OfflineMintDirectoryFetcher: MintDirectoryFetching {
    func fetchMints() async throws -> [DiscoveredMint] {
        throw URLError(.notConnectedToInternet)
    }
}

/// Reads the Internet Mint Finder directory and the auditor's health states.
final class IMFMintDirectoryFetcher: MintDirectoryFetching, @unchecked Sendable {
    static let directoryURL = URL(string: "https://imf.gg/api/mints")!
    static let auditURL = URL(string: "https://audit.imf.gg/api/mints/?limit=500")!
    private static let maxPages = 10

    private let session: URLSession

    init(session: URLSession? = nil) {
        if let session {
            self.session = session
        } else {
            let configuration = URLSessionConfiguration.ephemeral
            configuration.waitsForConnectivity = false
            configuration.timeoutIntervalForRequest = 8
            configuration.timeoutIntervalForResource = 15
            self.session = URLSession(configuration: configuration)
        }
    }

    func fetchMints() async throws -> [DiscoveredMint] {
        async let failingAudits = fetchFailingAudits()
        let first = try await fetchPage(0)
        let pageSize = max(first.mints.count, 1)
        let pageCount = min((first.total + pageSize - 1) / pageSize, Self.maxPages)

        var pages: [Int: [MintDirectoryParser.Entry]] = [0: first.mints]
        if pageCount > 1 {
            try await withThrowingTaskGroup(of: (Int, [MintDirectoryParser.Entry]).self) { group in
                for index in 1..<pageCount {
                    group.addTask { (index, try await self.fetchPage(index).mints) }
                }
                for try await (index, entries) in group {
                    pages[index] = entries
                }
            }
        }
        let entries = pages.keys.sorted().flatMap { pages[$0] ?? [] }
        return MintDirectoryParser.mints(from: entries, failingAudits: await failingAudits)
    }

    private func fetchPage(_ index: Int) async throws -> MintDirectoryParser.Page {
        var components = URLComponents(url: Self.directoryURL, resolvingAgainstBaseURL: false)!
        components.queryItems = [
            URLQueryItem(name: "sort", value: "RatingHigh"),
            URLQueryItem(name: "page", value: String(index))
        ]
        return try MintDirectoryParser.page(try await get(components.url!))
    }

    /// Health is supplementary: without it the directory is still usable.
    private func fetchFailingAudits() async -> Set<String> {
        guard let data = try? await get(Self.auditURL) else { return [] }
        return MintDirectoryParser.failingAudits(data)
    }

    private func get(_ url: URL) async throws -> Data {
        var request = URLRequest(url: url)
        request.setValue("application/json", forHTTPHeaderField: "Accept")
        let (data, response) = try await session.data(for: request)
        guard let http = response as? HTTPURLResponse, (200...299).contains(http.statusCode) else {
            throw URLError(.badServerResponse)
        }
        return data
    }
}

// MARK: - Directory

@MainActor
final class MintDirectory: ObservableObject {
    static let shared = MintDirectory(
        fetcher: IntegrationTestConfig.shouldUseDeterministicUIRuntime
            ? OfflineMintDirectoryFetcher()
            : IMFMintDirectoryFetcher()
    )

    /// The onboarding and add-mint shortlist. Nil until the first load settles.
    @Published private(set) var recommendations: [DiscoveredMint]?

    private let fetcher: MintDirectoryFetching
    private let cacheLifetime: TimeInterval = 10 * 60
    private var cache: (mints: [DiscoveredMint], fetchedAt: Date)?
    private var inFlight: Task<[DiscoveredMint], Error>?
    private var showingFallback = false

    init(fetcher: MintDirectoryFetching = IMFMintDirectoryFetcher()) {
        self.fetcher = fetcher
    }

    func mints(refresh: Bool = false) async throws -> [DiscoveredMint] {
        if !refresh, let cache, Date().timeIntervalSince(cache.fetchedAt) < cacheLifetime {
            return cache.mints
        }
        if let inFlight {
            return try await inFlight.value
        }
        let task = Task { [fetcher] in try await fetcher.fetchMints() }
        inFlight = task
        defer { inFlight = nil }
        let mints = try await task.value
        cache = (mints, Date())
        return mints
    }

    /// Loads the shortlist once. A fallback list is replaced only when asked, so
    /// rows never change under a user who is already choosing.
    func loadRecommendations(retryingFallback: Bool = false) async {
        guard recommendations == nil || (showingFallback && retryingFallback) else { return }
        let ranked = (try? await mints()).map { MintDirectoryParser.recommendations(from: $0) } ?? []
        if ranked.isEmpty {
            if recommendations == nil {
                recommendations = Self.fallbackRecommendations
                showingFallback = true
            }
        } else {
            recommendations = ranked
            showingFallback = false
        }
    }

    /// Offered only when the directory cannot be reached.
    static let fallbackRecommendations: [DiscoveredMint] = [
        DiscoveredMint(url: "https://mint.minibits.cash/Bitcoin", name: "Minibits", iconUrl: "https://minibits.cash/icon-192.png", pubkey: nil),
        DiscoveredMint(url: "https://mint.chorus.community", name: "Chorus OFF Mint", iconUrl: "https://chorus.community/apple-touch-icon.png", pubkey: nil),
        DiscoveredMint(url: "https://mint.macadamia.cash", name: "Macadamia", iconUrl: "https://cypherbase.cc/images/logo_w256.png", pubkey: nil)
    ]
}
