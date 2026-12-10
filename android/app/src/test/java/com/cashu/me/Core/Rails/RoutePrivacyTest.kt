package com.cashu.me.Core.Rails

import com.cashu.me.Core.Rails.Onchain.OnchainNetwork
import com.cashu.me.Core.visibleUnissuedMintQuotes
import com.cashu.me.Models.MintQuoteInfo
import com.cashu.me.Models.MintQuoteState
import com.cashu.me.Models.PaymentMethodKind
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The mint never learns a destination it doesn't pay (onchain-wallet.md §7
 * step 2), network probes stay invisible, and the mint's own calls name the
 * detected network (§1 "Network").
 */
class RoutePrivacyTest {
    private val destination = PaymentDestination.BitcoinAddress("bc1qcr8te4kr609gcawutmrza0j4xv80jy8z306fyu")
    private object Detail : RailQuoteDetail
    private object Paid : RailPaymentDetail

    /** A rail that, like the mint, reveals the destination when asked; [spendable] answers locally. */
    private class Rail(
        override val id: PaymentRailID,
        override val privacy: PaymentPrivacy,
        private val revealing: Boolean,
        private val spendable: Long,
        private val fee: Long,
    ) : PaymentRail {
        override val isAvailable: StateFlow<Boolean> = MutableStateFlow(true)
        override val balance: StateFlow<RailBalance> = MutableStateFlow(RailBalance(spendableSat = spendable))
        override val activity: StateFlow<List<RailActivity>> = MutableStateFlow(emptyList())
        override val sourceLabel = id.raw
        var quotes = 0
        override fun canPay(destination: PaymentDestination) = true
        override fun canReceive(kind: ReceiveKind) = false
        override suspend fun refresh() = Unit

        override fun estimate(request: RailQuoteRequest): RailQuoteResult? {
            if (!revealing) return null
            val amount = request.amountSat ?: 0
            return if (amount <= spendable) {
                RailQuoteResult.Quoted(RailQuote(id, privacy, amount, 0, true, amount, Detail))
            } else {
                RailQuoteResult.Unaffordable(spendable, amount)
            }
        }

        override suspend fun quote(request: RailQuoteRequest): RailQuoteResult {
            quotes += 1
            val amount = request.amountSat ?: 0
            return if (amount + fee <= spendable) {
                RailQuoteResult.Quoted(RailQuote(id, privacy, amount, fee, revealing, amount + fee, Detail))
            } else {
                RailQuoteResult.Unaffordable(spendable, amount + fee)
            }
        }

        override suspend fun pay(quote: RailQuote): RailPaymentResult = RailPaymentResult.Settled(id, quote.amountSat, quote.feeSat, Paid)
    }

    private fun mint(spendable: Long = 50_000, fee: Long = 900) =
        Rail(PaymentRailID.Cashu, PaymentPrivacy.Private, revealing = true, spendable = spendable, fee = fee)

    private fun wallet(spendable: Long = 80_000) =
        Rail(PaymentRailID.Onchain, PaymentPrivacy.Standard, revealing = false, spendable = spendable, fee = 281)

    @Test
    fun `preferring on-chain never asks the mint`() = runBlocking {
        val mint = mint()
        val wallet = wallet()
        val plan = PaymentRouter { listOf(mint, wallet) }.plan(destination, 10_000, PaymentPrivacy.Standard)
        assertEquals(PaymentRailID.Onchain, plan.selectedQuote?.railId)
        assertEquals(0, mint.quotes)
        assertEquals(1, wallet.quotes)
        // The mint could pay, from its balance: the switch stays usable.
        assertEquals(PrivacySwitchState.Enabled, plan.privacySwitch)
        assertTrue(plan.candidates.single { it.railId == PaymentRailID.Cashu }.estimated)
    }

    @Test
    fun `flipping to the mint asks it then, and only then`() = runBlocking {
        val mint = mint()
        val router = PaymentRouter { listOf(mint, wallet()) }
        val plan = router.plan(destination, 10_000, PaymentPrivacy.Standard)
        val flipped = router.replan(plan, PaymentPrivacy.Private)
        assertTrue(flipped.needsQuote)
        assertFalse(flipped.payable)
        assertNull(flipped.selectedQuote)
        assertEquals(0, mint.quotes)
        val resolved = router.resolve(flipped)
        assertEquals(1, mint.quotes)
        assertFalse(resolved.needsQuote)
        assertEquals(PaymentRailID.Cashu, resolved.selectedQuote?.railId)
        assertEquals(900L, resolved.selectedQuote?.feeSat)
        // Flipping back and forth again asks no one.
        val back = router.replan(router.replan(resolved, PaymentPrivacy.Standard), PaymentPrivacy.Private)
        assertFalse(back.needsQuote)
        assertEquals(1, mint.quotes)
    }

    @Test
    fun `preferring private asks the mint, which then decides by its real fee`() = runBlocking {
        // 10_000 fits the balance, not with the fee reserve.
        val mint = mint(spendable = 10_500)
        val plan = PaymentRouter { listOf(mint, wallet()) }.plan(destination, 10_000, PaymentPrivacy.Private)
        assertEquals(1, mint.quotes)
        assertEquals(PaymentRailID.Cashu, plan.selected?.railId)
        assertFalse(plan.payable)
        assertEquals(RouteNote.KeepPrivateCannotPay, plan.note)
    }

    @Test
    fun `a mint short of balance is never asked while on-chain pays`() = runBlocking {
        val mint = mint(spendable = 1_000)
        val plan = PaymentRouter { listOf(mint, wallet()) }.plan(destination, 10_000, PaymentPrivacy.Standard)
        assertEquals(0, mint.quotes)
        assertEquals(PrivacySwitchState.Disabled, plan.privacySwitch)
        assertEquals(RouteNote.OtherSideCannotPay, plan.note)
    }

    @Test
    fun `a lone mint rail is asked straight away`() = runBlocking {
        val mint = mint()
        val plan = PaymentRouter { listOf(mint) }.plan(PaymentDestination.LightningInvoice("lnbc1", 1_000), 1_000, PaymentPrivacy.Standard)
        assertEquals(1, mint.quotes)
        assertTrue(plan.payable)
    }

    @Test
    fun `network probes are hidden until Receive shows them`() {
        fun quote(id: String) = MintQuoteInfo(
            id = id, request = "bc1q$id", amount = null, paymentMethod = PaymentMethodKind.Onchain,
            state = MintQuoteState.Unpaid, expiryEpochSeconds = null, mintUrl = "https://mint.example",
        )
        val quotes = listOf(quote("shown"), quote("probe"), quote("transfer"))
        assertEquals(
            listOf("shown"),
            visibleUnissuedMintQuotes(quotes, transferQuoteIds = setOf("transfer"), probeQuoteIds = setOf("probe")).map { it.id },
        )
        // Released by Receive: listed like any deposit address.
        assertEquals(
            listOf("shown", "probe"),
            visibleUnissuedMintQuotes(quotes, transferQuoteIds = setOf("transfer"), probeQuoteIds = emptySet()).map { it.id },
        )
    }

    @Test
    fun `the mint's calls name the detected network, the hostname only before detection`() {
        assertEquals(OnchainNetwork.Bitcoin, OnchainNetwork.forMintCalls(OnchainNetwork.Bitcoin, "https://signet.mint.example"))
        assertEquals(OnchainNetwork.Regtest, OnchainNetwork.forMintCalls(OnchainNetwork.Regtest, "http://127.0.0.1:3338"))
        assertEquals(OnchainNetwork.Signet, OnchainNetwork.forMintCalls(null, "https://onchain.cashudevkit.org"))
        assertEquals(OnchainNetwork.Testnet, OnchainNetwork.forMintCalls(null, "https://testnet.mint.example"))
        assertEquals(OnchainNetwork.Bitcoin, OnchainNetwork.forMintCalls(null, "https://mint.example"))
    }
}
