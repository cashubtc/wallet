package com.cashu.me.ui.bitcoin

import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import com.cashu.me.Core.Rails.PaymentPrivacy
import com.cashu.me.Core.Rails.PrivacySwitchState
import com.cashu.me.Core.Rails.RailQuoteResult
import com.cashu.me.Core.Rails.RouteNote
import com.cashu.me.Core.Rails.RoutePlan
import com.cashu.me.Core.WalletHaptic
import com.cashu.me.Core.rememberWalletHaptics
import com.cashu.me.ui.components.IconSwap
import com.cashu.me.ui.components.paymentDetailWidth
import com.cashu.me.ui.theme.CashuTheme

/** Which surface the Private row explains itself on. */
enum class PrivatePaymentContext { Send, Receive }

/** The one-line consequence under "Private" (docs/product/onchain-wallet.md §1). */
fun privatePaymentSupportingText(isPrivate: Boolean, context: PrivatePaymentContext): String = when (context) {
    PrivatePaymentContext.Send -> if (isPrivate) {
        "Paid through your mint as ecash"
    } else {
        "Sent on-chain. Visible on the blockchain"
    }
    PrivatePaymentContext.Receive -> if (isPrivate) {
        "Received as ecash at your mint"
    } else {
        "Your own address. Visible on the blockchain"
    }
}

/**
 * The plan's routing note under Review (§7), or null when it has none of its
 * own: [RouteNote.NothingCanPay] is the selected rail's own shortfall, which
 * that rail's review already says, and [RouteNote.OtherSideCannotPay] is said
 * by the disabled switch ([privacySwitchReason]).
 */
fun routeNoteText(plan: RoutePlan, formatSats: (Long) -> String): String? = when (plan.note) {
    RouteNote.KeepPrivateCannotPay -> when (val selected = plan.selected?.result) {
        is RailQuoteResult.Failed -> firstSentence(selected.message) + " Turn off Private to pay on-chain."
        is RailQuoteResult.Unaffordable ->
            "Not enough ecash. Turn off Private to pay on-chain (${formatSats(selected.availableSat)} available)"
        else -> "Not enough ecash. Turn off Private to pay on-chain."
    }
    RouteNote.FellBackToPrivate -> "Not enough on-chain balance, paying through your mint"
    RouteNote.None, RouteNote.OtherSideCannotPay, RouteNote.NothingCanPay -> null
}

/**
 * The failure's first sentence only, so the note keeps to its reserved two
 * lines ("Couldn't reach the mint." without the retry advice).
 */
internal fun firstSentence(text: String): String {
    val trimmed = text.trim()
    val end = trimmed.indexOf(". ")
    return if (end >= 0) trimmed.substring(0, end + 1) else withPeriod(trimmed)
}

/** Why the Private switch is disabled: the other side's failure or shortfall; null while it is usable. */
fun privacySwitchReason(plan: RoutePlan, formatSats: (Long) -> String): String? {
    if (plan.privacySwitch != PrivacySwitchState.Disabled) return null
    val other = plan.decision.otherSide ?: return null
    return when (val result = other.result) {
        is RailQuoteResult.Failed -> result.message
        is RailQuoteResult.Unaffordable -> railShortfallText(other.privacy, formatSats(result.availableSat))
        is RailQuoteResult.Quoted -> null
    }
}

/** A rail's shortfall in the user's words: ecash for the private side, on-chain for the standard one. */
fun railShortfallText(privacy: PaymentPrivacy, available: String): String = when (privacy) {
    PaymentPrivacy.Standard -> onchainShortfallText(available)
    PaymentPrivacy.Private -> "Not enough ecash. $available available"
}

private fun withPeriod(message: String): String {
    val trimmed = message.trim()
    return if (trimmed.isEmpty() || trimmed.last() in ".!?") trimmed else "$trimmed."
}

/**
 * The Private switch: a Material [ListItem] whose whole row is one switch
 * control (a single TalkBack stop announcing "Private, switch, on" and the
 * consequence), with a filled shield when on and an outlined one when off.
 * Shown only when both privacies can handle the payment; hosts hide it
 * otherwise, and disable it (with [supportingText] saying why) when the other
 * side can't pay this amount.
 */
@Composable
fun PrivatePaymentRow(
    isPrivate: Boolean,
    onPrivateChange: (Boolean) -> Unit,
    context: PrivatePaymentContext,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    /** Replaces the consequence line; a disabled switch says why here. */
    supportingText: String? = null,
) {
    val haptics = rememberWalletHaptics()
    val contentAlpha = if (enabled) 1f else 0.38f
    ListItem(
        modifier = modifier
            .paymentDetailWidth()
            .toggleable(
                value = isPrivate,
                enabled = enabled,
                role = Role.Switch,
                onValueChange = { next ->
                    haptics.perform(WalletHaptic.Selection)
                    onPrivateChange(next)
                },
            )
            .testTag(PrivatePaymentRowTestTag),
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        leadingContent = {
            IconSwap(
                icon = if (isPrivate) Icons.Filled.Shield else Icons.Outlined.Shield,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = contentAlpha),
                iconSize = CashuTheme.spacing.section,
            )
        },
        headlineContent = {
            Text(
                text = "Private",
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = contentAlpha),
            )
        },
        supportingContent = {
            Text(
                text = supportingText ?: privatePaymentSupportingText(isPrivate, context),
                // Two lines reserved in every state, so a longer reason (a
                // disabled switch) stays readable and flipping never changes
                // the row's height (§8).
                minLines = 2,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = contentAlpha),
            )
        },
        trailingContent = {
            // The row is the control; a null callback keeps the thumb from
            // becoming a second TalkBack node.
            Switch(checked = isPrivate, onCheckedChange = null, enabled = enabled)
        },
    )
}

const val PrivatePaymentRowTestTag = "cashu.payment.private-switch"
