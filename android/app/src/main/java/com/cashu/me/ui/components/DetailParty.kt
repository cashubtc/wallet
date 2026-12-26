package com.cashu.me.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.cashu.me.ui.theme.CashuTheme

/** The avatar of whoever a review is about. */
internal val DetailPartyAvatarSize = 64.dp

/**
 * Who or which mint a payment is about, at the top of its review: the avatar
 * with the name under it, and anything to mark the name with beside it. One
 * TalkBack stop that reads [spoken]. iOS: `DetailPartyView`.
 */
@Composable
internal fun DetailParty(
    name: String,
    modifier: Modifier = Modifier,
    spoken: String = name,
    badge: (@Composable () -> Unit)? = null,
    avatar: @Composable () -> Unit = { NameMonogram(name = name, size = DetailPartyAvatarSize) },
) {
    Column(
        modifier = modifier.clearAndSetSemantics { contentDescription = spoken },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(CashuTheme.spacing.snug),
    ) {
        avatar()
        Row(
            horizontalArrangement = Arrangement.spacedBy(CashuTheme.spacing.tight),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = withHostBreaks(name),
                modifier = Modifier.weight(1f, fill = false),
                style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            badge?.invoke()
        }
    }
}
