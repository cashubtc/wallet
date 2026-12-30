package com.cashu.me.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.cashu.me.model.MintInfo
import com.cashu.me.ui.theme.CashuTheme

/** The selected mint's role in the value flow. */
enum class MintSelectorDirection(val label: String) {
    Source("From"),
    Destination("To"),
}

private val ChevronSize = 18.dp
private val MinimumTouchTarget = 48.dp

/**
 * The centered mint context used by Receive, Send and Create Ecash amount entry.
 * [enabled] false keeps the row exactly as laid out but inert, for a request in
 * flight: dropping the chevron or Max instead re-centres the row.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AmountEntryMintSelector(
    direction: MintSelectorDirection,
    mint: MintInfo,
    balanceText: String? = null,
    onPickMint: (() -> Unit)? = null,
    onUseMax: (() -> Unit)? = null,
    enabled: Boolean = true,
    isFindingMax: Boolean = false,
    /**
     * False leaves only the "N available · Max" line: a Bitcoin address names
     * the paying rail on review's From row instead (docs/product/onchain-wallet.md §8).
     */
    showsMint: Boolean = true,
) {
    val description = "${direction.label} ${mint.name}"
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        if (showsMint) Row(
            modifier = Modifier
                .heightIn(min = MinimumTouchTarget)
                .then(
                    if (onPickMint != null) {
                        Modifier.clickable(enabled = enabled, role = Role.Button, onClick = onPickMint)
                    } else {
                        Modifier
                    },
                )
                .semantics(mergeDescendants = true) { }
                .padding(horizontal = CashuTheme.spacing.snug),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(CashuTheme.spacing.micro),
        ) {
            Text(
                text = description,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                modifier = Modifier.weight(1f, fill = false),
            )
            if (onPickMint != null) {
                Icon(
                    Icons.Outlined.KeyboardArrowDown,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(ChevronSize),
                )
            }
        }
        if (balanceText != null) {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(CashuTheme.spacing.default, Alignment.CenterHorizontally),
            ) {
                Box(Modifier.heightIn(min = MinimumTouchTarget), contentAlignment = Alignment.Center) {
                    Text(
                        text = "$balanceText available",
                        style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    )
                }
                if (onUseMax != null) {
                    GhostButton(
                        onClick = onUseMax,
                        context = TextButtonContext.Compact,
                        enabled = enabled && !isFindingMax,
                        modifier = Modifier
                            .defaultMinSize(minWidth = MinimumTouchTarget, minHeight = MinimumTouchTarget)
                            .semantics {
                                contentDescription = "Send maximum"
                                if (isFindingMax) stateDescription = "Checking the network fee"
                            },
                        contentPadding = PaddingValues(horizontal = 0.dp),
                    ) {
                        // The label keeps the button's width while the spinner stands in.
                        Box(contentAlignment = Alignment.Center) {
                            Text("Max",
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.alpha(if (isFindingMax) 0f else 1f))
                            if (isFindingMax) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
