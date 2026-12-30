package com.cashu.me.Core.Rails

import com.cashu.me.Core.CachedMaxMeltQuote
import com.cashu.me.Core.Rails.Cashu.CashuMeltDetail
import com.cashu.me.Core.Rails.Cashu.CashuMeltOperations
import com.cashu.me.Core.Rails.Cashu.CashuMeltPayment
import com.cashu.me.Core.Rails.Cashu.CashuPaymentRail
import com.cashu.me.Core.Rails.Cashu.CashuQuoteOptions
import com.cashu.me.Core.WalletState
import com.cashu.me.Core.CDK.MeltInputFeeChangedException
import com.cashu.me.Core.Rails.Cashu.MELT_FEE_CHANGED_MESSAGE
import com.cashu.me.Core.Rails.Cashu.MeltFeeChanged
import com.cashu.me.Core.Rails.Cashu.MeltPriceChanged
import com.cashu.me.Models.MeltPaymentResult
import com.cashu.me.Models.MeltPreparationFees
import com.cashu.me.Models.MeltQuoteInfo
import com.cashu.me.Models.MeltQuoteState
import com.cashu.me.Models.MeltSettlement
import com.cashu.me.Models.MintInfo
import com.cashu.me.Models.PaymentMethodKind
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The ecash rail through the routing interface (§7): today's melt quote and
 * melt, unchanged — the mint it picks, the fee reserve as an upper bound, a
 * reused Max quote, shortfalls, refusals, and async "processing" melts.
 */
class CashuPaymentRailTest {
    private val address = "bc1qcr8te4kr609gcawutmrza0j4xv80jy8z306fyu"
    private val big = MintInfo(
        url = "https://big.example",
        name = "Big",
        balance = 50_000,
        supportedMeltMethods = listOf(PaymentMethodKind.Bolt11, PaymentMethodKind.Onchain),
    )
    private val small = MintInfo(
        url = "https://small.example",
        name = "Small",
        balance = 2_000,
        supportedMeltMethods = listOf(PaymentMethodKind.Bolt11, PaymentMethodKind.Onchain),
    )

    private class FakeMelt(
        var feeReserve: Long = 500,
        var quoteFailure: Throwable? = null,
        var settlement: MeltSettlement = MeltSettlement.Settled,
        var meltFailure: Throwable? = null,
        var preparationFees: MeltPreparationFees = MeltPreparationFees(input = 0, swap = 0),
        var reviewFailure: Throwable? = null,
        var expiry: Long? = null,
    ) : CashuMeltOperations {
        val quoted = mutableListOf<Triple<String, Long?, String?>>()
        val melted = mutableListOf<Pair<String, String?>>()
        val reviewed = mutableListOf<String>()
        val paidWithFees = mutableListOf<MeltPreparationFees?>()

        val tiers = mutableListOf<FeeTier?>()

        override suspend fun createMeltQuote(
            request: String,
            amountSats: Long?,
            preferredMintURL: String?,
            onchainFeeTier: FeeTier?,
        ): MeltQuoteInfo {
            tiers += onchainFeeTier
            quoted += Triple(request, amountSats, preferredMintURL)
            quoteFailure?.let { throw it }
            return MeltQuoteInfo(
                id = "q${quoted.size}",
                mintUrl = preferredMintURL.orEmpty(),
                amount = amountSats ?: 1_000,
                feeReserve = feeReserve,
                paymentMethod = PaymentMethodKind.Onchain,
                state = MeltQuoteState.Unpaid,
                expiryEpochSeconds = expiry,
            )
        }

        override suspend fun reviewMeltPreparation(quote: MeltQuoteInfo): MeltPreparationFees {
            reviewed += quote.id
            reviewFailure?.let { throw it }
            return preparationFees
        }

        override suspend fun meltTokens(quoteId: String, mintUrl: String?, reviewedFees: MeltPreparationFees?): MeltPaymentResult {
            melted += quoteId to mintUrl
            paidWithFees += reviewedFees
            meltFailure?.let { throw it }
            return MeltPaymentResult(preimage = null, amount = 10_000, feePaid = 300, mintUrl = mintUrl.orEmpty(), settlement = settlement)
        }
    }

    private fun rail(melt: FakeMelt, scope: CoroutineScope, vararg mints: MintInfo) = CashuPaymentRail(
        walletState = MutableStateFlow(WalletState(isRuntimeReady = true, mints = mints.toList(), activeMint = mints.firstOrNull())),
        scope = scope,
        melt = melt,
    ) {}

    private fun request(amount: Long?, options: CashuQuoteOptions? = null) = RailQuoteRequest(
        destination = PaymentDestination.BitcoinAddress(address, raw = "bitcoin:$address?amount=0.0001"),
        amountSat = amount,
        options = options,
    )

    @Test
    fun `a quote is the mint's melt quote, its fee reserve an upper bound`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob())
        val melt = FakeMelt()
        val result = rail(melt, scope, big).quote(request(10_000)) as RailQuoteResult.Quoted
        assertEquals(PaymentPrivacy.Private, result.quote.privacy)
        assertEquals(10_000L, result.quote.amountSat)
        assertEquals(500L, result.quote.feeSat)
        assertTrue(result.quote.feeIsUpperBound)
        assertEquals(10_500L, result.quote.totalSat)
        // Quoted with what was entered, at the paying mint.
        assertEquals(Triple("bitcoin:$address?amount=0.0001", 10_000L, big.url), melt.quoted.single())
        scope.cancel()
    }

    @Test
    fun `the user's mint is used, and a shortfall there is unaffordable`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob())
        val melt = FakeMelt(feeReserve = 600)
        // 1_500 fits the small mint's balance but not with its fee reserve.
        val result = rail(melt, scope, big, small).quote(request(1_500, CashuQuoteOptions(selectedMintUrl = small.url)))
        result as RailQuoteResult.Unaffordable
        assertEquals(2_000L, result.availableSat)
        assertEquals(2_100L, result.neededSat)
        assertEquals(small.url, (result.detail as CashuMeltDetail).mintUrl)
        assertEquals(small.url, melt.quoted.single().third)
        scope.cancel()
    }

    @Test
    fun `a refusal for balance is unaffordable, any other refusal failed`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob())
        val melt = FakeMelt(quoteFailure = IllegalStateException("Insufficient funds"))
        val short = rail(melt, scope, big).quote(request(10_000)) as RailQuoteResult.Unaffordable
        assertEquals(50_000L, short.availableSat)
        assertTrue((short.detail as CashuMeltDetail).errorInsufficient)

        melt.quoteFailure = IllegalStateException("mint offline")
        val failed = rail(melt, scope, big).quote(request(10_000)) as RailQuoteResult.Failed
        assertEquals(failed.message, (failed.detail as CashuMeltDetail).error)
        scope.cancel()
    }

    @Test
    fun `a matching Max quote is reused, not asked for again`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob())
        val melt = FakeMelt()
        val raw = "bitcoin:$address?amount=0.0001"
        val cached = MeltQuoteInfo("max", big.url, 49_000, 900, PaymentMethodKind.Onchain, MeltQuoteState.Unpaid, null)
        val options = CashuQuoteOptions(reusableQuote = CachedMaxMeltQuote(raw, 49_000, big.url, cached))
        val result = rail(melt, scope, big).quote(request(49_000, options)) as RailQuoteResult.Quoted
        assertEquals("max", (result.quote.detail as CashuMeltDetail).meltQuote?.id)
        assertTrue(melt.quoted.isEmpty())
        scope.cancel()
    }

    @Test
    fun `an invoice's own amount is not overridden`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob())
        val melt = FakeMelt()
        val invoice = RailQuoteRequest(PaymentDestination.LightningInvoice("lnbc1invoice", amountSat = 1_000), amountSat = null)
        rail(melt, scope, big).quote(invoice)
        assertEquals(Triple("lnbc1invoice", null, big.url), melt.quoted.single())
        scope.cancel()
    }

    @Test
    fun `paying melts the quote at its mint, settled or processing`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob())
        val melt = FakeMelt()
        val rail = rail(melt, scope, big)
        val quote = (rail.quote(request(10_000)) as RailQuoteResult.Quoted).quote
        val settled = rail.pay(quote) as RailPaymentResult.Settled
        assertEquals("q1" to big.url, melt.melted.single())
        assertEquals(MeltSettlement.Settled, (settled.detail as CashuMeltPayment).result.settlement)

        melt.settlement = MeltSettlement.Pending
        val processing = rail.pay(quote) as RailPaymentResult.Pending
        assertEquals(PendingKind.Processing, processing.kind)
        assertNull(processing.reference)

        val failure = IllegalStateException("route not found")
        melt.meltFailure = failure
        assertEquals(failure, (rail.pay(quote) as RailPaymentResult.Failed).error)
        scope.cancel()
    }

    @Test
    fun `Review's Speed reaches the mint and skips a Max quote fetched at the default fee`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob())
        val melt = FakeMelt()
        val raw = "bitcoin:$address?amount=0.0001"
        val cached = MeltQuoteInfo("max", big.url, 10_000, 900, PaymentMethodKind.Onchain, MeltQuoteState.Unpaid, null)
        val options = CashuQuoteOptions(
            reusableQuote = CachedMaxMeltQuote(raw, 10_000, big.url, cached),
            feeTier = FeeTier.Slow,
        )
        rail(melt, scope, big).quote(request(10_000, options))
        assertEquals(listOf<FeeTier?>(FeeTier.Slow), melt.tiers)
        // Lightning never carries an on-chain tier.
        rail(melt, scope, big).quote(
            RailQuoteRequest(PaymentDestination.LightningInvoice("lnbc1", 1_000), null, options = CashuQuoteOptions(feeTier = FeeTier.Fast)),
        )
        assertEquals(null, melt.tiers.last())
        scope.cancel()
    }

    @Test
    fun `an on-chain review includes the preparation fees and paying holds the melt to them`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob())
        val fees = MeltPreparationFees(input = 3, swap = 2)
        val melt = FakeMelt(preparationFees = fees)
        val rail = rail(melt, scope, big)
        val quote = (rail.quote(request(10_000)) as RailQuoteResult.Quoted).quote
        assertEquals(listOf("q1"), melt.reviewed)
        assertEquals(505L, quote.feeSat)
        assertTrue(quote.feeIsUpperBound)
        assertEquals(10_505L, quote.totalSat)
        assertEquals(fees, (quote.detail as CashuMeltDetail).meltQuote?.preparationFees)

        rail.pay(quote) as RailPaymentResult.Settled
        assertEquals(listOf<MeltPreparationFees?>(fees), melt.paidWithFees)
        scope.cancel()
    }

    @Test
    fun `a fee that changed after review is sent back to the review, nothing paid`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob())
        val melt = FakeMelt(preparationFees = MeltPreparationFees(input = 1, swap = 0))
        val rail = rail(melt, scope, big)
        val quote = (rail.quote(request(10_000)) as RailQuoteResult.Quoted).quote
        melt.meltFailure = MeltInputFeeChangedException(expected = 1, actual = 2)
        val failed = rail.pay(quote) as RailPaymentResult.Failed
        assertTrue(failed.error is MeltFeeChanged)
        assertTrue(failed.requiresFreshQuote)
        assertEquals(
            MELT_FEE_CHANGED_MESSAGE,
            com.cashu.me.Core.Wallet.WalletErrorMessages.classify(failed.error).text,
        )
        assertEquals("The mint's fee changed. Check it and send again.", MELT_FEE_CHANGED_MESSAGE)
        scope.cancel()
    }

    @Test
    fun `preparation fees the balance can't cover, or a refusal to prepare, are no quote`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob())
        // 1_500 + 400 fits the small mint's 2_000, the preparation's 200 more doesn't.
        val melt = FakeMelt(feeReserve = 400, preparationFees = MeltPreparationFees(input = 150, swap = 50))
        val options = CashuQuoteOptions(selectedMintUrl = small.url)
        val short = rail(melt, scope, big, small).quote(request(1_500, options)) as RailQuoteResult.Unaffordable
        assertEquals(2_100L, short.neededSat)

        melt.reviewFailure = IllegalStateException("Insufficient funds")
        val refused = rail(melt, scope, big).quote(request(10_000)) as RailQuoteResult.Unaffordable
        assertTrue((refused.detail as CashuMeltDetail).errorInsufficient)

        melt.reviewFailure = IllegalStateException("mint offline")
        val failed = rail(melt, scope, big).quote(request(10_000)) as RailQuoteResult.Failed
        assertEquals(failed.message, (failed.detail as CashuMeltDetail).error)
        scope.cancel()
    }

    @Test
    fun `Lightning melts are not prepared for review`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob())
        val melt = FakeMelt(preparationFees = MeltPreparationFees(input = 5, swap = 0))
        val rail = rail(melt, scope, big)
        val quote = (rail.quote(
            RailQuoteRequest(PaymentDestination.LightningInvoice("lnbc1invoice", amountSat = 1_000), amountSat = null),
        ) as RailQuoteResult.Quoted).quote
        assertTrue(melt.reviewed.isEmpty())
        assertEquals(500L, quote.feeSat)
        rail.pay(quote)
        assertEquals(listOf<MeltPreparationFees?>(null), melt.paidWithFees)
        scope.cancel()
    }

    @Test
    fun `an expired quote is prepared again and paid only at no higher preparation fee`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob())
        val reviewedFees = MeltPreparationFees(input = 2, swap = 0)
        val melt = FakeMelt(preparationFees = reviewedFees, expiry = 1)
        val rail = rail(melt, scope, big)
        val quote = (rail.quote(request(10_000)) as RailQuoteResult.Quoted).quote

        melt.preparationFees = MeltPreparationFees(input = 3, swap = 0)
        val dearer = rail.pay(quote) as RailPaymentResult.Failed
        assertTrue(dearer.error is MeltPriceChanged)
        assertTrue(dearer.requiresFreshQuote)
        assertTrue(melt.melted.isEmpty())

        melt.preparationFees = reviewedFees
        rail.pay(quote) as RailPaymentResult.Settled
        assertEquals(listOf<MeltPreparationFees?>(reviewedFees), melt.paidWithFees)
        assertEquals(listOf("q1", "q2", "q3"), melt.reviewed)
        scope.cancel()
    }

    @Test
    fun `the quoted fee option names its tier and the tiers on offer`() = runBlocking {
        val detail = CashuMeltDetail(
            request = address,
            mint = big,
            meltQuote = MeltQuoteInfo(
                "q", big.url, 10_000, 900, PaymentMethodKind.Onchain, MeltQuoteState.Unpaid, null,
                estimatedBlocks = 6,
                onchainFeeOptions = listOf(
                    com.cashu.me.Models.OnchainMeltFeeOption(6, 900),
                    com.cashu.me.Models.OnchainMeltFeeOption(1, 2_000),
                ),
            ),
        )
        assertEquals(FeeTier.Normal, detail.selectedTier)
        assertEquals(setOf(FeeTier.Normal, FeeTier.Fast), detail.offeredTiers)
    }

    @Test
    fun `while not selected the mint is evaluated from its balance, never asked`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob())
        val melt = FakeMelt()
        val rail = rail(melt, scope, big, small)
        val fits = rail.estimate(request(10_000)) as RailQuoteResult.Quoted
        assertEquals(10_000L, fits.quote.totalSat)
        assertEquals(big.url, (fits.quote.detail as CashuMeltDetail).mintUrl)
        val short = rail.estimate(request(60_000)) as RailQuoteResult.Unaffordable
        assertEquals(50_000L, short.availableSat)
        assertTrue(melt.quoted.isEmpty())
        // Its own payments (tokens, requests) aren't routed here.
        assertNull(rail.estimate(RailQuoteRequest(PaymentDestination.EcashToken("cashuB"), 1)))
        scope.cancel()
    }

    @Test
    fun `wrong-network bitcoin address does not match a mint on another network`() {
        val signetMint = MintInfo(
            url = "https://signet.example",
            balance = 50_000,
            supportedMeltMethods = listOf(com.cashu.me.Models.PaymentMethodKind.Onchain),
        )
        val state = WalletState(isRuntimeReady = true, mints = listOf(signetMint))
        val mainnetDest = PaymentDestination.BitcoinAddress("bc1qcr8te4kr609gcawutmrza0j4xv80jy8z306fyu")
        val signetDest = PaymentDestination.BitcoinAddress("tb1qw508d6qejxtdg4y5r3zarvary0c5xw7kxpjzsx")
        val lookup: (String) -> com.cashu.me.Core.Rails.Onchain.OnchainNetwork? = {
            com.cashu.me.Core.Rails.Onchain.OnchainNetwork.Signet
        }
        org.junit.Assert.assertFalse(com.cashu.me.Core.Rails.Cashu.cashuCanPay(state, mainnetDest, lookup))
        assertTrue(com.cashu.me.Core.Rails.Cashu.cashuCanPay(state, signetDest, lookup))
    }

    @Test
    fun `bolt12-only mint can pay a lightning address via bip353`() {
        val bolt12Mint = MintInfo(
            url = "https://bolt12.example",
            balance = 50_000,
            supportedMeltMethods = listOf(com.cashu.me.Models.PaymentMethodKind.Bolt12),
        )
        val state = WalletState(isRuntimeReady = true, mints = listOf(bolt12Mint))
        assertTrue(com.cashu.me.Core.Rails.Cashu.cashuCanPay(state, PaymentDestination.LightningAddress("alice@example.com")))
    }
}


class ExpiredMeltQuoteTest {
    private fun melt(expiry: Long?) = com.cashu.me.Models.MeltQuoteInfo(
        id = "q", mintUrl = "https://mint.example.com", amount = 5_000, feeReserve = 1_379,
        paymentMethod = com.cashu.me.Models.PaymentMethodKind.Onchain,
        state = com.cashu.me.Models.MeltQuoteState.Unpaid, expiryEpochSeconds = expiry,
    )

    @org.junit.Test
    fun aQuoteThatExpiredOrIsAboutToNeedsAFreshOne() {
        org.junit.Assert.assertTrue(com.cashu.me.Core.Rails.Cashu.needsFreshMeltQuote(melt(999), 1_000))
        org.junit.Assert.assertTrue(com.cashu.me.Core.Rails.Cashu.needsFreshMeltQuote(melt(1_004), 1_000))
        org.junit.Assert.assertFalse(com.cashu.me.Core.Rails.Cashu.needsFreshMeltQuote(melt(1_060), 1_000))
        org.junit.Assert.assertFalse(com.cashu.me.Core.Rails.Cashu.needsFreshMeltQuote(melt(null), 1_000))
        org.junit.Assert.assertFalse(com.cashu.me.Core.Rails.Cashu.needsFreshMeltQuote(melt(0), 1_000))
    }

    @org.junit.Test
    fun aPriceChangeReadsAsItsOwnMessage() {
        org.junit.Assert.assertEquals(
            "The mint's fee changed. Check it and send again.",
            com.cashu.me.Core.Wallet.WalletErrorMessages.classify(com.cashu.me.Core.Rails.Cashu.MeltPriceChanged()).text,
        )
    }
}
