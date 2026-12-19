package com.cashu.me.ui.worst

import androidx.compose.runtime.Composable
import androidx.compose.ui.tooling.preview.Preview
import com.android.tools.screenshot.PreviewTest
import com.cashu.me.bitchat.session.BitchatSendState
import com.cashu.me.ui.bitchat.BitchatNearbyActions
import com.cashu.me.ui.bitchat.BitchatNearbyContent
import com.cashu.me.ui.bitchat.BitchatPreviewSurface
import com.cashu.me.ui.bitchat.BitchatReceiveSegmentStack
import com.cashu.me.ui.bitchat.BitchatReceiveVerifyPreview
import com.cashu.me.ui.bitchat.BitchatSamples
import com.cashu.me.ui.bitchat.NearbyPayStep
import com.cashu.me.ui.settings.NearbyPaymentsContent

// Nearby at its worst: a 320dp phone at twice the text size, with many
// receivers, a name that runs the width of the row, an emoji-first name,
// the impersonation caution, the emoji check, and a send nobody confirmed. Each preview has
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
@Preview(name = "nearby-single-long-name-compact-large-text", widthDp = 320, heightDp = 649, fontScale = 2f)
@Composable
fun nearbySingleLongNameWorstScreenshot() = Sheet(BitchatSamples.scanning(BitchatSamples.LongName))

@PreviewTest
@Preview(name = "nearby-single-impersonation-compact-large-text", widthDp = 320, heightDp = 650, fontScale = 2f)
@Composable
fun nearbySingleImpersonationWorstScreenshot() = Sheet(BitchatSamples.scanning(BitchatSamples.Impersonation))

@PreviewTest
@Preview(name = "verify-impersonation-compact-large-text", widthDp = 320, heightDp = 644, fontScale = 2f)
@Composable
fun verifyImpersonationWorstScreenshot() = Sheet(BitchatSamples.verifying(BitchatSamples.Impersonation))

@PreviewTest
@Preview(name = "verify-long-name-compact-large-text", widthDp = 320, heightDp = 651, fontScale = 2f)
@Composable
fun verifyLongNameWorstScreenshot() = Sheet(BitchatSamples.verifying(BitchatSamples.LongName))

@PreviewTest
@Preview(name = "receive-verify-long-name-compact-large-text", widthDp = 320, heightDp = 652, fontScale = 2f)
@Composable
fun receiveVerifyWorstScreenshot() = BitchatPreviewSurface {
    BitchatReceiveVerifyPreview(
        BitchatSamples.ReceiverVerifying.copy(
            senderNickname = "The Extraordinarily Long Named Farmers Market Stall",
            emojiCode = listOf(139, 201, 211, 212),
        ),
    )
}

@PreviewTest
@Preview(name = "pay-emoji-amountless-compact-large-text", widthDp = 320, heightDp = 645, fontScale = 2f)
@Composable
fun payEmojiAmountlessWorstScreenshot() = Sheet(BitchatSamples.paying(BitchatSamples.EmojiName), amount = "21")

@PreviewTest
@Preview(name = "sent-unconfirmed-compact-large-text", widthDp = 320, heightDp = 646, fontScale = 2f)
@Composable
fun sentUnconfirmedWorstScreenshot() = Sheet(BitchatSamples.sent(receipt = false))

@PreviewTest
@Preview(name = "receive-segments-long-names-compact-large-text", widthDp = 320, heightDp = 654, fontScale = 2f)
@Composable
fun receiveSegmentsWorstScreenshot() = BitchatPreviewSurface {
    BitchatReceiveSegmentStack(name = "The Extraordinarily Long Named Stall")
}

@PreviewTest
@Preview(name = "settings-nearby-compact-large-text", widthDp = 320, heightDp = 648, fontScale = 2f)
@Composable
fun settingsNearbyWorstScreenshot() = BitchatPreviewSurface {
    NearbyPaymentsContent(
        name = "The Extraordinarily Long Named Stall",
        fingerprint = "1f3a5c7e…8b0d1f",
        peers = listOf(BitchatSamples.RememberedPeer, BitchatSamples.RenamedPeer),
        onSaveName = {},
        onOpenReceiver = {},
        initiallyShowsDetails = true,
    )
}
