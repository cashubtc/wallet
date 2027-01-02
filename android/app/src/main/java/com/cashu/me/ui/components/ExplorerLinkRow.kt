package com.cashu.me.ui.components

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import com.cashu.me.ui.theme.CashuTheme

// Inline link glyph next to the "View in block explorer" label.
private val EXPLORER_GLYPH_SIZE = 18.dp

/**
 * Whole-row tappable external link to a block explorer — shared by the
 * transaction detail and on-chain receive screens. iOS parity:
 * `ReceiveLightningView.explorerLinkRow`.
 */
@Composable
fun ExplorerLinkRow(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    label: String = "View in block explorer",
    style: InspectorRowStyle = InspectorRowStyle.Payment,
) {
    // In a DetailRowGroup it takes the group's type and measures, whatever its style.
    val grouped = LocalInDetailRowGroup.current
    val payment = style == InspectorRowStyle.Payment && !grouped
    Row(
        modifier = (if (payment) modifier.paymentDetailWidth() else modifier.fillMaxWidth())
            .heightIn(min = 48.dp)
            .then(if (grouped) Modifier.clip(DetailRowPressShape) else Modifier)
            .clickable(onClick = onClick)
            .padding(
                horizontal = CashuTheme.spacing.comfortable,
                vertical = if (payment) CashuTheme.spacing.snug else CashuTheme.spacing.default,
            ),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(CashuTheme.spacing.snug),
    ) {
        // iOS `PaymentExplorerLink`: a secondary label with one trailing
        // external-link glyph.
        Text(
            text = label,
            style = if (grouped) MaterialTheme.typography.bodyLarge else MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        Icon(
            imageVector = Icons.AutoMirrored.Outlined.OpenInNew,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(EXPLORER_GLYPH_SIZE),
        )
    }
}

internal fun Context.openInBrowser(url: String) {
    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    startActivity(intent)
}
