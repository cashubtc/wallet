package com.cashu.me.Core.NfcReceive

import com.cashu.me.Models.CashuRequest
import com.cashu.me.Models.CashuRequestPayment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NfcReceiveTermsTest {
    @Test
    fun `nfc receive requires a positive request amount`() {
        assertTrue(!request(amount = null).canReceiveByNfc())
        assertTrue(!request(amount = 0).canReceiveByNfc())
        assertTrue(request(amount = 1).canReceiveByNfc())
    }

    @Test
    fun `reusable cashu request remains available for another tap after payment`() {
        assertTrue(request(amount = 1).shouldOfferNfcReceive())
        assertTrue(paidRequest().shouldOfferNfcReceive())
        assertTrue(paidRequest().canReceiveByNfc())
        assertTrue(!paidRequest().copy(quoteKind = "bolt11").shouldOfferNfcReceive())
    }

    @Test
    fun `selected mint is received directly`() {
        val request = request(mints = listOf("https://mint.example/"))
        assertEquals(
            NfcSettlementRoute.Direct,
            validateNfcReceiveTerms(request, "https://mint.example", "sat", 21, "https://active.example"),
        )
    }

    @Test
    fun `any mint request routes foreign token to settlement mint`() {
        assertEquals(
            NfcSettlementRoute.Foreign,
            validateNfcReceiveTerms(request(), "https://foreign.example", "sat", 21, "https://active.example"),
        )
    }

    @Test
    fun `any mint request receives active mint directly`() {
        assertEquals(
            NfcSettlementRoute.Direct,
            validateNfcReceiveTerms(request(), "https://active.example/", "sat", 21, "https://active.example"),
        )
    }

    @Test
    fun `strict request rejects active mint when it is not allowed`() {
        val failure = runCatching {
            validateNfcReceiveTerms(
                request(mints = listOf("https://accepted.example")),
                "https://active.example/",
                "sat",
                21,
                "https://active.example",
            )
        }.exceptionOrNull()
        assertTrue(failure is IllegalArgumentException)
        assertTrue(failure?.message.orEmpty().contains("selected mint"))
    }

    @Test
    fun `fixed amount rejects insufficient token`() {
        val failure = runCatching {
            validateNfcReceiveTerms(request(amount = 21), "https://active.example", "sat", 20, "https://active.example")
        }.exceptionOrNull()
        assertTrue(failure?.message.orEmpty().contains("at least 21"))
    }

    @Test
    fun `strict request rejects foreign mint`() {
        val failure = runCatching {
            validateNfcReceiveTerms(
                request(mints = listOf("https://accepted.example")),
                "https://foreign.example",
                "sat",
                21,
                "https://active.example",
            )
        }.exceptionOrNull()
        assertTrue(failure?.message.orEmpty().contains("selected mint"))
    }

    @Test
    fun `open request rejects unknown foreign mint when known-mint policy is required`() {
        val failure = runCatching {
            validateNfcReceiveTerms(
                request(),
                "https://unknown.example",
                "sat",
                21,
                "https://active.example",
                requireKnownForeignMint = true,
                isMintKnown = { false },
            )
        }.exceptionOrNull()
        assertTrue(failure is IllegalArgumentException)

        val allowed = validateNfcReceiveTerms(
            request(),
            "https://known-foreign.example",
            "sat",
            21,
            "https://active.example",
            requireKnownForeignMint = true,
            isMintKnown = { it == "https://known-foreign.example" },
        )
        assertEquals(NfcSettlementRoute.Foreign, allowed)
    }

    @Test
    fun `foreign mint URL policy rejects cleartext, loopback, link-local, private, and malformed hosts`() {
        val blocked = listOf(
            "http://foreign.example",
            "https://localhost",
            "https://sub.localhost",
            "https://127.0.0.1",
            "https://10.0.0.1",
            "https://172.16.0.5",
            "https://192.168.1.10",
            "https://169.254.169.254/latest/meta-data",
            "https://100.64.0.1",
            "https://0.0.0.0",
            "https://[::1]",
            "https://[fd00::1]",
            "https://[fe80::1]",
            "https://[::ffff:127.0.0.1]",
            "https://router.local",
            "https://mint.internal",
            "https://intranet",
            "https://2130706433",
            "https://0177.0.0.1",
            "https://user:pass@foreign.example",
        )
        blocked.forEach { badUrl ->
            val failure = runCatching { validateForeignMintUrl(badUrl) }.exceptionOrNull()
            assertTrue("Expected $badUrl to be rejected", failure is IllegalArgumentException)
        }

        // Valid public HTTPS mint passes.
        validateForeignMintUrl("https://mint.example.com/bitcoin")
        // Local HTTP test host allowed only when explicitly enabled for local test settlement mints.
        validateForeignMintUrl("http://127.0.0.1:3338", allowLocalTestHost = true)
    }

    private fun request(amount: Long? = null, mints: List<String> = emptyList()) = CashuRequest(
        id = "request",
        encoded = "creqA",
        amount = amount,
        unit = "sat",
        mints = mints,
    )

    private fun paidRequest() = request(amount = 1).copy(
        receivedPayments = listOf(
            CashuRequestPayment(
                transactionId = "transaction",
                amount = 1,
                receivedAtEpochMillis = 1,
            ),
        ),
    )
}
