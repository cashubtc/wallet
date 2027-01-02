package com.cashu.me.ui.components

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import com.cashu.me.format.AmountDisplayContext
import com.cashu.me.format.AmountDisplayPrimary
import com.cashu.me.format.AmountEntry
import com.cashu.me.format.AmountFormatter
import com.cashu.me.format.displayEntry
import com.cashu.me.ui.theme.AmountScale
import com.cashu.me.ui.theme.CashuTheme

/**
 * The shared hero number for every live amount-entry screen.
 *
 * Decides only *what* to format. Size, weight, tabular figures, the
 * value/unit lockup and the autoscale floor all belong to [AmountHero], so the
 * number being typed here and the balance on the home screen are the same
 * typographic object rather than two that happen to look similar.
 * See DESIGN-ANDROID.md.
 *
 * The primary line follows the typed text (partial decimals included) while
 * the conversion under it stays a settled amount, matching iOS live entry. An
 * amount in a unit with no price has no conversion, and nothing to flip.
 *
 * @param amount the amount itself, where the typed text can only come close
 *   to it (a Max quoted in sats while fiat is typed)
 * @param scale the rung; screens that share the amount's space with other
 *   content step it down rather than crowd them
 * @param color dims to `onSurfaceVariant` on insufficient balance
 */
@Composable
fun AmountEntryHero(
    entry: AmountEntry,
    modifier: Modifier = Modifier,
    onFlip: (AmountDisplayPrimary) -> Unit = {},
    amount: Long = entry.baseUnits,
    scale: AmountScale = AmountScale.Hero,
    color: Color = MaterialTheme.colorScheme.onSurface,
    accessibilityPrefix: String? = null,
    note: AmountNote? = null,
    holdsNoteLine: Boolean = false,
) {
    val formatter = remember { AmountFormatter() }
    val text = formatter.displayEntry(entry, amount)
    AmountPair(
        text = text,
        onFlip = onFlip,
        // The entry hero's line box is tighter than iOS's.
        // Compensate here so the visible conversion gap matches, without
        // changing the hero's metrics or the smaller receipt amount pairs.
        lineGap = CashuTheme.spacing.default,
        modifier = modifier,
        note = note,
        holdsNoteLine = holdsNoteLine,
    ) {
        // The entry is rewritten in the new unit on a flip, so animate the
        // resulting string directly.
        AmountHero(
            parts = text.primaryParts,
            scale = scale,
            color = color,
            typed = true,
            accessibilityPrefix = accessibilityPrefix,
        )
    }
}

/**
 * The amount a screen is typing, kept in the wallet's current [unit] and
 * [display] as they change: the unit flipping, a mint's own unit picked, a
 * price arriving. See [AmountEntry.reexpressed] for what each does to the text.
 *
 * @param exact the amount itself while the text only comes close to it
 */
@Composable
internal fun rememberAmountEntry(
    unit: String,
    display: AmountDisplayContext,
    exact: Long? = null,
    initial: () -> AmountEntry = { AmountEntry(unit = unit, display = display) },
): MutableState<AmountEntry> {
    val entry = remember { mutableStateOf(initial()) }
    LaunchedEffect(unit, display) {
        entry.value = entry.value.reexpressed(unit, display, amount = exact ?: entry.value.baseUnits)
    }
    return entry
}
