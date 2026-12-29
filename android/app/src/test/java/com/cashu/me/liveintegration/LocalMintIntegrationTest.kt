package com.cashu.me.liveintegration

import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import com.cashu.me.model.PaymentMethodKind
import com.cashu.me.requests.LightningRequestParser
import com.cashu.me.requests.PaymentRequestBuilder
import com.cashu.me.requests.PaymentRequestDecodeResult
import com.cashu.me.requests.PaymentRequestDecoder
import com.cashu.me.requests.TokenParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class LocalMintIntegrationTest {
    private val json = Json { ignoreUnknownKeys = true }
    private val nutshellMintUrl: String =
        System.getProperty("cashu.nutshellMintUrl") ?: "http://localhost:3338"
    private val cdkMintUrl: String =
        System.getProperty("cashu.cdkMintUrl") ?: "http://localhost:3339"

    @Test
    fun localMintInfoEndpointsExposeExpectedCapabilities() = runBlocking {
        assumeLiveMintTask()
        assertMintEndpointReady(nutshellMintUrl)
        assertMintEndpointReady(cdkMintUrl)

        val nutshell = getJson(nutshellMintUrl, "/v1/info")
        assertTrue(PaymentMethodKind.Bolt11.rawValue in nutshell.paymentMethods("4"))
        assertTrue("sat" in nutshell.paymentUnits("4"))

        val cdk = getJson(cdkMintUrl, "/v1/info")
        assertEquals("CDK Test Mint", cdk["name"]?.jsonPrimitive?.contentOrNull)
        val cdkMethods = cdk.paymentMethods("4")
        assertTrue(PaymentMethodKind.Bolt11.rawValue in cdkMethods)
        assertTrue(PaymentMethodKind.Bolt12.rawValue in cdkMethods)
        assertTrue(PaymentMethodKind.Onchain.rawValue in cdkMethods)
        val cdkUnits = cdk.paymentUnits("4") + cdk.paymentUnits("5")
        assertTrue("sat" in cdkUnits)
        assertTrue("usd" in cdkUnits)
        assertTrue(cdkUnits.size > 1)
    }

    @Test
    fun localMintKeysetsExposeSatAndUsdCoverage() {
        assumeLiveMintTask()

        val nutshellUnits = keysetUnits(nutshellMintUrl)
        assertTrue(nutshellUnits.contains("sat"))

        val cdkUnits = keysetUnits(cdkMintUrl)
        assertTrue(cdkUnits.contains("sat"))
        assertTrue(cdkUnits.contains("usd"))
    }

    @Test
    fun localMintQuoteEndpointsCreateBolt11QuotesForNutshellAndCdk() {
        assumeLiveMintTask()

        val nutshellQuote = postJson(
            mintUrl = nutshellMintUrl,
            path = "/v1/mint/quote/bolt11",
            body = """{"amount":12,"unit":"sat"}""",
        )
        assertMintQuote(nutshellQuote, amount = 12, unit = "sat")
        assertEquals(
            PaymentMethodKind.Bolt11,
            LightningRequestParser.parse(nutshellQuote.requiredString("request")).method,
        )

        val cdkQuote = postJson(
            mintUrl = cdkMintUrl,
            path = "/v1/mint/quote/bolt11",
            body = """{"amount":12,"unit":"sat"}""",
        )
        assertMintQuote(cdkQuote, amount = 12, unit = "sat")
        assertEquals(
            PaymentMethodKind.Bolt11,
            LightningRequestParser.parse(cdkQuote.requiredString("request")).method,
        )
    }

    @Test
    fun cdkQuoteEndpointsCoverBolt12OnchainAndMultiUnit() {
        assumeLiveMintTask()
        val pubkey = "02aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"

        val bolt12 = postJson(
            mintUrl = cdkMintUrl,
            path = "/v1/mint/quote/bolt12",
            body = """{"unit":"sat","pubkey":"$pubkey"}""",
        )
        assertNotNull(bolt12.quoteId())
        val offer = bolt12.requiredString("request")
        assertEquals(PaymentMethodKind.Bolt12, LightningRequestParser.parse(offer).method)

        val onchain = postJson(
            mintUrl = cdkMintUrl,
            path = "/v1/mint/quote/onchain",
            body = """{"amount":11,"unit":"sat","pubkey":"$pubkey"}""",
        )
        assertMintQuote(onchain, amount = 11, unit = "sat", requireAmount = false)
        assertTrue(onchain.requiredString("request").startsWith("bcrt", ignoreCase = true))

        val usdQuote = postJson(
            mintUrl = cdkMintUrl,
            path = "/v1/mint/quote/bolt11",
            body = """{"amount":125,"unit":"usd"}""",
        )
        assertMintQuote(usdQuote, amount = 125, unit = "usd")
        assertEquals(
            PaymentMethodKind.Bolt11,
            LightningRequestParser.parse(usdQuote.requiredString("request")).method,
        )
    }

    @Test
    fun cdkMeltQuoteEndpointsCoverBolt12AndOnchain() {
        assumeLiveMintTask()
        val pubkey = "02aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"

        // A bolt12 mint quote hands back a reusable offer we can melt against.
        val offer = postJson(
            mintUrl = cdkMintUrl,
            path = "/v1/mint/quote/bolt12",
            body = """{"unit":"sat","pubkey":"$pubkey"}""",
        ).requiredString("request")
        assertEquals(PaymentMethodKind.Bolt12, LightningRequestParser.parse(offer).method)

        // The offer is amountless, so the melt amount rides in the options.
        val bolt12Melt = postJson(
            mintUrl = cdkMintUrl,
            path = "/v1/melt/quote/bolt12",
            body = """{"request":"$offer","unit":"sat","options":{"amountless":{"amount_msat":21000}}}""",
        )
        assertNotNull(bolt12Melt.quoteId())
        assertEquals(21L, bolt12Melt["amount"]?.jsonPrimitive?.longOrNull)
        assertTrue(bolt12Melt.requiredString("state").equals("UNPAID", ignoreCase = true))

        // An onchain mint quote hands back a regtest address to melt to.
        val address = postJson(
            mintUrl = cdkMintUrl,
            path = "/v1/mint/quote/onchain",
            body = """{"amount":75,"unit":"sat","pubkey":"$pubkey"}""",
        ).requiredString("request")
        assertTrue(address.startsWith("bcrt", ignoreCase = true))

        val onchainMelt = postJson(
            mintUrl = cdkMintUrl,
            path = "/v1/melt/quote/onchain",
            body = """{"request":"$address","unit":"sat","amount":50}""",
        )
        assertNotNull(onchainMelt.quoteId())
        assertEquals(50L, onchainMelt["amount"]?.jsonPrimitive?.longOrNull)
        assertTrue(onchainMelt.requiredString("state").equals("UNPAID", ignoreCase = true))
        assertFalse(onchainMelt["fee_options"]?.jsonArray.orEmpty().isEmpty())
    }

    @Test
    fun androidParsersHandleLocalCashuRequestsAndTokenPrefixes() {
        assumeLiveMintTask()

        val cashuRequest = PaymentRequestBuilder.build(
            id = "local-cdk-request",
            amount = 7,
            unit = "sat",
            mints = listOf(cdkMintUrl),
            description = "Local CDK cashu request",
            nostrPubkeyHex = "1".repeat(64),
            relays = emptyList(),
        )
        val decoded = PaymentRequestDecoder.decode(
            cashuRequest,
            includeCashuPaymentRequests = true,
        ) as? PaymentRequestDecodeResult.CashuPaymentRequest

        assertNotNull(decoded)
        assertEquals(7L, decoded?.summary?.amount)
        assertEquals("sat", decoded?.summary?.unit)
        assertEquals(listOf(cdkMintUrl), decoded?.summary?.mints)
        assertEquals("cashuBtest", TokenParser.extractToken("cashu://cashuBtest"))
        assertNull(TokenParser.extractToken(cashuRequest))
    }

    private fun assumeLiveMintTask() {
        assumeTrue(
            "Run with :app:androidLocalMintIntegrationTest to enable live local mint coverage.",
            System.getProperty("cashu.localMintIntegration") == "true",
        )
    }

    private fun assertMintEndpointReady(mintUrl: String) {
        val connection = (URL("$mintUrl/v1/info").openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 2_000
            readTimeout = 2_000
        }
        try {
            assertTrue("Mint endpoint is not ready: $mintUrl", connection.responseCode in 200..299)
        } finally {
            connection.disconnect()
        }
    }

    private fun keysetUnits(mintUrl: String): Set<String> {
        val keysets = getJson(mintUrl, "/v1/keys")["keysets"]?.jsonArray.orEmpty()
        assertTrue("Expected at least one keyset for $mintUrl", keysets.isNotEmpty())
        return keysets.mapNotNull { keyset ->
            runCatching { keyset.jsonObject["unit"]?.jsonPrimitive?.contentOrNull }.getOrNull()
        }.toSet()
    }

    private fun JsonObject.paymentMethods(nutNumber: String): Set<String> =
        nutMethodFields(nutNumber)
            .mapNotNull { it["method"]?.jsonPrimitive?.contentOrNull?.lowercase() }
            .toSet()

    private fun JsonObject.paymentUnits(nutNumber: String): Set<String> =
        nutMethodFields(nutNumber)
            .map { it["unit"]?.jsonPrimitive?.contentOrNull ?: "sat" }
            .toSet()

    private fun JsonObject.nutMethodFields(nutNumber: String): List<JsonObject> {
        val nut = this["nuts"]?.jsonObject?.get(nutNumber)?.jsonObject ?: return emptyList()
        if (nut["disabled"]?.jsonPrimitive?.booleanOrNull == true) return emptyList()
        return nut["methods"]?.jsonArray.orEmpty().map { it.jsonObject }
    }

    private fun assertMintQuote(
        fields: JsonObject,
        amount: Long,
        unit: String,
        requireAmount: Boolean = true,
    ) {
        assertNotNull(fields.quoteId())
        assertTrue(fields.requiredString("request").isNotBlank())
        val responseAmount = fields["amount"]?.jsonPrimitive?.longOrNull
        if (requireAmount || responseAmount != null) {
            assertEquals(amount, responseAmount)
        }
        assertEquals(unit, fields["unit"]?.jsonPrimitive?.contentOrNull)
        fields["state"]?.jsonPrimitive?.contentOrNull?.let { state ->
            assertTrue(state.equals("UNPAID", ignoreCase = true) || state.equals("PENDING", ignoreCase = true))
        }
    }

    private fun getJson(mintUrl: String, path: String): JsonObject = requestJson(mintUrl, path)

    private fun postJson(mintUrl: String, path: String, body: String): JsonObject =
        requestJson(mintUrl, path, method = "POST", body = body)

    private fun requestJson(
        mintUrl: String,
        path: String,
        method: String = "GET",
        body: String? = null,
    ): JsonObject {
        val connection = (URL("$mintUrl$path").openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 3_000
            // Quote creation includes backend work, not just a loopback read.
            // Match the payment fixture's bounded upstream request timeout.
            readTimeout = 30_000
            if (body != null) {
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
            }
        }
        try {
            if (body != null) {
                connection.outputStream.use { output ->
                    output.write(body.toByteArray(Charsets.UTF_8))
                }
            }
            val responseBody = responseBody(connection)
            assertTrue(
                "$method $mintUrl$path returned HTTP ${connection.responseCode}: $responseBody",
                connection.responseCode in 200..299,
            )
            return json.parseToJsonElement(responseBody).jsonObject
        } catch (error: SocketTimeoutException) {
            throw AssertionError("$method $path exceeded the local mint request deadline", error)
        } finally {
            connection.disconnect()
        }
    }

    private fun responseBody(connection: HttpURLConnection): String {
        val stream = if (connection.responseCode in 200..299) connection.inputStream else connection.errorStream
        return stream?.bufferedReader()?.use { it.readText() }.orEmpty()
    }

    private fun JsonObject.quoteId(): String? =
        this["quote"]?.jsonPrimitive?.contentOrNull ?: this["id"]?.jsonPrimitive?.contentOrNull

    private fun JsonObject.requiredString(name: String): String =
        this[name]?.jsonPrimitive?.contentOrNull ?: error("Missing JSON field: $name")
}
