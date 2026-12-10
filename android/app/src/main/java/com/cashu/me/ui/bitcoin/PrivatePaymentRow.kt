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
 * The Private switch: a Material [ListItem] whose whole row is one switch
 * control (a single TalkBack stop announcing "Private, switch, on" and the
 * consequence), with a filled shield when on and an outlined one when off.
 * Shown only when both rails can handle the payment; hosts hide it otherwise.
 */
@Composable
fun PrivatePaymentRow(
    isPrivate: Boolean,
    onPrivateChange: (Boolean) -> Unit,
    context: PrivatePaymentContext,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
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
                text = privatePaymentSupportingText(isPrivate, context),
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
