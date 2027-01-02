package com.cashu.me.ui.receive

import android.content.res.Configuration
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import com.cashu.me.bitchat.session.BitchatReceivePhase
import com.cashu.me.ui.bitchat.BitchatSamples
import com.cashu.me.ui.bitchat.NearbyReceiveLook
import com.cashu.me.ui.receive.nfc.TapReceiveLook
import com.cashu.me.ui.theme.CashuTheme

/**
 * Fictional Cashu Requests for previews and screenshot tests, one per state
 * of the page's Nearby and Tap lines and its rows.
 */
internal object CashuRequestSamples {
    // A real-shaped NUT-18 request, so the QR has a realistic density.
    private const val Encoded =
        "creqApWF0gaNhdGVub3N0cmFheKlucHJvZmlsZTFxeTI4d3VtbjhnaGo3dW45ZDNzaGp0bnl2OWtoMnVld2Q5aHN6OW1od2Rl" +
            "bjV0ZTB3ZmprY2N0ZTljdXJ4dmVuOWVlaHFjdHJ2NWhzenJ0aHdkZW41dGUwZGVoaHh0bnZkYWtxcWd5ZGFxeTdjdXJrNDM5" +
            "eWtwdGt5c3Y3dWRoZGh1NjhzdWNtMjk1YWtxZWZkZWhrZjBkNDk1Y3d1bmw1YWeBgmFuYjE3YWloYjdhYTc3ZmE0YWEzZjY0"

    private val Visible = BitchatSamples.Broadcasting

    /** Any amount from one mint: a badge sets the amount, Nearby is visible. */
    val AnyAmount = CashuRequestDetailModel(
        encoded = Encoded,
        shareSubject = "Cashu Request",
        tap = TapReceiveLook.NeedsAmount,
        nearby = NearbyReceiveLook.Visible,
        nearbyState = Visible,
        amountEditable = true,
        mint = "Example Mint",
        mintEditable = true,
        canRegenerate = true,
    )

    /** As it opens from Receive: any amount, from any mint. */
    val New = AnyAmount.copy(mint = null)

    /** The same on a phone without NFC card emulation. */
    val NewWithoutNfc = New.copy(tap = TapReceiveLook.Hidden)

    /** ₿21 asked for: Tap is ready and a payer has connected over Nearby. */
    val AmountConnected = AnyAmount.copy(
        tap = TapReceiveLook.Ready,
        nearbyState = Visible.copy(phase = BitchatReceivePhase.Connected, senderNickname = "Brave Heron"),
        amount = "₿21",
    )

    /** A phone without NFC card emulation: Nearby alone. */
    val NoNfc = AnyAmount.copy(tap = TapReceiveLook.Hidden, amount = "₿21")

    /** NFC switched off: Tap says so and opens the switch. */
    val NfcOff = AnyAmount.copy(tap = TapReceiveLook.NfcOff, amount = "₿21")

    /** No default mint, and Nearby waiting for Bluetooth permission. */
    val NeedsSetup = AnyAmount.copy(
        tap = TapReceiveLook.NeedsDefaultMint,
        nearby = NearbyReceiveLook.NeedsPermission,
        nearbyState = Visible.copy(phase = BitchatReceivePhase.PermissionRequired),
        amount = "₿21",
    )

    /**
     * A reusable invoice opened from History after two payments: no way to
     * pay by tap or nearby (so neither line), a description, the total,
     * and nothing to change.
     */
    val ReusableReceived = CashuRequestDetailModel(
        encoded = "lno1pgqpvggzfyqv8gg09k4q35tc5mkmzr7re2nm20gw5qp5d08r3w5s6zzu4t5q",
        shareSubject = "Reusable Invoice",
        mint = "mint.northwind-industries.example",
        description = "Coffee tips for the stall by the station, thank you!",
        totalReceived = "₿1,234",
    )

    /** An ecash request whose New Request failed, with its delivery switched off. */
    val DeliveryOffWithError = AnyAmount.copy(
        deliveryNoticeTitle = "Payment requests are off",
        deliveryNoticeMessage = "You can share this request, but this wallet won't receive payments until you " +
            "turn on Listen for payment requests under Privacy in Settings.",
        description = "Coffee",
        regenerateError = "Your Nostr key isn't ready. Check it under Nostr in Settings, then try again.",
    )

    /**
     * The worst case for the rows: a long payer's name connected, a long mint
     * with units to choose from, a long description and a total, with Tap ready.
     */
    val LongNamesConnected = AnyAmount.copy(
        tap = TapReceiveLook.Ready,
        nearbyState = Visible.copy(
            phase = BitchatReceivePhase.Connected,
            senderNickname = "Bartholomew Featherstonehaugh",
        ),
        amount = "₿21,000",
        mint = "mint.northwind-industries.example",
        unit = "SAT",
        unitEditable = true,
        description = "Coffee tips for the stall by the station, thank you!",
        totalReceived = "₿1,234,567",
    )

    /** Your own name at its longest, in the line that edits it. */
    val LongNearbyName = AnyAmount.copy(
        nearbyState = Visible.copy(localNickname = "The Extraordinarily Long Stall"),
    )

    /** Bluetooth off with a long mint: the setup line at large text. */
    val LongNamesBluetoothOff = AnyAmount.copy(
        nearby = NearbyReceiveLook.BluetoothOff,
        nearbyState = Visible.copy(phase = BitchatReceivePhase.BluetoothOff),
        mint = "mint.northwind-industries.example",
    )
}

/** The page as it opens from Receive: the top bar over [CashuRequestDetailBody]. */
@Composable
internal fun CashuRequestDetailPreviewPage(model: CashuRequestDetailModel, dark: Boolean = false) {
    CashuTheme(darkTheme = dark) {
        Scaffold(
            containerColor = MaterialTheme.colorScheme.background,
            topBar = {
                CashuRequestDetailTopBar(title = model.shareSubject, onClose = {}, onShare = {})
            },
        ) { padding ->
            CashuRequestDetailBody(
                model = model,
                actions = CashuRequestDetailActions(),
                modifier = Modifier.padding(padding),
            )
        }
    }
}

@Preview(name = "Cashu Request · any amount", widthDp = 360, heightDp = 752)
@Composable
private fun AnyAmountPreview() = CashuRequestDetailPreviewPage(CashuRequestSamples.AnyAmount)

@Preview(name = "Cashu Request · ₿21, connected", widthDp = 360, heightDp = 752)
@Composable
private fun AmountConnectedPreview() = CashuRequestDetailPreviewPage(CashuRequestSamples.AmountConnected)

@Preview(name = "Cashu Request · dark", widthDp = 360, heightDp = 752, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun DarkPreview() = CashuRequestDetailPreviewPage(CashuRequestSamples.AnyAmount, dark = true)

@Preview(name = "Cashu Request · large text", widthDp = 360, heightDp = 752, fontScale = 2f)
@Composable
private fun LargeTextPreview() = CashuRequestDetailPreviewPage(CashuRequestSamples.AnyAmount)
