package com.cashu.me.ui.receive

import com.cashu.me.format.AmountDisplayContext
import com.cashu.me.model.CashuRequest
import com.cashu.me.model.MintInfo
import com.cashu.me.model.MintQuoteInfo
import com.cashu.me.model.MintQuoteRetryState
import com.cashu.me.model.MintQuoteRetryStatus
import com.cashu.me.model.MintQuoteState
import com.cashu.me.model.PaymentMethodKind
import com.cashu.me.model.PaymentMethodKind.Bolt11
import com.cashu.me.model.PaymentMethodKind.Bolt12
import com.cashu.me.model.PaymentMethodKind.Onchain
import com.cashu.me.model.TransactionKind
import com.cashu.me.model.TransactionStatus
import com.cashu.me.model.TransactionType
import com.cashu.me.model.WalletTransaction
import com.cashu.me.quotes.OnchainDepositStatus
import com.cashu.me.quotes.OnchainPaymentObservation
import com.cashu.me.quotes.WatchedMintQuote
import com.cashu.me.requests.CashuRequestPersistence
import com.cashu.me.requests.CashuRequestStore
import com.cashu.me.ui.FlowEffects
import com.cashu.me.ui.awaitUninterrupted
import com.cashu.me.ui.receive.ReceiveRequestFlow.Step
import com.cashu.me.wallet.MintQuoteSyncResult
import com.cashu.me.wallet.ReceiveConfirmationOwner
import com.cashu.me.wallet.ReceiveRequestFlowWallet
import com.cashu.me.wallet.WalletState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** Asking for a payment driven without its screen: what is requested, what a late answer may touch, and the receipt. */
@OptIn(ExperimentalCoroutinesApi::class)
class ReceiveRequestFlowTest {
    private val alpha = MintInfo(
        url = "https://alpha.example",
        name = "Alpha",
        units = listOf("sat", "usd"),
        supportedMintMethods = listOf(Bolt11, Bolt12, Onchain),
        supportsBolt12MintDescription = true,
    )
    private val beta = MintInfo(url = "https://beta.example", name = "Beta", supportedMintMethods = listOf(Bolt11))
    private val wallet = FakeWallet()
    private val store = CashuRequestStore(MemoryRequests())
    private var state = WalletState(mints = listOf(alpha, beta), activeMint = alpha)

    /** The screen: its scope, its effects and its flow. */
    private inner class Screen(private val test: TestScope, quote: MintQuoteInfo?) {
        val scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(test.testScheduler))
        val flow = ReceiveRequestFlow(
            wallet = wallet,
            requestStore = store,
            scope = scope,
            walletState = { state },
            display = AmountDisplayContext(),
            initialQuote = quote,
        )
        private val onScreen get() = (flow.step as? Step.Request)?.shown
        private val effects = FlowEffects(test, scope).apply {
            launchedEffect({ flow.unit }) { flow.entryContextChanged(AmountDisplayContext()) }
            launchedEffect({
                Triple(flow.offerDescriptionContext, store.state.value.requests, flow.supportsOfferDescription)
            }) { flow.restoreOfferDescription() }
            launchedEffect({ flow.mint }) { flow.mintChanged() }
            launchedEffect({ flow.oldAddresses.takeUnless { flow.step is Step.Received } }) {
                if (flow.step !is Step.Received) flow.oldAddresses.forEach { launch { flow.followOldAddress(it) } }
            }
            launchedEffect({ onScreen }) { onScreen?.let { flow.present(it) } }
            launchedEffect({ onScreen }) { onScreen?.let { flow.follow(it) } }
            launchedEffect({ onScreen?.let { it.watched.quote.mintUrl to it.depositStatus?.isSeen } }) {
                onScreen?.let { if (it.depositStatus?.isSeen == true) flow.depositSeen(it) }
            }
        }

        val shown get() = (flow.step as Step.Request).shown
        val receipt get() = (flow.step as Step.Received).receipt
        val failure get() = (flow.step as Step.Failed).failure

        fun act(action: ReceiveRequestFlow.() -> Unit = {}) {
            flow.action()
            effects.settle()
        }

        /** The wallet's watch of [quote] reports. */
        fun report(quote: MintQuoteInfo, change: WatchedMintQuote.() -> WatchedMintQuote = { this }) {
            wallet.watch(quote.id).tryEmit(WatchedMintQuote(quote).change())
            effects.settle()
        }

        /** An invoice for [amount], on screen. */
        fun invoice(amount: String = "21"): MintQuoteInfo {
            act { type(amount) }
            act { createRequest() }
            return shown.quote
        }

        fun request(method: PaymentMethodKind): MintQuoteInfo {
            act { selectMethod(method) }
            return shown.quote
        }

        fun close() = scope.cancel()
    }

    private fun screenTest(quote: MintQuoteInfo? = null, body: suspend Screen.() -> Unit) = runTest {
        val screen = Screen(this, quote)
        screen.act()
        try {
            screen.body()
        } finally {
            screen.close()
        }
    }

    // Making a request

    @Test
    fun theTypedAmountIsRequestedInItsUnitAtThePickedMint() = screenTest {
        act { selectUnit("usd") }
        act { type("5") }
        act { createRequest() }
        assertEquals("In cents", listOf("create bolt11 500 usd alpha null"), wallet.calls)
        assertFalse(flow.isCreating)
        assertEquals("quote-1", shown.quote.id)
        assertEquals("usd", flow.unit)
    }

    @Test
    fun thePickedMintIsForThisReceive() = screenTest {
        act { type("21") }
        act { selectMint(beta) }
        assertEquals("Another mint starts the amount over", "", flow.amount.raw)
        act { type("22") }
        act { createRequest() }
        assertEquals(listOf("create bolt11 22 sat beta null"), wallet.calls)
        assertEquals(alpha, state.activeMint)
    }

    @Test
    fun anotherMintStartsOnItsOwnUnit() = screenTest {
        val dollars = beta.copy(units = listOf("sat", "usd"))
        state = state.copy(mints = listOf(alpha, dollars))
        act { selectUnit("usd") }
        act { selectMint(dollars) }
        assertEquals("sat", flow.unit)
        assertEquals("sat", flow.amount.unit)
    }

    @Test
    fun whatCannotBeRequestedIsSaidUnderTheAmount() = screenTest {
        act { createRequest() }
        assertEquals("Enter an amount.", flow.inputError)
        act { type("1") }
        assertNull(flow.inputError)
        state = WalletState()
        act { createRequest() }
        assertEquals("Add a mint first.", flow.inputError)
        assertEquals(Step.Input, flow.step)
        assertTrue(wallet.calls.isEmpty())
    }

    @Test
    fun aRailWithoutAnAmountRequestsAtOnceAndReusesWhatIsStillOpen() = screenTest {
        wallet.address = quote("address", Onchain, amount = null)
        act { selectMethod(Onchain) }
        assertEquals(listOf("reuse address alpha"), wallet.calls)
        assertEquals("address", shown.quote.id)

        wallet.calls.clear()
        act { newAddress() }
        assertEquals("A new address does not look for the old one", listOf("create onchain null sat alpha null"), wallet.calls)
    }

    @Test
    fun anAddressIsNeverAskedForWithAnAmount() = screenTest {
        wallet.create = { error("offline") }
        act { selectMethod(Onchain) }
        wallet.create = null
        wallet.calls.clear()
        act { type("21") }
        act { createRequest() }
        assertEquals(listOf("reuse address alpha", "create onchain null sat alpha null"), wallet.calls)
    }

    @Test
    fun aMintWithoutTheKeypadsMethodLandsOnOneItHas() = screenTest {
        state = WalletState(mints = listOf(alpha.copy(supportedMintMethods = listOf(Onchain))))
        act()
        assertEquals(Onchain, flow.method)
        assertEquals(Onchain, shown.quote.paymentMethod)
    }

    @Test
    fun newsAboutTheMintLeavesARequestOnScreenAlone() = screenTest {
        val quote = invoice()
        state = state.copy(mints = listOf(alpha.copy(supportedMintMethods = listOf(Onchain)), beta))
        act()
        assertEquals(quote, shown.quote)
        assertEquals(Bolt11, flow.method)
    }

    @Test
    fun theLatestRequestWinsOverASlowerOne() = screenTest {
        val slow = CompletableDeferred<MintQuoteInfo>()
        val latest = CompletableDeferred<MintQuoteInfo>()
        wallet.create = { slow.awaitUninterrupted() }
        act { selectMethod(Bolt12) }
        wallet.create = { latest.await() }
        act { selectMethod(Onchain) }

        slow.complete(quote("slow", Bolt12, amount = null))
        act()
        assertEquals(Step.Input, flow.step)
        assertTrue("The latest is still being made", flow.isCreating)

        latest.complete(quote("latest", Onchain, amount = null))
        act()
        assertEquals("latest", shown.quote.id)
        assertFalse(flow.isCreating)
    }

    @Test
    fun aRequestOnScreenStaysUntilTheNextOneLands() = screenTest {
        val offer = request(Bolt12)
        val pending = CompletableDeferred<MintQuoteInfo>()
        wallet.create = { pending.await() }
        act { setOfferAmount(500) }
        assertEquals(offer, shown.quote)
        assertTrue(flow.isCreating)
        pending.complete(quote("fixed", Bolt12, amount = 500))
        act()
        assertEquals("fixed", shown.quote.id)
    }

    @Test
    fun leavingStopsTheWaiting() = screenTest {
        val pending = CompletableDeferred<MintQuoteInfo>()
        wallet.create = { pending.await() }
        act { type("21") }
        act { createRequest() }
        close()
        pending.complete(quote("late", Bolt11))
        act()
        assertEquals(Step.Input, flow.step)
    }

    // Failure

    @Test
    fun tryAgainAsksForTheSameRequest() = screenTest {
        wallet.create = { error("offline") }
        act { type("21") }
        act { createRequest() }
        assertEquals("Couldn't Create Invoice", failure.title)
        assertEquals("Couldn't reach the mint. Check your connection and try again.", failure.message)
        assertFalse(flow.isCreating)

        wallet.create = null
        act { tryAgain() }
        assertEquals(List(2) { "create bolt11 21 sat alpha null" }, wallet.calls)
        assertEquals(21L, shown.quote.amount)
    }

    @Test
    fun tryAgainKeepsAFixedOfferAmountAndTheWishForSomethingNew() = screenTest {
        request(Bolt12)
        wallet.calls.clear()
        wallet.create = { error("offline") }
        act { setOfferAmount(500) }
        act { tryAgain() }
        assertEquals(List(2) { "create bolt12 500 sat alpha null" }, wallet.calls)

        wallet.create = null
        act { tryAgain() }
        wallet.calls.clear()
        wallet.create = { error("offline") }
        act { newAddress() }
        assertEquals("Couldn't Create Address", failure.title)
        act { tryAgain() }
        assertEquals("Never the old address", List(2) { "create onchain null sat alpha null" }, wallet.calls)
    }

    /** A page opened for a request made in Receive: the mint it was made at is not the default one. */
    @Test
    fun checkTryAgainOnAPageStaysAtTheRequestsMintAndUnit() {
        val gamma = alpha.copy(url = "https://gamma.example", name = "Gamma")
        state = state.copy(mints = listOf(alpha, beta, gamma))
        screenTest(quote("offer", Bolt12, amount = null, unit = "usd", mintUrl = gamma.url)) {
            wallet.calls.clear()
            wallet.create = { error("offline") }
            act { setOfferAmount(500) }
            wallet.create = null
            act { tryAgain() }
            assertEquals(List(2) { "create bolt12 500 usd gamma null" }, wallet.calls)
        }
    }

    @Test
    fun checkTryAgainForANewAddressStaysAtItsMint() {
        val gamma = alpha.copy(url = "https://gamma.example", name = "Gamma")
        state = state.copy(mints = listOf(alpha, beta, gamma))
        screenTest(quote("address", Onchain, amount = null, mintUrl = gamma.url)) {
            wallet.calls.clear()
            wallet.create = { error("offline") }
            act { newAddress() }
            wallet.create = null
            act { tryAgain() }
            assertEquals(List(2) { "create onchain null sat gamma null" }, wallet.calls)
        }
    }

    // The payment

    @Test
    fun aReceiptNeedsIssuedEcash() = screenTest {
        val quote = invoice("21")
        report(quote.copy(state = MintQuoteState.Paid, amountPaid = 21))
        assertEquals(MintQuoteSettlementState.PaymentDetected, shown.settlementState)
        report(quote.copy(state = MintQuoteState.Paid, amountPaid = 21)) { copy(isIssuing = true) }
        assertEquals(MintQuoteSettlementState.Issuing, shown.settlementState)
        report(quote.paid(21)) { copy(isIssuing = true) }
        assertTrue("Issuing still runs", flow.step is Step.Request)

        report(quote.paid(21))
        assertEquals(ReceiveReceipt(21, "sat", "Alpha", Bolt11), receipt)
    }

    @Test
    fun anInvoiceBeingAddedDoesNotGoBackToItsCountdown() = screenTest {
        val quote = invoice("21")
        assertNull(shown.settlementState)
        report(quote.copy(amountPaid = 21)) { copy(isIssuing = true) }
        val shown = shown
        report(quote.paid(21))
        shown.update(WatchedMintQuote(quote.paid(21)))
        assertEquals("What the leaving request says", MintQuoteSettlementState.Issuing, shown.settlementState)
    }

    @Test
    fun aRequestReplacedOnScreenHasNoReceiptAndKeepsWhatItShowed() = screenTest {
        val first = request(Bolt12)
        val leaving = shown
        // It is composed, and watched, until it has slid away.
        scope.launch { flow.follow(leaving) }
        act { newReusableOffer() }
        val next = shown

        report(first.paid(21))
        assertEquals(21L, leaving.watched.quote.amountPaid)
        assertEquals(0L, next.watched.quote.amountPaid)
        assertSame(next, shown)
    }

    @Test
    fun aReceiptStaysUntilItIsDismissed() = screenTest {
        val quote = request(Bolt12)
        val leaving = shown
        report(quote.paid(21))
        // The request keeps its watch while it fades out under the receipt.
        scope.launch { flow.follow(leaving) }
        act()
        report(quote.paid(50))
        assertEquals(21L, receipt.amount)

        act { returnToRequest() }
        report(quote.paid(50))
        assertEquals("The payment missed meanwhile has its own", 29L, receipt.amount)
    }

    @Test
    fun aReusableOfferCountsEachPaymentOnce() = screenTest(quote("offer", Bolt12, amount = null).paid(100)) {
        val quote = shown.quote
        report(quote)
        assertEquals("What was paid before is not news", MintQuoteSettlementState.Ready, shown.settlementState)

        report(quote.paid(121))
        assertEquals(ReceiveReceipt(21, "sat", "Alpha", Bolt12), receipt)
        act { returnToRequest() }
        assertEquals("offer", shown.quote.id)
        report(quote.paid(121))
        assertTrue("The same payment does not come up again", flow.step is Step.Request)
        report(quote.paid(130))
        assertEquals(9L, receipt.amount)
    }

    @Test
    fun anotherOfferStartsItsOwnCount() = screenTest(quote("offer", Bolt12, amount = null).paid(100)) {
        wallet.create = { quote("fixed", Bolt12, amount = 500) }
        act { setOfferAmount(500) }
        report(shown.quote.paid(500))
        assertEquals(500L, receipt.amount)
    }

    @Test
    fun aRequestMadeWhileAReceiptIsUpWaitsBehindIt() = screenTest {
        val offer = request(Bolt12)
        val pending = CompletableDeferred<MintQuoteInfo>()
        wallet.create = { pending.await() }
        act { newReusableOffer() }
        report(offer.paid(21))
        assertEquals(21L, receipt.amount)

        pending.complete(quote("next", Bolt12, amount = null))
        act()
        assertEquals("The receipt stays", 21L, receipt.amount)
        act { returnToRequest() }
        assertEquals("next", shown.quote.id)
    }

    @Test
    fun aPaymentToAReplacedAddressStillLands() = screenTest {
        val old = request(Onchain)
        act { newAddress() }
        assertEquals(setOf(old.id), flow.oldAddresses)
        report(old.copy(amountPaid = 500))
        assertTrue("Not issued yet", flow.step is Step.Request)

        report(old.paid(500))
        assertEquals(ReceiveReceipt(500, "sat", "Alpha", Onchain), receipt)
        assertTrue(flow.oldAddresses.isEmpty())
    }

    @Test
    fun anAddressThatWasPaidIsNotWatchedAgain() = screenTest(quote("address", Onchain, amount = null).paid(500)) {
        act { newAddress() }
        assertTrue(flow.oldAddresses.isEmpty())
    }

    // Issuing again

    @Test
    fun oneRetryAtATimeAndItShowsAtOnce() = screenTest {
        val quote = invoice("21")
        report(quote.copy(amountPaid = 21)) {
            copy(retryStatus = MintQuoteRetryStatus(MintQuoteRetryState.NeedsAttention))
        }
        assertEquals(MintQuoteSettlementState.NeedsAttention, shown.settlementState)

        val answer = CompletableDeferred<MintQuoteSyncResult>()
        wallet.refresh = { answer.await() }
        act { retryIssuing(shown) }
        act { retryIssuing(shown) }
        assertEquals(listOf("refresh ${quote.id} forced"), wallet.calls.filter { it.startsWith("refresh") })
        assertEquals(MintQuoteSettlementState.Issuing, shown.settlementState)

        answer.completeExceptionally(IllegalStateException("offline"))
        act()
        assertEquals("A failed one can be tried again", MintQuoteSettlementState.NeedsAttention, shown.settlementState)
        assertFalse(shown.isRetrying)
    }

    // An on-chain deposit

    @Test
    fun aReopenedAddressStartsFromItsLastSighting() {
        state = state.copy(transactions = listOf(deposit("address", confirmations = 2)))
        screenTest(quote("address", Onchain, amount = null)) {
            assertEquals(OnchainDepositStatus.Confirming(500, 2), shown.depositStatus)
            assertEquals(listOf("confirmations alpha"), wallet.calls)

            report(shown.quote)
            assertEquals("An update without a sighting keeps the last", OnchainDepositStatus.Confirming(500, 2), shown.depositStatus)
            report(shown.quote) { copy(deposit = OnchainPaymentObservation("txid", 500, true, 3)) }
            assertEquals(OnchainDepositStatus.Confirming(500, 3), shown.depositStatus)
            assertEquals("Asked for once", 1, wallet.calls.size)
        }
    }

    // The reusable offer

    @Test
    fun anOfferOnScreenJoinsHistory() = screenTest {
        val offer = request(Bolt12)
        assertEquals(listOf(offer.id), store.state.value.requests.map { it.quoteId })
        assertEquals(1, wallet.historyLoads)

        act { newAddress() }
        assertEquals("Only offers are kept as requests", 1, store.state.value.requests.size)
        assertEquals(2, wallet.historyLoads)
    }

    @Test
    fun aDescriptionMintsAFreshOfferAndIsRememberedForTheNextVisit() = screenTest {
        request(Bolt12)
        wallet.calls.clear()
        act { setOfferDescription("  Coffee  ") }
        assertEquals(
            listOf("reuse offer sat alpha Coffee", "create bolt12 null sat alpha Coffee"),
            wallet.calls,
        )

        wallet.calls.clear()
        val again = Screen(TestScope(), null)
        again.act()
        again.act { selectMethod(Bolt12) }
        assertEquals("reuse offer sat alpha Coffee", wallet.calls.first())
        wallet.calls.clear()
        again.act { setOfferDescription(" ") }
        assertEquals("reuse offer sat alpha null", wallet.calls.first())
        again.close()
    }

    @Test
    fun aDescriptionKeepsAFixedAmount() = screenTest {
        request(Bolt12)
        act { setOfferAmount(500) }
        wallet.calls.clear()
        act { setOfferDescription("Coffee") }
        assertEquals(listOf("create bolt12 500 sat alpha Coffee"), wallet.calls)
    }

    @Test
    fun aDescriptionBelongsToItsMintAndUnitAndNeedsTheMintsSupport() = screenTest {
        request(Bolt12)
        act { setOfferDescription("Coffee") }

        val invoice = Screen(TestScope(), null)
        invoice.act()
        wallet.calls.clear()
        invoice.invoice("21")
        assertEquals("An invoice does not carry it", listOf("create bolt11 21 sat alpha null"), wallet.calls)
        invoice.close()

        val again = Screen(TestScope(), null)
        again.act()
        again.act { selectUnit("usd") }
        wallet.calls.clear()
        again.act { selectMethod(Bolt12) }
        assertEquals("reuse offer usd alpha null", wallet.calls.first())
        again.close()

        state = state.copy(
            mints = listOf(alpha.copy(supportsBolt12MintDescription = false)),
            activeMint = alpha.copy(supportsBolt12MintDescription = false),
        )
        val unsupported = Screen(TestScope(), null)
        unsupported.act()
        wallet.calls.clear()
        unsupported.act { selectMethod(Bolt12) }
        assertEquals("reuse offer sat alpha null", wallet.calls.first())
        unsupported.close()
    }

    @Test
    fun clearingTheAmountGoesBackToTheOfferForAny() = screenTest {
        val any = request(Bolt12)
        act { setOfferAmount(500) }
        wallet.offer = any
        wallet.calls.clear()
        act { setOfferAmount(null) }
        assertEquals(listOf("reuse offer sat alpha null"), wallet.calls)
        assertEquals(any.id, shown.quote.id)

        val shown = shown
        act { setOfferAmount(0) }
        assertSame("The offer on screen stays as it is", shown, this.shown)
    }

    // Fixtures

    private fun quote(id: String, method: PaymentMethodKind, amount: Long? = 21, unit: String = "sat", mintUrl: String? = alpha.url) =
        MintQuoteInfo(
            id = id,
            request = "request-$id",
            amount = amount,
            paymentMethod = method,
            state = MintQuoteState.Pending,
            expiryEpochSeconds = null,
            mintUrl = mintUrl,
            unit = unit,
        )

    private fun MintQuoteInfo.paid(total: Long) =
        copy(state = MintQuoteState.Issued, amountPaid = total, amountIssued = total)

    private fun deposit(quoteId: String, confirmations: Int) = WalletTransaction(
        id = quoteId,
        amount = 500,
        type = TransactionType.Incoming,
        kind = TransactionKind.Onchain,
        dateEpochMillis = 0,
        status = TransactionStatus.Pending,
        quoteId = quoteId,
        preimage = "txid",
        onchainDeposit = OnchainDepositStatus.Confirming(500, confirmations),
    )

    private inner class FakeWallet : ReceiveRequestFlowWallet {
        val calls = mutableListOf<String>()
        var historyLoads = 0
        var create: (suspend () -> MintQuoteInfo)? = null
        var refresh: suspend () -> MintQuoteSyncResult = { MintQuoteSyncResult() }
        var offer: MintQuoteInfo? = null
        var address: MintQuoteInfo? = null
        private var made = 0
        private val watches = mutableMapOf<String, MutableSharedFlow<WatchedMintQuote>>()

        fun watch(quoteId: String) = watches.getOrPut(quoteId) { MutableSharedFlow(extraBufferCapacity = 8) }

        private fun name(url: String?) = state.mints.firstOrNull { it.url == url }?.name?.lowercase()

        override suspend fun createMintQuote(
            amount: Long?,
            method: PaymentMethodKind,
            unit: String,
            description: String?,
            targetMintUrl: String?,
        ): MintQuoteInfo {
            calls += "create ${method.name.lowercase()} $amount $unit ${name(targetMintUrl)} $description"
            create?.let { return it() }
            made += 1
            return quote("quote-$made", method, amount, unit, targetMintUrl).copy(description = description)
        }

        override suspend fun existingAmountlessBolt12Offer(unit: String, description: String?, targetMintUrl: String?): MintQuoteInfo? {
            calls += "reuse offer $unit ${name(targetMintUrl)} $description"
            return offer
        }

        override suspend fun existingOnchainMintQuote(targetMintUrl: String?): MintQuoteInfo? {
            calls += "reuse address ${name(targetMintUrl)}"
            return address
        }

        override fun watchMintQuote(quoteId: String, confirmationOwner: ReceiveConfirmationOwner?): Flow<WatchedMintQuote> {
            assertEquals(ReceiveConfirmationOwner.InFlow, confirmationOwner)
            return watch(quoteId)
        }

        override suspend fun refreshPendingMintQuote(
            quoteId: String,
            confirmationOwner: ReceiveConfirmationOwner?,
            force: Boolean,
        ): MintQuoteSyncResult {
            assertEquals(ReceiveConfirmationOwner.InFlow, confirmationOwner)
            calls += "refresh $quoteId ${if (force) "forced" else "due"}"
            return refresh()
        }

        override fun mintQuoteRetryStatus(quoteId: String) = MintQuoteRetryStatus()

        override fun refreshOnchainConfirmations(mintUrl: String) {
            calls += "confirmations ${name(mintUrl)}"
        }

        override suspend fun loadTransactions(includeRemoteObservations: Boolean) {
            assertFalse(includeRemoteObservations)
            historyLoads += 1
        }
    }

    private class MemoryRequests : CashuRequestPersistence {
        private var saved = emptyList<CashuRequest>()
        override var currentCashuRequestId: String? = null
        override fun loadCashuRequests() = saved
        override fun saveCashuRequests(requests: List<CashuRequest>) {
            saved = requests
        }
    }
}
