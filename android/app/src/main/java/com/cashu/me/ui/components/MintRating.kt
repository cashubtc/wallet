package com.cashu.me.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.cashu.me.Core.DiscoveredMint
import com.cashu.me.Core.MintRating
import com.cashu.me.Core.shortenMintUrl
import com.cashu.me.ui.theme.CashuTheme

/** "★ 4.8 (31)" — takes its style and colour from the caller. */
@Composable
fun MintRatingLabel(rating: MintRating, style: TextStyle, modifier: Modifier = Modifier) {
    val average = String.format(LocalLocale.current.platformLocale, "%.1f", rating.average)
    val reviews = if (rating.count == 1) "review" else "reviews"
    Row(
        modifier = modifier.clearAndSetSemantics {
            contentDescription = "Rated $average out of 5 from ${rating.count} $reviews"
        },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Icon(Icons.Filled.Star, contentDescription = null, modifier = Modifier.size(12.dp))
        Text(text = average, style = style)
        Text(
            text = "(${rating.count})",
            style = style,
            color = LocalContentColor.current.copy(alpha = 0.6f),
        )
    }
}

/** The line under a listed mint's name: its rating, when it has one, and host. */
@Composable
fun DiscoveredMintSubtitle(mint: DiscoveredMint, style: TextStyle, modifier: Modifier = Modifier) {
    CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurfaceVariant) {
        Row(
            modifier = modifier,
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            mint.rating?.let { rating ->
                MintRatingLabel(rating = rating, style = style)
                Text(
                    text = "·",
                    style = style,
                    color = LocalContentColor.current.copy(alpha = 0.6f),
                    modifier = Modifier.clearAndSetSemantics {},
                )
            }
            Text(
                text = shortenMintUrl(mint.url),
                style = style,
                maxLines = 1,
                overflow = TextOverflow.MiddleEllipsis,
            )
        }
    }
}

/** Shown when the auditor's last swap through the mint failed. */
@Composable
fun MintAuditFailingLabel(style: TextStyle, modifier: Modifier = Modifier) {
    val color = CashuTheme.colors.onPendingContainer
    Row(
        modifier = modifier.semantics(mergeDescendants = true) {},
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Icon(Icons.Filled.Warning, contentDescription = null, tint = color, modifier = Modifier.size(12.dp))
        Text(text = "Failing audits", style = style, color = color)
    }
}
