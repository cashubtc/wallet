package com.cashu.me.Views.Components

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import com.google.zxing.common.BitMatrix
import com.google.zxing.qrcode.decoder.Version
import kotlin.math.abs
import kotlin.math.min

/** The dark/light modules of one QR symbol, without its quiet zone. */
internal class QrModuleMatrix private constructor(
    /** Modules per side: 21 for version 1, up to 177 for version 40. */
    val size: Int,
    private val dark: BooleanArray,
) {
    val version: Int get() = (size - 17) / 4

    operator fun get(row: Int, column: Int): Boolean =
        row in 0 until size && column in 0 until size && dark[row * size + column]

    companion object {
        /**
         * Reads the symbol out of ZXing's matrix. The bounding box of the dark
         * modules is the symbol itself (finder patterns sit in three corners),
         * so the result never depends on the margin the writer adds.
         */
        fun from(bitMatrix: BitMatrix): QrModuleMatrix? {
            val (left, top, width, height) = bitMatrix.enclosingRectangle ?: return null
            if (width != height || width < 21 || (width - 17) % 4 != 0) return null
            val dark = BooleanArray(width * width) { i -> bitMatrix[left + i % width, top + i / width] }
            return QrModuleMatrix(width, dark)
        }

        fun encode(content: String): QrModuleMatrix? =
            if (content.isEmpty()) null else from(qrBitMatrix(content))
    }
}

/**
 * One filled rounded square of the styled symbol, in module units with the
 * quiet zone included (the symbol's top-left module starts at [QrSymbolStyle.QUIET_ZONE]).
 */
internal data class QrRoundedSquare(val x: Float, val y: Float, val side: Float, val radius: Float)

/**
 * The app's QR look: rounded-square modules and rounded finder markers on
 * white, with the alignment markers kept as standard squares. iOS draws the
 * same geometry in `QRCodeStyle.swift`; see docs/product/DESIGN.md → QR codes.
 *
 * The squares are filled together with the even-odd rule: a finder marker is
 * three nested squares (filled ring, light gap, filled centre), and so is an
 * alignment marker.
 */
internal object QrSymbolStyle {
    /** Light modules around the symbol, inside the white card's own padding. */
    const val QUIET_ZONE = 1
    /** A data module is a rounded square inset by this much on every side... */
    const val MODULE_INSET = 0.07f
    /** ...with this corner radius, in module units. */
    const val MODULE_CORNER_RADIUS = 0.29f
    const val MODULE_SIDE = 1f - 2f * MODULE_INSET
    /** Finder marker radii: outer 7×7 ring, its 5×5 light gap, and 3×3 centre. */
    const val FINDER_OUTER_RADIUS = 2.2f
    const val FINDER_GAP_RADIUS = 1.3f
    const val FINDER_CENTER_RADIUS = 0.9f

    /** Side of the drawn square in module units, quiet zone included. */
    fun extent(matrix: QrModuleMatrix): Int = matrix.size + 2 * QUIET_ZONE

    fun squares(matrix: QrModuleMatrix): List<QrRoundedSquare> {
        val n = matrix.size
        val q = QUIET_ZONE.toFloat()
        val alignments = alignmentCenters(n)
        fun inFinder(row: Int, column: Int) =
            (row < 8 && column < 8) || (row < 8 && column >= n - 8) || (row >= n - 8 && column < 8)
        fun inAlignment(row: Int, column: Int) =
            alignments.any { (r, c) -> abs(row - r) <= 2 && abs(column - c) <= 2 }

        val squares = ArrayList<QrRoundedSquare>(n * n / 2)
        for (row in 0 until n) {
            for (column in 0 until n) {
                if (!matrix[row, column] || inFinder(row, column) || inAlignment(row, column)) continue
                squares += QrRoundedSquare(
                    x = q + column + MODULE_INSET,
                    y = q + row + MODULE_INSET,
                    side = MODULE_SIDE,
                    radius = MODULE_CORNER_RADIUS,
                )
            }
        }
        for ((row, column) in listOf(0 to 0, 0 to n - 7, n - 7 to 0)) {
            val x = q + column
            val y = q + row
            squares += QrRoundedSquare(x, y, 7f, FINDER_OUTER_RADIUS)
            squares += QrRoundedSquare(x + 1, y + 1, 5f, FINDER_GAP_RADIUS)
            squares += QrRoundedSquare(x + 2, y + 2, 3f, FINDER_CENTER_RADIUS)
        }
        for ((row, column) in alignments) {
            val x = q + column
            val y = q + row
            squares += QrRoundedSquare(x - 2, y - 2, 5f, 0f)
            squares += QrRoundedSquare(x - 1, y - 1, 3f, 0f)
            squares += QrRoundedSquare(x, y, 1f, 0f)
        }
        return squares
    }

    /**
     * Alignment marker centres (row, column) for a symbol of [size] modules,
     * skipping the three that would overlap the finder markers.
     */
    fun alignmentCenters(size: Int): List<Pair<Int, Int>> {
        val version = (size - 17) / 4
        if (version < 2 || version > 40) return emptyList()
        val positions = Version.getVersionForNumber(version).alignmentPatternCenters
        val last = positions.lastIndex
        return buildList {
            for (i in positions.indices) {
                for (j in positions.indices) {
                    val overlapsFinder = (i == 0 && j == 0) || (i == 0 && j == last) || (i == last && j == 0)
                    if (!overlapsFinder) add(positions[i] to positions[j])
                }
            }
        }
    }
}

/**
 * A styled QR symbol ready to draw: built once per payload (or animated frame)
 * off the main thread, then scaled to whatever size the layout gives it.
 */
internal class QrSymbol(val matrix: QrModuleMatrix) {
    val squares: List<QrRoundedSquare> = QrSymbolStyle.squares(matrix)
    val extent: Int = QrSymbolStyle.extent(matrix)

    companion object {
        fun encode(content: String): QrSymbol? = QrModuleMatrix.encode(content)?.let(::QrSymbol)
    }
}

/**
 * Draws a [QrSymbol] black on white as a vector path, so modules stay sharp at
 * every size without allocating a bitmap per animated frame.
 */
@Composable
internal fun QrSymbolImage(symbol: QrSymbol, modifier: Modifier = Modifier) {
    Spacer(
        modifier = modifier
            .fillMaxWidth()
            .aspectRatio(1f)
            .semantics {
                contentDescription = "QR code"
                role = Role.Image
            }
            .drawWithCache {
                val side = min(size.width, size.height)
                val scale = side / symbol.extent
                val origin = Offset((size.width - side) / 2f, (size.height - side) / 2f)
                val path = Path().apply {
                    fillType = PathFillType.EvenOdd
                    for (square in symbol.squares) {
                        val left = origin.x + square.x * scale
                        val top = origin.y + square.y * scale
                        val length = square.side * scale
                        addRoundRect(
                            RoundRect(
                                left = left,
                                top = top,
                                right = left + length,
                                bottom = top + length,
                                cornerRadius = CornerRadius(square.radius * scale),
                            ),
                        )
                    }
                }
                onDrawBehind {
                    drawRect(Color.White, topLeft = origin, size = Size(side, side))
                    drawPath(path, Color.Black)
                }
            },
    )
}
