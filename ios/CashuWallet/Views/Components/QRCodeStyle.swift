import SwiftUI
import CoreImage.CIFilterBuiltins

// MARK: - QR module grid

/// The dark/light modules of one QR symbol, without its quiet zone.
struct QRModuleMatrix: Equatable, Sendable {
    /// Modules per side: 21 for version 1, up to 177 for version 40.
    let size: Int
    private let dark: [Bool]

    init?(size: Int, dark: [Bool]) {
        guard size >= 21, (size - 17) % 4 == 0, dark.count == size * size else { return nil }
        self.size = size
        self.dark = dark
    }

    var version: Int { (size - 17) / 4 }

    subscript(row: Int, column: Int) -> Bool {
        guard row >= 0, column >= 0, row < size, column < size else { return false }
        return dark[row * size + column]
    }

    private nonisolated(unsafe) static let ciContext = CIContext()

    /// Encodes `string` with CoreImage at error correction M and reads the
    /// symbol back one pixel per module. The bounding box of the dark modules
    /// is the symbol itself (finder patterns sit in three corners), so the
    /// result never depends on the quiet zone CoreImage adds.
    static func encode(_ string: String) -> QRModuleMatrix? {
        guard !string.isEmpty else { return nil }
        let filter = CIFilter.qrCodeGenerator()
        filter.message = Data(string.utf8)
        filter.correctionLevel = "M"
        guard let output = filter.outputImage,
              let cgImage = ciContext.createCGImage(output, from: output.extent) else {
            return nil
        }

        let width = cgImage.width
        let height = cgImage.height
        var pixels = [UInt8](repeating: 255, count: width * height)
        let drawn = pixels.withUnsafeMutableBytes { buffer -> Bool in
            guard let context = CGContext(
                data: buffer.baseAddress,
                width: width,
                height: height,
                bitsPerComponent: 8,
                bytesPerRow: width,
                space: CGColorSpaceCreateDeviceGray(),
                bitmapInfo: CGImageAlphaInfo.none.rawValue
            ) else { return false }
            context.interpolationQuality = .none
            context.draw(cgImage, in: CGRect(x: 0, y: 0, width: width, height: height))
            return true
        }
        guard drawn else { return nil }

        var minX = width, minY = height, maxX = -1, maxY = -1
        for y in 0..<height {
            for x in 0..<width where pixels[y * width + x] < 128 {
                minX = min(minX, x); maxX = max(maxX, x)
                minY = min(minY, y); maxY = max(maxY, y)
            }
        }
        let size = maxX - minX + 1
        guard maxX >= 0, size == maxY - minY + 1 else { return nil }

        var dark = [Bool](repeating: false, count: size * size)
        for row in 0..<size {
            for column in 0..<size {
                dark[row * size + column] = pixels[(minY + row) * width + minX + column] < 128
            }
        }
        return QRModuleMatrix(size: size, dark: dark)
    }
}

// MARK: - Shared QR look

/// One filled rounded square of the styled symbol, in module units with the
/// quiet zone included (the symbol's top-left module starts at `quietZone`).
struct QRRoundedSquare: Equatable, Sendable {
    let x: CGFloat
    let y: CGFloat
    let side: CGFloat
    let radius: CGFloat
}

/// The app's QR look: rounded-square modules and rounded finder markers on
/// white, with the alignment markers kept as standard squares. Android draws
/// the same geometry in `QrSymbolStyle.kt`; see docs/product/DESIGN.md → QR codes.
///
/// The squares are filled together with the even-odd rule: a finder marker is
/// three nested squares (filled ring, light gap, filled centre), and so is an
/// alignment marker.
enum QRCodeStyle {
    /// Light modules around the symbol, inside the white card's own padding.
    static let quietZone = 1
    /// A data module is a rounded square inset by this much on every side...
    static let moduleInset: CGFloat = 0.07
    /// ...with this corner radius, in module units.
    static let moduleCornerRadius: CGFloat = 0.29
    /// Finder marker radii: outer 7×7 ring, its 5×5 light gap, and 3×3 centre.
    static let finderRadii: (outer: CGFloat, gap: CGFloat, center: CGFloat) = (2.2, 1.3, 0.9)

    /// Side of the drawn square in module units, quiet zone included.
    static func extent(of matrix: QRModuleMatrix) -> Int {
        matrix.size + 2 * quietZone
    }

    static func squares(for matrix: QRModuleMatrix) -> [QRRoundedSquare] {
        let n = matrix.size
        let q = CGFloat(quietZone)
        var squares: [QRRoundedSquare] = []
        squares.reserveCapacity(n * n / 2)

        let finders = [(0, 0), (0, n - 7), (n - 7, 0)]
        let alignments = alignmentCenters(size: n)

        func inFinder(_ row: Int, _ column: Int) -> Bool {
            (row < 8 && column < 8) || (row < 8 && column >= n - 8) || (row >= n - 8 && column < 8)
        }
        func inAlignment(_ row: Int, _ column: Int) -> Bool {
            alignments.contains { abs(row - $0.row) <= 2 && abs(column - $0.column) <= 2 }
        }

        for row in 0..<n {
            for column in 0..<n where matrix[row, column] {
                guard !inFinder(row, column), !inAlignment(row, column) else { continue }
                squares.append(QRRoundedSquare(
                    x: q + CGFloat(column) + moduleInset,
                    y: q + CGFloat(row) + moduleInset,
                    side: 1 - 2 * moduleInset,
                    radius: moduleCornerRadius
                ))
            }
        }

        for (row, column) in finders {
            let x = q + CGFloat(column), y = q + CGFloat(row)
            squares.append(QRRoundedSquare(x: x, y: y, side: 7, radius: finderRadii.outer))
            squares.append(QRRoundedSquare(x: x + 1, y: y + 1, side: 5, radius: finderRadii.gap))
            squares.append(QRRoundedSquare(x: x + 2, y: y + 2, side: 3, radius: finderRadii.center))
        }

        for center in alignments {
            let x = q + CGFloat(center.column), y = q + CGFloat(center.row)
            squares.append(QRRoundedSquare(x: x - 2, y: y - 2, side: 5, radius: 0))
            squares.append(QRRoundedSquare(x: x - 1, y: y - 1, side: 3, radius: 0))
            squares.append(QRRoundedSquare(x: x, y: y, side: 1, radius: 0))
        }
        return squares
    }

    /// The styled symbol as one path in module units; fill it even-odd.
    static func path(for matrix: QRModuleMatrix) -> Path {
        var path = Path()
        for square in squares(for: matrix) {
            let rect = CGRect(x: square.x, y: square.y, width: square.side, height: square.side)
            if square.radius > 0 {
                path.addRoundedRect(in: rect, cornerSize: CGSize(width: square.radius, height: square.radius),
                                    style: .circular)
            } else {
                path.addRect(rect)
            }
        }
        return path
    }

    /// Alignment marker centres (row, column) for a symbol of `size` modules,
    /// skipping the three that would overlap the finder markers.
    static func alignmentCenters(size: Int) -> [(row: Int, column: Int)] {
        let version = (size - 17) / 4
        guard version >= 2, version < alignmentPositions.count else { return [] }
        let positions = alignmentPositions[version]
        let last = positions.count - 1
        var centers: [(row: Int, column: Int)] = []
        for (i, row) in positions.enumerated() {
            for (j, column) in positions.enumerated() {
                let overlapsFinder = (i == 0 && j == 0) || (i == 0 && j == last) || (i == last && j == 0)
                if !overlapsFinder { centers.append((row, column)) }
            }
        }
        return centers
    }

    /// ISO/IEC 18004 Annex E, indexed by version (1...40).
    private static let alignmentPositions: [[Int]] = [
        [], [],
        [6, 18], [6, 22], [6, 26], [6, 30], [6, 34],
        [6, 22, 38], [6, 24, 42], [6, 26, 46], [6, 28, 50], [6, 30, 54], [6, 32, 58], [6, 34, 62],
        [6, 26, 46, 66], [6, 26, 48, 70], [6, 26, 50, 74], [6, 30, 54, 78], [6, 30, 56, 82],
        [6, 30, 58, 86], [6, 34, 62, 90],
        [6, 28, 50, 72, 94], [6, 26, 50, 74, 98], [6, 30, 54, 78, 102], [6, 28, 54, 80, 106],
        [6, 32, 58, 84, 110], [6, 30, 58, 86, 114], [6, 34, 62, 90, 118],
        [6, 26, 50, 74, 98, 122], [6, 30, 54, 78, 102, 126], [6, 26, 52, 78, 104, 130],
        [6, 30, 56, 82, 108, 134], [6, 34, 60, 86, 112, 138], [6, 30, 58, 86, 114, 142],
        [6, 34, 62, 90, 118, 146],
        [6, 30, 54, 78, 102, 126, 150], [6, 24, 50, 76, 102, 128, 154], [6, 28, 54, 80, 106, 132, 158],
        [6, 32, 58, 84, 110, 136, 162], [6, 26, 54, 82, 110, 138, 166], [6, 30, 58, 86, 114, 142, 170],
    ]
}

// MARK: - Rendered symbol

/// A styled QR symbol ready to draw: built once per payload (or animated
/// frame) off the main actor, then scaled to whatever size the view lays out.
final class QRSymbol: @unchecked Sendable {
    let matrix: QRModuleMatrix
    /// The styled symbol in module units, `extent` × `extent`.
    let unitPath: Path
    let extent: Int

    init(matrix: QRModuleMatrix) {
        self.matrix = matrix
        self.unitPath = QRCodeStyle.path(for: matrix)
        self.extent = QRCodeStyle.extent(of: matrix)
    }

    convenience init?(encoding string: String) {
        guard let matrix = QRModuleMatrix.encode(string) else { return nil }
        self.init(matrix: matrix)
    }
}

/// Draws a `QRSymbol` black on white, as a vector path so modules stay sharp
/// at every size without allocating a large bitmap per frame.
struct QRSymbolView: View {
    let symbol: QRSymbol

    var body: some View {
        QRSymbolShape(symbol: symbol)
            .fill(Color.black, style: FillStyle(eoFill: true, antialiased: true))
            .aspectRatio(1, contentMode: .fit)
            .background(Color.white)
    }
}

private struct QRSymbolShape: Shape {
    let symbol: QRSymbol

    func path(in rect: CGRect) -> Path {
        let side = min(rect.width, rect.height)
        let scale = side / CGFloat(symbol.extent)
        let transform = CGAffineTransform(translationX: rect.midX - side / 2, y: rect.midY - side / 2)
            .scaledBy(x: scale, y: scale)
        return symbol.unitPath.applying(transform)
    }
}
