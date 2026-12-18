package com.cashu.me.ui.bitchat

import android.content.res.Configuration
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import com.cashu.me.Models.MintInfo
import com.cashu.me.bitchat.session.BitchatReceivePhase
import com.cashu.me.bitchat.session.BitchatReceiveState
import com.cashu.me.bitchat.session.BitchatSendPhase
import com.cashu.me.bitchat.session.BitchatSendState
import com.cashu.me.bitchat.session.NearbyPaymentRequest
import com.cashu.me.bitchat.store.PeerTrustState
import com.cashu.me.bitchat.store.RememberedBitchatPeer
import com.cashu.me.ui.theme.CashuTheme

// Fictional sample data only: no real people, devices or keys.

private const val SampleKeyA = "1f3a5c7e9b2d4f6a8c0e1b3d5f7a9c2e4b6d8f0a1c3e5b7d9f2a4c6e8b0d1f3a"
private const val SampleKeyB = "2a4c6e8b0d1f3a5c7e9b2d4f6a8c0e1b3d5f7a9c2e4b6d8f0a1c3e5b7d9f2a4c"
private const val SampleKeyC = "3b5d7f9a1c3e5b7d9f2a4c6e8b0d1f3a5c7e9b2d4f6a8c0e1b3d5f7a9c2e4b6d"

private val SampleRemembered = RememberedBitchatPeer(
    noisePublicKeyHex = SampleKeyA,
    signingPublicKeyHex = SampleKeyA,
    savedLabel = "Coffee Cart",
    lastSeenNickname = "Coffee Cart",
    createdAtEpochMs = 0L,
)

private fun sampleRequest(
    id: String,
    name: String,
    key: String,
    trust: PeerTrustState,
    amount: Long?,
    hops: Int = 0,
    rssi: Int? = -55,
    memo: String? = null,
) = NearbyPaymentRequest(
    requestId = id,
    encodedRequest = "creqA$id",
    peerId = key.take(16),
    noisePublicKeyHex = key,
    signingPublicKeyHex = key,
    advertisedNickname = name,
    safetyCode = "482 910",
    shortFingerprint = "${key.take(8)}…${key.takeLast(6)}",
    amount = amount,
    unit = "sat",
    mints = emptyList(),
    description = memo,
    trustState = trust,
    rssi = rssi,
    hops = hops,
    lastSeenMs = 0L,
)

private val RememberedRequest = sampleRequest(
    id = "r1", name = "Coffee Cart", key = SampleKeyA,
    trust = PeerTrustState.Remembered(SampleRemembered), amount = 2_100, memo = "Flat white",
)
private val NewRequest = sampleRequest(
    id = "r2", name = "Market Stall", key = SampleKeyB,
    trust = PeerTrustState.New, amount = 21, rssi = -78,
)
private val ImpersonationRequest = sampleRequest(
    id = "r3", name = "Coffee Cart", key = SampleKeyC,
    trust = PeerTrustState.PossibleImpersonation("Coffee Cart"), amount = 5_000, hops = 2,
)
private val AmountlessRequest = sampleRequest(
    id = "r4", name = "Tip Jar", key = SampleKeyB,
    trust = PeerTrustState.New, amount = null, memo = "Thanks for the show",
)

private val SampleMints = listOf(
    MintInfo(url = "https://mint.example.com", name = "Example Mint", balance = 125_000),
    MintInfo(url = "https://second.example.org", name = "Second Mint", balance = 4_200),
)

private val SampleContext = BitchatPayContext(
    mints = SampleMints,
    activeMintUrl = SampleMints.first().url,
    useBitcoinSymbol = true,
    fiatFor = { sats -> "$" + "%.2f".format(sats / 100_000_000.0 * 100_000) },
)

@Composable
private fun PreviewSurface(dark: Boolean, content: @Composable () -> Unit) {
    CashuTheme(darkTheme = dark) {
        Surface(color = MaterialTheme.colorScheme.background, modifier = Modifier.fillMaxSize()) { content() }
    }
}

@Composable
private fun SheetPreview(dark: Boolean, state: BitchatSendState) {
    PreviewSurface(dark) {
        BitchatNearbyContent(state = state, context = SampleContext, actions = BitchatNearbyActions())
    }
}

private fun scanning(vararg requests: NearbyPaymentRequest) = BitchatSendState(
    phase = BitchatSendPhase.Scanning,
    localNickname = "Cashu #1a2b",
    nearbyRequests = requests.toList(),
)

private fun reviewing(offer: NearbyPaymentRequest) = BitchatSendState(
    phase = BitchatSendPhase.ReadyToConfirm,
    selectedRequest = offer,
    confirmedOffer = offer,
)

// Nearby radar

@Preview(name = "Nearby · empty", heightDp = 800)
@Composable
private fun NearbyEmptyPreview() = SheetPreview(dark = false, state = scanning())

@Preview(name = "Nearby · empty · dark", heightDp = 800, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun NearbyEmptyDarkPreview() = SheetPreview(dark = true, state = scanning())

@Preview(name = "Nearby · one", heightDp = 800)
@Composable
private fun NearbyOnePreview() = SheetPreview(dark = false, state = scanning(NewRequest))

@Preview(name = "Nearby · one · dark", heightDp = 800, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun NearbyOneDarkPreview() = SheetPreview(dark = true, state = scanning(NewRequest))

@Preview(name = "Nearby · three", heightDp = 900)
@Composable
private fun NearbyThreePreview() =
    SheetPreview(dark = false, state = scanning(RememberedRequest, NewRequest, ImpersonationRequest))

@Preview(name = "Nearby · three · dark", heightDp = 900, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun NearbyThreeDarkPreview() =
    SheetPreview(dark = true, state = scanning(RememberedRequest, NewRequest, ImpersonationRequest))

@Preview(name = "Setup · permission")
@Composable
private fun PermissionPreview() = PreviewSurface(dark = false) {
    BitchatNearbyContent(
        state = BitchatSendState(phase = BitchatSendPhase.PermissionRequired),
        context = SampleContext,
        actions = BitchatNearbyActions(),
        permissionDenied = true,
    )
}

@Preview(name = "Handshaking · dark", heightDp = 700, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun HandshakePreview() = SheetPreview(
    dark = true,
    state = BitchatSendState(phase = BitchatSendPhase.Handshaking, selectedRequest = NewRequest),
)

// Verify & Send

@Preview(name = "Review · new", heightDp = 900)
@Composable
private fun ReviewNewPreview() = SheetPreview(dark = false, state = reviewing(NewRequest))

@Preview(name = "Review · new · dark", heightDp = 900, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun ReviewNewDarkPreview() = SheetPreview(dark = true, state = reviewing(NewRequest))

@Preview(name = "Review · remembered", heightDp = 800)
@Composable
private fun ReviewRememberedPreview() = SheetPreview(dark = false, state = reviewing(RememberedRequest))

@Preview(name = "Review · impersonation · dark", heightDp = 1000, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun ReviewImpersonationPreview() = SheetPreview(dark = true, state = reviewing(ImpersonationRequest))

@Preview(name = "Review · amountless", heightDp = 900)
@Composable
private fun ReviewAmountlessPreview() = SheetPreview(dark = false, state = reviewing(AmountlessRequest))

@Preview(name = "Sent", heightDp = 800)
@Composable
private fun SentPreview() = SheetPreview(
    dark = false,
    state = BitchatSendState(
        phase = BitchatSendPhase.Success,
        confirmedOffer = RememberedRequest,
        paidAmount = 2_100,
        paidMintUrl = SampleMints.first().url,
        receiptAcknowledged = true,
    ),
)

// Receiver

private val ReceiveBroadcasting = BitchatReceiveState(
    phase = BitchatReceivePhase.Broadcasting,
    localNickname = "Cashu #1a2b",
    safetyCode = "482 910",
)

@Composable
private fun IndicatorPreviews(dark: Boolean) = PreviewSurface(dark) {
    Column(Modifier.fillMaxWidth().padding(CashuTheme.spacing.comfortable)) {
        BitchatReceiveIndicatorContent(state = ReceiveBroadcasting)
        BitchatReceiveIndicatorContent(
            state = ReceiveBroadcasting.copy(phase = BitchatReceivePhase.Connected),
            modifier = Modifier.padding(top = CashuTheme.spacing.default),
        )
        BitchatReceiveIndicatorContent(
            state = ReceiveBroadcasting.copy(phase = BitchatReceivePhase.PermissionRequired),
            modifier = Modifier.padding(top = CashuTheme.spacing.default),
        )
        BitchatReceiveIndicatorContent(
            state = ReceiveBroadcasting.copy(phase = BitchatReceivePhase.BluetoothOff),
            modifier = Modifier.padding(top = CashuTheme.spacing.default),
        )
    }
}

@Preview(name = "Receive indicator", heightDp = 260)
@Composable
private fun IndicatorPreview() = IndicatorPreviews(dark = false)

@Preview(name = "Receive indicator · dark", heightDp = 260, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun IndicatorDarkPreview() = IndicatorPreviews(dark = true)

@Preview(name = "Received overlay", heightDp = 800)
@Composable
private fun ReceivedOverlayPreview() = PreviewSurface(dark = false) {
    BitchatReceiveOverlayContent(
        state = ReceiveBroadcasting.copy(phase = BitchatReceivePhase.Success, amountReceived = 2_100),
        successAmountLabel = "₿2,100",
        successMintName = "Example Mint",
        onSuccessDone = {},
        onRetry = {},
    )
}

@Preview(name = "Received overlay · dark", heightDp = 800, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun ReceivedOverlayDarkPreview() = PreviewSurface(dark = true) {
    BitchatReceiveOverlayContent(
        state = ReceiveBroadcasting.copy(phase = BitchatReceivePhase.Redeeming),
        successAmountLabel = null,
        successMintName = null,
        onSuccessDone = {},
        onRetry = {},
    )
}

@Preview(name = "Identity", heightDp = 700)
@Composable
private fun IdentityPreview() = PreviewSurface(dark = false) {
    BitchatIdentityContent(
        nickname = "Cashu #1a2b",
        safetyCode = "482 910",
        shortFingerprint = "1f3a5c7e…8b0d1f",
        peers = listOf(SampleRemembered),
        onClose = {},
        onSaveNickname = {},
        onRenamePeer = { _, _ -> },
        onForgetPeer = {},
    )
}
