package com.cashu.me.ui.send

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import com.cashu.me.Core.AmountFormatter
import com.cashu.me.Core.AmountParts
import com.cashu.me.Core.displayMintUnitAmount
import com.cashu.me.ui.components.AmountHero
import com.cashu.me.ui.theme.AmountScale
import com.cashu.me.ui.theme.CashuTheme

internal data class PaymentConfirmationAmountPresentation(
    val primary: String,
    val alternate: String?,
    val talkBackDescription: String,
)

internal fun paymentConfirmationAmountPresentation(
    amount: Long,
    unit: String,
    preferredPrimary: String,
    showFiat: Boolean,
    btcPrice: Double?,
    currencyCode: String,
    useBitcoinSymbol: Boolean,
    formatter: AmountFormatter = AmountFormatter(),
): PaymentConfirmationAmountPresentation {
    val display = formatter.displayMintUnitAmount(
        amount = amount,
        unit = unit,
        preferredPrimary = preferredPrimary,
        showFiat = showFiat,
        btcPrice = btcPrice,
        currencyCode = currencyCode,
        useBitcoinSymbol = useBitcoinSymbol,
    )
    val description = buildString {
        append("Payment amount, ")
        append(display.primary)
        display.secondary?.let {
            append(". Alternate value, ")
            append(it)
        }
    }
    return PaymentConfirmationAmountPresentation(
        primary = display.primary,
        alternate = display.secondary,
        talkBackDescription = description,
    )
}

/**
 * Read-only confirmation hero, at the entry hero's size. The persisted primary
 * unit leads while the conversion remains visible as supporting information;
 * the whole pair is one concise TalkBack stop instead of an iOS-style
 * unit-flip control.
 */
@Composable
internal fun PaymentConfirmationAmount(
    amount: Long,
    unit: String,
    preferredPrimary: String,
    showFiat: Boolean,
    btcPrice: Double?,
    currencyCode: String,
    useBitcoinSymbol: Boolean,
    formatter: AmountFormatter,
    modifier: Modifier = Modifier,
) {
    val presentation = paymentConfirmationAmountPresentation(
        amount = amount,
        unit = unit,
        preferredPrimary = preferredPrimary,
        showFiat = showFiat,
        btcPrice = btcPrice,
        currencyCode = currencyCode,
        useBitcoinSymbol = useBitcoinSymbol,
        formatter = formatter,
    )
    PaymentConfirmationAmount(presentation, modifier = modifier)
}

@Composable
internal fun PaymentConfirmationAmount(
    presentation: PaymentConfirmationAmountPresentation,
    modifier: Modifier = Modifier,
    generatedReceipt: Boolean = false,
) {
    Column(
        modifier = modifier.clearAndSetSemantics {
            contentDescription = presentation.talkBackDescription
        },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(CashuTheme.spacing.snug),
    ) {
        if (generatedReceipt) {
            // A generated token's amount sits under its code at the receipt's
            // compact size, as History's receipt and iOS draw it.
            AmountHero(
                parts = AmountParts.parse(presentation.primary),
                scale = AmountScale.Compact,
                animated = false,
            )
        } else {
            // Entry, review and the status face share one hero size (iOS
            // keeps `.amountHero` through review too), so the amount holds
            // its size from the keypad to completion.
            AmountHero(
                parts = AmountParts.parse(presentation.primary),
                scale = AmountScale.Hero,
                animated = false,
            )
        }
        // The conversion is plain secondary text under the amount, in the iOS
        // `.bodyEmphasis` role (17sp semibold) on every face, as History's
        // receipt draws it.
        presentation.alternate?.let { alternate ->
            Text(
                text = alternate,
                style = CashuTheme.type.amountSecondary,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
