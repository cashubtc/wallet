package com.cashu.me.ui.bitchat

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.cashu.me.bitchat.session.NearbyPaymentRequest
import com.cashu.me.bitchat.store.PeerTrustState
import com.cashu.me.ui.components.InlineAvatarSize
import com.cashu.me.ui.components.NameMonogram
import com.cashu.me.ui.send.ToRow
import com.cashu.me.ui.send.toRowRecipientStyle
import com.cashu.me.ui.theme.CashuTheme

/** The trust glyph sits beside a name at the size of its cap height. */
internal val TrustGlyphSize = 16.dp

/**
 * Trust beside a receiver's name, without colour: a small check in secondary
 * ink for a remembered key, the caution glyph for a phone that borrows a
 * saved receiver's name, and nothing for a new one. TalkBack hears the
 * words from [BitchatPresentation.trustWords] on the row instead.
 */
@Composable
internal fun BitchatTrustGlyph(trust: PeerTrustState, modifier: Modifier = Modifier) {
    when (BitchatPresentation.trustMark(trust)) {
        BitchatTrustMark.Remembered -> Icon(
            imageVector = Icons.Rounded.Check,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = modifier.size(TrustGlyphSize),
        )
        BitchatTrustMark.Caution -> Icon(
            imageVector = Icons.Rounded.Warning,
            contentDescription = null,
            tint = CashuTheme.colors.onPendingContainer,
            modifier = modifier.size(TrustGlyphSize),
        )
        BitchatTrustMark.New -> Unit
    }
}

/**
 * The pay faces' pinned chrome: Send's To row with the receiver's monogram,
 * name and trust glyph. A receiver that was not remembered was checked with
 * the emojis (and remembered) before this row ever shows.
 */
@Composable
internal fun NearbyRecipient(offer: NearbyPaymentRequest, modifier: Modifier = Modifier) {
    val trust = offer.trustState
    Column(modifier = modifier.fillMaxWidth()) {
        ToRow(
            accessibilityDescription = BitchatCopy.recipient(offer.displayName, BitchatPresentation.trustWords(trust)),
            modifier = Modifier.testTag("bitchatRecipient"),
        ) {
            NameMonogram(name = offer.displayName, size = InlineAvatarSize)
            Spacer(Modifier.width(CashuTheme.spacing.snug))
            Text(
                text = offer.displayName,
                style = toRowRecipientStyle(),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            BitchatTrustGlyph(trust, Modifier.padding(start = CashuTheme.spacing.micro))
        }
    }
}

/**
 * A caution in words, in caution ink (never red). It carries no glyph of its
 * own: the caution glyph already sits beside the name it is about.
 */
@Composable
internal fun CautionLine(text: String, modifier: Modifier = Modifier, maxLines: Int = Int.MAX_VALUE) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = CashuTheme.colors.cautionText,
        maxLines = maxLines,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier,
    )
}
