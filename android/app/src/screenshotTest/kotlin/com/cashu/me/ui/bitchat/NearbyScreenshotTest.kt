package com.cashu.me.ui.bitchat

import android.content.res.Configuration
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.tooling.preview.Preview
import com.android.tools.screenshot.PreviewTest
import com.cashu.me.bitchat.session.BitchatReceivePhase
import com.cashu.me.bitchat.session.BitchatSendPhase
import com.cashu.me.bitchat.session.BitchatSendState
import com.cashu.me.bitchat.session.NearbyCheckStop
import com.cashu.me.ui.settings.NearbyPaymentsContent
import com.cashu.me.ui.settings.NearbyReceiverContent
import com.cashu.me.ui.theme.CashuTheme

// Nearby (pay a phone close by): every face of the payer's sheet, the emoji
// check on both phones, the receiver's segment and overlay, and Settings ›
// Nearby payments, drawn from the
// fictional samples in BitchatSamples. Each preview has its own viewport
// height so Layoutlib never reuses a cached layer between them.

@Composable
private fun Sheet(
    state: BitchatSendState,
    dark: Boolean = false,
    step: NearbyPayStep? = null,
    amount: String = "",
    submitting: Boolean = false,
    context: BitchatPayContext = BitchatSamples.Context,
    reducedMotion: Boolean = false,
    matched: Boolean = false,
) = BitchatPreviewSurface(dark, reducedMotion) {
    BitchatNearbyContent(
        state = state,
        context = context,
        actions = BitchatNearbyActions(),
        submitting = submitting,
        initialPayStep = step,
        initialAmount = amount,
        initiallyMatched = matched,
    )
}

// The list

@PreviewTest
@Preview(name = "nearby-empty", widthDp = 412, heightDp = 800)
@Composable
fun nearbyEmptyScreenshot() = Sheet(BitchatSamples.scanning())

@PreviewTest
@Preview(name = "nearby-list", widthDp = 412, heightDp = 801)
@Composable
fun nearbyListScreenshot() = Sheet(
    BitchatSamples.scanning(
        BitchatSamples.Remembered,
        BitchatSamples.New,
        BitchatSamples.Impersonation,
        BitchatSamples.Amountless,
    ),
)

@PreviewTest
@Preview(name = "nearby-list-dark", widthDp = 412, heightDp = 802, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
fun nearbyListDarkScreenshot() = Sheet(
    BitchatSamples.scanning(BitchatSamples.Remembered, BitchatSamples.New, BitchatSamples.Impersonation),
    dark = true,
)

@PreviewTest
@Preview(name = "nearby-single", widthDp = 412, heightDp = 824)
@Composable
fun nearbySingleScreenshot() = Sheet(BitchatSamples.scanning(BitchatSamples.Remembered))

@PreviewTest
@Preview(name = "nearby-single-new-dark", widthDp = 412, heightDp = 825, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
fun nearbySingleNewDarkScreenshot() = Sheet(BitchatSamples.scanning(BitchatSamples.New), dark = true)

@PreviewTest
@Preview(name = "nearby-single-connecting", widthDp = 412, heightDp = 826)
@Composable
fun nearbySingleConnectingScreenshot() = Sheet(BitchatSamples.connecting(BitchatSamples.Amountless))

@PreviewTest
@Preview(name = "nearby-connecting", widthDp = 412, heightDp = 803)
@Composable
fun nearbyConnectingScreenshot() = Sheet(
    BitchatSamples.connecting(BitchatSamples.New, BitchatSamples.Remembered, BitchatSamples.Amountless),
)

// Setup: the compact sheet's first face, on the compact sheet's ground.

@Composable
private fun SetupSheet(state: BitchatSendState, dark: Boolean = false, permissionDenied: Boolean = false) =
    BitchatPreviewSurface(dark) {
        Surface(color = CashuTheme.colors.compactSheetContainer) {
            BitchatNearbyContent(
                state = state,
                context = BitchatSamples.Context,
                actions = BitchatNearbyActions(),
                permissionDenied = permissionDenied,
            )
        }
    }

@PreviewTest
@Preview(name = "setup-permission", widthDp = 412, heightDp = 520)
@Composable
fun setupPermissionScreenshot() = SetupSheet(
    BitchatSendState(phase = BitchatSendPhase.PermissionRequired, localNickname = BitchatSamples.LocalName),
)

@PreviewTest
@Preview(name = "setup-permission-denied-dark", widthDp = 412, heightDp = 521, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
fun setupPermissionDeniedDarkScreenshot() = SetupSheet(
    BitchatSendState(phase = BitchatSendPhase.PermissionRequired, localNickname = BitchatSamples.LocalName),
    dark = true,
    permissionDenied = true,
)

@PreviewTest
@Preview(name = "setup-bluetooth-off-dark", widthDp = 412, heightDp = 522, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
fun setupBluetoothOffDarkScreenshot() = SetupSheet(
    BitchatSendState(phase = BitchatSendPhase.BluetoothOff, localNickname = BitchatSamples.LocalName),
    dark = true,
)

// The emoji check

@PreviewTest
@Preview(name = "verify-payer", widthDp = 412, heightDp = 827)
@Composable
fun verifyPayerScreenshot() = Sheet(BitchatSamples.verifying(BitchatSamples.New))

@PreviewTest
@Preview(name = "verify-payer-dark", widthDp = 412, heightDp = 828, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
fun verifyPayerDarkScreenshot() = Sheet(BitchatSamples.verifying(BitchatSamples.New), dark = true)

@PreviewTest
@Preview(name = "verify-payer-reduced-motion", widthDp = 412, heightDp = 829)
@Composable
fun verifyPayerReducedMotionScreenshot() = Sheet(BitchatSamples.verifying(BitchatSamples.New), reducedMotion = true)

@PreviewTest
@Preview(name = "verify-payer-impersonation", widthDp = 412, heightDp = 830)
@Composable
fun verifyPayerImpersonationScreenshot() = Sheet(BitchatSamples.verifying(BitchatSamples.Impersonation))

@PreviewTest
@Preview(name = "verify-payer-matched", widthDp = 412, heightDp = 831)
@Composable
fun verifyPayerMatchedScreenshot() = Sheet(BitchatSamples.verifying(BitchatSamples.New), matched = true)

@PreviewTest
@Preview(name = "receive-verify", widthDp = 412, heightDp = 832)
@Composable
fun receiveVerifyScreenshot() = BitchatPreviewSurface { BitchatReceiveVerifyPreview() }

@PreviewTest
@Preview(name = "receive-verify-dark", widthDp = 412, heightDp = 833, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
fun receiveVerifyDarkScreenshot() = BitchatPreviewSurface(dark = true) { BitchatReceiveVerifyPreview() }

@PreviewTest
@Preview(name = "receive-verify-no-name-reduced-motion", widthDp = 412, heightDp = 834)
@Composable
fun receiveVerifyReducedMotionScreenshot() = BitchatPreviewSurface(reducedMotion = true) {
    BitchatReceiveVerifyPreview(BitchatSamples.ReceiverVerifying.copy(senderNickname = null))
}

@PreviewTest
@Preview(name = "receive-verify-matched", widthDp = 412, heightDp = 835)
@Composable
fun receiveVerifyMatchedScreenshot() = BitchatPreviewSurface { BitchatReceiveVerifyPreview(matched = true) }

// Paying (always after a check, or to a remembered receiver)

@PreviewTest
@Preview(name = "pay-just-matched", widthDp = 412, heightDp = 804)
@Composable
fun payJustMatchedScreenshot() = Sheet(BitchatSamples.paying(BitchatSamples.New))

@PreviewTest
@Preview(name = "pay-remembered", widthDp = 412, heightDp = 805)
@Composable
fun payRememberedScreenshot() = Sheet(BitchatSamples.paying(BitchatSamples.Remembered))

@PreviewTest
@Preview(name = "pay-remembered-dark", widthDp = 412, heightDp = 806, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
fun payRememberedDarkScreenshot() = Sheet(BitchatSamples.paying(BitchatSamples.Remembered), dark = true)

@PreviewTest
@Preview(name = "pay-amountless-keypad", widthDp = 412, heightDp = 809)
@Composable
fun payAmountlessKeypadScreenshot() = Sheet(BitchatSamples.paying(BitchatSamples.Amountless), amount = "500")

@PreviewTest
@Preview(name = "pay-amountless-confirm", widthDp = 412, heightDp = 810)
@Composable
fun payAmountlessConfirmScreenshot() = Sheet(
    BitchatSamples.paying(BitchatSamples.Amountless),
    step = NearbyPayStep.Confirm,
    amount = "500",
)

@PreviewTest
@Preview(name = "pay-not-enough-balance", widthDp = 412, heightDp = 811)
@Composable
fun payNotEnoughScreenshot() = Sheet(
    BitchatSamples.paying(BitchatSamples.Remembered),
    context = BitchatSamples.Context.copy(mints = BitchatSamples.Mints.map { it.copy(balance = 1_000) }),
)

@PreviewTest
@Preview(name = "pay-unsupported-unit", widthDp = 412, heightDp = 812)
@Composable
fun payUnsupportedUnitScreenshot() = Sheet(BitchatSamples.paying(BitchatSamples.Euro))

@PreviewTest
@Preview(name = "pay-no-accepted-mint", widthDp = 412, heightDp = 813)
@Composable
fun payNoAcceptedMintScreenshot() = Sheet(BitchatSamples.paying(BitchatSamples.ForeignMint))

// Status

@PreviewTest
@Preview(name = "status-processing", widthDp = 412, heightDp = 814)
@Composable
fun statusProcessingScreenshot() = Sheet(BitchatSamples.Processing)

@PreviewTest
@Preview(name = "status-sent", widthDp = 412, heightDp = 815)
@Composable
fun statusSentScreenshot() = Sheet(BitchatSamples.sent(receipt = true))

@PreviewTest
@Preview(name = "status-sent-unconfirmed", widthDp = 412, heightDp = 816)
@Composable
fun statusSentUnconfirmedScreenshot() = Sheet(BitchatSamples.sent(receipt = false))

@PreviewTest
@Preview(name = "status-could-not-connect", widthDp = 412, heightDp = 817)
@Composable
fun statusCouldNotConnectScreenshot() = Sheet(BitchatSamples.CouldNotConnect)

@PreviewTest
@Preview(name = "status-payment-failed", widthDp = 412, heightDp = 818)
@Composable
fun statusPaymentFailedScreenshot() = Sheet(BitchatSamples.PaymentFailed)

@PreviewTest
@Preview(name = "status-stopped", widthDp = 412, heightDp = 836)
@Composable
fun statusStoppedScreenshot() = Sheet(BitchatSamples.stopped(NearbyCheckStop.Local))

@PreviewTest
@Preview(name = "status-stopped-by-receiver", widthDp = 412, heightDp = 837)
@Composable
fun statusStoppedByReceiverScreenshot() = Sheet(BitchatSamples.stopped(NearbyCheckStop.Peer))

// Receiver

@PreviewTest
@Preview(name = "receive-name-sheet", widthDp = 412, heightDp = 240)
@Composable
fun receiveNameSheetScreenshot() = BitchatPreviewSurface {
    BitchatNameSheetContent(name = BitchatSamples.LocalName, onSave = {}, focusOnAppear = false)
}

@PreviewTest
@Preview(name = "receive-overlay-success", widthDp = 412, heightDp = 819)
@Composable
fun receiveOverlaySuccessScreenshot() = BitchatPreviewSurface {
    BitchatReceiveOverlayContent(
        state = BitchatSamples.Broadcasting.copy(phase = BitchatReceivePhase.Success, amountReceived = 2_100),
        successAmountLabel = "₿2,100",
        successMintName = "Example Mint",
        onSuccessDone = {},
        onRetry = {},
    )
}

@PreviewTest
@Preview(name = "receive-overlay-processing", widthDp = 412, heightDp = 820)
@Composable
fun receiveOverlayProcessingScreenshot() = BitchatPreviewSurface {
    BitchatReceiveOverlayContent(
        state = BitchatSamples.Broadcasting.copy(phase = BitchatReceivePhase.Redeeming),
        successAmountLabel = null,
        successMintName = null,
        onSuccessDone = {},
        onRetry = {},
    )
}

// Settings › Nearby payments

@PreviewTest
@Preview(name = "settings-nearby", widthDp = 412, heightDp = 821)
@Composable
fun settingsNearbyScreenshot() = BitchatPreviewSurface {
    NearbyPaymentsContent(
        name = BitchatSamples.LocalName,
        fingerprint = "1f3a5c7e…8b0d1f",
        peers = listOf(BitchatSamples.RememberedPeer, BitchatSamples.RenamedPeer),
        onSaveName = {},
        onOpenReceiver = {},
        initiallyShowsDetails = true,
    )
}

@PreviewTest
@Preview(name = "settings-nearby-empty", widthDp = 412, heightDp = 822)
@Composable
fun settingsNearbyEmptyScreenshot() = BitchatPreviewSurface {
    NearbyPaymentsContent(
        name = BitchatSamples.LocalName,
        fingerprint = "1f3a5c7e…8b0d1f",
        peers = emptyList(),
        onSaveName = {},
        onOpenReceiver = {},
    )
}

@PreviewTest
@Preview(name = "settings-nearby-receiver", widthDp = 412, heightDp = 823)
@Composable
fun settingsNearbyReceiverScreenshot() = BitchatPreviewSurface {
    NearbyReceiverContent(peer = BitchatSamples.RenamedPeer, onRename = {}, onForget = {})
}
