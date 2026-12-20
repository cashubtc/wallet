package com.cashu.me.Views.Components

import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.max

/**
 * The styled QR look (rounded modules, rounded finder markers, square
 * alignment markers) must keep every payload scannable. iOS mirrors these
 * checks in `QRCodeStyleTests`.
 */
class QrSymbolStyleTest {
    private companion object {
        const val WHITE = 0xFFFFFFFF.toInt()
        const val BLACK = 0xFF000000.toInt()
    }

    @Test
    fun emptyPayloadHasNoSymbol() {
        assertNull(QrModuleMatrix.encode(""))
        assertNull(QrSymbol.encode(""))
    }

    @Test
    fun matrixIsTheBareSymbolWithoutQuietZone() {
        val matrix = assertNotNull(QrModuleMatrix.encode("lnbc2500n1deterministicpreviewrequest"))
        assertEquals("Size must be a QR version size, got ${matrix.size}", 0, (matrix.size - 17) % 4)
        assertTrue(matrix.size in 21 until 100)

        // Finder markers in the top-left, top-right and bottom-left corners only.
        for ((row, column) in listOf(0 to 0, 0 to matrix.size - 7, matrix.size - 7 to 0)) {
            assertTrue(matrix[row, column] && matrix[row + 6, column + 6] && matrix[row + 3, column + 3])
            assertFalse(matrix[row + 1, column + 1])
        }
        // The always-dark module beside the bottom-left finder proves the grid
        // was not read back upside down.
        assertTrue(matrix[matrix.size - 8, 8])
    }

    @Test
    fun alignmentCentersMatchEncodedSymbols() {
        val versions = mutableSetOf<Int>()
        for (length in listOf(12, 40, 90, 160, 300, 500, 800, 1200, 1700, 2300)) {
            val matrix = assertNotNull(QrModuleMatrix.encode(payload(length, seed = length.toLong())))
            versions += matrix.version
            for ((row, column) in QrSymbolStyle.alignmentCenters(matrix.size)) {
                for (dr in -2..2) for (dc in -2..2) {
                    val expectedDark = max(abs(dr), abs(dc)) != 1
                    assertEquals(
                        "Alignment marker mismatch, version ${matrix.version}",
                        expectedDark,
                        matrix[row + dr, column + dc],
                    )
                }
            }
        }
        assertTrue("Expected a spread of QR versions, got ${versions.sorted()}", versions.size >= 8)
    }

    @Test
    fun finderAndAlignmentMarkersAreDrawnSeparatelyFromDataModules() {
        val matrix = assertNotNull(QrModuleMatrix.encode(payload(300, seed = 7)))
        val squares = QrSymbolStyle.squares(matrix)
        val alignments = QrSymbolStyle.alignmentCenters(matrix.size)
        val markerSquares = squares.filter { it.side != QrSymbolStyle.MODULE_SIDE }

        assertEquals(3 * 3 + alignments.size * 3, markerSquares.size)
        assertEquals(listOf(2.2f, 2.2f, 2.2f), markerSquares.filter { it.side == 7f }.map { it.radius })
        assertEquals(
            "Alignment markers stay standard squares",
            alignments.size,
            markerSquares.count { it.side == 5f && it.radius == 0f },
        )

        val n = matrix.size
        val q = QrSymbolStyle.QUIET_ZONE
        val dataSquares = squares.filter { it.side == QrSymbolStyle.MODULE_SIDE }
        assertTrue(dataSquares.all { it.radius == QrSymbolStyle.MODULE_CORNER_RADIUS })
        for (square in dataSquares) {
            val row = (square.y - q).toInt()
            val column = (square.x - q).toInt()
            assertFalse((row < 8 && column < 8) || (row < 8 && column >= n - 8) || (row >= n - 8 && column < 8))
            assertFalse(alignments.any { (r, c) -> abs(row - r) <= 2 && abs(column - c) <= 2 })
            assertTrue(matrix[row, column])
        }
    }

    @Test
    fun styledSymbolsDecodeBackToTheirPayload() {
        val payloads = listOf(
            "lightning:satoshi@minibits.cash",
            "lnbc21u1p" + payload(300, seed = 7),
            "ur:bytes/1-9/" + payload(180, seed = 3),
            payload(1500, seed = 11),
        )
        for (content in payloads) {
            val symbol = assertNotNull(QrSymbol.encode(content))
            val decoded = decode(render(symbol))
            assertEquals("Styled QR (version ${symbol.matrix.version}) did not scan back", content, decoded)
        }
    }

    private fun <T> assertNotNull(value: T?): T {
        org.junit.Assert.assertNotNull(value)
        return value!!
    }

    /**
     * Rasterizes the styled symbol black on white with the same even-odd rule
     * as Compose (one sample per pixel centre), plus a few extra light modules
     * standing in for the card padding. Android unit tests have no java.awt.
     */
    private fun render(symbol: QrSymbol, pixelsPerModule: Int = 8): Raster {
        val border = 3
        val side = (symbol.extent + 2 * border) * pixelsPerModule
        // Index squares by the module cells they cover, so each pixel only
        // tests the few squares that can contain it.
        val cells = HashMap<Int, MutableList<QrRoundedSquare>>()
        for (square in symbol.squares) {
            for (cy in square.y.toInt()..(square.y + square.side).toInt()) {
                for (cx in square.x.toInt()..(square.x + square.side).toInt()) {
                    cells.getOrPut(cy * symbol.extent + cx) { mutableListOf() } += square
                }
            }
        }
        val pixels = IntArray(side * side) { WHITE }
        for (py in 0 until side) {
            for (px in 0 until side) {
                val x = (px + 0.5f) / pixelsPerModule - border
                val y = (py + 0.5f) / pixelsPerModule - border
                if (x < 0 || y < 0 || x >= symbol.extent || y >= symbol.extent) continue
                val candidates = cells[y.toInt() * symbol.extent + x.toInt()] ?: continue
                if (candidates.count { it.contains(x, y) } % 2 == 1) pixels[py * side + px] = BLACK
            }
        }
        return Raster(side, pixels)
    }

    private fun QrRoundedSquare.contains(px: Float, py: Float): Boolean {
        if (px < x || py < y || px > x + side || py > y + side) return false
        val cx = px.coerceIn(x + radius, x + side - radius)
        val cy = py.coerceIn(y + radius, y + side - radius)
        val dx = px - cx
        val dy = py - cy
        return dx * dx + dy * dy <= radius * radius
    }

    private class Raster(val side: Int, val pixels: IntArray)

    private fun decode(raster: Raster): String {
        val source = RGBLuminanceSource(raster.side, raster.side, raster.pixels)
        val bitmap = BinaryBitmap(HybridBinarizer(source))
        return QRCodeReader().decode(bitmap, mapOf(DecodeHintType.TRY_HARDER to true)).text
    }

    /** Deterministic bech32-alphabet text, like the data part of an invoice. */
    private fun payload(length: Int, seed: Long): String {
        val alphabet = "qpzry9x8gf2tvdw0s3jn54khce6mua7l"
        val random = java.util.Random(seed)
        return String(CharArray(length) { alphabet[random.nextInt(alphabet.length)] })
    }
}
