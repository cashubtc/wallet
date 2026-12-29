package com.cashu.me.ui.theme

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import com.cashu.me.R

/**
 * Inter, as shipped in the rsms/inter 4.1 GitHub release.
 *
 * Chosen because it is the closest open face to SF Pro, which the iOS app is
 * set in and which Apple does not license for Android. The two apps then share
 * letter shapes, figures and the Bitcoin sign.
 *
 * One variable file rather than static instances per weight, so the
 * OpenType-table sourcing mistake can only be made once: a build without `tnum`
 * would silently stop `withMonoDigits()` working and every amount column would
 * jitter with no error anywhere. `AppFontTest` asserts the features are there.
 *
 * The file varies on `wght` 100-900 and on `opsz` 14-32. Android does not set
 * the optical size from the text size as iOS does for SF Pro, so it is chosen
 * here: [InterText] for reading sizes, [InterDisplay] for 20sp and up.
 */
private fun inter(weight: Int, opticalSize: Float) = Font(
    R.font.inter,
    FontWeight(weight),
    variationSettings = FontVariation.Settings(
        FontVariation.weight(weight),
        FontVariation.Setting("opsz", opticalSize),
    ),
)

private fun interFamily(opticalSize: Float) = FontFamily(
    listOf(400, 500, 600, 700, 800).map { inter(it, opticalSize) },
)

val InterText = interFamily(opticalSize = 16f)

val InterDisplay = interFamily(opticalSize = 32f)

private fun geistMono(weight: Int) = Font(
    R.font.geist_mono,
    FontWeight(weight),
    variationSettings = FontVariation.Settings(FontVariation.weight(weight)),
)

/** Technical strings only: keys, seed words, tokens and invoices. */
val GeistMono = FontFamily(
    geistMono(400), geistMono(500), geistMono(600), geistMono(700),
)

/**
 * The single point of indirection for the app's typefaces.
 *
 * A family token owns more than a name. It also owns the metrics the
 * typographic lockups depend on ([capHeightRatio], [ascentRatio]) and the
 * per-role tracking table ([tracking]) — because optical fit is a property of
 * the face, not of the role. Keeping all three together is what makes swapping
 * a family a one-file change instead of a re-tuning expedition.
 *
 * Resolves to Inter and Geist Mono; see DESIGN-ANDROID.md.
 */
@Immutable
data class CashuFonts(
    /** Reading sizes, below 20sp. */
    val sans: FontFamily,
    /** 20sp and up: the same face at its display optical size. */
    val display: FontFamily,
    val mono: FontFamily,
    /**
     * Cap height as a fraction of the em, measured from the shipped face.
     * Drives the cap-aligned unit in the amount lockup: a unit word sits on
     * the value's cap line, not its baseline, so the two read as one object.
     */
    val capHeightRatio: Float,
    /**
     * Ascent as a fraction of the em, measured from the shipped face.
     *
     * Compose's `BaselineShift` is expressed as a multiple of the *ascent*,
     * not as an absolute offset, so converting a cap-height delta into a shift
     * requires this number. It differs between faces, which is exactly why it
     * belongs to the family token — carrying Roboto's value into another face
     * mis-aligns the lockup silently.
     */
    val ascentRatio: Float,
    /**
     * How far private mode's asterisks drop, as a fraction of the em, for
     * their centre to meet the digits' centre (half the cap height). Faces
     * draw `*` up near the cap line, so unlowered asterisks read as a hidden
     * amount jumping up when they replace the digits. Measured from the
     * shipped face at the weights amounts use.
     */
    val asteriskDropRatio: Float,
    val tracking: CashuTracking,
) {
    companion object {
        /**
         * What the app renders. Ratios are measured from the shipped Inter
         * (unitsPerEm 2048: cap height 1490, ascender 1984) and pinned by
         * `AppFontTest`, because the cap-aligned amount lockup mis-aligns
         * silently if they drift.
         */
        val App = CashuFonts(
            sans = InterText,
            display = InterDisplay,
            mono = GeistMono,
            capHeightRatio = 0.7275f,
            ascentRatio = 0.96875f,
            // The same at every weight and optical size the app uses.
            asteriskDropRatio = 0.159f,
            tracking = CashuTracking.Inter,
        )
    }
}

/**
 * Per-role tracking, in **em**.
 *
 * Em rather than `sp` is deliberate. The five copy-pasted `.tracking(1.2)`
 * overlines on iOS are 0.1em frozen at 12pt: correct at one size and wrong at
 * every other, because a point value cannot scale. Expressing tracking as a
 * fraction of the em and resolving it against the live size fixes that by
 * construction.
 *
 * Values are authored per family: SF Pro tightens itself as it grows, through a
 * table inside the font, and Inter does not. Each value below is the spacing at
 * which Inter sets a line as wide as SF Pro does at the same size and weight,
 * plus the role's own delta from the iOS table (`CashuTracking.sfPro`).
 */
@Immutable
data class CashuTracking(
    val amountHero: Float,
    val amountConfirm: Float,
    val amountCompact: Float,
    val amountRow: Float,
    val amountSecondary: Float,
    val mintSelector: Float,
    val title: Float,
    /** The documented overline value, 0.06em, plus Inter's own fit at 12sp. */
    val overline: Float,
    val buttonLabel: Float,
    val sheetTitle: Float,
    val metadata: Float,
    /** Monospaced faces are already fitted; extra tracking only hurts. */
    val mono: Float,
    // The Material scale, one value per size it is set at.
    val display: Float,
    val headlineLarge: Float,
    val headlineMedium: Float,
    val headlineSmall: Float,
    val titleLarge: Float,
    val titleMedium: Float,
    val body: Float,
    val bodyMedium: Float,
    val bodySmall: Float,
    val label: Float,
    val labelMedium: Float,
    val labelSmall: Float,
) {
    companion object {
        val Inter = CashuTracking(
            amountHero = -0.028f,
            amountConfirm = -0.020f,
            amountCompact = -0.012f,
            amountRow = -0.020f,
            amountSecondary = -0.013f,
            mintSelector = -0.004f,
            title = -0.006f,
            overline = 0.070f,
            buttonLabel = -0.014f,
            sheetTitle = -0.014f,
            metadata = -0.004f,
            mono = 0f,
            display = -0.014f,
            headlineLarge = -0.009f,
            headlineMedium = -0.006f,
            headlineSmall = -0.004f,
            titleLarge = -0.002f,
            titleMedium = -0.017f,
            body = -0.021f,
            bodyMedium = -0.007f,
            bodySmall = 0.003f,
            label = -0.002f,
            labelMedium = 0.008f,
            labelSmall = 0.014f,
        )
    }
}

val LocalCashuFonts = staticCompositionLocalOf { CashuFonts.App }
