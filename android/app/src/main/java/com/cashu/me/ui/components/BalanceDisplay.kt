package com.cashu.me.ui.components

import androidx.compose.ui.platform.LocalDensity

import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow


import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.widthIn
import com.cashu.me.format.AmountDisplayText
import com.cashu.me.format.HomeBalanceCycle
import com.cashu.me.ui.theme.successGrowSpec
import com.cashu.me.ui.theme.AmountScale
import com.cashu.me.ui.theme.CashuTheme
import com.cashu.me.ui.theme.quietSpec
import com.cashu.me.ui.theme.rememberReducedMotion
import com.cashu.me.ui.theme.withMonoDigits

/**
 * Status-line height (bodyLarge, iOS `.body` / delta / empty reserve): one
 * bodyLarge line at the current text size. A fixed 24dp cut the bottom off the
 * fiat line as soon as the text was set larger than the default.
 */
@Composable
fun balanceHeroStatusHeight(): Dp =
    with(LocalDensity.current) { MaterialTheme.typography.bodyLarge.lineHeight.toDp() }

/**
 * The hero column's reserved height: primary line box + micro gap + status.
 *
 * Derived from the resolved type metrics rather than being a constant. It stays
 * fixed for a given text size, so a unit swap or a fiat show/hide still cannot
 * reflow the home canvas — that guarantee is why the reservation exists. But it
 * now grows with the text size, so a large-text user is no longer cropped by a
 * box that was sized for the default.
 */
@Composable
fun balanceHeroHeight(): Dp = amountHeroHeight(AmountScale.Hero) + 4.dp + balanceHeroStatusHeight()

/** What occupies the status line under the hero number. */
private sealed interface BalanceStatusLine {
    /** Transient "+2,500" received beat (takes over the fiat slot). */
    data class Delta(val text: String) : BalanceStatusLine

    /** A wallet lifecycle message that takes precedence over the regular sub-amount. */
    data class Status(val text: String) : BalanceStatusLine

    /** The regular fiat/secondary sub-amount. */
    data class Secondary(val text: String) : BalanceStatusLine

    data object None : BalanceStatusLine
}

/**
 * Large hero balance with optional secondary line.
 * The balance and its fiat line roll the digits that changed (iOS
 * `.numericText`); a sats ↔ fiat swap cross-fades. See [RollingAmountText].
 *
 * Primary and status lines use fixed heights so unit swaps / fiat show-hide never
 * reflow the home canvas (iOS MainWalletView parity).
 *
 * @param receivedDelta transient received-delta beat ("+2,500"): while non-null
 *   it takes over the secondary slot with the sanctioned celebration spring
 *   (scale 0.9 + fade in, fade out), then the fiat line fades back. Same slot,
 *   so the swap never reflows the balance.
 * @param statusMessage wallet lifecycle copy, such as runtime preparation,
 *   shown ahead of the regular secondary amount.
 * @param onPrimaryClick advances the home balance tap cycle. The balance is
 *   tappable whenever this is set, with or without a fiat line, because the
 *   cycle always has private mode to go to.
 * @param primaryClickLabel what that tap does next, for TalkBack.
 * @param hidden private mode: [amount] is already masked, the hero reads
 *   "Balance hidden", and the fiat line stays empty. A delta beat and a
 *   status message still show.
 * @param primaryMaxWidth the widest the amount may run. A longer one shrinks to
 *   fit it (the hero's own auto-size) rather than reaching the screen's edges.
 */
@Composable
fun BalanceDisplay(
    amount: AmountDisplayText,
    modifier: Modifier = Modifier,
    padding: PaddingValues = PaddingValues(),
    receivedDelta: String? = null,
    statusMessage: String? = null,
    onPrimaryClick: (() -> Unit)? = null,
    primaryClickLabel: String? = null,
    hidden: Boolean = false,
    primaryMaxWidth: Dp = Dp.Unspecified,
    /** Spoken after the amount (Home's "Spending N sats, Savings M sats"); never while hidden. */
    accessibilityDetail: String? = null,
) {
    val reduceMotion = rememberReducedMotion()
    val primaryClickModifier = if (onPrimaryClick != null) {
        Modifier
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                // The home balance is an informational lockup, not a button.
                // Keep its direct tap affordance quiet so the bounded Material
                // ripple does not draw a rectangular bar around the numeral.
                indication = null,
                role = Role.Button,
                // The hero's own label already names the amount; repeating it
                // here made TalkBack read the balance twice.
                onClickLabel = primaryClickLabel ?: amount.secondary?.let { "Make $it primary" },
                onClick = onPrimaryClick,
            )
            .sizeIn(minHeight = 48.dp)
    } else {
        Modifier
    }
    Column(
        modifier = modifier
            .padding(padding),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(CashuTheme.spacing.micro),
    ) {
        AmountHero(
            parts = amount.primaryParts,
            scale = AmountScale.Hero,
            modifier = Modifier.widthIn(max = primaryMaxWidth).then(primaryClickModifier),
            rollDigits = true,
            accessibilityPrefix = "Balance",
            accessibilityLabel = if (hidden) {
                HomeBalanceCycle.HiddenLabel
            } else {
                accessibilityDetail?.let { "Balance: ${amount.primaryParts.spoken}. $it" }
            },
        )
        val statusLine: BalanceStatusLine = when {
            receivedDelta != null -> BalanceStatusLine.Delta(receivedDelta)
            statusMessage != null -> BalanceStatusLine.Status(statusMessage)
            !hidden && amount.secondary != null -> BalanceStatusLine.Secondary(amount.secondary)
            else -> BalanceStatusLine.None
        }
        Box(
            modifier = Modifier.height(balanceHeroStatusHeight()),
            contentAlignment = Alignment.Center,
        ) {
            AnimatedContent(
                targetState = statusLine,
                transitionSpec = {
                    if (initialState is BalanceStatusLine.Secondary && targetState is BalanceStatusLine.Secondary) {
                        // Same slot, new value: the line rolls its own digits.
                        return@AnimatedContent (EnterTransition.None togetherWith ExitTransition.None).using(null)
                    }
                    // Celebration spring only when the delta beat lands; everything
                    // else (fiat return, plain show/hide) is a quiet cross-fade.
                    // Reduce-motion collapses the beat to the same cross-fade.
                    val enter = if (targetState is BalanceStatusLine.Delta && !reduceMotion) {
                        fadeIn(quietSpec()) + scaleIn(
                            animationSpec = successGrowSpec(),
                            initialScale = 0.9f,
                        )
                    } else {
                        fadeIn(quietSpec())
                    }
                    // No size transform. The amounts are as wide as the slot and
                    // the empty line is a sliver, so animating between the two
                    // widths dragged the amount sideways and cut it as the
                    // balance was hidden or shown.
                    enter.togetherWith(fadeOut(quietSpec())).using(null)
                },
                contentAlignment = Alignment.Center,
                // Every fiat value shares one slot, so a new value reaches the
                // same rolling text instead of fading in a fresh one.
                contentKey = { line -> if (line is BalanceStatusLine.Secondary) BalanceStatusLine.Secondary::class else line },
                label = "balance-status-line",
            ) { line ->
                when (line) {
                    is BalanceStatusLine.Delta ->
                        // Quiet monochrome beat — no green, no checkmark, no bounce:
                        // the rolling balance above is the primary signal.
                        // One line, shrunk to fit like the fiat value it
                        // stands in for: the slot holds a single line, so a
                        // wrap at a large text size was cut in half.
                        Text(
                            text = AnnotatedString(line.text).withLoweredHiddenDigits(CashuTheme.fonts),
                            style = MaterialTheme.typography.bodyLarge
                                .withMonoDigits()
                                .copy(fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            autoSize = MaterialTheme.typography.bodyLarge.shrinkToFit(),
                            modifier = Modifier.widthIn(max = primaryMaxWidth),
                        )
                    is BalanceStatusLine.Status ->
                        // Same single-line slot: "Preparing wallet…" shrinks
                        // rather than wrapping out of it at a large text size.
                        Text(
                            text = line.text,
                            style = MaterialTheme.typography.bodyLarge.copy(textAlign = TextAlign.Center),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            autoSize = MaterialTheme.typography.bodyLarge.shrinkToFit(),
                            modifier = Modifier.widthIn(max = primaryMaxWidth),
                        )
                    is BalanceStatusLine.Secondary -> {
                        // One line in a fixed slot: a long fiat value (won,
                        // rupiah) shrinks to fit the hero's width instead of
                        // wrapping into a second line the slot would cut.
                        val fiatStyle = MaterialTheme.typography.bodyLarge
                        AmountText(
                            text = line.text,
                            style = fiatStyle.copy(textAlign = TextAlign.Center),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            rollDigits = true,
                            maxLines = 1,
                            autoSize = fiatStyle.shrinkToFit(),
                            modifier = Modifier.widthIn(max = primaryMaxWidth),
                        )
                    }
                    BalanceStatusLine.None ->
                        // Keep the slot — invisible stand-in so height never collapses.
                        Text(
                            text = "\u00A0",
                            style = MaterialTheme.typography.bodyLarge,
                            color = Color.Transparent,
                        )
                }
            }
        }
    }
}
