package com.cashu.me.Core.Rails

import com.cashu.me.Core.Rails.Onchain.FakeOnchainWalletService
import com.cashu.me.Core.Rails.Onchain.FakeOnchainWalletServiceFactory
import com.cashu.me.Core.Rails.Onchain.OnchainBalance
import com.cashu.me.Core.Rails.Onchain.OnchainNetwork
import com.cashu.me.Core.Rails.Onchain.OnchainPaymentRail
import com.cashu.me.Core.Rails.Onchain.OnchainRailState
import com.cashu.me.Core.Rails.Onchain.OnchainWalletEvent
import com.cashu.me.Core.Rails.Onchain.OnchainWalletException
import com.cashu.me.Core.SettingsState
import com.cashu.me.Core.WalletState
import com.cashu.me.Models.MintInfo
import com.cashu.me.Models.PaymentMethodKind
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * The on-chain rail over a fake wallet: activation, first full scan, arrivals,
 * sends and the wallet boundary, with no BDK and no network.
 */
class OnchainPaymentRailTest {
    private val signetMint = MintInfo(
        url = "https://onchain.cashudevkit.org",
        supportedMintMethods = listOf(PaymentMethodKind.Onchain),
        supportedMeltMethods = listOf(PaymentMethodKind.Onchain),
    )
    private val lightningMint = MintInfo(
        url = "https://mint.example",
        supportedMintMethods = listOf(PaymentMethodKind.Bolt11),
        supportedMeltMethods = listOf(PaymentMethodKind.Bolt11),
    )
    private val readyWallet = WalletState(isInitialized = true, isRuntimeReady = true, needsOnboarding = false)

    private class Harness(
        val wallet: MutableStateFlow<WalletState>,
        val settings: MutableStateFlow<SettingsState>,
        val factory: FakeOnchainWalletServiceFactory,
        val rail: OnchainPaymentRail,
        val retained: MutableList<OnchainNetwork>,
        val scope: CoroutineScope,
    ) {
        val service: FakeOnchainWalletService get() = factory.created.last()
    }

    private fun CoroutineScope.harness(
        mints: List<MintInfo>,
        configure: (FakeOnchainWalletService) -> Unit = {},
    ): Harness {
        val wallet = MutableStateFlow(readyWallet.copy(mints = mints))
        val settings = MutableStateFlow(SettingsState())
        val factory = FakeOnchainWalletServiceFactory { network, server ->
            FakeOnchainWalletService(network = network, server = server).also(configure)
        }
        val retained = mutableListOf<OnchainNetwork>()
        val railScope = CoroutineScope(coroutineContext + SupervisorJob())
        val rail = OnchainPaymentRail(
            walletState = wallet,
            settings = settings,
            retainNetwork = { retained += it },
            factory = factory,
            databaseFile = { null },
            mnemonic = { "abandon ".repeat(11) + "about" },
            scope = railScope,
            now = { 1_800_000_000_000L },
        )
        return Harness(wallet, settings, factory, rail, retained, railScope)
    }

    private suspend fun Harness.awaitReady(): OnchainRailState = withTimeout(5_000) {
        rail.state.first { it.isAvailable && it.phase == OnchainRailState.Phase.Ready && it.lastSyncEpochMillis != null }
    }

    private suspend fun settle() {
        repeat(20) { yield() }
        delay(20)
    }

    @Test
    fun `a Cashu-only wallet never opens an on-chain wallet or contacts a server`() = runBlocking {
        val h = harness(listOf(lightningMint))
        settle()
        assertTrue(h.factory.created.isEmpty())
        assertFalse(h.rail.isAvailable.value)
        assertFalse(h.rail.canReceive(ReceiveKind.Onchain))
        assertFalse(h.rail.canPay(PaymentDestination.BitcoinAddress("tb1qw508d6qejxtdg4y5r3zarvary0c5xw7kxpjzsx")))
        h.scope.cancel()
    }

    @Test
    fun `an on-chain mint opens the network's wallet and full scans it first`() = runBlocking {
        val h = harness(listOf(signetMint)) { it.balance = OnchainBalance(confirmedSat = 21_000) }
        val state = h.awaitReady()
        assertEquals(OnchainNetwork.Signet, state.network)
        assertEquals(listOf(true), h.service.syncCalls)
        assertEquals(21_000L, h.rail.balance.value.spendableSat)
        assertEquals(listOf(OnchainNetwork.Signet), h.retained.distinct())
        assertTrue(h.rail.canPay(PaymentDestination.BitcoinAddress("tb1qw508d6qejxtdg4y5r3zarvary0c5xw7kxpjzsx")))
        assertFalse(h.rail.canPay(PaymentDestination.BitcoinAddress("bc1qcr8te4kr609gcawutmrza0j4xv80jy8z306fyu")))
        assertFalse(h.rail.canPay(PaymentDestination.LightningInvoice("lnbc1")))
        h.scope.cancel()
    }

    @Test
    fun `a new incoming transaction seen by a sync is announced once`() = runBlocking {
        val h = harness(listOf(signetMint))
        h.awaitReady()
        val arrival = async { withTimeout(5_000) { h.rail.arrivals.first() } }
        yield()
        h.service.pendingEvents = listOf(
            OnchainWalletEvent("t1", OnchainWalletEvent.Kind.Seen, netSat = 5_000, isNew = true),
            OnchainWalletEvent("t2", OnchainWalletEvent.Kind.Seen, netSat = -700, isNew = true),
        )
        h.rail.refresh()
        assertEquals("t1", arrival.await().txid)
        assertEquals(5_000L, arrival.await().amountSat)
        assertEquals(listOf(true, false), h.service.syncCalls)
        h.scope.cancel()
    }

    @Test
    fun `a full scan replays history without announcing it`() = runBlocking {
        val h = harness(listOf(signetMint)) {
            it.pendingEvents = listOf(OnchainWalletEvent("old", OnchainWalletEvent.Kind.Confirmed, 9_000, isNew = true))
        }
        val announced = mutableListOf<String>()
        val collector = h.scope.async { h.rail.arrivals.collect { announced += it.txid } }
        h.awaitReady()
        settle()
        assertTrue(announced.isEmpty())
        collector.cancel()
        h.scope.cancel()
    }

    @Test
    fun `sends are priced from the fee tiers and broadcast through the service`() = runBlocking {
        val h = harness(listOf(signetMint)) { it.balance = OnchainBalance(confirmedSat = 100_000) }
        h.awaitReady()
        val request = RailSendRequest(
            destination = PaymentDestination.BitcoinAddress("tb1qw508d6qejxtdg4y5r3zarvary0c5xw7kxpjzsx"),
            amountSat = 20_000,
            sendMax = false,
            fee = FeeSelection.Tier(FeeTier.Normal),
        )
        val quote = h.rail.prepareSend(request)
        assertEquals(20_000L, quote.amountSat)
        assertEquals((10.0 * FakeOnchainWalletService.FakeVsize).toLong(), quote.feeSat)
        val result = h.rail.send(quote)
        assertEquals(PaymentRailID.Onchain, result.railId)
        assertEquals("https://mutinynet.com/tx/${result.txid}", result.explorerUrl)
        assertEquals(10.0, h.service.sentDrafts.single().feeRateSatPerVb, 0.0)

        val max = h.rail.prepareSend(request.copy(sendMax = true, fee = FeeSelection.Tier(FeeTier.Slow)))
        assertEquals(100_000L - max.feeSat, max.amountSat)

        try {
            h.rail.prepareSend(request.copy(amountSat = 200_000))
            fail("expected a shortfall")
        } catch (shortfall: OnchainWalletException.InsufficientFunds) {
            assertEquals(100_000L, shortfall.availableSat)
        }
        h.scope.cancel()
    }

    @Test
    fun `a wallet boundary closes the wallet and the next wallet opens fresh`() = runBlocking {
        val h = harness(listOf(signetMint))
        h.awaitReady()
        val first = h.service
        h.rail.resetForWalletBoundary()
        assertTrue(first.closed)
        assertFalse(h.rail.isAvailable.value)
        // While the old wallet is still marked ready nothing reopens it.
        settle()
        assertEquals(1, h.factory.created.size)
        h.wallet.value = h.wallet.value.copy(isRuntimeReady = false)
        settle()
        h.wallet.value = h.wallet.value.copy(isRuntimeReady = true)
        h.awaitReady()
        assertEquals(2, h.factory.created.size)
        assertEquals(listOf(true), h.service.syncCalls)
        h.scope.cancel()
    }

    @Test
    fun `funds keep the rail on after the mint is removed`() = runBlocking {
        val h = harness(listOf(signetMint)) { it.balance = OnchainBalance(confirmedSat = 1) }
        h.awaitReady()
        h.settings.value = h.settings.value.copy(onchainRetainedNetworks = setOf(OnchainNetwork.Signet.raw))
        h.wallet.value = h.wallet.value.copy(mints = listOf(lightningMint))
        settle()
        assertTrue(h.rail.isAvailable.value)
        assertEquals(1, h.factory.created.size)
        h.scope.cancel()
    }
}
