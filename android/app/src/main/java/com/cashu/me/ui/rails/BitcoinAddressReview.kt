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
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.cashu.me.rails.FeeTier
import com.cashu.me.ui.components.GhostButton
import com.cashu.me.ui.components.NoticeSeverity
import com.cashu.me.ui.components.PrimaryButton
import com.cashu.me.ui.components.SkeletonValue
import com.cashu.me.ui.components.TextButtonContext
import com.cashu.me.ui.components.noteColor
import com.cashu.me.ui.components.paymentDetailWidth
import com.cashu.me.ui.components.scrollEndDivider
import com.cashu.me.ui.send.PaymentConfirmationAmount
import com.cashu.me.ui.testing.UiTestTags
import com.cashu.me.ui.theme.CashuTheme
import com.cashu.me.ui.theme.quietFade
import com.cashu.me.ui.theme.withMonoDigits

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
    /**
     * Spending without a route row (no Savings): the review's first row names
     * the mint instead. Null where the From row names the source.
     */
    val mint: MintRowModel? = null,
    val note: ReviewNote?,
    val sendEnabled: Boolean,
)

/**
 * The Arrives row and the Speed sheet it opens (§5, §9): when the payment is
 * likely to confirm, the speeds this source can pay at, and what only
 * Savings has (a custom rate, coin control).
 */
internal class SpeedModel(
    /** The selected tier; null for a custom rate or while unknown. */
    val selected: FeeTier?,
    /** The Arrives row's value: "~1 hr", "Custom · 5 sat/vB", "Checking…". */
    val value: String,
    /** [value] as TalkBack says it after "Arrives, ". */
    val spokenValue: String,
    /** The speeds this source can pay at, fastest first. */
    val options: List<SpeedOption>,
    /** Under the Speed sheet's rows. */
    val footnote: String,
    val onSelect: (FeeTier) -> Unit,
    /** Savings: the custom rate that is set ("5 sat/vB"), the Custom link's value. */
    val customRate: String? = null,
    /** Savings: a custom rate is one tap deeper. */
    val onCustom: (() -> Unit)? = null,
    /** Savings: what coin control is set to ("Automatic", "2 coins"). */
    val coins: String? = null,
    val onCoins: (() -> Unit)? = null,
) {
    /** With one speed and nothing to set, the row only names it. */
    val canChange: Boolean get() = options.size > 1 || onCustom != null
}

/** One speed on offer, for the Speed sheet. */
internal data class SpeedOption(
    val tier: FeeTier,
    /**
     * What it costs, from real numbers only: the wallet's rate ("12 sat/vB")
     * or the mint's reserve ("Fee up to 1,554 sat").
     */
    val detail: String? = null,
    val enabled: Boolean = true,
)

/**
 * The Mint row of a wallet without Savings (§8): the mint's name (null while
 * the plan is priced), with a chevron to the mint picker when another mint
 * can pay.
 */
internal class MintRowModel(
    val name: String?,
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
 * height. The hero amount, then four quiet rows (From, Arrives, Network fee,
 * Total), one reserved note line and "Send <amount>". The choices most people
 * never make (speed, a custom rate, coins) are one tap deeper, in the Speed
 * sheet [onSpeed] opens. Every row is one line at a fixed size and always
 * present, so picking another source (or a re-quote) changes only values,
 * which cross-fade in place: nothing reflows and the sheet never resizes.
 */
@Composable
internal fun BitcoinAddressReview(
    model: BitcoinReviewModel,
    context: RailReviewContext,
    onSpeed: () -> Unit = {},
) {
    val formatter = context.formatter
    val scroll = rememberScrollState()
    BoxWithConstraints(modifier = Modifier.fillMaxSize().testTag(BitcoinReviewTags.Root)) {
        val scaffoldHeight = maxHeight
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = CashuTheme.spacing.comfortable),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .scrollEndDivider(scroll, CashuTheme.colors.canvasDivider),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(scroll)
                        .padding(bottom = CashuTheme.spacing.section),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    // One compact hero for every Bitcoin-address review, so the
                    // rows sit above Send on a phone-size screen.
                    Spacer(Modifier.height(scaffoldHeight * BitcoinReviewTopFraction))
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = BitcoinReviewHeroHeight)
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
                            display = context.display,
                            formatter = formatter,
                        )
                    }
                }
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = CashuTheme.spacing.snug),
                ) {
                    val routeRow = context.routeRow
                    val mint = model.mint
                    if (routeRow != null) {
                        // Send's From row; a move's From and To rows.
                        Column(Modifier.testTag(BitcoinReviewTags.Route)) { routeRow() }
                    } else if (mint != null) {
                        // Without Savings there is no route row: the first
                        // row names the mint, as on every other send.
                        BitcoinValueRow(
                            label = MintRowLabel,
                            value = mint.name,
                            tag = BitcoinReviewTags.Source,
                            onClick = mint.onClick,
                            trailingIcon = Icons.AutoMirrored.Outlined.KeyboardArrowRight.takeIf { mint.onClick != null },
                            monospaced = false,
                            onClickLabel = "choose the mint that pays",
                            role = Role.Button,
                            reserveTrailingSlot = true,
                        )
                    }
                    val speed = model.speed
                    // A pending speed says so in words ("Checking…"), so the
                    // row never waits as a skeleton.
                    BitcoinValueRow(
                        label = ArrivesRowLabel,
                        value = speed.value,
                        tag = BitcoinReviewTags.Speed,
                        onClick = onSpeed.takeIf { speed.canChange },
                        trailingIcon = Icons.AutoMirrored.Outlined.KeyboardArrowRight.takeIf { speed.canChange },
                        monospaced = false,
                        contentDescription = "$ArrivesRowLabel, ${speed.spokenValue}",
                        onClickLabel = "change speed",
                        role = Role.Button,
                        reserveTrailingSlot = true,
                    )
                    BitcoinValueRow(
                        label = "Network fee",
                        value = model.networkFee,
                        tag = BitcoinReviewTags.NetworkFee,
                        reserveTrailingSlot = true,
                    )
                    BitcoinValueRow(
                        label = "Total",
                        value = model.total,
                        tag = BitcoinReviewTags.Total,
                        reserveTrailingSlot = true,
                    )
                    NoteLine(model.note)
                }
                }
            }
            val commit = context.commit
            if (commit == null) {
                PrimaryButton(
                    text = "Send ${formatter.formatWalletSats(model.amountSat, context.useBitcoinSymbol)}",
                    onClick = context.onPay,
                    enabled = model.sendEnabled,
                    modifier = Modifier.testTag(UiTestTags.SendPaymentSubmit),
                )
            } else {
                PrimaryButton(
                    text = commit.title,
                    onClick = commit.onClick,
                    enabled = if (commit.retry) !context.requoting else model.sendEnabled,
                    modifier = Modifier
                        .testTag(commit.tag)
                        .semantics { contentDescription = commit.contentDescription },
                )
            }
            Spacer(Modifier.navigationBarsPadding())
        }
    }
}

/**
 * "Speed" (§5, §9): the shared choice sheet with the tiers on offer, fastest
 * first, then what only Savings has (a custom rate, coin control) and one
 * footnote. Picking a tier closes the sheet and re-prices the review; a link
 * closes it and opens its own sheet in its place.
 */
@Composable
internal fun SpeedSheet(speed: SpeedModel, onDismiss: () -> Unit) {
    val links = buildList {
        if (speed.onCustom != null) {
            add(
                PaymentChoiceLink(
                    id = SpeedSheetTags.Custom,
                    title = "Custom",
                    value = speed.customRate,
                    actionLabel = "set your own fee rate",
                ),
            )
        }
        if (speed.onCoins != null) {
            add(
                PaymentChoiceLink(
                    id = SpeedSheetTags.Coins,
                    title = "Coins",
                    value = speed.coins,
                    actionLabel = "choose which coins pay for this",
                ),
            )
        }
    }
    PaymentChoiceSheet(
        title = "Speed",
        rows = speed.options.map { option ->
            val tier = option.tier
            PaymentChoiceRow(
                id = SpeedSheetTags.tier(tier),
                title = tier.title,
                supporting = "Arrives in ${tier.arrivalHint}",
                trailing = option.detail,
                selected = speed.selected == tier,
                enabled = option.enabled,
                contentDescription = listOfNotNull(
                    "${tier.title}, arrives in ${tier.spokenArrivalHint}",
                    option.detail,
                ).joinToString(", "),
            )
        },
        onPick = { id ->
            onDismiss()
            FeeTier.entries.firstOrNull { SpeedSheetTags.tier(it) == id }?.let(speed.onSelect)
        },
        onDismiss = onDismiss,
        links = links,
        onLink = { id ->
            onDismiss()
            when (id) {
                SpeedSheetTags.Custom -> speed.onCustom?.invoke()
                SpeedSheetTags.Coins -> speed.onCoins?.invoke()
            }
        },
        footnote = speed.footnote,
        tag = SpeedSheetTags.List,
    )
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
    /**
     * Keeps the chevron's place when the row has none, so a review's values
     * share one right edge whether or not their row can be tapped.
     */
    reserveTrailingSlot: Boolean = false,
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
                            MaterialTheme.typography.bodyMedium.withMonoDigits()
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
        } else if (reserveTrailingSlot) {
            Spacer(Modifier.size(20.dp))
        }
    }
}

/** The one note line: two lines tall at default scale, expanding cleanly at accessibility font sizes. */
@Composable
private fun NoteLine(note: ReviewNote?) {
    val largeFont = LocalDensity.current.fontScale > 1.3f
    val action = note?.onAction
    val label = note?.actionLabel
    if (largeFont) {
        Column(
            modifier = Modifier
                .paymentDetailWidth()
                .heightIn(min = BitcoinReviewRowHeight)
                .padding(horizontal = CashuTheme.spacing.comfortable)
                .semantics { liveRegion = LiveRegionMode.Polite }
                .testTag(BitcoinReviewTags.Note),
        ) {
            AnimatedContent(
                targetState = note?.text.orEmpty() to note?.severity,
                transitionSpec = { quietFade() },
                label = "bitcoin-review-note",
            ) { (text, severity) ->
                Text(
                    text = text,
                    style = MaterialTheme.typography.bodyMedium,
                    color = severity?.let { noteColor(it) } ?: MaterialTheme.colorScheme.onSurfaceVariant,
                    minLines = 2,
                )
            }
            if (action != null && label != null) {
                GhostButton(text = label, onClick = action, context = TextButtonContext.Compact)
            }
        }
    } else {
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
            if (action != null && label != null) {
                GhostButton(text = label, onClick = action, context = TextButtonContext.Compact)
            }
        }
    }
}

/** Test tags of the shared review's anatomy, for the layout-stability test. */
object BitcoinReviewTags {
    const val Root = "cashu.send.btc-review"
    const val Hero = "cashu.send.btc-review.hero"
    const val Route = "cashu.send.btc-review.route"
    /** The Arrives row, which opens the Speed sheet. */
    const val Speed = "cashu.send.btc-review.speed"
    const val NetworkFee = "cashu.send.btc-review.fee"
    const val Total = "cashu.send.btc-review.total"
    /** The Mint row, in the route row's place while there is no Savings. */
    const val Source = "cashu.send.btc-review.source"
    const val Note = "cashu.send.btc-review.note"
}

/** Test tags of the Speed sheet: its list, one row per tier, and Savings' links. */
object SpeedSheetTags {
    const val List = "cashu.send.speeds"
    const val Custom = "cashu.send.speed.custom"
    const val Coins = "cashu.send.speed.coins"

    fun tier(tier: FeeTier): String = "cashu.send.speed.${tier.name.lowercase()}"
}

/** The hero sits higher and shorter than a Lightning review's so the rows fit above Send. */
internal const val BitcoinReviewTopFraction = 0.05f
internal val BitcoinReviewHeroHeight = 148.dp
internal val BitcoinReviewRowHeight = 48.dp
