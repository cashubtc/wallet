import CoreImage
import SwiftUI
import UIKit
import XCTest
@testable import CashuWallet

/// The styled QR look (rounded modules, rounded finder markers, square
/// alignment markers) must keep every payload scannable. Android mirrors these
/// checks in `QrSymbolStyleTest`.
final class QRCodeStyleTests: XCTestCase {
    func testEmptyPayloadHasNoSymbol() {
        XCTAssertNil(QRModuleMatrix.encode(""))
        XCTAssertNil(QRSymbol(encoding: ""))
    }

    func testMatrixIsTheBareSymbolWithoutQuietZone() throws {
        let matrix = try XCTUnwrap(QRModuleMatrix.encode("lnbc2500n1deterministicpreviewrequest"))
        XCTAssertEqual((matrix.size - 17) % 4, 0, "Size must be a QR version size, got \(matrix.size)")
        XCTAssertTrue((21..<100).contains(matrix.size))

        // Finder markers in the top-left, top-right and bottom-left corners only.
        for (row, column) in [(0, 0), (0, matrix.size - 7), (matrix.size - 7, 0)] {
            XCTAssertTrue(matrix[row, column] && matrix[row + 6, column + 6] && matrix[row + 3, column + 3])
            XCTAssertFalse(matrix[row + 1, column + 1])
        }
        // The always-dark module beside the bottom-left finder proves the grid
        // was not read back upside down.
        XCTAssertTrue(matrix[matrix.size - 8, 8])
    }

    func testAlignmentCentersMatchEncodedSymbols() throws {
        var versions = Set<Int>()
        for length in [12, 40, 90, 160, 300, 500, 800, 1200, 1700, 2300] {
            let matrix = try XCTUnwrap(QRModuleMatrix.encode(Self.payload(length: length, seed: UInt64(length))))
            versions.insert(matrix.version)
            for center in QRCodeStyle.alignmentCenters(size: matrix.size) {
                for dr in -2...2 {
                    for dc in -2...2 {
                        let expectedDark = max(abs(dr), abs(dc)) != 1
                        XCTAssertEqual(matrix[center.row + dr, center.column + dc], expectedDark,
                                       "Alignment marker mismatch, version \(matrix.version)")
                    }
                }
            }
        }
        XCTAssertGreaterThanOrEqual(versions.count, 8, "Expected a spread of QR versions, got \(versions.sorted())")
    }

    func testFinderAndAlignmentMarkersAreDrawnSeparatelyFromDataModules() throws {
        let matrix = try XCTUnwrap(QRModuleMatrix.encode(Self.payload(length: 300, seed: 7)))
        let squares = QRCodeStyle.squares(for: matrix)
        let alignments = QRCodeStyle.alignmentCenters(size: matrix.size)
        let markerSquares = squares.filter { $0.side != 1 - 2 * QRCodeStyle.moduleInset }

        XCTAssertEqual(markerSquares.count, 3 * 3 + alignments.count * 3)
        XCTAssertEqual(markerSquares.filter { $0.side == 7 }.map(\.radius), [2.2, 2.2, 2.2])
        XCTAssertTrue(markerSquares.filter { $0.side == 5 && $0.radius == 0 }.count == alignments.count,
                      "Alignment markers stay standard squares")

        let dataSquares = squares.filter { $0.side == 1 - 2 * QRCodeStyle.moduleInset }
        XCTAssertTrue(dataSquares.allSatisfy { $0.radius == QRCodeStyle.moduleCornerRadius })
        let q = CGFloat(QRCodeStyle.quietZone)
        for square in dataSquares {
            let row = Int(square.y - q), column = Int(square.x - q)
            let n = matrix.size
            XCTAssertFalse((row < 8 && column < 8) || (row < 8 && column >= n - 8) || (row >= n - 8 && column < 8))
            XCTAssertFalse(alignments.contains { abs(row - $0.row) <= 2 && abs(column - $0.column) <= 2 })
            XCTAssertTrue(matrix[row, column])
        }
    }

    func testStyledSymbolsDecodeBackToTheirPayload() throws {
        let payloads = [
            "lightning:satoshi@minibits.cash",
            "lnbc21u1p" + Self.payload(length: 300, seed: 7),
            "ur:bytes/1-9/" + Self.payload(length: 180, seed: 3),
            Self.payload(length: 1500, seed: 11),
        ]
        let detector = try XCTUnwrap(CIDetector(
            ofType: CIDetectorTypeQRCode,
            context: nil,
            options: [CIDetectorAccuracy: CIDetectorAccuracyHigh]
        ))
        for payload in payloads {
            let symbol = try XCTUnwrap(QRSymbol(encoding: payload))
            let image = CIImage(cgImage: try Self.render(symbol))
            let decoded = detector.features(in: image).compactMap { ($0 as? CIQRCodeFeature)?.messageString }
            XCTAssertEqual(decoded, [payload], "Styled QR (version \(symbol.matrix.version)) did not scan back")
        }
    }

    // MARK: - Helpers

    /// Draws the styled symbol black on white, with a few extra light modules
    /// standing in for the white card's padding around the code.
    private static func render(_ symbol: QRSymbol, pixelsPerModule: CGFloat = 8) throws -> CGImage {
        let border: CGFloat = 3
        let side = (CGFloat(symbol.extent) + 2 * border) * pixelsPerModule
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        format.opaque = true
        let image = UIGraphicsImageRenderer(size: CGSize(width: side, height: side), format: format).image { context in
            UIColor.white.setFill()
            context.fill(CGRect(x: 0, y: 0, width: side, height: side))
            let cg = context.cgContext
            cg.translateBy(x: border * pixelsPerModule, y: border * pixelsPerModule)
            cg.scaleBy(x: pixelsPerModule, y: pixelsPerModule)
            cg.addPath(symbol.unitPath.cgPath)
            cg.setFillColor(UIColor.black.cgColor)
            cg.fillPath(using: .evenOdd)
        }
        return try XCTUnwrap(image.cgImage)
    }

    /// Deterministic bech32-alphabet text, like the data part of an invoice.
    private static func payload(length: Int, seed: UInt64) -> String {
        let alphabet = Array("qpzry9x8gf2tvdw0s3jn54khce6mua7l")
        var state = seed &* 6364136223846793005 &+ 1442695040888963407
        return String((0..<length).map { _ in
            state = state &* 6364136223846793005 &+ 1442695040888963407
            return alphabet[Int((state >> 33) % UInt64(alphabet.count))]
        })
    }
}
