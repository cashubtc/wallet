package com.cashu.me.ui.rails

import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.cashu.me.Core.Rails.FeeTier
import com.cashu.me.ui.components.GhostButton
import com.cashu.me.ui.components.NoticeSeverity
import com.cashu.me.ui.components.PrimaryButton
import com.cashu.me.ui.components.SkeletonValue
import com.cashu.me.ui.components.TextButtonContext
import com.cashu.me.ui.components.noteColor
import com.cashu.me.ui.components.paymentDetailWidth
import com.cashu.me.ui.send.PaymentConfirmationAmount
import com.cashu.me.ui.testing.UiTestTags
import com.cashu.me.ui.theme.CashuTheme
import com.cashu.me.ui.theme.quietFade

/**
 * What the shared Bitcoin-address review shows (docs/product/onchain-wallet.md
 * §8): each rail fills the same rows with its own values. A null value is a
 * pending row: a skeleton at the row's final height, never a spinner face.
 */
internal class BitcoinReviewModel(
    val amountSat: Long,
    val speed: SpeedModel,
    val networkFee: String?,
    val total: String?,
    /** The last row: Coins (Savings) or Mint (Spending), same height either way. */
    val source: SourceDetail,
    val note: ReviewNote?,
    val sendEnabled: Boolean,
)

/** The Speed row: Slow / Normal / Fast, the arrival hint, and the rail's extra actions. */
internal class SpeedModel(
    /** The selected tier; null for a custom rate or while unknown. */
    val selected: FeeTier?,
    /** The tiers this rail offers now; the others are disabled. */
    val enabled: Set<FeeTier>,
    val hint: String,
    val onSelect: (FeeTier) -> Unit,
    /** "Custom" one tap deeper (on-chain); null keeps its place, invisible. */
    val customLabel: String = "Custom",
    val onCustom: (() -> Unit)? = null,
    /** "Try again" on failed fee estimates. */
    val onRetry: (() -> Unit)? = null,
)

/**
 * The review's last row (§8): "Coins" with "Automatic" / "N coins" and a
 * chevron to coin control (Savings), or "Mint" with the mint's name and no
 * chevron (Spending; the mint is chosen in the source list).
 */
internal class SourceDetail(
    val label: String,
    val value: String?,
    val onClick: (() -> Unit)? = null,
)

/** The one reserved note line (§8): a routing note, a shortfall, or a failure. */
internal class ReviewNote(
    val text: String,
    val severity: NoticeSeverity,
    val actionLabel: String? = null,
    val onAction: (() -> Unit)? = null,
)

/**
 * Send → Review for a Bitcoin address, both sources (§8): one anatomy at one
 * height. The hero amount, then the From route row, Speed, Network fee,
 * Total and Coins / Mint, one reserved note line and "Send <amount>". Every
 * row is one line at a fixed size and always present, so picking another
 * source (or a re-quote) changes only values, which cross-fade in place:
 * nothing reflows and the sheet never resizes.
 */
@Composable
internal fun BitcoinAddressReview(model: BitcoinReviewModel, context: RailReviewContext) {
    val formatter = context.formatter
    BoxWithConstraints(modifier = Modifier.fillMaxSize().testTag(BitcoinReviewTags.Root)) {
        val scaffoldHeight = maxHeight
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = CashuTheme.spacing.comfortable),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(bottom = CashuTheme.spacing.section),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                // One compact hero for every Bitcoin-address review, so the
                // rows sit above Send on a phone-size screen.
                Spacer(Modifier.height(scaffoldHeight * BitcoinReviewTopFraction))
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(BitcoinReviewHeroHeight)
                        .testTag(BitcoinReviewTags.Hero),
                    contentAlignment = Alignment.Center,
                ) {
                    AnimatedContent(
                        targetState = model.amountSat,
                        transitionSpec = { quietFade() },
                        label = "bitcoin-review-amount",
                    ) { amount ->
                        PaymentConfirmationAmount(
                            amount = amount,
                            unit = "sat",
                            preferredPrimary = context.preferredPrimary,
                            showFiat = context.showFiat,
                            btcPrice = context.btcPrice,
                            currencyCode = context.currencyCode,
                            useBitcoinSymbol = context.useBitcoinSymbol,
                            formatter = formatter,
                        )
                    }
                }
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = CashuTheme.spacing.snug),
                ) {
                    context.routeRow?.let { row ->
                        Box(Modifier.testTag(BitcoinReviewTags.Route)) { row() }
                    }
                    SpeedBlock(model.speed)
                    BitcoinValueRow(label = "Network fee", value = model.networkFee, tag = BitcoinReviewTags.NetworkFee)
                    BitcoinValueRow(label = "Total", value = model.total, tag = BitcoinReviewTags.Total)
                    BitcoinValueRow(
                        label = model.source.label,
                        value = model.source.value,
                        tag = BitcoinReviewTags.Source,
                        onClick = model.source.onClick,
                        trailingIcon = Icons.AutoMirrored.Outlined.KeyboardArrowRight.takeIf { model.source.onClick != null },
                        monospaced = false,
                    )
                    NoteLine(model.note)
                }
            }
            PrimaryButton(
                text = "Send ${formatter.formatWalletSats(model.amountSat, context.useBitcoinSymbol)}",
                onClick = context.onPay,
                enabled = model.sendEnabled,
                modifier = Modifier.testTag(UiTestTags.SendPaymentSubmit),
            )
            Spacer(Modifier.navigationBarsPadding())
        }
    }
}

/** "Speed" with Custom (and Try again) at its end, the segmented tiers, then the arrival hint. */
@Composable
private fun SpeedBlock(speed: SpeedModel) {
    Column(
        modifier = Modifier
            .paymentDetailWidth()
            .padding(horizontal = CashuTheme.spacing.comfortable, vertical = CashuTheme.spacing.snug)
            .testTag(BitcoinReviewTags.Speed),
        verticalArrangement = Arrangement.spacedBy(CashuTheme.spacing.snug),
    ) {
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "Speed",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            speed.onRetry?.let { retry ->
                GhostButton(text = "Try again", onClick = retry, context = TextButtonContext.Compact)
            }
            // Always laid out, so both rails' Speed rows are the same height;
            // a rail without a custom rate leaves it invisible and silent.
            val custom = speed.onCustom
            GhostButton(
                text = speed.customLabel,
                onClick = { custom?.invoke() },
                context = TextButtonContext.Compact,
                enabled = custom != null,
                modifier = if (custom == null) Modifier.alpha(0f).clearAndSetSemantics {} else Modifier,
            )
        }
        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth().testTag(BitcoinReviewTags.SpeedTiers)) {
            val tiers = FeeTier.entries
            tiers.forEachIndexed { index, tier ->
                SegmentedButton(
                    selected = speed.selected == tier,
                    onClick = { speed.onSelect(tier) },
                    shape = SegmentedButtonDefaults.itemShape(index = index, count = tiers.size),
                    enabled = tier in speed.enabled,
                    label = { Text(tier.title, maxLines = 1) },
                )
            }
        }
        AnimatedContent(
            targetState = speed.hint,
            transitionSpec = { quietFade() },
            label = "bitcoin-review-speed-hint",
        ) { hint ->
            Text(
                text = hint,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .fillMaxWidth()
                    .semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
    }
}

/**
 * One label/value row, one line at a fixed height, shared by the Bitcoin
 * review and receive faces (§8): the value cross-fades in place and waits as
 * a skeleton, so both rails' rows sit at the same place.
 */
@Composable
internal fun BitcoinValueRow(
    label: String,
    value: String?,
    tag: String,
    onClick: (() -> Unit)? = null,
    trailingIcon: ImageVector? = null,
    monospaced: Boolean = true,
    enabled: Boolean = true,
    /** Replaces what TalkBack reads for the row (the route row's "Pay from, Savings"). */
    contentDescription: String? = null,
    /** What TalkBack says a double tap does. */
    onClickLabel: String? = null,
    role: Role? = null,
) {
    Row(
        modifier = Modifier
            .paymentDetailWidth()
            .heightIn(min = BitcoinReviewRowHeight)
            .then(
                if (onClick != null) {
                    Modifier.clickable(enabled = enabled, onClickLabel = onClickLabel, role = role, onClick = onClick)
                } else {
                    Modifier
                },
            )
            .padding(horizontal = CashuTheme.spacing.comfortable)
            .semantics(mergeDescendants = true) {
                if (value == null) stateDescription = "Calculating"
                contentDescription?.let { this.contentDescription = it }
            }
            .testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(CashuTheme.spacing.default),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
        )
        Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
            AnimatedContent(
                targetState = value,
                transitionSpec = { quietFade() },
                contentAlignment = Alignment.CenterEnd,
                label = "bitcoin-review-$tag",
            ) { shown ->
                SkeletonValue(loading = shown == null) {
                    Text(
                        text = shown ?: "0,000 sat",
                        style = if (monospaced) {
                            MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum")
                        } else {
                            MaterialTheme.typography.bodyMedium
                        },
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.End,
                    )
                }
            }
        }
        if (trailingIcon != null) {
            Icon(
                imageVector = trailingIcon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

/** The one note line: always two lines tall, empty or not, with an optional action at its end. */
@Composable
private fun NoteLine(note: ReviewNote?) {
    Row(
        modifier = Modifier
            .paymentDetailWidth()
            .heightIn(min = BitcoinReviewRowHeight)
            .padding(horizontal = CashuTheme.spacing.comfortable)
            .semantics { liveRegion = LiveRegionMode.Polite }
            .testTag(BitcoinReviewTags.Note),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AnimatedContent(
            targetState = note?.text.orEmpty() to note?.severity,
            transitionSpec = { quietFade() },
            modifier = Modifier.weight(1f),
            label = "bitcoin-review-note",
        ) { (text, severity) ->
            Text(
                text = text,
                style = MaterialTheme.typography.bodyMedium,
                color = severity?.let { noteColor(it) } ?: MaterialTheme.colorScheme.onSurfaceVariant,
                minLines = 2,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        val action = note?.onAction
        val label = note?.actionLabel
        if (action != null && label != null) {
            GhostButton(text = label, onClick = action, context = TextButtonContext.Compact)
        }
    }
}

/** Test tags of the shared review's anatomy, for the layout-stability test. */
object BitcoinReviewTags {
    const val Root = "cashu.send.btc-review"
    const val Hero = "cashu.send.btc-review.hero"
    const val Route = "cashu.send.btc-review.route"
    const val Speed = "cashu.send.btc-review.speed"
    const val SpeedTiers = "cashu.send.btc-review.speed.tiers"
    const val NetworkFee = "cashu.send.btc-review.fee"
    const val Total = "cashu.send.btc-review.total"
    const val Source = "cashu.send.btc-review.source"
    const val Note = "cashu.send.btc-review.note"
}

/** The hero sits higher and shorter than a Lightning review's so the rows fit above Send. */
internal const val BitcoinReviewTopFraction = 0.05f
internal val BitcoinReviewHeroHeight = 148.dp
internal val BitcoinReviewRowHeight = 48.dp
