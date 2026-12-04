import SwiftUI
import XCTest
@testable import CashuWallet

/// Notes after a screen's detail rows (`DetailNotes`): no glyph, so the words
/// carry the tier, and VoiceOver still hears it first (Android `DetailNotesTest`).
final class DetailNotesTests: XCTestCase {
    func testACautionSaysSoInItsTitleAndKeepsItsBodySecondary() {
        XCTAssertEqual(DetailNoteInk.title(.caution), .tier(.caution))
        XCTAssertEqual(DetailNoteInk.message(.caution, hasTitle: true), .secondary)
    }

    func testAnErrorSaysSoInItsTitleOrInItsWordsWhenItHasNone() {
        XCTAssertEqual(DetailNoteInk.title(.error), .tier(.error))
        XCTAssertEqual(DetailNoteInk.message(.error, hasTitle: true), .secondary)
        // With no glyph and no title, plain secondary words would hide that
        // anything broke.
        XCTAssertEqual(DetailNoteInk.message(.error, hasTitle: false), .tier(.error))
        XCTAssertEqual(DetailNoteInk.message(.caution, hasTitle: false), .tier(.caution))
    }

    func testInformationAndSuccessWearTheRowsOwnInk() {
        for severity in [ErrorSeverity.info, .success] {
            XCTAssertEqual(DetailNoteInk.title(severity), .primary)
            XCTAssertEqual(DetailNoteInk.message(severity, hasTitle: true), .secondary)
            XCTAssertEqual(DetailNoteInk.message(severity, hasTitle: false), .secondary)
        }
    }

    func testVoiceOverHearsTheTierBeforeTheWords() {
        XCTAssertEqual(
            InlineNotice.spokenText(message: "Receiving adds it.", title: "New mint", severity: .caution, detail: nil),
            "Caution. New mint. Receiving adds it."
        )
        XCTAssertEqual(
            InlineNotice.spokenText(message: "Couldn't reach the mint.", title: nil, severity: .error, detail: "Try again."),
            "Error. Couldn't reach the mint. Try again."
        )
        XCTAssertEqual(
            InlineNotice.spokenText(message: "The fee was updated.", title: nil, severity: .info, detail: nil),
            "The fee was updated."
        )
    }

    func testTheNotesSitUnderOneHairlineInTheRowsRhythm() {
        XCTAssertEqual(DetailNotes<EmptyView>.ruleTopGap, 8)
        XCTAssertEqual(DetailNotes<EmptyView>.gap(beforeNoteAt: 0), 10)
        XCTAssertEqual(DetailNotes<EmptyView>.gap(beforeNoteAt: 1), 12)
        XCTAssertEqual(DetailNotes<EmptyView>.gap(beforeNoteAt: 2), 12)
    }

    func testTheNewMintNoteReadsAsAndroidsDoes() {
        XCTAssertEqual(
            ReceiveTokenDetailView.newMintMessage(host: "mint.coinos.io"),
            "You haven't used mint.coinos.io before. Receiving adds it to your wallet, so only continue if you trust it."
        )
    }
}
