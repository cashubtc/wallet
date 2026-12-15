package com.cashu.me.Core.Rails

import com.cashu.me.Core.Rails.Onchain.FakeOnchainWalletService
import com.cashu.me.Core.Rails.Onchain.FakeOnchainWalletServiceFactory
import com.cashu.me.Core.Rails.Onchain.OnchainBalance
import com.cashu.me.Core.Rails.Onchain.OnchainBroadcastPolicy
import com.cashu.me.Core.Rails.Onchain.OnchainBroadcastPolicy.Failure
import com.cashu.me.Core.Rails.Onchain.OnchainBroadcastPolicy.Resolution
import com.cashu.me.Core.Rails.Onchain.OnchainChainServer
import com.cashu.me.Core.Rails.Onchain.OnchainCoinPolicy
import com.cashu.me.Core.Rails.Onchain.ServerValidation
import com.cashu.me.Core.Rails.Onchain.OnchainDirection
import com.cashu.me.Core.Rails.Onchain.OnchainFeeEstimates
import com.cashu.me.Core.Rails.Onchain.OnchainNetwork
import com.cashu.me.Core.Rails.Onchain.OnchainOutpoint
import com.cashu.me.Core.Rails.Onchain.OnchainPaymentRail
import com.cashu.me.Core.Rails.Onchain.OnchainRailActivation
import com.cashu.me.Core.Rails.Onchain.OnchainRailState
import com.cashu.me.Core.Rails.Onchain.OnchainSendDraft
import com.cashu.me.Core.Rails.Onchain.OnchainSendGuard
import com.cashu.me.Core.Rails.Onchain.OnchainTransaction
import com.cashu.me.Core.Rails.Onchain.OnchainUtxo
import com.cashu.me.Core.Rails.Onchain.OnchainWalletException
import com.cashu.me.Core.SettingsState
import com.cashu.me.Core.WalletState
import com.cashu.me.Models.MintInfo
import com.cashu.me.Models.PaymentMethodKind
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Sending on-chain safely (code review 2026-12-10): a reviewed quote is
 * signed exactly, an unclear broadcast never invites a second payment, a
 * quote can't be paid twice, and unconfirmed coins from others never fund a
 * payment.
 */
class OnchainSendSafetyTest {
    private val signetMintKey = OnchainRailActivation.mintKey("https://onchain.cashudevkit.org")
    private val signetMint = MintInfo(
        url = "https://onchain.cashudevkit.org",
        supportedMintMethods = listOf(PaymentMethodKind.Onchain),
        supportedMeltMethods = listOf(PaymentMethodKind.Onchain),
    )
    private val recipient = PaymentDestination.BitcoinAddress("tb1qw508d6qejxtdg4y5r3zarvary0c5xw7kxpjzsx")

    private fun coin(tag: Char, sat: Long, confirmations: Int = 6, change: Boolean = false) = OnchainUtxo(
        outpoint = OnchainOutpoint(tag.toString().repeat(64), 0),
        amountSat = sat,
        address = null,
        confirmations = confirmations,
        isFrozen = false,
        isChange = change,
    )

    private class Harness(
        val rail: OnchainPaymentRail,
        val factory: FakeOnchainWalletServiceFactory,
        val scope: CoroutineScope,
        val funds: MutableList<Pair<OnchainNetwork, Boolean>>,
    ) {
        val service: FakeOnchainWalletService get() = factory.created.last()
    }

    private suspend fun CoroutineScope.harness(
        retryMillis: List<Long> = listOf(60_000),
        configure: (FakeOnchainWalletService) -> Unit,
    ): Harness {
        val factory = FakeOnchainWalletServiceFactory { network, server ->
            FakeOnchainWalletService(network = network, server = server).also(configure)
        }
        val railScope = CoroutineScope(coroutineContext + SupervisorJob())
        val funds = mutableListOf<Pair<OnchainNetwork, Boolean>>()
        val rail = OnchainPaymentRail(
            walletState = MutableStateFlow(
                WalletState(isInitialized = true, isRuntimeReady = true, needsOnboarding = false, mints = listOf(signetMint)),
            ),
            // The signet mint's deposit address was read as signet (§1 "Network").
            settings = MutableStateFlow(SettingsState(onchainMintNetworks = mapOf(signetMintKey to "signet"))),
            retainNetwork = {},
            factory = factory,
            databaseFile = { null },
            mnemonic = { "abandon ".repeat(11) + "about" },
            scope = railScope,
            now = { 1_800_000_000_000L },
            possiblySentRetryMillis = retryMillis,
            recordFunds = { network, funded -> funds += network to funded },
        )
        withTimeout(5_000) {
            rail.state.first { it.isAvailable && it.phase == OnchainRailState.Phase.Ready && it.lastSyncEpochMillis != null }
        }
        return Harness(rail, factory, railScope, funds)
    }

    private fun request(amount: Long, sendMax: Boolean = false) = RailSendRequest(
        destination = recipient,
        amountSat = amount,
        sendMax = sendMax,
        fee = FeeSelection.Tier(FeeTier.Normal),
    )

    @Test
    fun `sending signs exactly the reviewed coins, amount and fee`() = runBlocking {
        val h = harness { it.utxoList = listOf(coin('a', 50_000), coin('b', 40_000)) }
        val quote = h.rail.prepareSend(request(30_000))
        assertEquals(listOf(OnchainOutpoint("a".repeat(64), 0)), quote.inputs)
        val result = h.rail.send(quote)
        val draft = h.service.sentDrafts.single()
        assertEquals(quote.inputs, draft.coins)
        assertEquals(quote.feeSat, draft.maxFeeSat)
        assertEquals(quote.amountSat, draft.expectedAmountSat)
        assertEquals(quote.amountSat, result.amountSat)
        assertEquals(quote.feeSat, result.feeSat)
        h.scope.cancel()
    }

    @Test
    fun `send max drains exactly the previewed coins`() = runBlocking {
        val h = harness { it.utxoList = listOf(coin('a', 50_000), coin('b', 40_000)) }
        val quote = h.rail.prepareSend(request(0, sendMax = true))
        assertEquals(2, quote.inputs.size)
        assertEquals(90_000L - quote.feeSat, quote.amountSat)
        h.rail.send(quote)
        assertEquals(quote.inputs, h.service.sentDrafts.single().coins)
        h.scope.cancel()
    }

    @Test
    fun `a fee that grew since review signs nothing`() = runBlocking {
        val h = harness { it.utxoList = listOf(coin('a', 50_000)) }
        val quote = h.rail.prepareSend(request(30_000))
        h.service.vsize += 40
        try {
            h.rail.send(quote)
            fail("a bigger fee than reviewed must not be signed")
        } catch (changed: OnchainWalletException.QuoteChanged) {
            assertTrue(h.service.broadcastAttempts.isEmpty())
        }
        h.scope.cancel()
    }

    @Test
    fun `an unclear broadcast keeps the coins and resends the same transaction`() = runBlocking {
        val h = harness { it.utxoList = listOf(coin('a', 50_000), coin('b', 40_000)) }
        val quote = h.rail.prepareSend(request(30_000))
        h.service.broadcastFailure = Failure.Unknown
        val txid = try {
            h.rail.send(quote)
            fail("expected possibly sent")
            ""
        } catch (possiblySent: OnchainWalletException.PossiblySent) {
            possiblySent.txid
        }
        // Its coin is reserved: no new payment can be funded from it.
        assertFalse(h.service.utxos().any { it.outpoint in quote.inputs })
        // The same quote can't be paid a second time.
        try {
            h.rail.send(quote)
            fail("a quote whose coins are spent can't be sent again")
        } catch (changed: OnchainWalletException.QuoteChanged) {
            // expected
        }
        // A fresh quote for the same amount can only use the other coin,
        // which is why the UI never re-quotes a possibly sent payment.
        h.service.broadcastFailure = null
        val confirmed = h.rail.confirmBroadcast(txid)
        assertEquals(txid, confirmed.txid)
        assertEquals(listOf(txid, txid), h.service.broadcastAttempts)
        assertEquals(1, h.service.sentDrafts.size)
        h.scope.cancel()
    }

    @Test
    fun `a payment the server already has is sent, whatever the broadcast said`() = runBlocking {
        val h = harness { it.utxoList = listOf(coin('a', 50_000)) }
        val quote = h.rail.prepareSend(request(30_000))
        h.service.broadcastFailure = Failure.Unknown
        val txid = runCatching { h.rail.send(quote) }.exceptionOrNull()
            .let { (it as OnchainWalletException.PossiblySent).txid }
        h.service.serverTransactions += txid
        assertEquals(txid, h.rail.confirmBroadcast(txid).txid)
        // Found by id: not broadcast again.
        assertEquals(listOf(txid), h.service.broadcastAttempts)
        h.scope.cancel()
    }

    @Test
    fun `only a refusal the server confirms releases the coins`() = runBlocking {
        val h = harness { it.utxoList = listOf(coin('a', 50_000)) }
        val quote = h.rail.prepareSend(request(30_000))
        h.service.broadcastFailure = Failure.Rejected
        try {
            h.rail.send(quote)
            fail("expected a rejection")
        } catch (rejected: OnchainWalletException.BroadcastRejected) {
            assertTrue(h.service.utxos().any { it.outpoint in quote.inputs })
            assertTrue(h.service.reservedTxids.isEmpty())
        }
        h.scope.cancel()
    }

    @Test
    fun `a refusal while the server can't be asked stays possibly sent`() = runBlocking {
        val h = harness { it.utxoList = listOf(coin('a', 50_000)) }
        val quote = h.rail.prepareSend(request(30_000))
        h.service.broadcastFailure = Failure.Rejected
        h.service.serverReachable = false
        try {
            h.rail.send(quote)
            fail("expected possibly sent")
        } catch (possiblySent: OnchainWalletException.PossiblySent) {
            assertFalse(h.service.utxos().any { it.outpoint in quote.inputs })
        }
        h.scope.cancel()
    }

    @Test
    fun `the rail keeps resending a possibly sent payment after Send closes`() = runBlocking {
        val h = harness(retryMillis = listOf(10, 10)) { it.utxoList = listOf(coin('a', 50_000)) }
        val quote = h.rail.prepareSend(request(30_000))
        h.service.broadcastFailure = Failure.Unknown
        val txid = (runCatching { h.rail.send(quote) }.exceptionOrNull() as OnchainWalletException.PossiblySent).txid
        h.service.broadcastFailure = null
        withTimeout(5_000) {
            while (txid !in h.service.serverTransactions) delay(5)
        }
        assertTrue(h.service.broadcastAttempts.all { it == txid })
        assertEquals(1, h.service.sentDrafts.size)
        h.scope.cancel()
    }

    @Test
    fun `two taps on Send broadcast one payment`() = runBlocking {
        val h = harness { it.utxoList = listOf(coin('a', 50_000), coin('b', 40_000)) }
        val quote = h.rail.prepareSend(request(30_000))
        val outcomes = listOf(
            async { runCatching { h.rail.send(quote) } },
            async { runCatching { h.rail.send(quote) } },
        ).awaitAll()
        assertEquals(1, outcomes.count { it.isSuccess })
        assertTrue(outcomes.single { it.isFailure }.exceptionOrNull() is OnchainWalletException.QuoteChanged)
        assertEquals(1, h.service.broadcastAttempts.size)
        h.scope.cancel()
    }

    @Test
    fun `unconfirmed coins from others never fund a payment, own change does`() = runBlocking {
        val h = harness {
            it.utxoList = listOf(
                coin('a', 20_000),
                coin('u', 500_000, confirmations = 0),
                coin('c', 10_000, confirmations = 0, change = true),
            )
        }
        val max = h.rail.prepareSend(request(0, sendMax = true))
        assertEquals(
            setOf(OnchainOutpoint("a".repeat(64), 0), OnchainOutpoint("c".repeat(64), 0)),
            max.inputs.toSet(),
        )
        try {
            h.rail.prepareSend(request(100_000))
            fail("the unconfirmed incoming coin must not count")
        } catch (shortfall: OnchainWalletException.InsufficientFunds) {
            assertEquals(30_000L, shortfall.availableSat)
        }
        // Coin control can't pick it either.
        try {
            h.rail.prepareSend(request(1_000).copy(coins = listOf(OnchainOutpoint("u".repeat(64), 0))))
            fail("an untrusted coin can't be chosen")
        } catch (unavailable: OnchainWalletException.CoinsUnavailable) {
            // expected
        }
        h.scope.cancel()
    }

    @Test
    fun `speed up refuses a rate that can't replace the payment`() = runBlocking {
        val pending = OnchainTransaction(
            txid = "d".repeat(64),
            direction = OnchainDirection.Outgoing,
            amountSat = 10_000,
            feeSat = 282,
            feeRateSatPerVb = 2.0,
            confirmationHeight = null,
            confirmationTimeEpochSeconds = null,
            lastSeenEpochSeconds = 1_800_000_000,
            counterpartyAddress = null,
            signalsReplaceable = true,
        )
        val h = harness {
            it.history = listOf(pending)
            it.balance = OnchainBalance(confirmedSat = 50_000)
            // Mutinynet: flat ~1.2 sat/vB everywhere.
            it.fees = OnchainFeeEstimates(mapOf(1 to 1.2, 6 to 1.2, 144 to 1.2))
        }
        assertEquals(3.0, h.rail.minimumSpeedUpRate(pending.txid)!!, 0.0)
        val tiers = h.rail.feeTierRates().forSpeedUp(pending.feeRateSatPerVb)
        FeeTier.entries.forEach { assertTrue(tiers.rate(it) >= 3.0) }
        assertEquals(3.0, h.rail.previewSpeedUp(pending.txid, tiers.rate(FeeTier.Normal)).feeRateSatPerVb, 0.0)
        try {
            h.rail.previewSpeedUp(pending.txid, 2.0)
            fail("2 sat/vB can't replace a 2 sat/vB payment")
        } catch (tooLow: OnchainWalletException.FeeTooLow) {
            assertEquals(3.0, tooLow.minimumSatPerVb!!, 0.0)
            assertEquals("The fee rate is too low to speed this up. Choose at least 3 sat/vB.", tooLow.message)
        }
        h.service.broadcastFailure = Failure.Rejected
        try {
            h.rail.speedUp(pending.txid, 4.0)
            fail("expected the refusal")
        } catch (refused: OnchainWalletException.SpeedUpRejected) {
            assertTrue(refused.message!!.contains("still on its way"))
        }
        h.scope.cancel()
    }

    @Test
    fun `a network holding coins is recorded, and cleared only by a sync`() = runBlocking {
        val h = harness { it.balance = OnchainBalance(confirmedSat = 1_000) }
        assertEquals(OnchainNetwork.Signet to true, h.funds.last())
        h.service.balance = OnchainBalance.Zero
        h.rail.refresh()
        assertEquals(OnchainNetwork.Signet to false, h.funds.last())
        h.scope.cancel()
    }
}

class OnchainSendPoliciesTest {
    @Test
    fun `only a confirmed refusal releases a payment`() {
        assertEquals(Resolution.Sent, OnchainBroadcastPolicy.resolve(Failure.Rejected, serverHasTransaction = true))
        assertEquals(Resolution.Sent, OnchainBroadcastPolicy.resolve(Failure.Unknown, serverHasTransaction = true))
        assertEquals(Resolution.Release, OnchainBroadcastPolicy.resolve(Failure.Rejected, serverHasTransaction = false))
        assertEquals(Resolution.PossiblySent, OnchainBroadcastPolicy.resolve(Failure.Rejected, serverHasTransaction = null))
        assertEquals(Resolution.PossiblySent, OnchainBroadcastPolicy.resolve(Failure.Unknown, serverHasTransaction = false))
        assertEquals(Resolution.PossiblySent, OnchainBroadcastPolicy.resolve(Failure.Unknown, serverHasTransaction = null))
    }

    @Test
    fun `the send guard refuses a higher fee or another amount`() {
        val draft = OnchainSendDraft("tb1q", 1_000, false, 2.0, maxFeeSat = 300, expectedAmountSat = 1_000)
        OnchainSendGuard.verify(draft, builtAmountSat = 1_000, builtFeeSat = 300)
        OnchainSendGuard.verify(draft, builtAmountSat = 1_000, builtFeeSat = 280)
        listOf(1_000L to 301L, 999L to 300L).forEach { (amount, fee) ->
            try {
                OnchainSendGuard.verify(draft, amount, fee)
                fail("$amount / $fee must be refused")
            } catch (changed: OnchainWalletException.QuoteChanged) {
                // expected
            }
        }
        // A preview (no quote yet) is never guarded.
        OnchainSendGuard.verify(draft.copy(maxFeeSat = null, expectedAmountSat = null), 5, 5_000)
    }

    @Test
    fun `incoming unconfirmed coins are untrusted, own change is not`() {
        assertTrue(OnchainCoinPolicy.isUntrustedPending(confirmations = 0, isChange = false))
        assertFalse(OnchainCoinPolicy.isUntrustedPending(confirmations = 0, isChange = true))
        assertFalse(OnchainCoinPolicy.isUntrustedPending(confirmations = 1, isChange = false))
    }

    @Test
    fun `speed up floors sit one sat per vB above the original`() {
        assertEquals(3.0, FeeRateRules.minimumSpeedUpRate(2.0)!!, 0.0)
        assertEquals(2.2, FeeRateRules.minimumSpeedUpRate(1.2)!!, 0.0)
        assertNull(FeeRateRules.minimumSpeedUpRate(null))
        val flat = FeeTierRates(slow = 1.2, normal = 1.2, fast = 1.2)
        assertEquals(FeeTierRates(slow = 3.0, normal = 3.0, fast = 3.0), flat.forSpeedUp(2.0))
        val busy = FeeTierRates(slow = 4.0, normal = 9.0, fast = 20.0)
        assertEquals(FeeTierRates(slow = 4.0, normal = 9.0, fast = 20.0), busy.forSpeedUp(2.0))
        assertEquals(flat, flat.forSpeedUp(null))
    }

    @Test
    fun `transient http 4xx and non-not-found electrum errors are not definite rejections`() {
        assertTrue(OnchainBroadcastPolicy.isDefiniteHttpRejection(400))
        assertFalse(OnchainBroadcastPolicy.isDefiniteHttpRejection(408))
        assertFalse(OnchainBroadcastPolicy.isDefiniteHttpRejection(429))
        assertFalse(OnchainBroadcastPolicy.isDefiniteHttpRejection(499))
        assertFalse(OnchainBroadcastPolicy.isDefiniteHttpRejection(500))

        assertTrue(OnchainBroadcastPolicy.isElectrumTransactionNotFound("No such mempool or blockchain transaction"))
        assertTrue(OnchainBroadcastPolicy.isElectrumTransactionNotFound("Transaction not found"))
        assertFalse(OnchainBroadcastPolicy.isElectrumTransactionNotFound("Server busy, rate limit exceeded"))
        assertFalse(OnchainBroadcastPolicy.isElectrumTransactionNotFound(null))
    }

    @Test
    fun `server fee estimates are capped and uppercase schemes are normalized`() {
        val runaway = FeeTierRates.from(OnchainFeeEstimates(mapOf(1 to 1e308, 6 to 50_000.0, 144 to Double.POSITIVE_INFINITY)))
        assertEquals(FeeTierRates.MaximumRate, runaway.fast, 0.0)
        assertEquals(FeeTierRates.MaximumRate, runaway.normal, 0.0)
        assertEquals(FeeTierRates.MaximumRate, runaway.slow, 0.0)

        val electrum = OnchainChainServer.validate(OnchainChainServer.Kind.Electrum, "SSL://Electrum.Example.com:50002", allowCleartext = false)
        assertEquals(
            ServerValidation.Valid(OnchainChainServer.Electrum("ssl://electrum.example.com:50002")),
            electrum,
        )
        assertTrue(
            OnchainChainServer.validate(OnchainChainServer.Kind.Electrum, "ssl://user:pass@example.com:50002", allowCleartext = false)
                is ServerValidation.Invalid,
        )
        assertTrue(
            OnchainChainServer.validate(OnchainChainServer.Kind.Electrum, "ssl://example.com:50002/path", allowCleartext = false)
                is ServerValidation.Invalid,
        )
    }
}
