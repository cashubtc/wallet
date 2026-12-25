package com.cashu.me.Core.CDK

import com.cashu.me.Models.MeltSettlement
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.cashudevkit.Amount
import org.cashudevkit.CurrencyUnit
import org.cashudevkit.FinalizedMelt
import org.cashudevkit.MeltConfirmOutcome
import org.cashudevkit.MeltQuote
import org.cashudevkit.MintUrl
import org.cashudevkit.PaymentMethod
import org.cashudevkit.Proof
import org.cashudevkit.ProofInfo
import org.cashudevkit.ProofState
import org.cashudevkit.PublicKey
import org.cashudevkit.QuoteState
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout

/** How the gateway reports a payment, and what it does when the outcome is unclear. */
class CdkGatewayMeltTest {
    /** A broken lane shows up as a deadlock, which must fail rather than hang. */
    @get:Rule val deadlock: Timeout = Timeout.seconds(60)

    private val background = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val cdk = FakeCdk().apply {
        addWallet(MINT)
        meltQuotes[QUOTE] = quote()
    }

    @After fun stopBackgroundWork() = background.cancel()

    @Test
    fun aPaidMeltReportsTheNetworkFeeAndTheSwapFee() = runBlocking {
        cdk.confirmOutcome = MeltConfirmOutcome.Paid(finalized())
        val confirmation = cdk.openGateway().meltTokens(QUOTE, MINT)

        assertEquals(MeltSettlement.Settled, confirmation.result.settlement)
        assertEquals(100L, confirmation.result.amount)
        assertEquals(2L + FakePreparedMelt.SWAP_FEE, confirmation.result.feePaid)
        assertEquals("preimage", confirmation.result.preimage)
        assertNull(confirmation.pendingMelt)
    }

    @Test
    fun anOnchainMeltHandsBackItsPendingHandleWithTheHighestPossibleFee() = runBlocking {
        cdk.meltQuotes[QUOTE] = quote(method = PaymentMethod.Onchain)
        cdk.confirmOutcome = MeltConfirmOutcome.Pending(cdk.pendingMelt)
        val confirmation = cdk.openGateway().meltTokens(QUOTE, MINT)

        assertEquals(MeltSettlement.Pending, confirmation.result.settlement)
        assertEquals(5L + FakePreparedMelt.PREPARATION_FEE, confirmation.result.feePaid)
        assertSame(cdk.pendingMelt, confirmation.pendingMelt)
    }

    @Test
    fun aFailedConfirmationTheMintPaidIsSettled() = runBlocking {
        cdk.hooks["confirmPreferAsync"] = {
            cdk.meltQuotes[QUOTE] = quote(state = QuoteState.PAID)
            error("Connection lost")
        }
        val result = cdk.openGateway().meltTokens(QUOTE, MINT).result

        assertEquals(MeltSettlement.Settled, result.settlement)
        assertEquals(100L, result.amount)
        assertEquals("proof", result.preimage)
    }

    @Test
    fun aFailedConfirmationIsOnlyOverOnceNothingHoldsTheFunds() = runBlocking {
        cdk.hooks["confirmPreferAsync"] = { error("Connection lost") }
        val gateway = cdk.openGateway()
        suspend fun failure() = runCatching { gateway.meltTokens(QUOTE, MINT) }
            .exceptionOrNull() as MeltPaymentRecoveryException

        assertFalse(failure().unresolved)

        cdk.sagas[FakePreparedMelt.OPERATION] = "{}"
        assertTrue(failure().unresolved)

        cdk.sagas.clear()
        cdk.proofs += reserved(FakePreparedMelt.OPERATION)
        assertTrue(failure().unresolved)
    }

    @Test
    fun cancellingAPaymentDoesNotStartItsRecovery() = runBlocking {
        val confirming = CompletableDeferred<Unit>()
        cdk.hooks["confirmPreferAsync"] = {
            confirming.complete(Unit)
            CompletableDeferred<Unit>().await()
        }
        val gateway = cdk.openGateway()
        val payment = background.launch { gateway.meltTokens(QUOTE, MINT) }
        confirming.await()
        payment.cancel()
        withTimeout(TIMEOUT_MS) {
            payment.join()
            gateway.listMeltQuotes()
        }

        assertTrue(payment.isCancelled)
        assertFalse("checkMeltQuoteStatus" in cdk.names())
        assertFalse("recoverIncompleteSagas" in cdk.names())
    }

    @Test
    fun aMaxTransferWhoseInputFeeChangedIsCancelledUnsent() = runBlocking {
        val failure = runCatching {
            cdk.openGateway().meltAllUnspentSkippingSwap(QUOTE, MINT, FakePreparedMelt.INPUT_FEE + 1)
        }.exceptionOrNull()

        assertTrue("Unexpected outcome: $failure", failure is MeltInputFeeChangedException)
        assertTrue("cancelMelt" in cdk.names())
        assertFalse("confirmWithOptions" in cdk.names())
    }

    @Test
    fun aPaymentThatOutlivesItsCallerKeepsTheWalletOpen() = runBlocking {
        cdk.confirmResult = finalized()
        val confirming = CompletableDeferred<Unit>()
        val settle = CompletableDeferred<Unit>()
        cdk.hooks["confirmWithOptions"] = {
            confirming.complete(Unit)
            settle.await()
        }
        val gateway = cdk.openGateway()
        val payment = background.launch {
            gateway.meltAllUnspentSkippingSwap(QUOTE, MINT, FakePreparedMelt.INPUT_FEE)
        }
        confirming.await()
        payment.cancel()
        withTimeout(TIMEOUT_MS) {
            payment.join()
            gateway.listMeltQuotes()
        }

        for (reopenOrClose in listOf<suspend () -> Unit>(
            { gateway.closeWalletRepository() },
            { gateway.openWalletRepository("seed", "wallet.sqlite") },
        )) {
            val attempt = background.async { reopenOrClose() }
            delay(SETTLE_MS)
            assertFalse(attempt.isCompleted)
            assertFalse("closeRepository" in cdk.names())
            attempt.cancel()
            withTimeout(TIMEOUT_MS) { attempt.join() }
        }

        settle.complete(Unit)
        withTimeout(TIMEOUT_MS) { gateway.closeWalletRepository() }
        assertEquals(listOf("closeRepository", "closeDatabase"), cdk.names().takeLast(2))
        assertTrue(runCatching { gateway.hasWallets() }.exceptionOrNull() is CdkGatewayUnavailable)
    }

    /** The owners are read when the wallet opens and released by a later recovery. */
    @Test
    fun fundsHeldByAnAbandonedPaymentAreReleasedOnce() = runBlocking {
        mintReportingUnspent(Y).use { mint ->
            val mintUrl = "http://${mint.inetAddress.hostAddress}:${mint.localPort}"
            val owner = "0b2c1f1e-6b0d-4b53-8a39-5d8c1f1c9a11"
            cdk.addWallet(mintUrl)
            cdk.proofs += reserved(owner, mintUrl)
            val gateway = cdk.openGateway()

            assertEquals(1L, gateway.recoverIncompleteSagas(mintUrl).compensated)
            assertEquals(listOf(ProofState.UNSPENT), cdk.proofs.map { it.state })
            assertEquals(0L, gateway.recoverIncompleteSagas(mintUrl).compensated)
            assertEquals(1, cdk.names().count { it == "releaseProofs $owner" })
        }
    }

    /** A payment that failed while being prepared returns its funds without reopening the wallet. */
    @Test
    fun aFailedPreparationReleasesItsOwnReservation() = runBlocking {
        mintReportingUnspent(Y).use { mint ->
            val mintUrl = "http://${mint.inetAddress.hostAddress}:${mint.localPort}"
            cdk.addWallet(mintUrl)
            val gateway = cdk.openGateway()
            cdk.hooks["prepareMelt"] = {
                cdk.meltQuotes[QUOTE] = quote(usedByOperation = FakePreparedMelt.OPERATION)
                cdk.proofs += reserved(FakePreparedMelt.OPERATION, mintUrl)
                error("Storage unavailable")
            }
            val failure = runCatching { gateway.meltTokens(QUOTE, mintUrl) }.exceptionOrNull()

            // The quote is still marked as in use, so the outcome stays open.
            assertTrue("Unexpected outcome: $failure", failure is MeltPaymentRecoveryException && failure.unresolved)
            assertEquals(listOf(ProofState.UNSPENT), cdk.proofs.map { it.state })
        }
    }

    /** Answers every request as a mint whose proof [y] is unspent. */
    private fun mintReportingUnspent(y: String): ServerSocket {
        val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        thread(isDaemon = true) {
            runCatching {
                while (true) server.accept().use { client ->
                    val request = client.getInputStream().bufferedReader()
                    val headers = generateSequence { request.readLine()?.takeIf { it.isNotEmpty() } }.toList()
                    val length = headers.first { it.startsWith("Content-Length:", ignoreCase = true) }
                        .substringAfter(':').trim().toInt()
                    repeat(length) { request.read() }
                    val body = """{"states":[{"Y":"$y","state":"UNSPENT"}]}"""
                    client.getOutputStream().write(
                        "HTTP/1.1 200 OK\r\nContent-Length: ${body.length}\r\nConnection: close\r\n\r\n$body".toByteArray(),
                    )
                }
            }
        }
        return server
    }

    private fun quote(
        state: QuoteState = QuoteState.UNPAID,
        method: PaymentMethod = PaymentMethod.Bolt11,
        usedByOperation: String? = null,
    ) = MeltQuote(
        id = QUOTE, mintUrl = MintUrl(MINT), amount = Amount(100uL), unit = CurrencyUnit.Sat, request = "lnbc1",
        feeReserve = Amount(5uL), state = state, expiry = 0uL, paymentProof = "proof", estimatedBlocks = null,
        feeIndex = null, paymentMethod = method, usedByOperation = usedByOperation, version = 0u,
    )

    private fun finalized() = FinalizedMelt(
        quoteId = QUOTE, state = QuoteState.PAID, preimage = "preimage", change = null,
        amount = Amount(100uL), feePaid = Amount(2uL),
    )

    private fun reserved(owner: String, mintUrl: String = MINT) = ProofInfo(
        proof = Proof(Amount(8uL), "secret", "c", "keyset", null, null, null), y = PublicKey(Y),
        mintUrl = MintUrl(mintUrl), state = ProofState.RESERVED, spendingCondition = null, unit = CurrencyUnit.Sat,
        derivationIndex = null, usedByOperation = owner, createdByOperation = null,
    )

    private companion object {
        const val MINT = "https://mint.example"
        const val QUOTE = "quote"
        const val Y = "02aa"
        const val SETTLE_MS = 200L
        const val TIMEOUT_MS = 10_000L
    }
}
