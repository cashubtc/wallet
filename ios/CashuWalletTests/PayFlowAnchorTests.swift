import CoreGraphics
import XCTest
@testable import CashuWallet

/// The status icon and the amount start at one height on the screen, whether
/// the face is in a sheet under a title bar or fills the screen. Sizes are an
/// 852pt iPhone with a 34pt home indicator inset.
final class PayFlowAnchorTests: XCTestCase {
    private let window: CGFloat = 852
    private let homeIndicator: CGFloat = 34

    private func heroTop(viewTop: CGFloat) -> CGFloat {
        let height = window - viewTop - homeIndicator
        return viewTop + PayFlowAnchor.topInset(height: height, bottomInset: homeIndicator, windowHeight: window)
    }

    func testSheetAndFullScreenPutTheHeroOnOneLine() {
        // A sheet's content starts under its title bar; a full screen's under
        // the status bar and its close button.
        let sheet = heroTop(viewTop: 116)
        let full = heroTop(viewTop: 98)
        XCTAssertEqual(sheet, full, accuracy: 0.01)
        XCTAssertEqual(sheet, window * PayFlowAnchor.screenFraction, accuracy: 0.01)
    }

    func testASheetKeepsWhereItsHeroWasBefore() {
        let height = window - 116 - homeIndicator
        let before = 116 + height * PayFlowAnchor.fallbackFraction
        XCTAssertEqual(heroTop(viewTop: 116), before, accuracy: 1)
    }

    func testTheKeyboardDoesNotMoveTheHero() {
        let down = PayFlowAnchor.topInset(height: window - 116 - homeIndicator, bottomInset: homeIndicator, windowHeight: window)
        let up = PayFlowAnchor.topInset(height: window - 116 - 336, bottomInset: 336, windowHeight: window)
        XCTAssertEqual(down, up, accuracy: 0.01)
    }

    func testAViewThatStartsLowKeepsItsOwnShare() {
        // A part-height sheet, or an iPad form sheet floating mid-window.
        XCTAssertEqual(
            PayFlowAnchor.topInset(height: 400, bottomInset: homeIndicator, windowHeight: window),
            400 * PayFlowAnchor.fallbackFraction,
            accuracy: 0.01
        )
    }

    func testNoWindowKeepsItsOwnShare() {
        XCTAssertEqual(
            PayFlowAnchor.topInset(height: 600, bottomInset: 0, windowHeight: nil),
            600 * PayFlowAnchor.fallbackFraction,
            accuracy: 0.01
        )
    }
}
