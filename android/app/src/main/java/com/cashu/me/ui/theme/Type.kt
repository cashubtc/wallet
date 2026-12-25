package com.cashu.me.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp

// ---------------------------------------------------------------------------
// Leading
// ---------------------------------------------------------------------------

/** Prose and UI text. Roomy enough to read a paragraph in. */
const val LeadingText = 1.4f

/** Display numerals. Big type needs proportionally less air, not more. */
const val LeadingHero = 1.1f

/** Single-line labels: buttons, sheet titles, overlines. */
const val LeadingLabel = 1.3f

// ---------------------------------------------------------------------------
// The size primitive
// ---------------------------------------------------------------------------

/**
 * The **only** sanctioned way to change a [TextStyle]'s size.
 *
 * Every bare `copy(fontSize = …)` written in this app orphaned its line
 * height, because `copy` carries the old one forward. The worst case was
 * `displayMedium.copy(fontSize = 64.sp)`, which kept `displayMedium`'s 52sp
 * line box — a 0.81x ratio that vertically crops the glyph. The balance hero
 * managed the same trick at 53sp in the same 52sp box, so the font was
 * literally larger than the line it sat on.
 *
 * Here the line box is a *function* of the size, so the ratio cannot drift.
 * Tracking is em-relative for the same reason: a hardcoded `sp` value is
 * correct at exactly one size and wrong at every other.
 *
 * `TypographyGuardTest` fails the build on any bare `fontSize` override
 * outside this file, so the bug cannot come back.
 *
 * @param leading multiple of [size]; becomes the resulting line box.
 * @param trackingEm tracking as a fraction of the em.
 */
fun TextStyle.atSize(
    size: TextUnit,
    leading: Float = LeadingText,
    trackingEm: Float = 0f,
): TextStyle = copy(
    fontSize = size,
    lineHeight = size * leading,
    letterSpacing = (size.value * trackingEm).sp,
    lineHeightStyle = LineHeightStyle(
        alignment = LineHeightStyle.Alignment.Center,
        trim = LineHeightStyle.Trim.None,
    ),
)

/** Scale an existing role while preserving its leading and tracking. */
fun TextStyle.scaledBy(scale: Float): TextStyle = copy(
    fontSize = fontSize * scale,
    lineHeight = if (lineHeight.isSp) lineHeight * scale else lineHeight,
    letterSpacing = if (letterSpacing.isSp) letterSpacing * scale else letterSpacing,
)

/** Retrack without resizing. Em-relative, so it survives a size change. */
fun TextStyle.tracked(em: Float): TextStyle =
    copy(letterSpacing = (fontSize.value * em).sp)

// ---------------------------------------------------------------------------
// OpenType features
// ---------------------------------------------------------------------------

/**
 * Tabular figures. Every balance, amount and fee chains this, so digits keep a
 * fixed advance and a changing number rolls instead of reflowing — numeric
 * jitter on money reads as broken. See DESIGN.md, The Tabular Figure Rule.
 */
fun TextStyle.withMonoDigits(): TextStyle =
    copy(fontFeatureSettings = listOfNotNull(this.fontFeatureSettings, "tnum").joinToString(", "))

/**
 * Slashed zero, for the monospaced roles — a `0` beside an `O` in a mnemonic
 * word, token id, npub or Lightning address is a transcription error waiting to
 * happen.
 *
 * Reached through **`ss09`, not the standard `zero` feature**: Geist Mono ships
 * no `zero` feature, but does carry a `zero.ss09` alternate that `ss09`
 * substitutes in. For the mono face only: Inter has no `ss09`.
 *
 * A face without the feature ignores it rather than failing, and a slashed zero
 * has the same advance as a plain one — so no measurement can detect it. The
 * guard for this is necessarily a rendered pixel test.
 */
fun TextStyle.withSlashedZero(): TextStyle =
    copy(fontFeatureSettings = listOfNotNull(this.fontFeatureSettings, "ss09").joinToString(", "))

/**
 * Moves a style onto the mono face. The tracking goes with the family: the
 * Material scale's is fitted to Inter and would crowd a monospaced string.
 */
fun TextStyle.inMono(fonts: CashuFonts): TextStyle =
    copy(fontFamily = fonts.mono).tracked(fonts.tracking.mono)

// ---------------------------------------------------------------------------
// The Material scale
// ---------------------------------------------------------------------------

private val M3 = Typography()

private fun TextStyle.on(family: FontFamily, trackingEm: Float): TextStyle =
    copy(fontFamily = family).tracked(trackingEm)

/** The iOS body size. Material's own is 16sp; the line box stays Material's 24sp. */
private val BodySize = 17.sp

/**
 * The Material 3 type scale, written out in full.
 *
 * Every role is listed even where it matches stock. That is deliberate: the
 * scale becomes greppable and diffable, and `TypographyGuardTest` can assert
 * that this differs from stock only in the family, the tracking and the sizes
 * declared here, so a Material upgrade that moves a token underneath us fails
 * loudly instead of quietly reshaping the app.
 *
 * Two things are not Material's. `bodyLarge` and `titleMedium` are the iOS body
 * size, so row titles, values and prose match the other app. And Material's
 * tracking is replaced throughout: it is reading compensation for Roboto, it
 * adds a visible gap between the letters of another face, and it was the
 * largest visible difference between the two apps. See [CashuTracking.Inter].
 *
 * `bodyMedium` stays at 14sp because it stands in for two iOS sizes, 15pt
 * subheadline and 13pt footnote.
 */
fun cashuTypography(fonts: CashuFonts): Typography {
    val sans = fonts.sans
    val display = fonts.display
    val t = fonts.tracking
    return Typography(
        displayLarge = M3.displayLarge.on(display, t.display),
        displayMedium = M3.displayMedium.on(display, t.display),
        displaySmall = M3.displaySmall.on(display, t.display),
        headlineLarge = M3.headlineLarge.on(display, t.headlineLarge),
        headlineMedium = M3.headlineMedium.on(display, t.headlineMedium),
        headlineSmall = M3.headlineSmall.on(display, t.headlineSmall),
        titleLarge = M3.titleLarge.on(display, t.titleLarge),
        titleMedium = M3.titleMedium.copy(fontSize = BodySize).on(sans, t.titleMedium),
        titleSmall = M3.titleSmall.on(sans, t.label),
        bodyLarge = M3.bodyLarge.copy(fontSize = BodySize).on(sans, t.body),
        bodyMedium = M3.bodyMedium.on(sans, t.bodyMedium),
        bodySmall = M3.bodySmall.on(sans, t.bodySmall),
        labelLarge = M3.labelLarge.on(sans, t.label),
        labelMedium = M3.labelMedium.on(sans, t.labelMedium),
        labelSmall = M3.labelSmall.on(sans, t.labelSmall),
    )
}

// ---------------------------------------------------------------------------
// The amount ladder
// ---------------------------------------------------------------------------

/**
 * The four sizes an amount is ever set at. Amounts are typed by *role*, never
 * by point size — six different sizes serving this one role is how the same
 * number ended up rendering in two different typefaces on adjacent screens.
 */
enum class AmountScale { Hero, Confirm, Compact, Row }

/**
 * The unit's size as a fraction of the value's.
 *
 * 0.5 is two rungs of the ladder, and combines with a weight step and a drop to
 * secondary ink for three independent axes of subordination. The unit is a
 * label, not a quantity; at parity it occupies roughly a third of the lockup
 * while carrying none of the information.
 */
const val AmountUnitScale = 0.5f

/** One step down the weight ramp, for the subordinated unit. */
internal fun FontWeight.oneStepDown(): FontWeight = when (this) {
    FontWeight.Bold -> FontWeight.SemiBold
    FontWeight.SemiBold -> FontWeight.Medium
    FontWeight.Medium -> FontWeight.Normal
    else -> FontWeight.Normal
}

/**
 * Derives the unit run's style from the value's, so the relationship holds at
 * every rung of the ladder and through a family swap.
 *
 * Vertical placement is not set here — the unit sits on the value's *cap* line
 * rather than its baseline, which needs font metrics and therefore belongs to
 * the lockup component.
 */
fun TextStyle.asSubordinateUnit(): TextStyle =
    atSize(size = fontSize * AmountUnitScale, leading = LeadingHero)
        .copy(fontWeight = (fontWeight ?: FontWeight.Normal).oneStepDown())

// ---------------------------------------------------------------------------
// App roles
// ---------------------------------------------------------------------------

/**
 * The app-specific roles, layered on the Material scale.
 *
 * Follows the [CashuSpacing] / [CashuIconSizes] pattern: an immutable value
 * provided through a composition local and read as `CashuTheme.type`.
 */
@Immutable
data class CashuTypeRoles(
    // Money.
    val amountHero: TextStyle,
    val amountConfirm: TextStyle,
    val amountCompact: TextStyle,
    val amountRow: TextStyle,
    val amountSecondary: TextStyle,
    val mintSelector: TextStyle,
    // Structure.
    val title: TextStyle,
    val overline: TextStyle,
    val buttonLabel: TextStyle,
    val compactButtonLabel: TextStyle,
    val sheetTitle: TextStyle,
    val numberPadKey: TextStyle,
    val metadata: TextStyle,
    // Technical strings.
    val monoDisplay: TextStyle,
    val monoBody: TextStyle,
    val monoCaption: TextStyle,
) {
    /** Screen text actions share the main button's metrics, with quieter weight. */
    val textButtonLabel: TextStyle
        get() = buttonLabel.copy(fontWeight = FontWeight.Normal)

    fun amount(scale: AmountScale): TextStyle = when (scale) {
        AmountScale.Hero -> amountHero
        AmountScale.Confirm -> amountConfirm
        AmountScale.Compact -> amountCompact
        AmountScale.Row -> amountRow
    }
}

fun cashuTypeRoles(fonts: CashuFonts = CashuFonts.App): CashuTypeRoles {
    val t = fonts.tracking
    val m3 = cashuTypography(fonts)
    return CashuTypeRoles(
        // Match iOS's 64pt hero base so the Home balance and live amount-entry
        // screens carry the same visual weight on both platforms. Long values
        // still share AmountHero's 0.5 autosize floor, so parity does not cost
        // narrow-screen resilience.
        amountHero = m3.displayMedium
            .atSize(64.sp, leading = LeadingHero, trackingEm = t.amountHero)
            .copy(fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
            .withMonoDigits(),

        amountConfirm = m3.displaySmall
            .atSize(48.sp, leading = LeadingHero, trackingEm = t.amountConfirm)
            .copy(fontWeight = FontWeight.SemiBold)
            .withMonoDigits(),

        amountCompact = m3.headlineMedium
            .atSize(36.sp, leading = 1.15f, trackingEm = t.amountCompact)
            .copy(fontWeight = FontWeight.SemiBold)
            .withMonoDigits(),

        // Money in list rows, at the size of the title it sits across from.
        amountRow = m3.bodyLarge
            .atSize(BodySize, leading = 1.42f, trackingEm = t.amountRow)
            .copy(fontWeight = FontWeight.Medium)
            .withMonoDigits(),

        // The onboarding / restore hero heading. Display leading is deliberately
        // tighter than Material's 44sp default: a heading this size needs less
        // air between lines, not more.
        title = m3.displaySmall
            .atSize(34.sp, leading = 1.18f, trackingEm = t.title)
            .copy(fontWeight = FontWeight.ExtraBold),

        // Section headers. Casing belongs to the component, not the style.
        overline = m3.labelMedium
            .atSize(12.sp, leading = LeadingLabel, trackingEm = t.overline)
            .copy(fontWeight = FontWeight.SemiBold),

        compactButtonLabel = m3.titleMedium.atSize(17.sp, leading = LeadingLabel, trackingEm = t.buttonLabel)
            .copy(fontWeight = FontWeight.SemiBold),
        buttonLabel = m3.titleMedium
            .atSize(17.sp, leading = LeadingLabel, trackingEm = t.buttonLabel)
            .copy(fontWeight = FontWeight.SemiBold),

        sheetTitle = m3.titleMedium
            .atSize(17.sp, leading = 1.42f, trackingEm = t.sheetTitle)
            .copy(fontWeight = FontWeight.SemiBold),

        // iOS uses a 17pt semibold supporting amount and a 15pt mint row.
        amountSecondary = m3.bodyLarge
            .atSize(17.sp, leading = LeadingLabel, trackingEm = t.amountSecondary)
            .copy(fontWeight = FontWeight.SemiBold)
            .withMonoDigits(),
        mintSelector = m3.bodyMedium
            .atSize(15.sp, leading = LeadingText, trackingEm = t.mintSelector)
            .copy(fontWeight = FontWeight.SemiBold),

        // Match the iOS title-sized keypad without changing the font family.
        numberPadKey = m3.headlineSmall
            .atSize(28.sp, leading = LeadingLabel)
            .withMonoDigits(),

        // Timestamps and secondary row text, at the iOS footnote size. One step
        // up from the 12sp floor: metadata is already demoted by secondary ink,
        // and 12sp on top of that is a double demotion that pushes it under the
        // legibility line.
        metadata = m3.bodyMedium.atSize(13.sp, leading = LeadingText, trackingEm = t.metadata),

        // The value a QR/receipt sheet displays under its code — the technical
        // string as the sheet's second focal point, not a caption-sized
        // footnote (iOS `monoDisplay` parity).
        monoDisplay = m3.bodyLarge
            .inMono(fonts)
            .withSlashedZero(),

        monoBody = m3.bodyMedium
            .inMono(fonts)
            .withSlashedZero(),

        monoCaption = m3.bodySmall
            .inMono(fonts)
            .withSlashedZero(),
    )
}

val LocalCashuTypeRoles = staticCompositionLocalOf { cashuTypeRoles() }
