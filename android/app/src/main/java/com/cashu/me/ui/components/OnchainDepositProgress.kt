package com.cashu.me.ui.components

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.cashu.me.format.AmountDisplayContext
import com.cashu.me.format.AmountFormatter
import com.cashu.me.quotes.OnchainDepositStatus
import com.cashu.me.ui.theme.CashuTheme
import com.cashu.me.ui.theme.rememberReducedMotion

private val SpinnerSize = 16.dp
private val SpinnerGap = 8.dp
private val LineGap = 2.dp

/**
 * An on-chain deposit's amount with its progress beneath: a spinner hanging
 * left of one quiet word, and the confirmation count on its own line. The
 * receive sheet draws it in the QR's place and the receipt under its amount
 * (iOS `OnchainDepositProgress` parity; see On-chain receive status in DESIGN.md).
 */
@Composable
fun OnchainDepositProgress(
    status: OnchainDepositStatus,
    requiredConfirmations: Int?,
    modifier: Modifier = Modifier,
    amountLabel: String? = null,
) {
    val fade = if (rememberReducedMotion()) snap<Float>() else tween<Float>(200)
    val quiet = MaterialTheme.typography.bodyLarge
    val ink = MaterialTheme.colorScheme.onSurfaceVariant
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(CashuTheme.spacing.micro),
    ) {
        if (amountLabel != null) {
            AmountText(
                text = amountLabel,
                style = CashuTheme.type.amountConfirm.copy(textAlign = TextAlign.Center),
                color = MaterialTheme.colorScheme.onSurface,
                rollDigits = true,
                maxLines = 1,
            )
        }
        // The two quiet lines sit closer to each other than to the amount
        // (iOS `OnchainDepositProgress` parity: 4 under the amount, 2 between).
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(LineGap),
        ) {
            // The spinner hangs outside the word's box, so both lines share one centre.
            Box(contentAlignment = Alignment.Center) {
                Crossfade(targetState = status.progressLine.orEmpty(), animationSpec = fade, label = "deposit-line") {
                    Text(it, style = quiet, color = ink, textAlign = TextAlign.Center)
                }
                if (status.showsProgress) {
                    CircularProgressIndicator(
                        modifier = Modifier
                            .align(Alignment.CenterStart)
                            .offset(x = -(SpinnerSize + SpinnerGap))
                            .size(SpinnerSize),
                        color = ink,
                        strokeWidth = 2.dp,
                    )
                }
            }
            // Reserved while empty, so the count arriving moves nothing.
            Crossfade(
                targetState = status.confirmationLine(requiredConfirmations).orEmpty(),
                animationSpec = fade,
                label = "deposit-count",
            ) {
                Text(it.ifEmpty { " " }, style = quiet, color = ink, textAlign = TextAlign.Center)
            }
        }
    }
}

/** What a screen reader hears for the block: "10,000 sat, pending, 1 of 3 confirmations". */
fun onchainDepositSpoken(
    status: OnchainDepositStatus,
    requiredConfirmations: Int?,
    display: AmountDisplayContext,
    formatter: AmountFormatter = AmountFormatter(),
): String = listOfNotNull(
    status.seenAmount?.let { formatter.satsParts(it, display.useBitcoinSymbol).spoken },
    status.progressLine?.lowercase(),
    status.confirmationLine(requiredConfirmations),
).joinToString(", ")
