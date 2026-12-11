package com.cashu.me.ui.rails

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import com.cashu.me.Core.Rails.Cashu.CashuMeltDetail
import com.cashu.me.Core.Rails.PaymentPrivacy
import com.cashu.me.Core.Rails.PaymentRailID
import com.cashu.me.Core.Rails.RailQuoteResult
import com.cashu.me.Core.Rails.RouteNote
import com.cashu.me.Core.Rails.RouteOption
import com.cashu.me.Core.Rails.RoutePlan
import com.cashu.me.Core.WalletHaptic
import com.cashu.me.Core.rememberWalletHaptics
import com.cashu.me.Models.MintInfo
import com.cashu.me.ui.components.CashuModalBottomSheet
import com.cashu.me.ui.components.CompactSheetContent
import com.cashu.me.ui.components.FlowSheetTitle
import com.cashu.me.ui.components.rememberSheetDismissAction
import com.cashu.me.ui.theme.CashuTheme

/*
 * Savings and Spending (docs/product/onchain-wallet.md §1): the wallet picks
 * where a payment comes from (or goes to) and names it in one quiet route
 * row; tapping the row opens the source list. "Spending" is ecash at one of
 * the user's mints, "Savings" the user's own on-chain Bitcoin. Internally
 * they are still the private and standard privacies of the rails.
 */

/** Which way the money moves: Send's "Pay from" or Receive's "Receive to". */
enum class RouteDirection {
    Send,
    Receive;

    /** The route row's label. */
    val rowLabel: String get() = if (this == Send) "From" else "To"

    /** The source list's title, and the start of the row's spoken label. */
    val listTitle: String get() = if (this == Send) "Pay from" else "Receive to"

    /**
     * The row's TalkBack action (§1's hint, "Shows where this payment can
     * come from"), worded as the action TalkBack announces after "Double tap to".
     */
    val actionLabel: String
        get() = if (this == Send) "show where this payment can come from" else "show where this payment can go"
}

/** One place money can come from or go to: a mint (Spending) or the own wallet (Savings). */
data class RouteSourceKey(val railId: PaymentRailID, val mintUrl: String? = null) {
    val isSavings: Boolean get() = mintUrl == null && railId != PaymentRailID.Cashu

    companion object {
        val Savings = RouteSourceKey(PaymentRailID.Onchain)
        fun spending(mintUrl: String) = RouteSourceKey(PaymentRailID.Cashu, mintUrl)
    }
}

/** One row of the source list (§1). */
data class RouteSource(
    val key: RouteSourceKey,
    /** "Spending · Testnut" / "Savings": the list row's title and the route row's value. */
    val title: String,
    /** The tradeoff and balance, or the reason the source can't be picked. */
    val supporting: String,
    /** The fee from a real quote ("Up to 1,022 sat", "281 sat"); never an invented number. */
    val fee: String? = null,
    val selected: Boolean = false,
    val enabled: Boolean = true,
)

object RouteSourceCopy {
    const val Savings = "Savings"
    const val Spending = "Spending"

    fun spending(mintName: String?): String = mintName?.takeIf { it.isNotBlank() }?.let { "$Spending · $it" } ?: Spending

    fun sendSpendingSupporting(available: String) = "Through your mint · $available available"
    fun sendSavingsSupporting(available: String) = "Public on the Bitcoin network · $available available"
    const val ReceiveSpendingSupporting = "Arrives at your mint"
    const val ReceiveSavingsSupporting = "Your own address, public on the Bitcoin network"
    fun notEnough(available: String) = "Not enough · $available available"

    /** "Pay from, Spending, Testnut" / "Receive to, Savings". */
    fun spokenRoute(direction: RouteDirection, value: String): String =
        "${direction.listTitle}, ${value.replace(" · ", ", ")}"
}

/** The mints that can pay [destination]'s on-chain melt, Spending's rows on Send. */
fun spendingMintsForSend(mints: List<MintInfo>): List<MintInfo> =
    mints.filter { it.canMelt(com.cashu.me.Models.PaymentMethodKind.Onchain) }

/** The mints that can hand out an on-chain deposit address, Spending's rows on Receive. */
fun spendingMintsForReceive(mints: List<MintInfo>): List<MintInfo> =
    mints.filter { com.cashu.me.Models.PaymentMethodKind.Onchain in it.effectiveMintMethods }

/** The mint the ecash rail's option is priced at, when it is. */
val RouteOption.mintUrl: String?
    get() = (result.detail as? CashuMeltDetail)?.mintUrl

/** The mint the ecash rail's option is priced at, when it is. */
val RouteOption.mint: MintInfo?
    get() = (result.detail as? CashuMeltDetail)?.mint

/**
 * The source list for Send (§1): each mint that can pay on-chain as
 * "Spending · <mint>", then Savings (and any further rail, in registration
 * order). A source the router marked unaffordable or failed stays in the list,
 * disabled, its reason replacing the supporting text. The selected source is
 * the plan's. A mint the router didn't price is judged by its balance only, as
 * the router judges a mint it hasn't asked (§7 step 2), and shows no fee.
 *
 * [available] is a rail's spendable balance (Savings' line).
 */
fun sendRouteSources(
    plan: RoutePlan,
    spendingMints: List<MintInfo>,
    available: (PaymentRailID) -> Long,
    formatSats: (Long) -> String,
): List<RouteSource> {
    val selected = plan.selected
    val amount = plan.request.amountSat ?: 0L
    val sources = mutableListOf<RouteSource>()
    val cashu = plan.candidates.firstOrNull { it.railId == PaymentRailID.Cashu }
    if (cashu != null) {
        val pricedMint = cashu.mintUrl
        val mints = spendingMints.ifEmpty { listOfNotNull(cashu.mint) }
        mints.forEach { mint ->
            val key = RouteSourceKey.spending(mint.url)
            val title = RouteSourceCopy.spending(mint.name)
            val isSelected = selected?.railId == PaymentRailID.Cashu && selected.mintUrl == mint.url
            sources += if (mint.url == pricedMint) {
                optionSource(key, title, cashu, mint.balance, isSelected, formatSats) {
                    RouteSourceCopy.sendSpendingSupporting(it)
                }
            } else {
                val affordable = amount > 0 && amount <= mint.balance
                RouteSource(
                    key = key,
                    title = title,
                    supporting = if (affordable) {
                        RouteSourceCopy.sendSpendingSupporting(formatSats(mint.balance))
                    } else {
                        RouteSourceCopy.notEnough(formatSats(mint.balance))
                    },
                    selected = isSelected,
                    enabled = affordable,
                )
            }
        }
    }
    plan.candidates.filter { it.railId != PaymentRailID.Cashu }.forEach { option ->
        val key = RouteSourceKey(option.railId)
        sources += optionSource(
            key = key,
            title = RouteSourceCopy.Savings,
            option = option,
            balance = available(option.railId),
            selected = selected?.railId == option.railId,
            formatSats = formatSats,
        ) { RouteSourceCopy.sendSavingsSupporting(it) }
    }
    return sources
}

private fun optionSource(
    key: RouteSourceKey,
    title: String,
    option: RouteOption,
    balance: Long,
    selected: Boolean,
    formatSats: (Long) -> String,
    supporting: (String) -> String,
): RouteSource = when (val result = option.result) {
    is RailQuoteResult.Quoted -> RouteSource(
        key = key,
        title = title,
        supporting = supporting(formatSats(balance)),
        // An estimate (the mint not asked yet) has no fee to show.
        fee = result.quote.takeUnless { option.estimated }?.let { quote ->
            if (quote.feeIsUpperBound) "Up to ${formatSats(quote.feeSat)}" else formatSats(quote.feeSat)
        },
        selected = selected,
    )
    is RailQuoteResult.Unaffordable -> RouteSource(
        key = key,
        title = title,
        supporting = RouteSourceCopy.notEnough(formatSats(result.availableSat)),
        selected = selected,
        enabled = false,
    )
    is RailQuoteResult.Failed -> RouteSource(
        key = key,
        title = title,
        supporting = firstSentence(result.message),
        selected = selected,
        enabled = false,
    )
}

/**
 * The source list for Receive (§1): each mint that can hand out an on-chain
 * address, then Savings when it is available. Every row can be picked.
 */
fun receiveRouteSources(
    spendingMints: List<MintInfo>,
    savingsAvailable: Boolean,
    selected: RouteSourceKey?,
): List<RouteSource> = buildList {
    spendingMints.forEach { mint ->
        val key = RouteSourceKey.spending(mint.url)
        add(
            RouteSource(
                key = key,
                title = RouteSourceCopy.spending(mint.name),
                supporting = RouteSourceCopy.ReceiveSpendingSupporting,
                selected = key == selected,
            ),
        )
    }
    if (savingsAvailable) {
        add(
            RouteSource(
                key = RouteSourceKey.Savings,
                title = RouteSourceCopy.Savings,
                supporting = RouteSourceCopy.ReceiveSavingsSupporting,
                selected = selected == RouteSourceKey.Savings,
            ),
        )
    }
}

/** The route row's value for a plan's selection: "Spending · <mint>" or "Savings". */
fun routeValue(option: RouteOption?): String? = when {
    option == null -> null
    option.privacy == PaymentPrivacy.Private -> RouteSourceCopy.spending(option.mint?.name)
    else -> RouteSourceCopy.Savings
}

/**
 * The plan's routing note under Review (§7), or null when it has none of its
 * own: [RouteNote.NothingCanPay] is the selected source's own shortfall,
 * which that source's rows already say, and [RouteNote.OtherSideCannotPay] is
 * said by the disabled row in the source list.
 *
 * [savingsAvailable] is Savings' spendable balance, the "N sat available" of
 * the note that offers it.
 */
fun routeNoteText(plan: RoutePlan, savingsAvailable: Long, formatSats: (Long) -> String): String? = when (plan.note) {
    RouteNote.KeepPrivateCannotPay -> when (val selected = plan.selected?.result) {
        is RailQuoteResult.Failed -> firstSentence(selected.message) + " Pay from Savings instead."
        else -> "Not enough in Spending. Pay from Savings instead (${formatSats(savingsAvailable)} available)."
    }
    RouteNote.FellBackToPrivate -> "Not enough in Savings, paying from Spending."
    RouteNote.None, RouteNote.OtherSideCannotPay, RouteNote.NothingCanPay -> null
}

/** A source's shortfall in the user's words (§7 `nothingCanPay`). */
fun railShortfallText(privacy: PaymentPrivacy, available: String): String = when (privacy) {
    PaymentPrivacy.Private -> "Not enough in Spending. $available available"
    PaymentPrivacy.Standard -> "Not enough in Savings. $available available"
}

/**
 * The failure's first sentence only, so a note keeps to its reserved two
 * lines and a disabled source to its line ("Couldn't reach the mint." without
 * the retry advice).
 */
fun firstSentence(text: String): String {
    val trimmed = text.trim()
    val end = trimmed.indexOf(". ")
    return if (end >= 0) trimmed.substring(0, end + 1) else withPeriod(trimmed)
}

private fun withPeriod(message: String): String {
    val trimmed = message.trim()
    return if (trimmed.isEmpty() || trimmed.last() in ".!?") trimmed else "$trimmed."
}

/**
 * The route row (§1): "From" / "To" with the chosen source, in the same row
 * component as the review's other rows, and a chevron when another source can
 * be picked. One TalkBack stop: "Pay from, Spending, Testnut", with the action
 * "show where this payment can come from". A null [value] waits as a skeleton
 * (the plan is still being made); a null [onClick] is a single source, named
 * but inert.
 */
@Composable
fun RouteRow(
    direction: RouteDirection,
    value: String?,
    onClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    Box(modifier.testTag(RouteSourceTags.Row)) {
        BitcoinValueRow(
            label = direction.rowLabel,
            value = value,
            tag = RouteSourceTags.RowContent,
            onClick = onClick,
            trailingIcon = Icons.AutoMirrored.Outlined.KeyboardArrowRight.takeIf { onClick != null },
            monospaced = false,
            contentDescription = value?.let { RouteSourceCopy.spokenRoute(direction, it) },
            onClickLabel = direction.actionLabel,
            role = Role.Button,
        )
    }
}

/**
 * The source list (§1): a Material bottom sheet of [ListItem]s titled "Pay
 * from" or "Receive to". Each row shows the source, its tradeoff and balance
 * (or why it can't be picked), the fee when a real quote has one, and a check
 * on the selected row. Picking a row closes the sheet, then [onSelect] runs.
 * The rows are the same in every state, so the sheet keeps its height.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SourceListSheet(
    direction: RouteDirection,
    sources: List<RouteSource>,
    onSelect: (RouteSource) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val dismiss = rememberSheetDismissAction(sheetState)
    CashuModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        sheetGesturesEnabled = !dismiss.isDismissing,
        containerColor = CashuTheme.colors.compactSheetContainer,
    ) {
        CompactSheetContent {
            SourceList(
                direction = direction,
                sources = sources,
                onSelect = { source -> dismiss { onSelect(source) } },
                modifier = Modifier.navigationBarsPadding(),
            )
        }
    }
}

/** The sheet's content: its title and one [ListItem] per source. */
@Composable
internal fun SourceList(
    direction: RouteDirection,
    sources: List<RouteSource>,
    onSelect: (RouteSource) -> Unit,
    modifier: Modifier = Modifier,
) {
    val haptics = rememberWalletHaptics()
    Column(modifier = modifier.fillMaxWidth().testTag(RouteSourceTags.List)) {
        FlowSheetTitle(title = direction.listTitle)
        Column(Modifier.fillMaxWidth().selectableGroup()) {
            sources.forEach { source ->
                SourceListItem(
                    source = source,
                    onClick = {
                        haptics.perform(WalletHaptic.Selection)
                        onSelect(source)
                    },
                )
            }
        }
        Spacer(Modifier.height(CashuTheme.spacing.default))
    }
}

@Composable
private fun SourceListItem(source: RouteSource, onClick: () -> Unit) {
    val alpha = if (source.enabled) 1f else 0.38f
    ListItem(
        modifier = Modifier
            .fillMaxWidth()
            .selectable(
                selected = source.selected,
                enabled = source.enabled,
                role = Role.RadioButton,
                onClick = onClick,
            )
            .testTag(RouteSourceTags.source(source.key)),
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        headlineContent = {
            Text(
                text = source.title,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = alpha),
            )
        },
        supportingContent = {
            Text(
                text = source.supporting,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = alpha),
            )
        },
        trailingContent = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(CashuTheme.spacing.snug),
            ) {
                source.fee?.let { fee ->
                    Text(
                        text = fee,
                        style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"),
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = alpha),
                        maxLines = 1,
                    )
                }
                // Reserved on every row, so the fee column lines up and a
                // new selection moves only the check.
                Box(Modifier.size(CashuTheme.spacing.section), contentAlignment = Alignment.Center) {
                    if (source.selected) {
                        Icon(
                            imageVector = Icons.Filled.Check,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(CashuTheme.spacing.section),
                        )
                    }
                }
            }
        },
    )
}

/** Test tags of the route row and the source list. */
object RouteSourceTags {
    const val Row = "cashu.route.row"
    const val RowContent = "cashu.route.row.content"
    const val List = "cashu.route.list"

    fun source(key: RouteSourceKey): String = "cashu.route.source.${key.railId.raw}" + (key.mintUrl?.let { ".$it" } ?: "")
}
