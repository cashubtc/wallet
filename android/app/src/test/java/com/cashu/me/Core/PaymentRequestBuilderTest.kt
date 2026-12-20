package com.cashu.me.Core

import com.cashu.me.Models.CashuRequest
import com.cashu.me.Models.CashuRequestPayment
import java.util.Base64
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PaymentRequestBuilderTest {
    @Test
    fun nprofileEncodesPubkeyAndRelays() {
        val pubkeyHex = PUBLIC_KEY_HEX
        val nprofile = PaymentRequestBuilder.makeNprofile(
            pubkeyHex = pubkeyHex,
            relays = listOf("wss://relay.example"),
        )
        val decoded = Bech32.decode("nprofile", nprofile)

        assertEquals(0, decoded[0].toInt())
        assertEquals(32, decoded[1].toInt())
        assertEquals(pubkeyHex, decoded.copyOfRange(2, 34).hex())
        assertEquals(1, decoded[34].toInt())
        assertEquals("wss://relay.example".length, decoded[35].toInt())
    }

    @Test
    fun builderCreatesSwiftCompatibleCashuRequestEncoding() {
        val encoded = PaymentRequestBuilder.build(
            id = "request-id",
            amount = 42,
            unit = "sat",
            mints = listOf("https://mint.example"),
            description = "coffee",
            nostrPubkeyHex = PUBLIC_KEY_HEX,
            relays = listOf("wss://relay.example"),
        )

        assertEquals(
            "creqAp2FpanJlcXVlc3QtaWRhYRgqYXVjc2F0YXP2YW2BdGh0dHBzOi8vbWludC5leGFtcGxlYWRmY29mZmVlYXSBo2F0ZW5vc3RyYWF4Z25wcm9maWxlMXFxczhuMG54MG11YWV3YXYya3N4OTl3d3N1OXN3cTVtbG5kam1uM2dtOXZsOXEybXptdXAweHFwemRtaHh1ZTY5dWhoeWV0dnY5dWp1ZXRjdjlraHFtcjk5bXZ0NTRhZ4GCYW5iMTc=",
            encoded,
        )
        val cbor = Base64.getUrlDecoder().decode(encoded.removePrefix("creqA"))
        assertEquals(0xA7.toByte(), cbor.first())
    }

    @Test
    fun nfcBuilderOmitsRemoteTransportsAndPreservesTerms() {
        val encoded = PaymentRequestBuilder.buildNfc(
            id = "tap-1",
            amount = 42,
            unit = "sat",
            mints = listOf("https://mint.example"),
            description = "coffee",
        )

        val request = PaymentRequestDecoder.cashuPaymentRequestSummary(encoded)!!
        assertEquals(42L, request.amount)
        assertEquals("sat", request.unit)
        assertEquals(listOf("https://mint.example"), request.mints)
        // Six top-level CBOR fields: i, a, u, s, m, d. A transport-bearing
        // request has a seventh `t` field and starts with A7 instead.
        val cbor = Base64.getUrlDecoder().decode(encoded.removePrefix("creqA"))
        assertEquals(0xA6.toByte(), cbor.first())
    }

    @Test
    fun bitchatBuilderEncodesTransportKeysAndDecodesInSummary() {
        val encoded = PaymentRequestBuilder.buildBitchat(
            id = "ble-1",
            amount = 500,
            unit = "sat",
            mints = listOf("https://testnut.cashu.space"),
            description = "lunch",
            noisePublicKeyHex = PUBLIC_KEY_HEX,
            signingPublicKeyHex = PRIVATE_KEY_HEX,
        )

        val summary = PaymentRequestDecoder.cashuPaymentRequestSummary(encoded)!!
        assertEquals(500L, summary.amount)
        assertEquals("sat", summary.unit)
        assertEquals("lunch", summary.description)
        assertEquals(listOf("https://testnut.cashu.space"), summary.mints)
        assertEquals("ble-1", summary.requestId)
        assertEquals(PUBLIC_KEY_HEX, summary.bitchatTransport?.noisePublicKeyHex)
        assertEquals(PRIVATE_KEY_HEX, summary.bitchatTransport?.signingPublicKeyHex)
    }

    @Test
    fun cashuRequestLegacyPaymentIdsArePreservedAsZeroAmountPayments() {
        val request = CashuRequest(
            id = "abc",
            encoded = "creqA-test",
            createdAtEpochMillis = 1234,
            receivedPaymentIds = listOf("legacy-tx"),
        ).withLegacyPaymentFallback()

        assertEquals(
            listOf(CashuRequestPayment("legacy-tx", amount = 0, receivedAtEpochMillis = 1234)),
            request.receivedPayments,
        )
    }

    @Test
    fun nostrReadinessReturnsNormalizedDeliverableConfiguration() {
        val publicKey = PUBLIC_KEY_HEX

        val readiness = CashuRequestNostrReadiness.evaluate(
            isIdentityInitialized = true,
            publicKeyHex = publicKey,
            privateKeyHex = PRIVATE_KEY_HEX,
            relays = listOf(
                " https://not-a-relay.example ",
                " wss://relay.example ",
                "wss://relay.example",
                "ws://localhost:7777",
            ),
            listenerEnabled = true,
        )

        assertEquals(
            CashuRequestNostrReadiness.Ready(
                publicKeyHex = publicKey,
                relays = listOf("wss://relay.example", "ws://localhost:7777"),
            ),
            readiness,
        )
    }

    @Test
    fun nostrReadinessNamesNostrKeySettingForMissingKeyMaterial() {
        val readiness = CashuRequestNostrReadiness.evaluate(
            isIdentityInitialized = true,
            publicKeyHex = "not-a-key",
            privateKeyHex = null,
            relays = listOf("wss://relay.example"),
            listenerEnabled = true,
        )

        assertEquals(
            CashuRequestNostrReadiness.Blocked(
                "Your Nostr key isn't ready. Check it under Nostr in Settings, then try again.",
            ),
            readiness,
        )
    }

    @Test
    fun nostrReadinessNamesRelaySettingWhenNoUsableRelayExists() {
        val readiness = CashuRequestNostrReadiness.evaluate(
            isIdentityInitialized = true,
            publicKeyHex = PUBLIC_KEY_HEX,
            privateKeyHex = PRIVATE_KEY_HEX,
            relays = listOf("", "https://relay.example", "wss://"),
            listenerEnabled = true,
        )

        assertEquals(
            CashuRequestNostrReadiness.Blocked(
                "No usable Nostr relay is configured. Add a ws:// or wss:// relay under Nostr in Settings, then try again.",
            ),
            readiness,
        )
    }

    @Test
    fun nostrReadinessKeepsRequestBuildableWhenListeningIsOff() {
        val readiness = CashuRequestNostrReadiness.evaluate(
            isIdentityInitialized = true,
            publicKeyHex = PUBLIC_KEY_HEX,
            privateKeyHex = PRIVATE_KEY_HEX,
            relays = listOf("wss://relay.example"),
            listenerEnabled = false,
        )

        assertEquals(
            CashuRequestNostrReadiness.Blocked(
                "Cashu Request listening is off. Turn on Listen for payment requests under Privacy in Settings, then try again.",
                requestConfiguration = CashuRequestNostrReadiness.RequestConfiguration(
                    publicKeyHex = PUBLIC_KEY_HEX,
                    relays = listOf("wss://relay.example"),
                ),
            ),
            readiness,
        )
    }

    @Test
    fun listenerDisabledReadinessUsesRequestDetailNotice() {
        val readiness = CashuRequestNostrReadiness.evaluate(
            isIdentityInitialized = true,
            publicKeyHex = PUBLIC_KEY_HEX,
            privateKeyHex = PRIVATE_KEY_HEX,
            relays = listOf("wss://relay.example"),
            listenerEnabled = false,
        )

        assertEquals(
            CashuRequestNostrReadiness.DeliveryNotice(
                title = "Payment requests are off",
                message = "You can share this request, but this wallet won't receive payments until you turn on Listen for payment requests under Privacy in Settings.",
            ),
            readiness.deliveryNoticeOrNull(),
        )
    }

    private companion object {
        private const val PRIVATE_KEY_HEX = "0000000000000000000000000000000000000000000000000000000000000001"
        // x-only public key of PRIVATE_KEY_HEX (the secp256k1 generator point).
        private const val PUBLIC_KEY_HEX =
            "79be667ef9dcbbac55a06295ce870b07029bfcdb2dce28d959f2815b16f81798"

        private fun ByteArray.hex(): String = joinToString("") { "%02x".format(it) }
    }
}
