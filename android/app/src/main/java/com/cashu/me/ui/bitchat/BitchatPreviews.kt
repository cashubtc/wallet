package com.cashu.me.ui.bitchat

import android.content.res.Configuration
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import com.cashu.me.Models.MintInfo
import com.cashu.me.bitchat.session.BitchatReceivePhase
import com.cashu.me.bitchat.session.BitchatReceiveState
import com.cashu.me.bitchat.session.BitchatSendPhase
import com.cashu.me.bitchat.session.BitchatSendState
import com.cashu.me.bitchat.session.NearbyCheckStop
import com.cashu.me.bitchat.session.NearbyPaymentRequest
import com.cashu.me.bitchat.store.PeerTrustState
import com.cashu.me.bitchat.store.RememberedBitchatPeer
import com.cashu.me.ui.components.SegmentedGroup
import com.cashu.me.ui.theme.CashuTheme
import com.cashu.me.ui.theme.LocalReducedMotion

/**
 * Sample Nearby states shared by the previews and the screenshot tests.
 * Fictional data only: no real people, devices or keys.
 */
internal object BitchatSamples {
    private const val KeyA = "1f3a5c7e9b2d4f6a8c0e1b3d5f7a9c2e4b6d8f0a1c3e5b7d9f2a4c6e8b0d1f3a"
    private const val KeyB = "2a4c6e8b0d1f3a5c7e9b2d4f6a8c0e1b3d5f7a9c2e4b6d8f0a1c3e5b7d9f2a4c"
    private const val KeyC = "3b5d7f9a1c3e5b7d9f2a4c6e8b0d1f3a5c7e9b2d4f6a8c0e1b3d5f7a9c2e4b6d"
    private const val KeyD = "4c6e8b0d1f3a5c7e9b2d4f6a8c0e1b3d5f7a9c2e4b6d8f0a1c3e5b7d9f2a4c6e"
    private const val KeyE = "5d7f9a1c3e5b7d9f2a4c6e8b0d1f3a5c7e9b2d4f6a8c0e1b3d5f7a9c2e4b6d8f"

    const val LocalName = "Quiet Otter"

    /** The first cross-platform vector: Tennis, Pineapple, Snowman, Beer. */
    val Code = listOf(0x90, 0x44, 0x7c, 0x70)

    val RememberedPeer = RememberedBitchatPeer(
        noisePublicKeyHex = KeyA,
        signingPublicKeyHex = KeyA,
        savedLabel = "Coffee Cart",
        lastSeenNickname = "Coffee Cart",
        createdAtEpochMs = 0L,
    )

    /** A remembered receiver whose phone now calls itself something else. */
    val RenamedPeer = RememberedPeer.copy(
        noisePublicKeyHex = KeyD,
        signingPublicKeyHex = KeyD,
        savedLabel = "Ana from the market",
        lastSeenNickname = "Brave Heron",
    )

    fun request(
        id: String,
        name: String,
        key: String,
        trust: PeerTrustState,
        amount: Long?,
        rssi: Int? = -55,
        memo: String? = null,
        unit: String = "sat",
        mints: List<String> = emptyList(),
    ) = NearbyPaymentRequest(
        requestId = id,
        encodedRequest = "creqA$id",
        peerId = key.take(16),
        noisePublicKeyHex = key,
        signingPublicKeyHex = key,
        advertisedNickname = name,
        shortFingerprint = "${key.take(8)}…${key.takeLast(6)}",
        amount = amount,
        unit = unit,
        mints = mints,
        description = memo,
        trustState = trust,
        rssi = rssi,
        hops = 0,
        lastSeenMs = 0L,
    )

    val Remembered = request(
        id = "r1", name = "Coffee Cart", key = KeyA,
        trust = PeerTrustState.Remembered(RememberedPeer), amount = 2_100, memo = "Flat white",
    )
    val New = request(id = "r2", name = "Market Stall", key = KeyB, trust = PeerTrustState.New, amount = 21, rssi = -78)
    val Impersonation = request(
        id = "r3", name = "Coffee Cart", key = KeyC,
        trust = PeerTrustState.PossibleImpersonation("Coffee Cart"), amount = 5_000, rssi = -80,
    )
    val Amountless = request(
        id = "r4", name = "Tip Jar", key = KeyB,
        trust = PeerTrustState.New, amount = null, memo = "Thanks for the show",
    )
    val LongName = request(
        id = "r5", name = "The Extraordinarily Long Named Farmers Market Stall", key = KeyD,
        trust = PeerTrustState.New, amount = 1_234_567,
        memo = "Two dozen eggs, a sourdough loaf and the jar of wildflower honey",
    )
    val EmojiName = request(
        id = "r6", name = "🌮 Taco Truck", key = KeyE,
        trust = PeerTrustState.New, amount = null, rssi = -60,
    )
    val Euro = request(id = "r7", name = "Bakery", key = KeyE, trust = PeerTrustState.New, amount = 450, unit = "eur")
    val ForeignMint = request(
        id = "r8", name = "Bike Repair", key = KeyD, trust = PeerTrustState.New,
        amount = 10_000, mints = listOf("https://mint.elsewhere.example"),
    )

    val Many = List(8) { index ->
        request(
            id = "m$index",
            name = listOf("Coffee Cart", "Market Stall", "Tip Jar", "Bakery", "Bike Repair", "Florist", "Bookshop", "Juice Bar")[index],
            key = (index.toString().repeat(64)).take(64),
            trust = if (index == 0) PeerTrustState.Remembered(RememberedPeer) else PeerTrustState.New,
            amount = if (index % 3 == 2) null else 100L * (index + 1),
            rssi = if (index % 2 == 0) -55 else -80,
        )
    }

    val Mints = listOf(
        MintInfo(url = "https://mint.example.com", name = "Example Mint", balance = 125_000),
        MintInfo(url = "https://second.example.org", name = "Second Mint", balance = 4_200),
    )

    val Context = BitchatPayContext(
        mints = Mints,
        activeMintUrl = Mints.first().url,
        useBitcoinSymbol = true,
    )

    fun scanning(vararg requests: NearbyPaymentRequest) = BitchatSendState(
        phase = BitchatSendPhase.Scanning,
        localNickname = LocalName,
        nearbyRequests = requests.toList(),
    )

    fun connecting(selected: NearbyPaymentRequest, vararg others: NearbyPaymentRequest) = BitchatSendState(
        phase = BitchatSendPhase.Handshaking,
        localNickname = LocalName,
        nearbyRequests = listOf(selected) + others,
        selectedRequest = selected,
    )

    fun verifying(request: NearbyPaymentRequest) = BitchatSendState(
        phase = BitchatSendPhase.Verifying,
        localNickname = LocalName,
        selectedRequest = request,
        emojiCode = Code,
    )

    fun stopped(by: NearbyCheckStop) = BitchatSendState(
        phase = BitchatSendPhase.Failure,
        selectedRequest = New,
        stoppedBy = by,
    )

    /** Paying always follows a check (or a remembered key), so the receiver is remembered by now. */
    fun paying(offer: NearbyPaymentRequest): BitchatSendState {
        val checked = offer.afterMatch()
        return BitchatSendState(
            phase = BitchatSendPhase.ReadyToConfirm,
            selectedRequest = checked,
            confirmedOffer = checked,
        )
    }

    private fun NearbyPaymentRequest.afterMatch(): NearbyPaymentRequest =
        if (trustState is PeerTrustState.Remembered) {
            this
        } else {
            copy(
                trustState = PeerTrustState.Remembered(
                    RememberedPeer.copy(
                        noisePublicKeyHex = noisePublicKeyHex,
                        signingPublicKeyHex = signingPublicKeyHex,
                        savedLabel = advertisedNickname,
                        lastSeenNickname = advertisedNickname,
                    ),
                ),
            )
        }

    fun sent(receipt: Boolean) = BitchatSendState(
        phase = BitchatSendPhase.Success,
        confirmedOffer = Remembered,
        paidAmount = 2_100,
        paidMintUrl = Mints.first().url,
        receiptAcknowledged = receipt,
    )

    val Processing = BitchatSendState(phase = BitchatSendPhase.Sending, confirmedOffer = Remembered)

    val CouldNotConnect = BitchatSendState(
        phase = BitchatSendPhase.Failure,
        selectedRequest = New,
        error = "The receiver's phone stopped answering.",
    )

    val PaymentFailed = BitchatSendState(
        phase = BitchatSendPhase.Failure,
        confirmedOffer = Remembered,
        error = "The receiver couldn't claim this ecash.",
    )

    val Broadcasting = BitchatReceiveState(
        phase = BitchatReceivePhase.Broadcasting,
        localNickname = LocalName,
    )

    val ReceiverVerifying = Broadcasting.copy(
        phase = BitchatReceivePhase.Verifying,
        emojiCode = Code,
        senderNickname = "Brave Heron",
    )
}

@Composable
internal fun BitchatPreviewSurface(
    dark: Boolean = false,
    reducedMotion: Boolean = false,
    content: @Composable () -> Unit,
) {
    CashuTheme(darkTheme = dark) {
        // Reduced motion is drawn by providing it over the theme's own reading.
        CompositionLocalProvider(LocalReducedMotion provides (reducedMotion || (LocalReducedMotion.current ?: false))) {
            Surface(color = MaterialTheme.colorScheme.background, modifier = Modifier.fillMaxSize()) { content() }
        }
    }
}

@Composable
private fun SheetPreview(
    state: BitchatSendState,
    dark: Boolean = false,
    step: NearbyPayStep? = null,
    amount: String = "",
) = BitchatPreviewSurface(dark) {
    BitchatNearbyContent(
        state = state,
        context = BitchatSamples.Context,
        actions = BitchatNearbyActions(),
        initialPayStep = step,
        initialAmount = amount,
    )
}

/**
 * Nearby's segment on a Cashu Request in each of its looks, as it sits in the
 * "how to pay you" group: visible, then the two setup looks that stand in for
 * it when Bluetooth is missing. Each is its own one-segment group.
 */
@Composable
internal fun BitchatReceiveSegmentStack(modifier: Modifier = Modifier, name: String = BitchatSamples.LocalName) {
    val base = BitchatSamples.Broadcasting.copy(localNickname = name)
    Column(
        modifier = modifier.fillMaxWidth().padding(CashuTheme.spacing.comfortable),
        verticalArrangement = Arrangement.spacedBy(CashuTheme.spacing.default),
    ) {
        NearbySegmentAlone(base)
        NearbySegmentAlone(base.copy(phase = BitchatReceivePhase.PermissionRequired))
        NearbySegmentAlone(base.copy(phase = BitchatReceivePhase.BluetoothOff))
    }
}

/**
 * The segment once a payer has connected: a remembered payer that announced
 * its name, then one whose name has not arrived yet.
 */
@Composable
internal fun BitchatReceiveConnectedStack(modifier: Modifier = Modifier) {
    val connected = BitchatSamples.Broadcasting.copy(phase = BitchatReceivePhase.Connected)
    Column(
        modifier = modifier.fillMaxWidth().padding(CashuTheme.spacing.comfortable),
        verticalArrangement = Arrangement.spacedBy(CashuTheme.spacing.default),
    ) {
        NearbySegmentAlone(connected.copy(senderNickname = "Brave Heron"))
        NearbySegmentAlone(connected.copy(phase = BitchatReceivePhase.Receiving, senderNickname = null))
    }
}

@Composable
private fun NearbySegmentAlone(state: BitchatReceiveState) {
    val look = state.nearbyReceiveLook() ?: NearbyReceiveLook.Hidden
    SegmentedGroup {
        segment(key = "nearby", visible = look != NearbyReceiveLook.Hidden) { shape ->
            NearbyReceiveSegment(state = state, look = look, shape = shape, actions = NearbyReceiveActions())
        }
    }
}

/** The receiver's emoji check over its request, waiting or matched. */
@Composable
internal fun BitchatReceiveVerifyPreview(state: BitchatReceiveState = BitchatSamples.ReceiverVerifying, matched: Boolean = false) =
    BitchatReceiveVerifyContent(
        senderName = state.senderNickname,
        code = state.emojiCode ?: BitchatSamples.Code,
        matched = matched,
        onStop = {},
    )

// The list

@Preview(name = "Nearby · empty", heightDp = 800)
@Composable
private fun NearbyEmptyPreview() = SheetPreview(BitchatSamples.scanning())

@Preview(name = "Nearby · three · dark", heightDp = 900, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun NearbyThreeDarkPreview() = SheetPreview(
    BitchatSamples.scanning(BitchatSamples.Remembered, BitchatSamples.New, BitchatSamples.Impersonation),
    dark = true,
)

@Preview(name = "Nearby · one phone", heightDp = 900)
@Composable
private fun NearbySinglePreview() = SheetPreview(BitchatSamples.scanning(BitchatSamples.Remembered))

@Preview(name = "Nearby · connecting", heightDp = 900)
@Composable
private fun NearbyConnectingPreview() = SheetPreview(
    BitchatSamples.connecting(BitchatSamples.New, BitchatSamples.Remembered, BitchatSamples.Amountless),
)

@Preview(name = "Setup · permission")
@Composable
private fun PermissionPreview() = BitchatPreviewSurface {
    BitchatNearbyContent(
        state = BitchatSendState(phase = BitchatSendPhase.PermissionRequired),
        context = BitchatSamples.Context,
        actions = BitchatNearbyActions(),
        permissionDenied = true,
    )
}

// The emoji check

@Preview(name = "Check · payer", heightDp = 860)
@Composable
private fun VerifyPayerPreview() = SheetPreview(BitchatSamples.verifying(BitchatSamples.New))

@Preview(name = "Check · payer · impersonation · dark", heightDp = 860, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun VerifyImpersonationPreview() = SheetPreview(BitchatSamples.verifying(BitchatSamples.Impersonation), dark = true)

@Preview(name = "Check · receiver", heightDp = 860)
@Composable
private fun VerifyReceiverPreview() = BitchatPreviewSurface { BitchatReceiveVerifyPreview() }

// Paying

@Preview(name = "Pay · just matched", heightDp = 800)
@Composable
private fun PayNewPreview() = SheetPreview(BitchatSamples.paying(BitchatSamples.New))

@Preview(name = "Pay · remembered · dark", heightDp = 800, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun PayRememberedPreview() = SheetPreview(BitchatSamples.paying(BitchatSamples.Remembered), dark = true)

@Preview(name = "Pay · amountless", heightDp = 800)
@Composable
private fun PayAmountlessPreview() = SheetPreview(BitchatSamples.paying(BitchatSamples.Amountless), amount = "500")

// Status

@Preview(name = "Sent · not confirmed", heightDp = 800)
@Composable
private fun SentUnconfirmedPreview() = SheetPreview(BitchatSamples.sent(receipt = false))

// Receiver

@Preview(name = "Receive segment", heightDp = 360)
@Composable
private fun CardPreview() = BitchatPreviewSurface { BitchatReceiveSegmentStack() }

@Preview(name = "Receive segment · connected", heightDp = 280)
@Composable
private fun CardConnectedPreview() = BitchatPreviewSurface { BitchatReceiveConnectedStack() }

@Preview(name = "Receive segment · dark", heightDp = 360, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun CardDarkPreview() = BitchatPreviewSurface(dark = true) { BitchatReceiveSegmentStack() }

@Preview(name = "Received overlay", heightDp = 800)
@Composable
private fun ReceivedOverlayPreview() = BitchatPreviewSurface {
    BitchatReceiveOverlayContent(
        state = BitchatSamples.Broadcasting.copy(phase = BitchatReceivePhase.Success, amountReceived = 2_100),
        successAmountLabel = "₿2,100",
        successMintName = "Example Mint",
        onSuccessDone = {},
        onRetry = {},
    )
}
