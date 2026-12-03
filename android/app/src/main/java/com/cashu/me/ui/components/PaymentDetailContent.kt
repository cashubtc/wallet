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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.cashu.me.ui.theme.CashuTheme

internal val LocalCompactPaymentDetails = compositionLocalOf { false }

/**
 * Fits the QR around the actual receipt text, with scrolling for oversized content.
 */
@Composable
fun PaymentDetailContent(
    modifier: Modifier = Modifier,
    fitsContent: Boolean = false,
    hero: @Composable (Dp) -> Unit,
    details: @Composable ColumnScope.() -> Unit,
) {
    var detailsHeight by remember { mutableIntStateOf(0) }
    val density = LocalDensity.current
    BoxWithConstraints(modifier = modifier.fillMaxWidth()) {
        val compact = !fitsContent && maxHeight < 600.dp
        val qrSize = if (fitsContent) minOf(280.dp, maxWidth - 64.dp) else minOf(280.dp, maxWidth - 64.dp,
            maxHeight - with(density) { detailsHeight.toDp() } - 64.dp).coerceAtLeast(120.dp)
        Column(
            modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(horizontal = CashuTheme.spacing.comfortable, vertical = CashuTheme.spacing.snug),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(CashuTheme.spacing.comfortable),
        ) {
            hero(qrSize)
            CompositionLocalProvider(LocalCompactPaymentDetails provides compact) {
                Column(
                    modifier = Modifier.fillMaxWidth().onSizeChanged { size ->
                        detailsHeight = size.height
                    },
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(CashuTheme.spacing.comfortable),
                    content = details,
                )
            }
        }
    }
}

/** Copy the complete ID; emphasizing the suffix does not change the scanner payload. */
@Composable
fun QuoteReferenceDetails(quoteId: String, request: String = "") {
    val clipboard = LocalClipboardManager.current
    val toast = LocalConfirmationToastController.current
    fun copy(value: String, message: String) {
        clipboard.setText(AnnotatedString(value))
        toast?.show(message)
    }
    Column {
        TextButton(
            onClick = { copy(quoteId, "Copied quote ID") },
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
            TextButton(onClick = { copy(request, "Copied payment request") }) { Text(request) }
        }
    }
}
