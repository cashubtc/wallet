package com.cashu.me.ui.rails

import androidx.compose.foundation.layout.Box
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import com.cashu.me.Core.Rails.Cashu.CashuMeltDetail
import com.cashu.me.Core.Rails.PaymentPrivacy
import com.cashu.me.Core.Rails.PaymentRailID
import com.cashu.me.Core.Rails.RailQuoteResult
import com.cashu.me.Core.Rails.RouteNote
import com.cashu.me.Core.Rails.RouteOption
import com.cashu.me.Core.Rails.RoutePlan
import com.cashu.me.Models.MintInfo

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
    /** What it can spend (or where it arrives), or the reason the source can't be picked. */
    val supporting: String,
    /** The fee from a real quote ("Fee up to 1,022 sat", "Fee 281 sat"); never an invented number. */
    val fee: String? = null,
    val selected: Boolean = false,
    val enabled: Boolean = true,
)

object RouteSourceCopy {
    const val Savings = "Savings"
    const val Spending = "Spending"

    fun spending(mintName: String?): String = mintName?.takeIf { it.isNotBlank() }?.let { "$Spending · $it" } ?: Spending

    /**
     * One line per row: what the source can spend. The trade-off is said
     * once, under the list ([listFootnote]).
     */
    fun sendSupporting(available: String) = "$available available"
    const val ReceiveSpendingSupporting = "Arrives at your mint"
    const val ReceiveSavingsSupporting = "Your own address"
    fun notEnough(available: String) = "Not enough · $available available"

    /** A quote's fee in words: "Fee up to 1,022 sat" (a mint's reserve) or "Fee 281 sat". */
    fun fee(amount: String, isUpperBound: Boolean) = if (isUpperBound) "Fee up to $amount" else "Fee $amount"

    /** The row's one supporting line: "849,719 sat available · fee up to 1,022 sat". */
    fun supportingLine(supporting: String, fee: String?): String =
        if (fee == null) supporting else "$supporting · ${fee.replaceFirstChar { it.lowercase() }}"

    /** The trade-off between the sources, said once under the list. */
    fun listFootnote(direction: RouteDirection): String = if (direction == RouteDirection.Send) {
        "Spending pays through your mint. Savings pays from your own Bitcoin, and its payments are public on the Bitcoin network."
    } else {
        "Spending arrives at your mint. Savings arrives at your own address, which is public on the Bitcoin network."
    }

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
                optionSource(key, title, cashu, mint.balance, isSelected, formatSats)
            } else {
                val affordable = amount > 0 && amount <= mint.balance
                RouteSource(
                    key = key,
                    title = title,
                    supporting = if (affordable) {
                        RouteSourceCopy.sendSupporting(formatSats(mint.balance))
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
        )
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
): RouteSource = when (val result = option.result) {
    is RailQuoteResult.Quoted -> RouteSource(
        key = key,
        title = title,
        supporting = RouteSourceCopy.sendSupporting(formatSats(balance)),
        // An estimate (the mint not asked yet) has no fee to show.
        fee = result.quote.takeUnless { option.estimated }?.let { quote ->
            RouteSourceCopy.fee(formatSats(quote.feeSat), quote.feeIsUpperBound)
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
            // A single source has no chevron but keeps its place.
            reserveTrailingSlot = true,
        )
    }
}

/**
 * The source list (§1): the shared choice sheet (§9) titled "Pay from" or
 * "Receive to". Each row shows the source, what it can spend (or why it
 * can't be picked), the fee when a real quote has one, and a check on the
 * selected row; the trade-off between the sources is said once, in the
 * footnote. Picking a row closes the sheet, then [onSelect] runs. The rows
 * are the same in every state, so the sheet keeps its height.
 */
@Composable
fun SourceListSheet(
    direction: RouteDirection,
    sources: List<RouteSource>,
    onSelect: (RouteSource) -> Unit,
    onDismiss: () -> Unit,
) {
    PaymentChoiceSheet(
        title = direction.listTitle,
        rows = sources.map { source ->
            val supporting = RouteSourceCopy.supportingLine(source.supporting, source.fee)
            PaymentChoiceRow(
                id = RouteSourceTags.source(source.key),
                title = source.title,
                // The fee follows the balance on the supporting line, so a
                // long mint name keeps the title's whole width.
                supporting = supporting,
                selected = source.selected,
                enabled = source.enabled,
                contentDescription = "${source.title.replace(" · ", ", ")}, ${supporting.replace(" · ", ", ")}",
            )
        },
        onPick = { id -> sources.firstOrNull { RouteSourceTags.source(it.key) == id }?.let(onSelect) },
        onDismiss = onDismiss,
        footnote = RouteSourceCopy.listFootnote(direction),
        tag = RouteSourceTags.List,
    )
}

/** Test tags of the route row and the source list. */
object RouteSourceTags {
    const val Row = "cashu.route.row"
    const val RowContent = "cashu.route.row.content"
    const val List = "cashu.route.list"

    fun source(key: RouteSourceKey): String = "cashu.route.source.${key.railId.raw}" + (key.mintUrl?.let { ".$it" } ?: "")
}
