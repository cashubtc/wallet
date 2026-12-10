import XCTest
@testable import CashuWallet

final class MintDirectoryTests: XCTestCase {
    private static let nuts = #"{\"4\":{\"methods\":[{\"method\":\"bolt11\",\"unit\":\"sat\"}]},\"5\":{\"methods\":[{\"method\":\"bolt11\",\"unit\":\"sat\"}]},\"29\":{\"methods\":[\"bolt11\"]}}"#

    private func entry(
        _ url: String,
        name: String? = nil,
        info: Bool = true,
        updatedAt: String = "2026-12-08T10:00:00Z",
        reviews: Int = 0,
        average: Double? = nil
    ) -> String {
        let infoValue = info
            ? "\"{\\\"name\\\":\\\"\(name ?? url)\\\",\\\"nuts\\\":\(Self.nuts)}\""
            : "null"
        return """
        {"id":"x","url":"\(url)","info":\(infoValue),"name":"\(name ?? "")",
         "updated_at":"\(updatedAt)","review_count":\(reviews),
         "review_avg":\(average.map { String($0) } ?? "null")}
        """
    }

    private func mints(_ entries: [String], failing: Set<String> = []) throws -> [DiscoveredMint] {
        let json = #"{"mints":[\#(entries.joined(separator: ","))],"total":\#(entries.count)}"#
        let page = try MintDirectoryParser.page(Data(json.utf8))
        return MintDirectoryParser.mints(from: page.mints, failingAudits: failing)
    }

    func testFewReviewsDoNotOutrankManyGoodOnes() throws {
        let listed = try mints([
            entry("https://one.example", reviews: 1, average: 5),
            entry("https://many.example", reviews: 31, average: 4.77),
            entry("https://unrated.example"),
            entry("https://poor.example", reviews: 6, average: 1.2),
        ])

        XCTAssertEqual(listed.map(\.url), [
            "https://many.example",
            "https://one.example",
            "https://unrated.example",
            "https://poor.example",
        ])
        XCTAssertEqual(listed.first?.rating, MintRating(average: 4.77, count: 31))
        XCTAssertNil(listed[2].rating)
    }

    func testUnreachableStaleAndInsecureMintsAreDropped() throws {
        let listed = try mints([
            entry("https://live.example"),
            entry("https://no-info.example", info: false),
            entry("https://stale.example", updatedAt: "2026-12-01T10:00:00Z"),
            entry("http://plain.example"),
        ])

        XCTAssertEqual(listed.map(\.url), ["https://live.example"])
        XCTAssertEqual(listed.first?.methods, [.bolt11])
    }

    func testRecommendationsNeedReviewsAndPassingAudits() throws {
        let listed = try mints([
            entry("https://best.example", reviews: 31, average: 4.8),
            entry("https://failing.example", reviews: 20, average: 4.9),
            entry("https://few.example", reviews: 2, average: 5),
            entry("https://low.example", reviews: 10, average: 3.4),
            entry("https://good.example", reviews: 5, average: 4.4),
        ], failing: ["https://failing.example"])

        let recommended = MintDirectoryParser.recommendations(from: listed)

        XCTAssertEqual(recommended.map(\.url), ["https://best.example", "https://good.example"])
        XCTAssertTrue(listed.first { $0.url == "https://failing.example" }?.auditFailing ?? false)
    }

    func testFailingAuditsReadOnlyErrorStates() {
        let data = Data("""
        [{"url":"https://ok.example","state":"OK"},
         {"url":"https://warn.example","state":"WARN"},
         {"url":"https://Down.example/","state":"ERROR"}]
        """.utf8)

        XCTAssertEqual(MintDirectoryParser.failingAudits(data), ["https://down.example"])
    }

    @MainActor
    func testUnreachableDirectoryFallsBackToTheBundledShortlist() async {
        struct Offline: MintDirectoryFetching {
            func fetchMints() async throws -> [DiscoveredMint] { throw URLError(.notConnectedToInternet) }
        }
        let directory = MintDirectory(fetcher: Offline())

        await directory.loadRecommendations()

        XCTAssertEqual(directory.recommendations, MintDirectory.fallbackRecommendations)
    }
}
