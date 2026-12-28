import SwiftUI
import XCTest
@testable import CashuWallet

/// The sentences payment screens say their facts in, and how the lines, chips
/// and open rows lay out (Android `DetailWordsTest`).
final class DetailWordsTests: XCTestCase {

    // MARK: - Who, from where, at what cost

    func testAPaymentSaysWhoGotItAndWhichMintPaidALineEach() {
        XCTAssertEqual(
            DetailWords.parties(to: "Mia", from: "Demo mint", fee: .amount("₿2", isNetwork: true)),
            ["To Mia", "From Demo mint, ₿2 network fee"]
        )
        XCTAssertEqual(DetailWords.parties(to: "Demo mint"), ["To Demo mint"])
        XCTAssertEqual(DetailWords.parties(from: "Demo mint"), ["From Demo mint"])
        XCTAssertEqual(DetailWords.parties(), [])
    }

    func testAnAmountThatIsNotShownLargeLeadsTheFirstLine() {
        XCTAssertEqual(
            DetailWords.parties(amount: "₿2,100", to: "Mia", from: "Demo mint"),
            ["₿2,100 to Mia", "From Demo mint"]
        )
        XCTAssertEqual(DetailWords.parties(amount: "₿2,100", from: "Demo mint"), ["₿2,100 from Demo mint"])
        XCTAssertEqual(DetailWords.parties(amount: "₿2,100"), ["₿2,100"])
    }

    func testAFeeWithNobodyToNameStandsAsItsOwnSentence() {
        XCTAssertEqual(DetailWords.parties(fee: .amount("₿1", isNetwork: false)), ["₿1 fee"])
        XCTAssertEqual(DetailWords.parties(fee: .unavailable), ["Fee unavailable"])
    }

    func testANameKeepsItsOwnCase() {
        XCTAssertEqual(DetailWords.parties(to: "mint.example.com"), ["To mint.example.com"])
        XCTAssertEqual(
            DetailWords.route(.topUpTargetMint(target: "mint.example.com")),
            "mint.example.com holds too little, so it's topped up first."
        )
    }

    // MARK: - What it will cost

    func testTheCostSaysTheFeeThenTheTotal() {
        XCTAssertEqual(
            DetailWords.cost(.amount("₿2", isNetwork: true), total: "₿2,102"),
            "₿2 network fee, ₿2,102 in total"
        )
        XCTAssertEqual(
            DetailWords.cost(.upTo("₿5"), total: "₿26"),
            "Up to ₿5 network fee, ₿26 in total"
        )
    }

    func testATotalWithoutTheMintsFeesSaysSo() {
        XCTAssertEqual(
            DetailWords.cost(.upTo("₿5"), total: "₿26", plusMintFees: true),
            "Up to ₿5 network fee\n₿26 in total, plus mint fees"
        )
    }

    func testAPaymentThatCostsNothingMoreSaysNothing() {
        XCTAssertNil(DetailWords.cost(nil))
        XCTAssertNil(DetailWords.cost(nil, total: "₿2,100"))
    }

    func testAFeeThatIsNotKnownIsSaidAndNeverTotalled() {
        XCTAssertEqual(DetailWords.cost(.checking, total: "₿2,100"), "Checking the fee…")
        XCTAssertEqual(DetailWords.cost(.toFollow, total: "₿2,100"), "Plus a network fee")
        XCTAssertEqual(DetailWords.cost(.unavailable, total: "₿2,100"), "Fee unavailable")
    }

    func testAnUnknownFeeNeverReadsAsNoFee() {
        for fee in [DetailFee.checking, .toFollow, .unavailable, .upTo("₿0")] {
            let words = DetailWords.parties(from: "Demo mint", fee: fee).joined()
            XCTAssertTrue(words.contains("fee"), words)
            for banned in ["Free", "free", "No fee", "no fee"] {
                XCTAssertFalse(words.contains(banned), words)
            }
        }
    }

    func testReceivingSaysWhyLessArrives() {
        XCTAssertEqual(DetailWords.deducted("₿1", from: "₿5,001"), "₿5,001 minus a ₿1 fee")
    }

    // MARK: - Paying a Cashu Request

    private func requestMint(
        _ route: CashuRequestRouteExplanation?,
        target: String? = nil,
        hasMint: Bool = true,
        accepted: [String] = [],
        chosen: Bool = false
    ) -> DetailWords.RequestMint? {
        DetailWords.requestMint(
            route: route, target: target, hasMint: hasMint, acceptedHosts: accepted, isMintChosen: chosen
        )
    }

    func testAHeldMintThatCanPayNeedsNoWords() {
        XCTAssertNil(requestMint(nil))
    }

    func testARequestThatNeedsItsMintFundedSaysWhatHappensFirst() {
        XCTAssertEqual(
            requestMint(.topUpTargetMint(target: "demo.example"), target: "Demo mint")?.text,
            "Demo mint holds too little, so it's topped up first."
        )
        XCTAssertEqual(
            requestMint(.addRequestedMint(target: "new.example"), hasMint: false, accepted: ["new.example"])?.text,
            "new.example is added to your wallet and topped up first."
        )
        XCTAssertEqual(requestMint(.lightningFallback)?.text, "Paid over Lightning")
        XCTAssertEqual(requestMint(.lightningFallback)?.isCaution, false, "It can be paid, so nothing is wrong")
    }

    func testSeveralAcceptedMintsAskForAChoiceUntilOneIsMade() {
        let accepted = ["one.example", "two.example"]
        XCTAssertEqual(
            requestMint(.addRequestedMint(target: "one.example"), hasMint: false, accepted: accepted)?.text,
            "This request accepts 2 mints. Choose one to add."
        )
        XCTAssertEqual(
            requestMint(.addRequestedMint(target: "one.example"), hasMint: false, accepted: accepted, chosen: true)?.text,
            "one.example is added to your wallet and topped up first."
        )
    }

    func testARequestNoHeldMintCanPayIsACaution() {
        XCTAssertEqual(
            requestMint(nil, hasMint: false),
            .init(text: "Add a mint to pay.", isCaution: true)
        )
        XCTAssertEqual(
            requestMint(nil, hasMint: false, accepted: ["new.example"]),
            .init(text: "new.example isn't in your wallet.", isCaution: true)
        )
        XCTAssertEqual(
            requestMint(nil, hasMint: false, accepted: ["one.example", "two.example"]),
            .init(text: "You hold none of the mints this request accepts.", isCaution: true)
        )
    }

    func testTheStatusScreenSaysWhatWasDone() {
        XCTAssertEqual(DetailWords.routeTaken(.lightningFallback), "Paid over Lightning")
        XCTAssertEqual(DetailWords.routeTaken(.addRequestedMint(target: "new.example")), "Added to your wallet first")
        XCTAssertEqual(DetailWords.routeTaken(.topUpTargetMint(target: nil)), "Topped up first")
    }

    // MARK: - A mint

    func testAMintSaysHowMoneyGetsInAndOut() {
        XCTAssertEqual(
            DetailWords.mint("Online.", receives: [.bolt11], pays: [.bolt11, .bolt12]),
            "Online. Pays and receives over Lightning."
        )
        XCTAssertEqual(
            DetailWords.mint("Online.", receives: [.bolt11, .onchain], pays: [.bolt11, .onchain]),
            "Online. Pays and receives over Lightning and Bitcoin."
        )
        XCTAssertEqual(
            DetailWords.mint("Online.", receives: [.bolt11, .onchain], pays: [.bolt11]),
            "Online. Receives over Lightning and Bitcoin. Pays over Lightning."
        )
        XCTAssertEqual(DetailWords.mint("Checking…", receives: [], pays: []), "Checking…")
        XCTAssertEqual(DetailWords.mint("Online.", receives: [.bolt11], pays: []), "Online. Receives over Lightning.")
    }

    // MARK: - What happened, and when

    private func receipt(
        _ type: WalletTransaction.TransactionType,
        _ kind: WalletTransaction.TransactionKind,
        _ status: WalletTransaction.TransactionStatus,
        change: (inout WalletTransaction) -> Void = { _ in }
    ) -> String {
        var transaction = WalletTransaction(
            id: "tx", amount: 21, type: type, kind: kind,
            date: Date(timeIntervalSince1970: 1_790_000_000), status: status
        )
        change(&transaction)
        return DetailWords.receipt(transaction, on: "Dec 25 at 6:04 PM")
    }

    func testAReceiptSaysWhatHappenedAndWhen() {
        XCTAssertEqual(receipt(.outgoing, .lightning, .completed), "Paid Dec 25 at 6:04 PM")
        XCTAssertEqual(receipt(.incoming, .lightning, .completed), "Paid Dec 25 at 6:04 PM")
        XCTAssertEqual(receipt(.incoming, .ecash, .completed), "Claimed Dec 25 at 6:04 PM")
        XCTAssertEqual(receipt(.incoming, .onchain, .completed), "Confirmed Dec 25 at 6:04 PM")
        XCTAssertEqual(receipt(.outgoing, .lightning, .failed), "Failed Dec 25 at 6:04 PM")
        XCTAssertEqual(receipt(.outgoing, .lightning, .pending), "Pending since Dec 25 at 6:04 PM")
        XCTAssertEqual(receipt(.incoming, .lightning, .expired), "Created Dec 25 at 6:04 PM, expired")
    }

    /// The row's date is when the payment was made, so a state it reached
    /// later must not claim that date.
    func testALaterStateFollowsTheDateInsteadOfClaimingIt() {
        XCTAssertEqual(receipt(.outgoing, .ecash, .completed), "Sent Dec 25 at 6:04 PM, claimed")
        XCTAssertEqual(receipt(.outgoing, .onchain, .completed), "Sent Dec 25 at 6:04 PM, confirmed")
    }

    func testATransferSaysWhichLegIsOutstanding() {
        let leg = MintTransferLeg(
            recordID: "r", sourceMintURL: "https://a.example", destinationMintURL: "https://b.example",
            destinationQuoteID: "q"
        )
        XCTAssertEqual(receipt(.outgoing, .lightning, .completed) { $0.transfer = leg }, "Completed Dec 25 at 6:04 PM")
        XCTAssertEqual(
            receipt(.outgoing, .lightning, .pending) { $0.transfer = leg; $0.statusNote = "Arriving at Harbor Mint" },
            "Arriving at Harbor Mint since Dec 25 at 6:04 PM"
        )
    }

    func testAnAddressSaysWhatItWaitsForUntilADepositIsSeen() {
        XCTAssertEqual(
            receipt(.incoming, .onchain, .pending) {
                $0.quoteId = "q"
                $0.isUnfundedAddress = true
                $0.statusNote = "Waiting for deposit"
                $0.onchainDeposit = .waiting
            },
            "Waiting for deposit since Dec 25 at 6:04 PM"
        )
        XCTAssertEqual(
            receipt(.incoming, .onchain, .pending) {
                $0.quoteId = "q"
                $0.statusNote = "Pending"
                $0.onchainDeposit = .inMempool(amount: 21)
            },
            "Dec 25 at 6:04 PM",
            "Its stage is said under the amount already"
        )
    }

    func testADateCarriesItsYearOnlyWhenItIsNotThisOne() throws {
        let calendar = Calendar.current
        let now = try XCTUnwrap(calendar.date(from: DateComponents(year: 2026, month: 12, day: 26, hour: 9)))
        let thisYear = try XCTUnwrap(calendar.date(from: DateComponents(year: 2026, month: 3, day: 4, hour: 18)))
        let lastYear = try XCTUnwrap(calendar.date(from: DateComponents(year: 2025, month: 3, day: 4, hour: 18)))
        XCTAssertFalse(DetailWords.date(thisYear, now: now).contains("2026"))
        XCTAssertTrue(DetailWords.date(lastYear, now: now).contains("2025"))
    }

    // MARK: - Out loud

    func testAmountsInALineAreSpokenAsWords() {
        XCTAssertEqual(DetailWords.spoken("From Demo mint, ₿2 network fee"), "From Demo mint, 2 sats network fee")
        XCTAssertEqual(
            DetailWords.spoken("₿1,234,567 network fee, ₿124,691,356 in total"),
            "1,234,567 sats network fee, 124,691,356 sats in total"
        )
        XCTAssertEqual(DetailWords.spoken("₿5,001 minus a ₿1 fee"), "5,001 sats minus a 1 sat fee")
        XCTAssertEqual(DetailWords.spoken("Runs nutshell 0.16.5."), "Runs nutshell 0.16.5.")
    }

    func testTwoLinesAreSpokenAsOneSentence() {
        XCTAssertEqual(
            DetailWords.spoken("Up to ₿5 network fee\n₿26 in total, plus mint fees"),
            "Up to 5 sats network fee, 26 sats in total, plus mint fees"
        )
    }

    // MARK: - The status screen

    func testTheStatusScreenSaysTheAmountOnlyWhereItIsNotShownLarge() {
        let facts = PaymentStatusView.Facts(
            amount: "₿2,100", to: "Mia", from: "Demo mint", fee: .amount("₿2", isNetwork: true)
        )
        XCTAssertEqual(facts.lines(amountIsShown: true, failed: false), ["To Mia", "From Demo mint, ₿2 network fee"])
        XCTAssertEqual(
            facts.lines(amountIsShown: false, failed: false),
            ["₿2,100 to Mia", "From Demo mint, ₿2 network fee"]
        )
    }

    func testAPaymentThatFailedCostNothing() {
        let facts = PaymentStatusView.Facts(
            amount: "₿2,100", to: "Mia", from: "Demo mint", fee: .upTo("₿2"), notes: ["Paid over Lightning"]
        )
        XCTAssertEqual(
            facts.lines(amountIsShown: false, failed: true),
            ["₿2,100 to Mia", "From Demo mint", "Paid over Lightning"]
        )
        XCTAssertEqual(PaymentStatusView.Facts.none.lines(amountIsShown: true, failed: false), [])
    }

    // MARK: - Layout

    func testLinesSitTogetherAndAQuoteStandsApart() {
        func gap(_ index: Int, quote: Bool = false, afterQuote: Bool = false) -> CGFloat {
            DetailLines<EmptyView>.gap(aboveLineAt: index, isQuote: quote, followsQuote: afterQuote)
        }
        XCTAssertEqual(gap(0), 0)
        XCTAssertEqual(gap(0, quote: true), 0)
        XCTAssertEqual(gap(1), 6)
        XCTAssertEqual(gap(2, quote: true), 12)
        XCTAssertEqual(gap(3, afterQuote: true), 12)
    }

    func testChipsWrapInOrderAndAWideOneTakesItsOwnRow() {
        func rows(_ widths: [CGFloat]) -> [[Int]] {
            DetailChipFlow.rows(widths: widths, available: 360, spacing: 8)
        }
        XCTAssertEqual(rows([100, 100, 100]), [[0, 1, 2]])
        XCTAssertEqual(rows([176, 176]), [[0, 1]], "Exactly the width still fits")
        XCTAssertEqual(rows([177, 176]), [[0], [1]])
        XCTAssertEqual(rows([100, 900, 100]), [[0], [1], [2]])
        XCTAssertEqual(rows([]), [])
    }

    func testTwoShortFactsShareALineInOrder() {
        XCTAssertEqual(DetailFactsLayout.lines(isShort: [true, true, true]), [[0, 1], [2]])
        XCTAssertEqual(DetailFactsLayout.lines(isShort: [false, true, true, false]), [[0], [1, 2], [3]])
        XCTAssertEqual(DetailFactsLayout.lines(isShort: [true, false, true]), [[0], [1], [2]])
        XCTAssertEqual(DetailFactsLayout.lines(isShort: []), [])
    }
}
