package com.cashu.me.Core.Rails

import com.cashu.me.Core.PaymentRequestDecodeResult
import com.cashu.me.Core.Rails.Cashu.cashuCanPay
import com.cashu.me.Core.Rails.Cashu.cashuCanReceive
import com.cashu.me.Core.Rails.Onchain.OnchainNetwork
import com.cashu.me.Core.WalletState
import com.cashu.me.Models.MintInfo
import com.cashu.me.Models.PaymentMethodKind
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Candidates per destination type (§1 "No dead control") and the plan's wiring (§7). */
class PaymentRouterTest {
    private val mainnetAddress = "bc1qcr8te4kr609gcawutmrza0j4xv80jy8z306fyu"
    private val signetAddress = "tb1qw508d6qejxtdg4y5r3zarvary0c5xw7kxpjzsx"

    private val onchainMeltMint = MintInfo(
        url = "https://mint.example",
        supportedMintMethods = listOf(PaymentMethodKind.Bolt11, PaymentMethodKind.Onchain),
        supportedMeltMethods = listOf(PaymentMethodKind.Bolt11, PaymentMethodKind.Onchain),
    )
    private val lightningOnlyMint = MintInfo(
        url = "https://ln.example",
        supportedMintMethods = listOf(PaymentMethodKind.Bolt11),
        supportedMeltMethods = listOf(PaymentMethodKind.Bolt11),
    )

    /** A rail that behaves like the real ones for routing, without their machinery. */
    private class StubRail(
        override val id: PaymentRailID,
        override val privacy: PaymentPrivacy,
        available: Boolean,
        private val pays: (PaymentDestination) -> Boolean,
        private val receives: (ReceiveKind) -> Boolean = { false },
        private val quoteWith: (RailQuoteRequest) -> RailQuoteResult = { request ->
            RailQuoteResult.Quoted(
                RailQuote(id, privacy, request.amountSat ?: 0, 10, false, (request.amountSat ?: 0) + 10, StubDetail),
            )
        },
        private val payWith: (RailQuote) -> RailPaymentResult = { RailPaymentResult.Settled(id, it.amountSat, it.feeSat, StubPayment) },
    ) : PaymentRail {
        override val isAvailable: StateFlow<Boolean> = MutableStateFlow(available)
        override val balance: StateFlow<RailBalance> = MutableStateFlow(RailBalance.Zero)
        override val activity: StateFlow<List<RailActivity>> = MutableStateFlow(emptyList())
        override val sourceLabel: String = id.raw
        val requests = mutableListOf<RailQuoteRequest>()
        val paid = mutableListOf<RailQuote>()
        override fun canPay(destination: PaymentDestination) = pays(destination)
        override fun canReceive(kind: ReceiveKind) = receives(kind)
        override suspend fun refresh() = Unit
        override suspend fun quote(request: RailQuoteRequest): RailQuoteResult {
            requests += request
            return quoteWith(request)
        }
        override suspend fun pay(quote: RailQuote): RailPaymentResult {
            paid += quote
            return payWith(quote)
        }
    }

    private object StubDetail : RailQuoteDetail
    private object StubPayment : RailPaymentDetail
    private data class StubOptions(val tag: String) : RailQuoteOptions

    private fun cashu(vararg mints: MintInfo) = StubRail(
        id = PaymentRailID.Cashu,
        privacy = PaymentPrivacy.Private,
        available = true,
        pays = { cashuCanPay(WalletState(isRuntimeReady = true, mints = mints.toList()), it) },
        receives = { cashuCanReceive(WalletState(isRuntimeReady = true, mints = mints.toList()), it) },
    )

    /** Mirrors `OnchainPaymentRail.canPay`: sat, available, and the address of its network. */
    private fun onchain(
        network: OnchainNetwork?,
        available: Boolean = network != null,
        quoteWith: ((RailQuoteRequest) -> RailQuoteResult)? = null,
        payWith: ((RailQuote) -> RailPaymentResult)? = null,
    ): StubRail {
        val pays: (PaymentDestination) -> Boolean = { destination ->
            destination is PaymentDestination.BitcoinAddress && destination.unit == "sat" &&
                network?.accepts(destination.address) == true
        }
        val receives: (ReceiveKind) -> Boolean = { it == ReceiveKind.Onchain && available }
        return when {
            quoteWith != null && payWith != null ->
                StubRail(PaymentRailID.Onchain, PaymentPrivacy.Standard, available, pays, receives, quoteWith, payWith)
            quoteWith != null -> StubRail(PaymentRailID.Onchain, PaymentPrivacy.Standard, available, pays, receives, quoteWith)
            payWith != null -> StubRail(
                PaymentRailID.Onchain, PaymentPrivacy.Standard, available, pays, receives,
                payWith = payWith,
            )
            else -> StubRail(PaymentRailID.Onchain, PaymentPrivacy.Standard, available, pays, receives)
        }
    }

    private fun router(vararg rails: PaymentRail) = PaymentRouter { rails.toList() }

    private fun privacies(router: PaymentRouter, destination: PaymentDestination) =
        router.candidates(destination).mapTo(LinkedHashSet()) { it.privacy }

    @Test
    fun `a bc1 address both rails can pay has both as candidates`() {
        val router = router(cashu(onchainMeltMint), onchain(OnchainNetwork.Bitcoin))
        val destination = PaymentDestination.BitcoinAddress(mainnetAddress)
        assertEquals(listOf(PaymentRailID.Cashu, PaymentRailID.Onchain), router.candidates(destination).map { it.id })
    }

    @Test
    fun `lightning and Cashu destinations never reach the on-chain rail`() {
        val router = router(cashu(onchainMeltMint), onchain(OnchainNetwork.Bitcoin))
        listOf(
            PaymentDestination.LightningInvoice("lnbc1..."),
            PaymentDestination.LightningOffer("lno1..."),
            PaymentDestination.LightningAddress("alice@example.com"),
            PaymentDestination.CashuRequest("creqA...", "sat"),
            PaymentDestination.EcashToken("cashuB..."),
        ).forEach { destination ->
            assertFalse("$destination", PaymentPrivacy.Standard in privacies(router, destination))
        }
    }

    @Test
    fun `without an available on-chain rail an address keeps today's mint flow`() {
        val router = router(cashu(onchainMeltMint), onchain(null))
        assertEquals(setOf(PaymentPrivacy.Private), privacies(router, PaymentDestination.BitcoinAddress(mainnetAddress)))
    }

    @Test
    fun `an address no mint can pay goes on-chain only`() {
        val router = router(cashu(lightningOnlyMint), onchain(OnchainNetwork.Bitcoin))
        assertEquals(setOf(PaymentPrivacy.Standard), privacies(router, PaymentDestination.BitcoinAddress(mainnetAddress)))
    }

    @Test
    fun `an address of another network is not offered on-chain`() {
        val router = router(cashu(onchainMeltMint), onchain(OnchainNetwork.Bitcoin))
        assertEquals(setOf(PaymentPrivacy.Private), privacies(router, PaymentDestination.BitcoinAddress(signetAddress)))
    }

    @Test
    fun `a non-sat unit hides the switch`() = runBlocking {
        val router = router(cashu(onchainMeltMint), onchain(OnchainNetwork.Bitcoin))
        val plan = router.plan(PaymentDestination.BitcoinAddress(mainnetAddress, unit = "usd"), 1_000, PaymentPrivacy.Private)
        assertEquals(PrivacySwitchState.Hidden, plan.privacySwitch)
        assertNull(plan.selected)
    }

    @Test
    fun `a plan hands each rail only its own options, and Max only to the rail it drains`() = runBlocking {
        val cashu = cashu(onchainMeltMint)
        val onchain = onchain(OnchainNetwork.Bitcoin)
        val plan = router(cashu, onchain).plan(
            destination = PaymentDestination.BitcoinAddress(mainnetAddress),
            amountSat = 5_000,
            preference = PaymentPrivacy.Standard,
            options = mapOf(PaymentRailID.Onchain to StubOptions("fast")),
            sendMaxRail = PaymentRailID.Onchain,
        )
        assertEquals(StubOptions("fast"), onchain.requests.single().options)
        assertTrue(onchain.requests.single().sendMax)
        assertNull(cashu.requests.single().options)
        assertFalse(cashu.requests.single().sendMax)
        assertEquals(5_000L, cashu.requests.single().amountSat)
        assertEquals(PaymentRailID.Onchain, plan.selectedQuote?.railId)
    }

    @Test
    fun `a new fee re-prices only that rail and keeps the preference`() = runBlocking {
        val cashu = cashu(onchainMeltMint)
        val onchain = onchain(OnchainNetwork.Bitcoin)
        val router = router(cashu, onchain)
        val plan = router.plan(PaymentDestination.BitcoinAddress(mainnetAddress), 5_000, PaymentPrivacy.Standard)
        val requoted = router.requote(plan, PaymentRailID.Onchain, StubOptions("slow"))
        assertEquals(1, cashu.requests.size)
        assertEquals(2, onchain.requests.size)
        assertEquals(StubOptions("slow"), onchain.requests.last().options)
        assertEquals(StubOptions("slow"), requoted.request.options[PaymentRailID.Onchain])
        assertEquals(PaymentPrivacy.Standard, requoted.preference)
        assertEquals(PaymentRailID.Onchain, requoted.selected?.railId)
    }

    @Test
    fun `a rail whose quote throws is a failed candidate, not a crash`() = runBlocking {
        val onchain = onchain(OnchainNetwork.Bitcoin, quoteWith = { error("server down") })
        val plan = router(cashu(onchainMeltMint), onchain)
            .plan(PaymentDestination.BitcoinAddress(mainnetAddress), 5_000, PaymentPrivacy.Private)
        assertEquals(PaymentRailID.Cashu, plan.selected?.railId)
        assertEquals(PrivacySwitchState.Disabled, plan.privacySwitch)
        assertEquals(RouteNote.OtherSideCannotPay, plan.note)
        assertEquals(RailQuoteResult.Failed("server down"), plan.decision.otherSide?.result)
    }

    @Test
    fun `pay runs the selected quote on the rail that priced it`() = runBlocking {
        val cashu = cashu(onchainMeltMint)
        val onchain = onchain(OnchainNetwork.Bitcoin)
        val router = router(cashu, onchain)
        val plan = router.plan(PaymentDestination.BitcoinAddress(mainnetAddress), 5_000, PaymentPrivacy.Private)
        val result = router.pay(checkNotNull(plan.selectedQuote))
        assertTrue(result is RailPaymentResult.Settled)
        assertEquals(1, cashu.paid.size)
        assertTrue(onchain.paid.isEmpty())
    }

    @Test
    fun `a rail that throws while paying is a failed payment`() = runBlocking {
        val onchain = onchain(OnchainNetwork.Bitcoin, payWith = { error("refused") })
        val router = router(onchain)
        val plan = router.plan(PaymentDestination.BitcoinAddress(mainnetAddress), 5_000, PaymentPrivacy.Standard)
        val result = router.pay(checkNotNull(plan.selectedQuote))
        assertEquals("refused", (result as RailPaymentResult.Failed).error.message)
    }

    @Test
    fun `the amount step shows the preferred rail and blocks only when no candidate affords it`() {
        val cashu = cashu(onchainMeltMint)
        val onchain = onchain(OnchainNetwork.Bitcoin)
        val candidates = listOf(cashu, onchain)
        assertEquals(PaymentRailID.Onchain, PaymentRouter.amountStepRail(candidates, PaymentPrivacy.Standard)?.id)
        assertEquals(PaymentRailID.Cashu, PaymentRouter.amountStepRail(candidates, PaymentPrivacy.Private)?.id)
        assertEquals(PaymentRailID.Cashu, PaymentRouter.amountStepRail(listOf(cashu), PaymentPrivacy.Standard)?.id)
        assertNull(PaymentRouter.amountStepRail(emptyList(), PaymentPrivacy.Private))
        val balances = mapOf(PaymentRailID.Cashu to 1_000L, PaymentRailID.Onchain to 50_000L)
        assertTrue(PaymentRouter.anyCandidateAffords(candidates, 20_000) { balances.getValue(it.id) })
        assertFalse(PaymentRouter.anyCandidateAffords(candidates, 60_000) { balances.getValue(it.id) })
        assertFalse(PaymentRouter.anyCandidateAffords(candidates, 0) { balances.getValue(it.id) })
    }

    @Test
    fun `the remembered privacy applies when possible`() {
        val both = setOf(PaymentPrivacy.Private, PaymentPrivacy.Standard)
        assertEquals(PaymentPrivacy.Standard, PaymentRouter.effectivePrivacy(both, PaymentPrivacy.Standard))
        assertEquals(PaymentPrivacy.Private, PaymentRouter.effectivePrivacy(both, PaymentPrivacy.Private))
        assertEquals(PaymentPrivacy.Private, PaymentRouter.effectivePrivacy(setOf(PaymentPrivacy.Private), PaymentPrivacy.Standard))
        assertNull(PaymentRouter.effectivePrivacy(emptySet(), PaymentPrivacy.Private))
    }

    @Test
    fun `receiving on-chain offers both rails only when both can`() {
        assertEquals(
            setOf(PaymentPrivacy.Private, PaymentPrivacy.Standard),
            router(cashu(onchainMeltMint), onchain(OnchainNetwork.Signet)).receivePrivacyChoice(ReceiveKind.Onchain),
        )
        assertEquals(
            setOf(PaymentPrivacy.Standard),
            router(cashu(lightningOnlyMint), onchain(OnchainNetwork.Signet)).receivePrivacyChoice(ReceiveKind.Onchain),
        )
        assertEquals(
            setOf(PaymentPrivacy.Private),
            router(cashu(onchainMeltMint), onchain(null)).receivePrivacyChoice(ReceiveKind.Onchain),
        )
        assertEquals(
            setOf(PaymentPrivacy.Private),
            router(cashu(onchainMeltMint), onchain(OnchainNetwork.Signet)).receivePrivacyChoice(ReceiveKind.Lightning),
        )
    }

    @Test
    fun `decoded send destinations map to routing destinations`() {
        val bip21 = "bitcoin:$mainnetAddress?amount=0.0001"
        val decoded = PaymentRequestDecodeResult.Onchain(mainnetAddress)
        assertEquals(
            PaymentDestination.BitcoinAddress(mainnetAddress, amountSat = 10_000, raw = bip21),
            PaymentDestination.from(bip21, decoded),
        )
        assertEquals(
            PaymentDestination.LightningAddress("alice@example.com"),
            PaymentDestination.from("alice@example.com", PaymentRequestDecodeResult.LightningAddress("alice@example.com")),
        )
        assertNull(PaymentDestination.from("x", PaymentRequestDecodeResult.Unrecognized))
    }

    @Test
    fun `requote pins the selected rail even when new options make it unaffordable`() {
        val cashuEstimate = RouteOption(
            railId = PaymentRailID.Cashu,
            privacy = PaymentPrivacy.Private,
            result = RailQuoteResult.Quoted(
                RailQuote(PaymentRailID.Cashu, PaymentPrivacy.Private, 50_000, 0, true, 50_000, detail = object : RailQuoteDetail {}),
            ),
            estimated = true,
        )
        val onchainShort = RouteOption(
            railId = PaymentRailID.Onchain,
            privacy = PaymentPrivacy.Standard,
            result = RailQuoteResult.Unaffordable(availableSat = 40_000, neededSat = 50_000),
        )
        val pinned = RouteDecision.decide(
            preference = PaymentPrivacy.Standard,
            candidates = listOf(cashuEstimate, onchainShort),
            pinnedRailId = PaymentRailID.Onchain,
        )
        assertEquals(PaymentRailID.Onchain, pinned.selected?.railId)
        assertFalse(pinned.payable)
        assertEquals(PrivacySwitchState.Enabled, pinned.privacySwitch)
    }
}
