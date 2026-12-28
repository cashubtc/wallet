package com.cashu.me.ui.mints

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import com.cashu.me.ui.components.GhostButton
import com.cashu.me.ui.components.TextButtonContext

/**
 * "Couldn't refresh mint information" with its Retry. Mint detail shows it
 * below its buttons, as every error there is, so the page above holds still
 * when a refresh fails or is retried.
 */
@Composable
internal fun MintRefreshRecovery(
    checking: Boolean,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val configuration = LocalConfiguration.current
    val stacked = configuration.fontScale > 1.3f || configuration.screenWidthDp < 360
    if (stacked) {
        Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            RecoveryText()
            RetryButton(checking, onRetry, Alignment.CenterStart)
        }
    } else {
        Row(
            modifier = modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            RecoveryText(Modifier.weight(1f))
            RetryButton(checking, onRetry, Alignment.CenterEnd)
        }
    }
}

@Composable
private fun RecoveryText(modifier: Modifier = Modifier) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text("Couldn't refresh mint information.", style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text("Showing saved information.", style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun RetryButton(checking: Boolean, onRetry: () -> Unit, labelAlignment: Alignment) {
    GhostButton(
        onClick = onRetry,
        context = TextButtonContext.Compact,
        enabled = !checking,
        contentColor = MaterialTheme.colorScheme.onSurface,
        disabledContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
    ) {
        // Both states share one box as wide as the wider one, so the tap
        // that starts a retry doesn't widen the button and re-wrap the
        // "Couldn't refresh" text beside it. The label keeps to the edge it
        // sat on before: the start when stacked, the end beside the text.
        Box(contentAlignment = labelAlignment) {
            // The reserve holds the spinner's room without running one: an
            // unseen indicator would animate for as long as the row shows.
            Box(Modifier.alpha(0f).clearAndSetSemantics {}) { RetryLabel(checking = true, reserveOnly = true) }
            Box(Modifier.alpha(0f).clearAndSetSemantics {}) { RetryLabel(checking = false) }
            RetryLabel(checking)
        }
    }
}

@Composable
private fun RetryLabel(checking: Boolean, reserveOnly: Boolean = false) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        if (checking && reserveOnly) {
            Spacer(Modifier.size(16.dp))
        } else if (checking) {
            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Text(
            text = if (checking) "Checking…" else "Retry",
            color = if (checking) MaterialTheme.colorScheme.onSurfaceVariant
                else MaterialTheme.colorScheme.onSurface,
        )
    }
}
