package com.cashu.me.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.cashu.me.ui.theme.CashuTheme

private val MinQrSize = 120.dp

internal val LocalCompactPaymentDetails = compositionLocalOf { false }

/**
 * Fits the QR around the actual receipt text, with scrolling for oversized content.
 *
 * @param endsAboveButtons for a page with fixed buttons under it: once the
 *   content runs longer than the room, a hairline marks the bottom edge while
 *   there's more below (`scrollEndDivider`) and the content ends with
 *   `spacing.section` of room, as the charter's scroll-edge rule asks.
 */
@Composable
fun PaymentDetailContent(
    modifier: Modifier = Modifier,
    fitsContent: Boolean = false,
    endsAboveButtons: Boolean = false,
    hero: @Composable (Dp) -> Unit,
    details: @Composable ColumnScope.() -> Unit,
) {
    val scroll = rememberScrollState()
    val edge = if (endsAboveButtons) Modifier.scrollEndDivider(scroll, CashuTheme.colors.canvasDivider) else Modifier
    BoxWithConstraints(modifier = modifier.fillMaxWidth().then(edge)) {
        val compact = !fitsContent && maxHeight < 600.dp
        val viewportWidth = maxWidth
        val viewportHeight = maxHeight
        val gap = CashuTheme.spacing.comfortable
        val endRoomWhenScrolling = CashuTheme.spacing.section
        // The details are measured first, in the same pass, so the QR is sized
        // around them from the first frame rather than one frame late.
        SubcomposeLayout(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(scroll)
                .padding(horizontal = CashuTheme.spacing.comfortable, vertical = CashuTheme.spacing.snug),
        ) { constraints ->
            val loose = constraints.copy(minWidth = 0, minHeight = 0, maxHeight = Constraints.Infinity)
            val detailPlaceables = subcompose(PaymentDetailSlot.Details) {
                CompositionLocalProvider(LocalCompactPaymentDetails provides compact) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(gap),
                        content = details,
                    )
                }
            }.map { it.measure(loose) }
            val detailsHeight = detailPlaceables.sumOf { it.height }
            val fittedQr = if (fitsContent) {
                minOf(280.dp, viewportWidth - 64.dp)
            } else {
                minOf(280.dp, viewportWidth - 64.dp, viewportHeight - detailsHeight.toDp() - 64.dp)
            }
            val qrSize = fittedQr.coerceAtLeast(MinQrSize)
            val heroPlaceables = subcompose(PaymentDetailSlot.Hero) { hero(qrSize) }.map { it.measure(loose) }
            val heroHeight = heroPlaceables.maxOfOrNull { it.height } ?: 0
            // The QR gives way to the details until it reaches its smallest; past
            // that the page scrolls, and then it ends with room above the buttons.
            val endRoom = if (endsAboveButtons && fittedQr < MinQrSize) endRoomWhenScrolling.roundToPx() else 0
            val height = heroHeight + gap.roundToPx() + detailsHeight + endRoom
            layout(constraints.maxWidth, height) {
                heroPlaceables.forEach { it.placeRelative((constraints.maxWidth - it.width) / 2, 0) }
                var y = heroHeight + gap.roundToPx()
                detailPlaceables.forEach {
                    it.placeRelative((constraints.maxWidth - it.width) / 2, y)
                    y += it.height
                }
            }
        }
    }
}

private enum class PaymentDetailSlot { Hero, Details }

/** Copy the complete ID; emphasizing the suffix does not change the scanner payload. */
@Composable
fun QuoteReferenceDetails(quoteId: String, request: String = "") {
    val copyAction = rememberCopyAction()
    Column {
        TextButton(
            onClick = { copyAction.copy(quoteId, "Copied quote ID", label = "Quote ID") },
            modifier = Modifier.semantics { contentDescription = "Quote ID: $quoteId. Copy the full quote ID" },
        ) {
            Column {
                Text("Quote ID", style = MaterialTheme.typography.labelSmall)
                Text(buildAnnotatedString {
                    append(quoteId.dropLast(6))
                    withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(quoteId.takeLast(6)) }
                }, fontFamily = FontFamily.Monospace)
            }
        }
        if (request.isNotEmpty() && request != quoteId) {
            TextButton(onClick = { copyAction.copy(request, "Copied payment request", label = "Payment request") }) {
                Text(request)
            }
        }
    }
}
