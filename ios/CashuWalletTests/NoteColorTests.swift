import UIKit
import XCTest
@testable import CashuWallet

/// A note said in words with no glyph (under an amount, after a screen's
/// details, a mint's problem on Transfer) takes its colour from its severity. A caution is
/// never red, and only system colours: the label's ink in light mode, the
/// system orange in dark (Android `NoteColorTest`).
final class NoteColorTests: XCTestCase {
    private let light = UITraitCollection(userInterfaceStyle: .light)
    private let dark = UITraitCollection(userInterfaceStyle: .dark)

    private func resolved(_ severity: ErrorSeverity, _ traits: UITraitCollection) throws -> UIColor {
        try XCTUnwrap(severity.noteColor).resolvedColor(with: traits)
    }

    private func rgba(_ color: UIColor) -> [CGFloat] {
        var r: CGFloat = 0, g: CGFloat = 0, b: CGFloat = 0, a: CGFloat = 0
        color.getRed(&r, green: &g, blue: &b, alpha: &a)
        return [r, g, b, a]
    }

    private func assertSameColor(_ a: UIColor, _ b: UIColor, file: StaticString = #filePath, line: UInt = #line) {
        for (x, y) in zip(rgba(a), rgba(b)) {
            XCTAssertEqual(x, y, accuracy: 0.002, file: file, line: line)
        }
    }

    func testACautionIsTheLabelsInkInLightMode() throws {
        let caution = try resolved(.caution, light)
        assertSameColor(caution, UIColor.label.resolvedColor(with: light))
        XCTAssertNotEqual(rgba(caution), rgba(UIColor.systemRed.resolvedColor(with: light)))
        // Plain orange is 2.2:1 on white: it stays on the glyphs.
        XCTAssertNotEqual(rgba(caution), rgba(UIColor.systemOrange.resolvedColor(with: light)))
    }

    func testACautionIsTheSystemOrangeInDarkMode() throws {
        let caution = try resolved(.caution, dark)
        // The system's own value, which iOS revises between versions (#FF9F0A,
        // then #FF9230 from iOS 26), never a hex of ours.
        assertSameColor(caution, UIColor.systemOrange.resolvedColor(with: dark))
        XCTAssertNotEqual(rgba(caution), rgba(UIColor.systemRed.resolvedColor(with: dark)))
    }

    func testAnErrorStaysRedInBothModes() throws {
        // Light takes the red iOS shows under Increase Contrast, which clears 4.5:1 on white.
        let highContrast = light.modifyingTraits { $0.accessibilityContrast = .high }
        assertSameColor(try resolved(.error, light), UIColor.systemRed.resolvedColor(with: highContrast))
        assertSameColor(try resolved(.error, dark), UIColor.systemRed.resolvedColor(with: dark))
    }

    func testInformationAndSuccessStaySecondary() {
        XCTAssertNil(ErrorSeverity.info.noteColor)
        XCTAssertNil(ErrorSeverity.success.noteColor)
    }
}
