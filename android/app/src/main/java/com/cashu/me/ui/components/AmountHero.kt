package com.cashu.me.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.BaselineShift
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.em
import com.cashu.me.Core.AmountFormatter
import com.cashu.me.Core.AmountParts
import com.cashu.me.ui.theme.AmountScale
import com.cashu.me.ui.theme.AmountUnitScale
import com.cashu.me.ui.theme.BitcoinSymbol
import com.cashu.me.ui.theme.CashuTheme
import com.cashu.me.ui.theme.asSubordinateUnit
import com.cashu.me.ui.theme.oneStepDown

/**
 * The gap between the numerals and a unit word, as a fraction of the value's
 * size.
 *
 * Carried by `letterSpacing` on a near-zero-size carrier rather than by a space
 * character, so the gap is an exact measurement instead of whatever advance the
 * face happens to give a space — which differs between families and would
 * silently retune itself on a font swap.
 */
private const val UnitGapEm = 0.15f

/**
 * A currency *symbol* is not a unit *word* and does not want the same handling.
 * `sat` is a label and recedes; the `$` in `$18.42` is part of reading the
 * number, and a greyed, half-size `$` reads as a rendering defect. So a symbol
 * keeps full ink and weight, drops only slightly in size, and tucks tight.
 */
private const val SymbolScale = 0.85f

/**
 * The one hero numeral.
 *
 * Owns the value/unit lockup, tabular figures, the line box and the autoscale
 * floor, so that no caller can get any of them individually wrong — which is
 * how the same amount ended up rendering at six different sizes in two
 * different typefaces before this existed.
 *
 * **One `Text`, two styled runs, deliberately.** An outer `Row` of two `Text`s
 * would let [TextAutoSize] shrink the value and the unit independently, so the
 * size relationship between them would drift exactly when it matters most — on
 * the long amounts that trigger scaling. Runs inside one string scale together.
 *
 * The reserved height is derived from the resolved line box rather than being a
 * constant: stable within a text size, so a unit swap or a fiat show/hide can
 * never reflow the home canvas, but growing with the text size, so large-text
 * users are not cropped. That pair of properties is the whole reason the old
 * fixed `62.dp` had to go.
 *
 * [rollDigits] rolls the digits that changed instead of cross-fading the whole
 * lockup, for an amount that takes a new value while it is on screen (iOS
 * `.numericText`). [typed] is for an amount on a keypad, whose digits each keep
 * their place (iOS `isEntry`).
 */
@Composable
fun AmountHero(
    parts: AmountParts,
    scale: AmountScale,
    modifier: Modifier = Modifier,
    color: Color = LocalContentColor.current,
    animated: Boolean = true,
    rollDigits: Boolean = false,
    typed: Boolean = false,
    accessibilityPrefix: String? = null,
    /** Replaces the spoken amount outright, e.g. "Balance hidden" in private mode. */
    accessibilityLabel: String? = null,
) {
    val style = CashuTheme.type.amount(scale)
    Box(
        modifier = modifier.fillMaxWidth().height(amountHeroHeight(scale)),
        contentAlignment = Alignment.Center,
    ) {
        AmountText(
            text = parts.value,
            annotated = lockup(parts, style),
            // AmountText fills the bounded hero while auto-sizing; the text
            // itself must therefore center within that width, not merely have
            // its composable centered by this Box.
            style = style.copy(textAlign = TextAlign.Center),
            color = color,
            animated = animated,
            rollDigits = rollDigits,
            typed = typed,
            maxLines = 1,
            autoSize = TextAutoSize.StepBased(
                // The floor is the default text size's floor: at large text a
                // long amount may shrink back to what everyone else sees, so
                // it is never cut short.
                minFontSize = style.fontSize * AmountHeroMinScale / LocalDensity.current.fontScale.coerceAtLeast(1f),
                maxFontSize = style.fontSize,
            ),
            semanticsLabel = accessibilityLabel
                ?: accessibilityPrefix?.let { "$it: ${parts.spoken}" }
                ?: parts.spoken,
        )
    }
}

/** One autoscale floor for every hero, rather than the 0.4/0.5/0.7 spread. */
const val AmountHeroMinScale = 0.5f

/**
 * Auto-size for a one-line amount that must never be cut short: it runs at
 * [this] style's size and shrinks to the hero's floor when the line is too
 * narrow (Home's fiat line under a long won or rupiah balance).
 */
internal fun TextStyle.shrinkToFit(): TextAutoSize = TextAutoSize.StepBased(
    minFontSize = fontSize * AmountHeroMinScale,
    maxFontSize = fontSize,
)

/** The height an [AmountHero] occupies, for parents that must pre-reserve it. */
@Composable
fun amountHeroHeight(scale: AmountScale): Dp =
    with(LocalDensity.current) { CashuTheme.type.amount(scale).lineHeight.toDp() }

/**
 * Composes the value and its unit into a single styled string.
 *
 * A unit word is demoted on three independent axes — size, weight and ink — so
 * the digits are unmistakably the subject. At parity the unit occupies roughly a
 * third of the lockup while carrying none of the information.
 */
@Composable
private fun lockup(parts: AmountParts, style: TextStyle): AnnotatedString {
    val unitStyle = style.asSubordinateUnit()
    val secondary = MaterialTheme.colorScheme.onSurfaceVariant

    // Center the unit beside the digits. Compose applies this shift against
    // the parent font's ascent. Relative units also follow the numeral when
    // auto-sizing reduces a long amount.
    val fonts = CashuTheme.fonts
    val unitRise = (1f - AmountUnitScale) * fonts.capHeightRatio / 2f
    val wordSpan = SpanStyle(
        fontSize = AmountUnitScale.em,
        fontWeight = unitStyle.fontWeight,
        color = secondary,
        baselineShift = BaselineShift(unitRise / fonts.ascentRatio),
    )
    val gapSpan = SpanStyle(
        fontSize = 1.sp,
        letterSpacing = (style.fontSize.value * UnitGapEm).sp,
    )
    // Sized relative to the line, not in fixed sp: when auto-size shrinks a
    // long amount the symbol shrinks with its digits. In sp it stayed full
    // size, set the line's height, and the shrunken digits were clipped.
    val symbolSpan = SpanStyle(fontSize = SymbolScale.em)
    val bitcoinSymbolSpan = SpanStyle(
        fontSize = 1.em,
        fontFamily = BitcoinSymbol,
        fontWeight = style.fontWeight,
    )

    return buildAnnotatedString {
        when (val affix = parts.affix) {
            // A hidden balance steps down one weight. Geist's asterisk carries
            // about 15% more ink than SF's at the same weight, so at the hero's
            // semibold it reads heavier than the iOS mask; at medium it sits
            // within 4% of it.
            is AmountParts.Affix.None -> if (parts.value == AmountFormatter.HiddenDigits) {
                withStyle(SpanStyle(fontWeight = (style.fontWeight ?: FontWeight.Normal).oneStepDown())) {
                    append(parts.value)
                }
            } else {
                append(parts.value)
            }
            is AmountParts.Affix.Prefix -> {
                withStyle(if (affix.symbol == "₿") bitcoinSymbolSpan else symbolSpan) {
                    append(affix.symbol)
                }
                append(parts.value)
            }
            is AmountParts.Affix.Suffix -> {
                append(parts.value)
                withStyle(gapSpan) { append(" ") }
                withStyle(wordSpan) { append(affix.word) }
            }
        }
    }
}
