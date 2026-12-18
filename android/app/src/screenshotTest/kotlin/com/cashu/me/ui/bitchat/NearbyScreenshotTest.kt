package com.cashu.me.ui.bitchat

import android.content.res.Configuration
import androidx.compose.runtime.Composable
import androidx.compose.ui.tooling.preview.Preview
import com.android.tools.screenshot.PreviewTest
import com.cashu.me.bitchat.session.BitchatReceivePhase
import com.cashu.me.bitchat.session.BitchatSendPhase
import com.cashu.me.bitchat.session.BitchatSendState
import com.cashu.me.ui.settings.NearbyPaymentsContent
import com.cashu.me.ui.settings.NearbyReceiverContent

// Nearby (pay a phone close by): every face of the payer's sheet, the
// receiver's pill and overlay, and Settings › Nearby payments, drawn from the
// fictional samples in BitchatSamples. Each preview has its own viewport
// height so Layoutlib never reuses a cached layer between them.

@Composable
private fun Sheet(
    state: BitchatSendState,
    dark: Boolean = false,
    step: NearbyPayStep? = null,
    amount: String = "",
    submitting: Boolean = false,
    permissionDenied: Boolean = false,
    locationOff: Boolean = false,
    context: BitchatPayContext = BitchatSamples.Context,
) = BitchatPreviewSurface(dark) {
    BitchatNearbyContent(
        state = state,
        context = context,
        actions = BitchatNearbyActions(),
        submitting = submitting,
        permissionDenied = permissionDenied,
        locationOff = locationOff,
        initialPayStep = step,
        initialAmount = amount,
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
@Preview(name = "nearby-connecting", widthDp = 412, heightDp = 803)
@Composable
fun nearbyConnectingScreenshot() = Sheet(
    BitchatSamples.connecting(BitchatSamples.New, BitchatSamples.Remembered, BitchatSamples.Amountless),
)

// Setup

@PreviewTest
@Preview(name = "setup-permission", widthDp = 412, heightDp = 420)
@Composable
fun setupPermissionScreenshot() = Sheet(BitchatSendState(phase = BitchatSendPhase.PermissionRequired))

@PreviewTest
@Preview(name = "setup-permission-denied", widthDp = 412, heightDp = 421)
@Composable
fun setupPermissionDeniedScreenshot() = Sheet(
    BitchatSendState(phase = BitchatSendPhase.PermissionRequired),
    permissionDenied = true,
)

@PreviewTest
@Preview(name = "setup-bluetooth-off", widthDp = 412, heightDp = 422)
@Composable
fun setupBluetoothOffScreenshot() = Sheet(BitchatSendState(phase = BitchatSendPhase.BluetoothOff))

@PreviewTest
@Preview(name = "setup-location-off", widthDp = 412, heightDp = 423)
@Composable
fun setupLocationOffScreenshot() = Sheet(BitchatSendState(phase = BitchatSendPhase.BluetoothOff), locationOff = true)

@PreviewTest
@Preview(name = "setup-unavailable", widthDp = 412, heightDp = 424)
@Composable
fun setupUnavailableScreenshot() = Sheet(BitchatSendState(phase = BitchatSendPhase.Unavailable))

// Paying

@PreviewTest
@Preview(name = "pay-new", widthDp = 412, heightDp = 804)
@Composable
fun payNewScreenshot() = Sheet(BitchatSamples.paying(BitchatSamples.New))

@PreviewTest
@Preview(name = "pay-remembered", widthDp = 412, heightDp = 805)
@Composable
fun payRememberedScreenshot() = Sheet(BitchatSamples.paying(BitchatSamples.Remembered))

@PreviewTest
@Preview(name = "pay-remembered-dark", widthDp = 412, heightDp = 806, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
fun payRememberedDarkScreenshot() = Sheet(BitchatSamples.paying(BitchatSamples.Remembered), dark = true)

@PreviewTest
@Preview(name = "pay-impersonation", widthDp = 412, heightDp = 807)
@Composable
fun payImpersonationScreenshot() = Sheet(BitchatSamples.paying(BitchatSamples.Impersonation))

@PreviewTest
@Preview(name = "pay-impersonation-dark", widthDp = 412, heightDp = 808, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
fun payImpersonationDarkScreenshot() = Sheet(BitchatSamples.paying(BitchatSamples.Impersonation), dark = true)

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

// Receiver

@PreviewTest
@Preview(name = "receive-pills", widthDp = 412, heightDp = 360)
@Composable
fun receivePillsScreenshot() = BitchatPreviewSurface { BitchatPillStack() }

@PreviewTest
@Preview(name = "receive-pills-dark", widthDp = 412, heightDp = 361, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
fun receivePillsDarkScreenshot() = BitchatPreviewSurface(dark = true) { BitchatPillStack() }

@PreviewTest
@Preview(name = "receive-name-sheet", widthDp = 412, heightDp = 240)
@Composable
fun receiveNameSheetScreenshot() = BitchatPreviewSurface {
    BitchatNameSheetContent(name = BitchatSamples.LocalName, onSave = {})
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
        safetyCode = BitchatSamples.SafetyCode,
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
        safetyCode = BitchatSamples.SafetyCode,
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
