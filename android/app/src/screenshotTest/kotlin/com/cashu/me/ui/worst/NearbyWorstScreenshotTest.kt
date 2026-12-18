package com.cashu.me.ui.worst

import androidx.compose.runtime.Composable
import androidx.compose.ui.tooling.preview.Preview
import com.android.tools.screenshot.PreviewTest
import com.cashu.me.bitchat.session.BitchatReceivePhase
import com.cashu.me.bitchat.session.BitchatSendState
import com.cashu.me.ui.bitchat.BitchatNearbyActions
import com.cashu.me.ui.bitchat.BitchatNearbyContent
import com.cashu.me.ui.bitchat.BitchatPreviewSurface
import com.cashu.me.ui.bitchat.BitchatReceiveIndicatorContent
import com.cashu.me.ui.bitchat.BitchatSamples
import com.cashu.me.ui.bitchat.NearbyPayStep
import com.cashu.me.ui.settings.NearbyPaymentsContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import com.cashu.me.ui.theme.CashuTheme

// Nearby at its worst: a 320dp phone at twice the text size, with many
// receivers, a name that runs the width of the row, an emoji-first name,
// the impersonation caution, and a send nobody confirmed. Each preview has
// its own viewport height so Layoutlib never reuses a cached layer.

@Composable
private fun Sheet(state: BitchatSendState, step: NearbyPayStep? = null, amount: String = "") =
    BitchatPreviewSurface {
        BitchatNearbyContent(
            state = state,
            context = BitchatSamples.Context,
            actions = BitchatNearbyActions(),
            initialPayStep = step,
            initialAmount = amount,
        )
    }

@PreviewTest
@Preview(name = "nearby-many-receivers", widthDp = 412, heightDp = 900)
@Preview(name = "nearby-many-receivers-compact-large-text", widthDp = 320, heightDp = 640, fontScale = 2f)
@Composable
fun nearbyManyReceiversWorstScreenshot() = Sheet(BitchatSamples.scanning(*BitchatSamples.Many.toTypedArray()))

@PreviewTest
@Preview(name = "nearby-long-and-emoji-names", widthDp = 412, heightDp = 901)
@Preview(name = "nearby-long-and-emoji-names-compact-large-text", widthDp = 320, heightDp = 641, fontScale = 2f)
@Composable
fun nearbyLongNamesWorstScreenshot() = Sheet(
    BitchatSamples.scanning(BitchatSamples.LongName, BitchatSamples.EmojiName, BitchatSamples.Impersonation),
)

@PreviewTest
@Preview(name = "nearby-connecting-long-name-compact-large-text", widthDp = 320, heightDp = 642, fontScale = 2f)
@Composable
fun nearbyConnectingWorstScreenshot() = Sheet(
    BitchatSamples.connecting(BitchatSamples.LongName, BitchatSamples.EmojiName),
)

@PreviewTest
@Preview(name = "pay-long-name", widthDp = 412, heightDp = 902)
@Preview(name = "pay-long-name-compact-large-text", widthDp = 320, heightDp = 643, fontScale = 2f)
@Composable
fun payLongNameWorstScreenshot() = Sheet(BitchatSamples.paying(BitchatSamples.LongName))

@PreviewTest
@Preview(name = "pay-impersonation-compact-large-text", widthDp = 320, heightDp = 644, fontScale = 2f)
@Composable
fun payImpersonationWorstScreenshot() = Sheet(BitchatSamples.paying(BitchatSamples.Impersonation))

@PreviewTest
@Preview(name = "pay-emoji-amountless-compact-large-text", widthDp = 320, heightDp = 645, fontScale = 2f)
@Composable
fun payEmojiAmountlessWorstScreenshot() = Sheet(BitchatSamples.paying(BitchatSamples.EmojiName), amount = "21")

@PreviewTest
@Preview(name = "sent-unconfirmed-compact-large-text", widthDp = 320, heightDp = 646, fontScale = 2f)
@Composable
fun sentUnconfirmedWorstScreenshot() = Sheet(BitchatSamples.sent(receipt = false))

@PreviewTest
@Preview(name = "receive-pills-long-names-compact-large-text", widthDp = 320, heightDp = 647, fontScale = 2f)
@Composable
fun receivePillsWorstScreenshot() = BitchatPreviewSurface {
    val base = BitchatSamples.Broadcasting.copy(localNickname = "The Extraordinarily Long Named Stall")
    Column(
        modifier = Modifier.padding(CashuTheme.spacing.comfortable),
        verticalArrangement = Arrangement.spacedBy(CashuTheme.spacing.default),
    ) {
        BitchatReceiveIndicatorContent(state = base)
        BitchatReceiveIndicatorContent(
            state = base.copy(phase = BitchatReceivePhase.Connected, senderNickname = "🌮 Taco Truck Downtown"),
        )
        BitchatReceiveIndicatorContent(state = base.copy(phase = BitchatReceivePhase.BluetoothOff))
    }
}

@PreviewTest
@Preview(name = "settings-nearby-compact-large-text", widthDp = 320, heightDp = 648, fontScale = 2f)
@Composable
fun settingsNearbyWorstScreenshot() = BitchatPreviewSurface {
    NearbyPaymentsContent(
        name = "The Extraordinarily Long Named Stall",
        safetyCode = BitchatSamples.SafetyCode,
        fingerprint = "1f3a5c7e…8b0d1f",
        peers = listOf(BitchatSamples.RememberedPeer, BitchatSamples.RenamedPeer),
        onSaveName = {},
        onOpenReceiver = {},
        initiallyShowsDetails = true,
    )
}
