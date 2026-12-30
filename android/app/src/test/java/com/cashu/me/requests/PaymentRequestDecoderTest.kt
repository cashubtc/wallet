package com.cashu.me.requests

import com.cashu.me.model.PaymentMethodKind
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PaymentRequestDecoderTest {
    @Test
    fun lightningSchemeIsNormalized() {
        val request = "lightning:lnbc10u1ptest"
        assertTrue(PaymentRequestParser.normalizeLightningRequest(request).startsWith("lnbc"))
    }

    @Test
    fun lightningDoubleSlashSchemeIsNormalized() {
        val request = "lightning://lnbc10u1ptest"
        assertEquals("lnbc10u1ptest", PaymentRequestParser.normalizeLightningRequest(request))
    }

    @Test
    fun rawBolt11PrefixIsRecognizedByLightningParser() {
        val parsed = LightningRequestParser.parse("lnbc10u1ptest")
        assertEquals(PaymentMethodKind.Bolt11, parsed.method)
        assertEquals("lnbc10u1ptest", parsed.request)
        assertEquals(1_000L, parsed.amountSats)
    }

    @Test
    fun bolt11AmountParserStopsAtMultiplierUnit() {
        val parsed = LightningRequestParser.parse(
            "lnbc2500u1pvjluezsp5zyg3zyg3zyg3zyg3zyg3zyg3zyg3zyg3zyg3zyg3zyg3zyg3zygspp5qqqsyqcyq5rqwzqfqqqsyqcyq5rqwzqfqqqsyqcyq5rqwzqfqypqdq5xysxxatsyp3k7enxv4jsxqzpu9qrsgquk0rl77nj30yxdy8j9vdx85fkpmdla2087ne0xh8nhedh8w27kyke0lp53ut353s06fv3qfegext0eh0ymjpf39tuven09sam30g4vgpfna3rh",
        )

        assertEquals(PaymentMethodKind.Bolt11, parsed.method)
        assertEquals(250_000L, parsed.amountSats)
    }

    @Test
    fun rawAndSchemedBolt12PrefixesAreRecognizedByLightningParser() {
        assertEquals(AmountlessBolt12Offer, LightningRequestParser.parseBolt12Offer(AmountlessBolt12Offer)?.request)
        assertEquals(
            AmountlessBolt12Offer,
            LightningRequestParser.parseBolt12Offer("lightning://$AmountlessBolt12Offer")?.request,
        )
        assertEquals(
            PaymentMethodKind.Bolt12,
            LightningRequestParser.parse("lightning:$AmountlessBolt12Offer").method,
        )
    }

    @Test
    fun bitcoinUriLightningQueryIsExtracted() {
        val request = "bitcoin:bc1qw508d6qejxtdg4y5r3zarvary0c5xw7kygt080?lightning=lnbc10u1ptest"
        assertTrue(PaymentRequestDecoder.encodedLightningRequest(request)?.startsWith("lnbc") == true)
    }

    @Test
    fun bitcoinUriLightningInvoiceQueryIsExtractedAndDecoded() {
        val request = "bitcoin:bc1qw508d6qejxtdg4y5r3zarvary0c5xw7kygt080?lightninginvoice=lightning%3Alnbc10u1ptest"
        assertEquals("lnbc10u1ptest", PaymentRequestDecoder.encodedLightningRequest(request))
    }

    @Test
    fun cashuPaymentRequestQueryIsExtractedFromBitcoinUri() {
        val request = "bitcoin:bc1qw508d6qejxtdg4y5r3zarvary0c5xw7kygt080?creq=creqa-test"
        assertTrue(PaymentRequestDecoder.encodedCashuPaymentRequest(request) == "creqa-test")
    }

    @Test
    fun rawAndWrappedCashuPaymentRequestsAreExtracted() {
        assertEquals("creqa-test", PaymentRequestDecoder.encodedCashuPaymentRequest("creqa-test"))
        assertEquals("creqb1-test", PaymentRequestDecoder.encodedCashuPaymentRequest("cashu:creqb1-test"))
        assertEquals("creqa-test", PaymentRequestDecoder.encodedCashuPaymentRequest("cashu://creqa-test"))
    }

    @Test
    fun cdkCompatibleLegacyCashuRequestsNormalizePrefixAndPadding() {
        assertEquals("creqAabc=", PaymentRequestDecoder.cdkCompatibleCashuPaymentRequest("CREQAabc"))
        assertEquals("creqAabc=", PaymentRequestDecoder.cdkCompatibleCashuPaymentRequest("cashu:creqAabc"))
        assertEquals("CREQB1abc", PaymentRequestDecoder.cdkCompatibleCashuPaymentRequest("CREQB1abc"))
    }

    @Test
    fun locallyBuiltLegacyCashuRequestsDecodeWithoutCdkFallback() {
        val encoded = PaymentRequestBuilder.build(
            id = "local-request",
            amount = 7,
            unit = "sat",
            mints = listOf("http://localhost:3339"),
            description = "Local request",
            nostrPubkeyHex = "1".repeat(64),
            relays = emptyList(),
        )

        val decoded = PaymentRequestDecoder.decode(
            encoded,
            includeCashuPaymentRequests = true,
        ) as? PaymentRequestDecodeResult.CashuPaymentRequest

        assertEquals(7L, decoded?.summary?.amount)
        assertEquals("sat", decoded?.summary?.unit)
        assertEquals("Local request", decoded?.summary?.description)
        assertEquals(listOf("http://localhost:3339"), decoded?.summary?.mints)
    }

    @Test
    fun cashuWrappedTokensAreExtracted() {
        assertEquals("cashuA-test-token", TokenParser.extractToken("cashu:cashuA-test-token"))
        assertEquals("cashuB-test-token", TokenParser.extractToken("cashu://cashuB-test-token"))
    }

    @Test
    fun decodeRecognizesHumanReadableLightningAddress() {
        val decoded = PaymentRequestDecoder.decode("alice@example.com")
        assertEquals(PaymentRequestDecodeResult.LightningAddress("alice@example.com"), decoded)
    }

    @Test
    fun decodeRecognizesRealAmountlessBolt12Offer() {
        val decoded = PaymentRequestDecoder.decode(AmountlessBolt12Offer)

        assertTrue(decoded is PaymentRequestDecodeResult.Bolt12)
        assertEquals(null, (decoded as PaymentRequestDecodeResult.Bolt12).amountSats)
        assertEquals(
            AmountlessBolt12Offer,
            PaymentRequestDecoder.encodedLightningRequest("lightning:$AmountlessBolt12Offer"),
        )
    }

    @Test
    fun bolt12TextEnvelopeNormalizesUppercaseAndContinuation() {
        val continued = AmountlessBolt12Offer.take(32) + "+\n " + AmountlessBolt12Offer.drop(32)
        val compactContinuation = AmountlessBolt12Offer.take(32) + "+" + AmountlessBolt12Offer.drop(32)

        assertEquals(
            AmountlessBolt12Offer,
            PaymentRequestDecoder.encodedLightningRequest(AmountlessBolt12Offer.uppercase()),
        )
        assertEquals(
            AmountlessBolt12Offer,
            PaymentRequestDecoder.encodedLightningRequest(continued),
        )
        assertEquals(
            AmountlessBolt12Offer,
            PaymentRequestDecoder.encodedLightningRequest(compactContinuation),
        )
        assertEquals(
            null,
            PaymentRequestDecoder.encodedLightningRequest("L${AmountlessBolt12Offer.drop(1)}"),
        )
        assertNull(LightningRequestParser.parseBolt12Offer("lno1ptest"))
    }

    @Test
    fun decodeRecognizesPlainBitcoinAddress() {
        val decoded = PaymentRequestDecoder.decode("1BoatSLRHtKNngkdXEeobR76b53LETtpyT")
        assertEquals(PaymentRequestDecodeResult.Onchain("1BoatSLRHtKNngkdXEeobR76b53LETtpyT"), decoded)
    }

    @Test
    fun lightningAddressIsNotBitcoinAddress() {
        assertTrue(!PaymentRequestParser.isBitcoinAddress("user@example.com"))
    }

    private companion object {
        const val AmountlessBolt12Offer =
            "lno1pgqpvggr25nht4nyqrgtnhxltctkdsfrf3myhj008f6fyulf4tplmarx8hxq"
    }

    // iOS parity: `PaymentRequestDisplayTests` in ScanRouterTests.swift.
    @Test
    fun caseInsensitiveRequestsFromUppercaseQrCodesShowLowercase() {
        assertEquals(
            "lnbc1p4t…u02s3t",
            PaymentRequestDecoder.displayRequest(
                " LNBC1P4T40C2PP5ARHNG9C7QPU02S3T ",
                PaymentRequestDecodeResult.Bolt11(amountSats = null, description = null),
            ),
        )
        assertEquals(
            "lno1pgqpvggr",
            PaymentRequestDecoder.displayRequest(
                "LNO1PGQPVGGR",
                PaymentRequestDecodeResult.Bolt12(amountSats = null, description = null),
            ),
        )
        val address = "BC1QW508D6QEJXTDG4Y5R3ZARVARY0C5XW7KV8F3T4"
        assertEquals(
            "bc1qw508…v8f3t4",
            PaymentRequestDecoder.displayRequest(address, PaymentRequestDecodeResult.Onchain(address)),
        )
    }

    @Test
    fun bip21UrisShowTheirShortenedAddress() {
        val address = "tb1qs0yjxhh2yyfzqwq6dgr4vxhsdewwvpsrstl8rzh0sxmrhy4nr7cqfd3636"
        listOf(
            "bitcoin:$address?amount=0.0003",
            "BITCOIN:${address.uppercase()}?AMOUNT=0.0003",
            "bitcoin://$address?label=Shop&amount=0.0003",
        ).forEach { uri ->
            assertEquals(
                uri,
                "tb1qs0yj…fd3636",
                PaymentRequestDecoder.displayRequest(uri, PaymentRequestDecodeResult.Onchain(address)),
            )
        }
    }

    @Test
    fun caseSensitiveRequestsKeepTheirCase() {
        val base58 = "1BvBMSEYstWetqTFn5Au4m4GFg7xJaNVN2"
        assertEquals(
            "1BvBMSEY…JaNVN2",
            PaymentRequestDecoder.displayRequest(base58, PaymentRequestDecodeResult.Onchain(base58)),
        )
        assertEquals(
            "creqApAy…9ydHOB",
            PaymentRequestDecoder.displayRequest(
                "creqApAyloADebbdfhZHRyYW5zcG9ydHOB",
                PaymentRequestDecodeResult.Unrecognized,
            ),
        )
    }

    @Test
    fun lightningAddressesStayWhole() {
        val address = "Satoshi.Nakamoto@lightning.example.com"
        assertEquals(
            address,
            PaymentRequestDecoder.displayRequest(address, PaymentRequestDecodeResult.LightningAddress(address)),
        )
    }

    @Test
    fun decodeCallsInvoiceDecoderOnceAndCachesAcrossEntryPoints() {
        val calls = AtomicInteger(0)
        val invoice = "lnbc2500u1cachetestinvoice"
        PaymentRequestDecoder.setInvoiceDecoderForTesting { normalized ->
            calls.incrementAndGet()
            if (normalized == invoice) {
                DecodedInvoiceSnapshot(
                    paymentMethod = PaymentMethodKind.Bolt11,
                    amountMsat = 250_000_000L,
                    description = "Coffee",
                )
            } else {
                null
            }
        }
        try {
            val expected = PaymentRequestDecodeResult.Bolt11(amountSats = 250_000L, description = "Coffee")
            assertEquals(expected, PaymentRequestDecoder.decode(invoice))
            assertEquals("decode() must invoke decodeInvoice once, not twice", 1, calls.get())

            assertEquals(expected, PaymentRequestDecoder.decode(invoice))
            assertEquals(expected, PaymentRequestDecoder.decode("lightning:$invoice"))
            assertEquals(
                expected,
                PaymentRequestDecoder.decode(
                    "bitcoin:bc1qw508d6qejxtdg4y5r3zarvary0c5xw7kygt080?lightning=$invoice",
                ),
            )
            assertEquals("Coffee", PaymentRequestDecoder.description(invoice))
            assertEquals(invoice, PaymentRequestDecoder.encodedLightningRequest(invoice))
            assertEquals(PaymentMethodKind.Bolt11, PaymentRequestParser.paymentMethod(invoice))
            assertEquals("cached invoice lookups must not re-enter decodeInvoice", 1, calls.get())
        } finally {
            PaymentRequestDecoder.setInvoiceDecoderForTesting(null)
        }
    }

    @Test
    fun invalidInvoicesAreNegativelyCachedForRepeatedLookups() {
        val calls = AtomicInteger(0)
        PaymentRequestDecoder.setInvoiceDecoderForTesting {
            calls.incrementAndGet()
            null
        }
        try {
            val address = "bc1qw508d6qejxtdg4y5r3zarvary0c5xw7kygt080"
            assertNull(PaymentRequestDecoder.description(address))
            assertNull(PaymentRequestDecoder.description(address))
            assertNull(PaymentRequestDecoder.description(address))
            assertEquals(1, calls.get())
        } finally {
            PaymentRequestDecoder.setInvoiceDecoderForTesting(null)
        }
    }

    @Test
    fun invoiceCacheEvictsLeastRecentlyUsedEntriesBeyondCapacity() {
        val calls = AtomicInteger(0)
        PaymentRequestDecoder.setInvoiceDecoderForTesting { normalized ->
            calls.incrementAndGet()
            if (normalized.startsWith("lnbc-cache-")) {
                DecodedInvoiceSnapshot(
                    paymentMethod = PaymentMethodKind.Bolt11,
                    amountMsat = 21_000L,
                    description = normalized,
                )
            } else {
                null
            }
        }
        try {
            val capacity = PaymentRequestDecoder.INVOICE_CACHE_CAPACITY
            for (index in 0..capacity) {
                val key = "lnbc-cache-$index"
                assertEquals(
                    PaymentRequestDecodeResult.Bolt11(amountSats = 21L, description = key),
                    PaymentRequestDecoder.decode(key),
                )
            }
            assertEquals(capacity + 1, calls.get())

            // Most recently used entry remains cached.
            assertEquals("lnbc-cache-$capacity", PaymentRequestDecoder.description("lnbc-cache-$capacity"))
            assertEquals(capacity + 1, calls.get())

            // Least recently used entry was evicted and re-decodes cleanly.
            assertEquals("lnbc-cache-0", PaymentRequestDecoder.description("lnbc-cache-0"))
            assertEquals(capacity + 2, calls.get())
        } finally {
            PaymentRequestDecoder.setInvoiceDecoderForTesting(null)
        }
    }
}
