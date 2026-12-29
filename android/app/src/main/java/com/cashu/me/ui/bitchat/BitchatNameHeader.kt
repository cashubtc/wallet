package com.cashu.me.ui.bitchat

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import com.cashu.me.nearby.BitchatCopy
import com.cashu.me.ui.components.GhostButton
import com.cashu.me.ui.components.TextButtonContext

/**
 * The name this phone shows to phones close by, as a lockup: "You appear as"
 * over the [name] in a large title style, with Edit beside it. TalkBack reads
 * the caption and name as one stop, then Edit.
 */
@Composable
internal fun NearbyNameLockup(name: String, onEdit: () -> Unit, modifier: Modifier = Modifier) {
    Row(modifier = modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(
            modifier = Modifier
                .weight(1f)
                .clearAndSetSemantics { contentDescription = "${BitchatCopy.YouAppearAs} $name" },
        ) {
            Text(
                text = BitchatCopy.YouAppearAs,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = name,
                style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        GhostButton(
            text = BitchatCopy.Edit,
            onClick = onEdit,
            context = TextButtonContext.Compact,
            modifier = Modifier.testTag("bitchatEditName"),
        )
    }
}
