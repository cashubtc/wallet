package com.cashu.me.ui.components

import androidx.compose.ui.text.style.TextOverflow

import androidx.compose.foundation.layout.Box

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import com.cashu.me.Core.AmountDisplayText
import com.cashu.me.Core.AmountFormatter
import com.cashu.me.Core.displayMintUnitAmount
import com.cashu.me.Core.Protocols.CurrencyAmount
import com.cashu.me.Core.Protocols.CurrencyRegistry
import com.cashu.me.Models.CashuRequest
import com.cashu.me.ui.theme.CashuTheme
import com.cashu.me.ui.theme.withMonoDigits

/**
 * Trailing amount for a request row, in the request's own unit: cumulative
 * received when payments landed, the fixed target while waiting, nothing for
 * a waiting any-amount request.
 */
fun requestRowAmount(
    request: CashuRequest,
    formatter: AmountFormatter,
    useBitcoinSymbol: Boolean,
): String? {
    val amount = when {
        request.totalReceived > 0L -> request.totalReceived
        request.amount != null && request.amount > 0L -> request.amount
        else -> return null
    }
    return if (CurrencyRegistry.isSatoshiUnit(request.unit)) {
        formatter.formatWalletSats(amount, useBitcoinSymbol)
    } else {
        CurrencyAmount(amount, CurrencyRegistry.currencyForMintUnit(request.unit)).formatted()
    }
}

fun requestRowDisplay(
    request: CashuRequest,
    formatter: AmountFormatter,
    preferredPrimary: String,
    showFiat: Boolean,
    btcPrice: Double?,
    currencyCode: String,
    useBitcoinSymbol: Boolean,
): AmountDisplayText? {
    val amount = when {
        request.totalReceived > 0L -> request.totalReceived
        request.amount != null && request.amount > 0L -> request.amount
        else -> return null
    }
    return formatter.displayMintUnitAmount(
        amount = amount,
        unit = request.unit,
        preferredPrimary = preferredPrimary,
        showFiat = showFiat,
        btcPrice = btcPrice,
        currencyCode = currencyCode,
        useBitcoinSymbol = useBitcoinSymbol,
    )
}

/**
 * Cashu Request timeline row, paired with [TransactionRow] in History. A
 * request is structurally an incoming-ecash event in waiting, so the
 * leading icon is the same muted down-arrow. Amount states mirror iOS
 * CashuRequestAmountColumn: fixed+waiting → bare muted amount; received →
 * "+amount" in primary; any-amount+waiting → no trailing element (caller passes
 * null primaryAmountText).
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun CashuRequestRow(
    request: CashuRequest,
    timestamp: String,
    primaryAmountText: String?,
    secondaryAmountText: String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onLongClick: (() -> Unit)? = null,
    amountHidden: Boolean = false,
) {
    val received = request.receivedPayments.isNotEmpty()
    // Private mode: the amount reads "Amount hidden" and the fading-out
    // digits never reach TalkBack.
    val amountSemantics = if (amountHidden && primaryAmountText != null) {
        Modifier.clearAndSetSemantics { contentDescription = AmountFormatter.HiddenAmountLabel }
    } else {
        Modifier
    }
    // The same parts and layout as a transaction row, so the amount and the
    // time are never cut short and the title gives way first.
    LedgerRowLayout(
        modifier = modifier
            .fillMaxWidth()
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongClick,
                onLongClickLabel = if (onLongClick != null) {
                    "Remove request from history"
                } else {
                    null
                },
            )
            .padding(horizontal = LedgerRowHorizontalPadding, vertical = LedgerRowVerticalPadding),
        icon = { DirectionIcon(incoming = true) },
        title = {
            Text(
                text = request.displayTitle,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = if (LocalDensity.current.fontScale >= LedgerLargeTextScale) 2 else 1,
                overflow = TextOverflow.Ellipsis,
            )
        },
        subtitle = {
            Text(
                text = timestamp,
                style = CashuTheme.type.metadata,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        },
        amount = {
            if (primaryAmountText != null) Box(amountSemantics) {
                AmountText(
                    text = when {
                        amountHidden -> AmountFormatter.HiddenDigits
                        received -> "+$primaryAmountText"
                        else -> primaryAmountText
                    },
                    style = MaterialTheme.typography.bodyLarge
                        .copy(fontWeight = FontWeight.Medium)
                        .withMonoDigits(),
                    color = if (received) {
                        // Match TransactionRow / iOS CashuRequestAmountColumn's plain
                        // .green — onReceivedContainer is the pale text-on-tinted-fill
                        // role and reads as washed-out mint on the bare canvas here.
                        CashuTheme.colors.received
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    animated = false,
                    rollDigits = true,
                    maxLines = 1,
                )
            }
        },
        secondaryAmount = {
            // The primary amount already says "Amount hidden"; the row merges
            // its children, so a second label here would be read twice.
            val secondarySemantics = if (amountHidden) Modifier.clearAndSetSemantics {} else Modifier
            if (secondaryAmountText != null) Box(secondarySemantics) {
                AmountText(
                    // Keeps the line's height while the fiat value fades out.
                    text = if (amountHidden) "\u00A0" else secondaryAmountText,
                    style = MaterialTheme.typography.bodyMedium
                        .copy(fontWeight = FontWeight.Normal)
                        .withMonoDigits(),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    animated = false,
                    maxLines = 1,
                )
            }
        },
    )
}
