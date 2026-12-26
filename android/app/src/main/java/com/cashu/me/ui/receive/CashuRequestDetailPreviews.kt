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
 * of the page's Nearby and Tap lines and of what it says about the request.
 */
internal object CashuRequestSamples {
    // A real-shaped NUT-18 request, so the QR has a realistic density.
    private const val Encoded =
        "creqApWF0gaNhdGVub3N0cmFheKlucHJvZmlsZTFxeTI4d3VtbjhnaGo3dW45ZDNzaGp0bnl2OWtoMnVld2Q5aHN6OW1od2Rl" +
            "bjV0ZTB3ZmprY2N0ZTljdXJ4dmVuOWVlaHFjdHJ2NWhzenJ0aHdkZW41dGUwZGVoaHh0bnZkYWtxcWd5ZGFxeTdjdXJrNDM5" +
            "eWtwdGt5c3Y3dWRoZGh1NjhzdWNtMjk1YWtxZWZkZWhrZjBkNDk1Y3d1bmw1YWeBgmFuYjE3YWloYjdhYTc3ZmE0YWEzZjY0"

    private const val LongMint = "mint.northwind-industries.example"

    private val Visible = BitchatSamples.Broadcasting

    /** What a request that can still be changed shows: its amount and its mint. */
    private fun facts(
        amount: String? = null,
        mint: String = "Example Mint",
        description: String? = null,
        received: String? = null,
    ) = CashuRequestFacts(
        choices = listOf(
            CashuRequestChoice(CashuRequestChoice.Field.Amount, amount ?: "Set an amount", isPrompt = amount == null),
            CashuRequestChoice(CashuRequestChoice.Field.Mint, mint),
        ),
        description = description,
        received = received,
    )

    /** Any amount: Tap asks for one, Nearby is visible. The common case. */
    val AnyAmount = CashuRequestDetailModel(
        encoded = Encoded,
        shareSubject = "Cashu Request",
        tap = TapReceiveLook.NeedsAmount,
        tapAction = TapAction.AddAmount,
        nearby = NearbyReceiveLook.Visible,
        nearbyState = Visible,
        facts = facts(),
        canRegenerate = true,
    )

    /** ₿21 asked for: Tap is ready and a payer has connected over Nearby. */
    val AmountConnected = AnyAmount.copy(
        tap = TapReceiveLook.Ready,
        tapAction = TapAction.None,
        nearbyState = Visible.copy(phase = BitchatReceivePhase.Connected, senderNickname = "Brave Heron"),
        facts = facts(amount = "₿21"),
    )

    /** A phone without NFC card emulation: Nearby alone. */
    val NoNfc = AnyAmount.copy(tap = TapReceiveLook.Hidden, tapAction = TapAction.None, facts = facts(amount = "₿21"))

    /** NFC switched off: Tap says so and opens the switch. */
    val NfcOff = AnyAmount.copy(
        tap = TapReceiveLook.NfcOff,
        tapAction = TapAction.OpenNfcSettings,
        facts = facts(amount = "₿21"),
    )

    /** No default mint, and Nearby waiting for Bluetooth permission. */
    val NeedsSetup = AnyAmount.copy(
        tap = TapReceiveLook.NeedsDefaultMint,
        tapAction = TapAction.None,
        nearby = NearbyReceiveLook.NeedsPermission,
        nearbyState = Visible.copy(phase = BitchatReceivePhase.PermissionRequired),
        facts = facts(amount = "₿21"),
    )

    /**
     * A reusable invoice opened from History after two payments: no way to
     * pay by tap or nearby (so neither line), nothing to change, a
     * description and the total.
     */
    val ReusableReceived = CashuRequestDetailModel(
        encoded = "lno1pgqpvggzfyqv8gg09k4q35tc5mkmzr7re2nm20gw5qp5d08r3w5s6zzu4t5q",
        shareSubject = "Reusable Invoice",
        facts = CashuRequestFacts(
            line = "Any amount to $LongMint",
            description = "Coffee tips for the stall by the station, thank you!",
            received = "₿1,234 received",
        ),
    )

    /** An ecash request whose New Request failed, with its delivery switched off. */
    val DeliveryOffWithError = AnyAmount.copy(
        deliveryNoticeTitle = "Payment requests are off",
        deliveryNoticeMessage = "You can share this request, but this wallet won't receive payments until you " +
            "turn on Listen for payment requests under Privacy in Settings.",
        facts = facts(description = "Coffee"),
        regenerateError = "Your Nostr key isn't ready. Check it under Nostr in Settings, then try again.",
    )

    /**
     * The worst case: a long Nearby name and a long payer's name connected, a
     * long mint, a long description and a total, with Tap ready.
     */
    val LongNamesConnected = AnyAmount.copy(
        tap = TapReceiveLook.Ready,
        tapAction = TapAction.None,
        nearbyState = Visible.copy(
            localNickname = "The Extraordinarily Long Named Stall",
            phase = BitchatReceivePhase.Connected,
            senderNickname = "Bartholomew Featherstonehaugh",
        ),
        facts = facts(
            amount = "₿21,000",
            mint = LongMint,
            description = "Coffee tips for the stall by the station, thank you!",
            received = "₿1,234,567 received",
        ),
    )

    /** Bluetooth off with a long mint: the radar's setup line at large text. */
    val LongNamesBluetoothOff = AnyAmount.copy(
        nearby = NearbyReceiveLook.BluetoothOff,
        nearbyState = Visible.copy(
            localNickname = "The Extraordinarily Long Named Stall",
            phase = BitchatReceivePhase.BluetoothOff,
        ),
        facts = facts(mint = LongMint),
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
