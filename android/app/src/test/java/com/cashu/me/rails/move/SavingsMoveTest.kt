package com.cashu.me.rails.move

import com.cashu.me.format.AmountDisplayContext
import com.cashu.me.model.MeltPaymentResult
import com.cashu.me.model.MeltQuoteInfo
import com.cashu.me.model.MeltQuoteState
import com.cashu.me.model.MintInfo
import com.cashu.me.model.MintQuoteInfo
import com.cashu.me.model.MintQuoteState
import com.cashu.me.model.OnchainRailDetails
import com.cashu.me.model.OnchainSatLimits
import com.cashu.me.model.PaymentMethodKind
import com.cashu.me.model.SavingsMoveDirection
import com.cashu.me.model.SavingsMoveRecord
import com.cashu.me.model.TransactionKind
import com.cashu.me.model.TransactionStatus
import com.cashu.me.model.TransactionType
import com.cashu.me.model.WalletTransaction
import com.cashu.me.model.moveMintQuoteIds
import com.cashu.me.model.upserting
import com.cashu.me.quotes.findReusableOnchainAddress
import com.cashu.me.rails.FeeTier
import com.cashu.me.rails.PaymentDestination
import com.cashu.me.rails.PaymentPrivacy
import com.cashu.me.rails.PaymentRailID
import com.cashu.me.rails.RailPaymentResult
import com.cashu.me.rails.RailQuote
import com.cashu.me.rails.RailQuoteRequest
import com.cashu.me.rails.RailQuoteResult
import com.cashu.me.rails.cashu.CashuMeltDetail
import com.cashu.me.rails.cashu.CashuMeltPayment
import com.cashu.me.rails.onchain.FakeOnchainWalletService
import com.cashu.me.rails.onchain.FakeOnchainWalletServiceFactory
import com.cashu.me.rails.onchain.OnchainBalance
import com.cashu.me.rails.onchain.OnchainBroadcastPolicy
import com.cashu.me.rails.onchain.OnchainDirection
import com.cashu.me.rails.onchain.OnchainNetwork
import com.cashu.me.rails.onchain.OnchainPaymentRail
import com.cashu.me.rails.onchain.OnchainRailActivation
import com.cashu.me.rails.onchain.OnchainRailState
import com.cashu.me.rails.onchain.OnchainTransaction
import com.cashu.me.rails.onchain.OnchainWalletEvent
import com.cashu.me.settings.SettingsState
import com.cashu.me.ui.bitcoin.SavingsMoveFlow
import com.cashu.me.wallet.WalletState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Moving money between Savings and Spending (onchain-wallet.md §10, iOS
 * `SavingsMoveTests`): each direction runs exactly once and survives a
 * relaunch, History shows one row per move, and the screen's rules (the
 * shortfall note, the mint's limits) hold.
 */
class SavingsMoveTest {
    private val mintUrl = "https://onchain.cashudevkit.org"
    private val mintKey = OnchainRailActivation.mintKey(mintUrl)

    /** Signet addresses (BIP173 test vectors): a mint's deposit address and Savings' own. */
    private val depositAddress = "tb1qrp33g0q5c5txsp9arysrx4k6zdkfs4nce4xj0gdcccefvpysxf3q0sl5k7"
    private val savingsAddress = "tb1qw508d6qejxtdg4y5r3zarvary0c5xw7kxpjzsx"

    private fun mint(
        url: String = mintUrl,
        balance: Long = 50_000,
        methods: List<PaymentMethodKind> = listOf(PaymentMethodKind.Onchain),
        limits: OnchainSatLimits? = null,
    ) = MintInfo(
        url = url,
        name = "Test Mint",
        balance = balance,
        supportedMintMethods = methods,
        supportedMeltMethods = methods,
        onchainSat = limits,
    )

    private class MemoryStore(var records: List<SavingsMoveRecord> = emptyList()) : SavingsMoveStore {
        override fun load() = records
        override fun save(records: List<SavingsMoveRecord>) {
            this.records = records
        }
    }

    private class FakeMints(
        override var mints: List<MintInfo>,
        val address: String,
    ) : SavingsMoveMints {
        override var activeMintUrl: String? = mints.firstOrNull()?.url
        var networks: Map<String, OnchainNetwork> = emptyMap()
        var depositQuotes = 0
        val meltQuotes = mutableListOf<RailQuoteRequest>()
        val paid = mutableListOf<RailQuote>()
        var meltFee = 300L
        var quotedMintUrl: String? = null
        var payResult: ((RailQuote) -> RailPaymentResult)? = null

        override fun network(mintUrl: String) = networks[mintUrl]

        override suspend fun createDepositQuote(mintUrl: String, onCreated: (String, String) -> Unit): DepositQuote {
            depositQuotes += 1
            val quote = DepositQuote("deposit-$depositQuotes", address)
            onCreated(quote.quoteId, quote.address)
            return quote
        }

        override suspend fun quoteMelt(request: RailQuoteRequest): RailQuoteResult {
            meltQuotes += request
            val options = request.options as com.cashu.me.rails.cashu.CashuQuoteOptions
            val url = quotedMintUrl ?: options.selectedMintUrl!!
            val amount = request.amountSat ?: 0
            val melt = MeltQuoteInfo("melt-${meltQuotes.size}", url, amount, meltFee, PaymentMethodKind.Onchain, MeltQuoteState.Unpaid, null)
            val detail = CashuMeltDetail(
                request = (request.destination as PaymentDestination.BitcoinAddress).address,
                mint = mints.first { it.url == url },
                meltQuote = melt,
            )
            return RailQuoteResult.Quoted(
                RailQuote(PaymentRailID.Cashu, PaymentPrivacy.Private, amount, meltFee, true, amount + meltFee, detail),
            )
        }

        var maxFeeTiers = mutableListOf<FeeTier?>()

        override suspend fun maxMelt(address: String, mintUrl: String, balance: Long, feeTier: FeeTier?): Long? {
            maxFeeTiers += feeTier
            return balance - meltFee
        }

        override suspend fun payMelt(quote: RailQuote): RailPaymentResult {
            paid += quote
            payResult?.let { return it(quote) }
            val melt = (quote.detail as CashuMeltDetail).meltQuote!!
            return RailPaymentResult.Settled(
                PaymentRailID.Cashu,
                quote.amountSat,
                quote.feeSat,
                CashuMeltPayment(MeltPaymentResult("a".repeat(64), quote.amountSat, quote.feeSat, melt.mintUrl), melt.id),
            )
        }
    }

    private class Harness(
        val rail: OnchainPaymentRail,
        val factory: FakeOnchainWalletServiceFactory,
        val scope: CoroutineScope,
        val mints: FakeMints,
        val store: MemoryStore,
    ) {
        val wallet: FakeOnchainWalletService get() = factory.created.last()
        var now = 1_800_000_000_000L
        private var ids = 0
        fun service() = SavingsMoveService(store, rail, mints, scope, now = { now }, newId = { "move-${++ids}" })
    }

    private suspend fun CoroutineScope.harness(
        savings: Long = 100_000,
        mints: List<MintInfo> = listOf(mint()),
        store: MemoryStore = MemoryStore(),
        configure: (FakeOnchainWalletService) -> Unit = {},
    ): Harness {
        val factory = FakeOnchainWalletServiceFactory { network, server ->
            FakeOnchainWalletService(network = network, server = server).also {
                it.balance = OnchainBalance(confirmedSat = savings)
                it.addresses = ArrayDeque(listOf(savingsAddress))
                configure(it)
            }
        }
        val scope = CoroutineScope(coroutineContext + SupervisorJob())
        val rail = OnchainPaymentRail(
            walletState = MutableStateFlow(
                WalletState(isInitialized = true, isRuntimeReady = true, needsOnboarding = false, mints = mints),
            ),
            settings = MutableStateFlow(SettingsState(onchainMintNetworks = mapOf(mintKey to "signet"))),
            retainNetwork = {},
            factory = factory,
            databaseFile = { null },
            mnemonic = { "abandon ".repeat(11) + "about" },
            scope = scope,
            now = { 1_800_000_000_000L },
            possiblySentRetryMillis = listOf(600_000),
        )
        withTimeout(5_000) {
            rail.state.first { it.isAvailable && it.phase == OnchainRailState.Phase.Ready && it.lastSyncEpochMillis != null }
        }
        return Harness(rail, factory, scope, FakeMints(mints, depositAddress), store)
    }

    // --- Who can take part ---------------------------------------------------------

    @Test
    fun `the Move group needs a mint that can mint or melt on-chain`() = runBlocking {
        val h = harness(mints = listOf(mint(methods = listOf(PaymentMethodKind.Bolt11))))
        val service = h.service()
        assertEquals(emptyList<SavingsMoveDirection>(), service.offeredDirections())

        h.mints.mints = listOf(mint())
        assertEquals(SavingsMoveDirection.entries, service.offeredDirections())

        // A mint read as another network takes no part.
        h.mints.networks = mapOf(mintUrl to OnchainNetwork.Testnet)
        assertEquals(emptyList<SavingsMoveDirection>(), service.offeredDirections())
        h.scope.cancel()
    }

    @Test
    fun `a row whose source holds nothing is disabled`() = runBlocking {
        val h = harness(savings = 0, mints = listOf(mint(balance = 0)))
        val service = h.service()
        assertEquals(SavingsMoveDirection.entries, service.offeredDirections())
        assertFalse(service.hasSourceFunds(SavingsMoveDirection.ToSpending))
        assertFalse(service.hasSourceFunds(SavingsMoveDirection.ToSavings))
        h.scope.cancel()
    }

    @Test
    fun `the default mint is the active one, else the fullest for a payout`() = runBlocking {
        val empty = mint(url = "https://a.example", balance = 0)
        val full = mint(url = "https://b.example", balance = 9_000)
        val h = harness(mints = listOf(empty, full))
        h.mints.activeMintUrl = empty.url
        val service = h.service()
        assertEquals(empty.url, service.defaultMint(SavingsMoveDirection.ToSpending)?.url)
        assertEquals(full.url, service.defaultMint(SavingsMoveDirection.ToSavings)?.url)
        h.scope.cancel()
    }

    // --- Savings → Spending --------------------------------------------------------------

    @Test
    fun `a move to Spending pays the mint's deposit address once`() = runBlocking {
        val h = harness()
        val service = h.service()
        val plan = service.plan(SavingsMoveDirection.ToSpending, 20_000, sendMax = false, mintUrl = mintUrl, options = null)
        assertEquals(depositAddress, plan.address)
        // The deposit quote is a draft before anything is sent.
        val draft = service.record(plan.recordId!!)!!
        assertEquals(SavingsMoveRecord.State.Draft, draft.state)
        assertEquals("deposit-1", draft.quoteId)

        val outcome = service.move(plan)
        assertEquals(SavingsMoveOutcome.Moving(draft.id), outcome)
        val record = service.record(draft.id)!!
        assertEquals(SavingsMoveRecord.State.Committed, record.state)
        assertEquals(20_000L, record.amount)
        assertNotNull(record.txid)
        assertEquals(depositAddress, h.wallet.sentDrafts.single().address)

        // A second tap, or the same plan again, sends nothing more.
        assertEquals(SavingsMoveOutcome.Moving(draft.id), service.move(plan))
        assertEquals(1, h.wallet.sentDrafts.size)
        h.scope.cancel()
    }

    @Test
    fun `a move to Spending with Max drains Savings to the deposit address`() = runBlocking {
        val h = harness()
        val service = h.service()
        val max = service.maxAmount(SavingsMoveDirection.ToSpending, mintUrl, null) as SavingsMoveMax.Amount
        assertTrue(max.amountSat in 1 until 100_000)
        val plan = service.plan(SavingsMoveDirection.ToSpending, max.amountSat, sendMax = true, mintUrl = mintUrl, options = null)
        service.move(plan)
        val sent = h.wallet.sentDrafts.single()
        assertTrue(sent.sendMax)
        assertEquals(depositAddress, sent.address)
        h.scope.cancel()
    }

    @Test
    fun `a refused move sends nothing and reuses its deposit quote`() = runBlocking {
        val h = harness { it.broadcastFailure = OnchainBroadcastPolicy.Failure.Rejected }
        val service = h.service()
        val plan = service.plan(SavingsMoveDirection.ToSpending, 20_000, false, mintUrl, null)
        val outcome = service.move(plan) as SavingsMoveOutcome.Failed
        assertTrue(outcome.failure.requiresFreshQuote)
        assertEquals(SavingsMoveRecord.State.Draft, service.record(plan.recordId!!)!!.state)

        h.wallet.broadcastFailure = null
        val again = service.plan(SavingsMoveDirection.ToSpending, 20_000, false, mintUrl, null)
        assertEquals(plan.recordId, again.recordId)
        assertEquals(1, h.mints.depositQuotes)
        h.scope.cancel()
    }

    @Test
    fun `an unanswered broadcast is checked, never sent again`() = runBlocking {
        val h = harness {
            it.broadcastFailure = OnchainBroadcastPolicy.Failure.Unknown
            it.serverReachable = false
        }
        val service = h.service()
        val plan = service.plan(SavingsMoveDirection.ToSpending, 20_000, false, mintUrl, null)
        val checking = service.move(plan) as SavingsMoveOutcome.Checking
        assertEquals(checking.txid, service.record(checking.recordId)!!.txid)
        // Moving again only reports it.
        assertEquals(checking, service.move(plan))
        assertEquals(1, h.wallet.sentDrafts.size)

        h.wallet.broadcastFailure = null
        h.wallet.serverReachable = true
        assertEquals(SavingsMoveOutcome.Moving(checking.recordId), service.checkAgain(checking.recordId))
        assertEquals(1, h.wallet.sentDrafts.size)
        h.scope.cancel()
    }

    @Test
    fun `a relaunch keeps a committed move and links its transaction`() = runBlocking {
        val store = MemoryStore()
        val h = harness(store = store)
        val first = h.service()
        val plan = first.plan(SavingsMoveDirection.ToSpending, 20_000, false, mintUrl, null)
        first.move(plan)
        val recordId = plan.recordId!!

        // A new process: the committed move is still known and never sent twice.
        val relaunched = h.service()
        assertEquals(SavingsMoveRecord.State.Committed, relaunched.record(recordId)!!.state)
        assertEquals(SavingsMoveOutcome.Moving(recordId), relaunched.move(plan))
        assertEquals(1, h.wallet.sentDrafts.size)

        // Cut off right after signing: the txid wasn't saved. Savings' next
        // snapshot links it by the deposit address.
        store.records = store.records.map { it.copy(txid = null) }
        val linked = h.service()
        h.wallet.history = listOf(onchainTx("c".repeat(64), OnchainDirection.Outgoing, 20_000, depositAddress))
        h.rail.refresh()
        withTimeout(5_000) { while (linked.record(recordId)?.txid == null) delay(10) }
        assertEquals("c".repeat(64), linked.record(recordId)!!.txid)
        h.scope.cancel()
    }

    // --- Spending → Savings --------------------------------------------------------------

    @Test
    fun `a move to Savings melts to Savings' own address`() = runBlocking {
        val h = harness()
        val service = h.service()
        val plan = service.plan(SavingsMoveDirection.ToSavings, 10_000, false, mintUrl, null)
        assertEquals(savingsAddress, plan.address)
        assertEquals(PaymentDestination.BitcoinAddress(savingsAddress), h.mints.meltQuotes.single().destination)

        val outcome = service.move(plan) as SavingsMoveOutcome.Moving
        val record = service.record(outcome.recordId)!!
        assertEquals(SavingsMoveRecord.State.Committed, record.state)
        assertEquals("melt-1", record.quoteId)
        assertEquals(savingsAddress, record.address)
        assertEquals(10_000L, record.amount)
        // Paid once, by the mint the review named.
        assertEquals(outcome, service.move(plan))
        assertEquals(1, h.mints.paid.size)
        h.scope.cancel()
    }

    @Test
    fun `Max for a move to Savings asks the mint at the review's speed`() = runBlocking {
        val h = harness()
        val service = h.service()
        val max = service.maxAmount(
            SavingsMoveDirection.ToSavings,
            mintUrl,
            com.cashu.me.rails.cashu.CashuQuoteOptions(feeTier = FeeTier.Fast),
        )
        assertEquals(SavingsMoveMax.Amount(50_000L - h.mints.meltFee), max)
        assertEquals(listOf<FeeTier?>(FeeTier.Fast), h.mints.maxFeeTiers)
        h.scope.cancel()
    }

    @Test
    fun `a quote from another mint is refused`() = runBlocking {
        val other = mint(url = "https://other.example")
        val h = harness(mints = listOf(mint(), other))
        h.mints.quotedMintUrl = other.url
        val service = h.service()
        val failure = runCatching { service.plan(SavingsMoveDirection.ToSavings, 10_000, false, mintUrl, null) }
            .exceptionOrNull() as SavingsMoveFailure
        assertEquals("This mint can't pay out to Savings right now.", failure.message)
        h.scope.cancel()
    }

    @Test
    fun `a move to Savings follows a re-quoted melt`() = runBlocking {
        val h = harness()
        h.mints.payResult = { quote ->
            RailPaymentResult.Pending(
                PaymentRailID.Cashu,
                com.cashu.me.rails.PendingKind.Processing,
                quote.amountSat,
                quote.feeSat,
                detail = CashuMeltPayment(MeltPaymentResult(null, quote.amountSat, null, mintUrl), "melt-fresh"),
            )
        }
        val service = h.service()
        val plan = service.plan(SavingsMoveDirection.ToSavings, 10_000, false, mintUrl, null)
        val outcome = service.move(plan) as SavingsMoveOutcome.Moving
        assertEquals("melt-fresh", service.record(outcome.recordId)!!.quoteId)
        h.scope.cancel()
    }

    @Test
    fun `a melt that sent nothing leaves no move`() = runBlocking {
        val h = harness()
        h.mints.payResult = { RailPaymentResult.Failed(PaymentRailID.Cashu, IllegalStateException("The mint refused it.")) }
        val service = h.service()
        val plan = service.plan(SavingsMoveDirection.ToSavings, 10_000, false, mintUrl, null)
        assertTrue(service.move(plan) is SavingsMoveOutcome.Failed)
        assertTrue(service.records.value.isEmpty())
        h.scope.cancel()
    }

    @Test
    fun `reconcile links a payout arriving at Savings`() = runBlocking {
        val h = harness()
        val service = h.service()
        val plan = service.plan(SavingsMoveDirection.ToSavings, 10_000, false, mintUrl, null)
        val recordId = (service.move(plan) as SavingsMoveOutcome.Moving).recordId
        // Another amount at the same address is not this payout.
        h.wallet.history = listOf(
            onchainTx("d".repeat(64), OnchainDirection.Incoming, 9_999, savingsAddress),
            onchainTx("e".repeat(64), OnchainDirection.Incoming, 10_000, savingsAddress),
        )
        h.rail.refresh()
        withTimeout(5_000) { while (service.record(recordId)?.txid == null) delay(10) }
        assertEquals("e".repeat(64), service.record(recordId)!!.txid)
        h.scope.cancel()
    }

    @Test
    fun `a move's payout arriving at Savings is no payment received`() = runBlocking {
        val h = harness()
        val service = h.service()
        val plan = service.plan(SavingsMoveDirection.ToSavings, 10_000, false, mintUrl, null)
        service.move(plan) as SavingsMoveOutcome.Moving
        val arrivals = mutableListOf<String>()
        val listening = h.scope.launch(start = CoroutineStart.UNDISPATCHED) {
            h.rail.arrivals.collect { arrivals += it.txid }
        }
        val payout = "e".repeat(64)
        val gift = "f".repeat(64)
        h.wallet.history = listOf(
            onchainTx(payout, OnchainDirection.Incoming, 10_000, savingsAddress),
            onchainTx(gift, OnchainDirection.Incoming, 5_000, savingsAddress),
        )
        h.wallet.pendingEvents = listOf(
            OnchainWalletEvent(payout, OnchainWalletEvent.Kind.Seen, netSat = 10_000, isNew = true),
            OnchainWalletEvent(gift, OnchainWalletEvent.Kind.Seen, netSat = 5_000, isNew = true),
        )
        h.rail.refresh()
        withTimeout(5_000) { while (arrivals.isEmpty()) delay(10) }
        // Someone else's payment to the same address still arrives.
        assertEquals(listOf(gift), arrivals)
        listening.cancel()
        h.scope.cancel()
    }

    @Test
    fun `a payout is found by its transaction, else by Savings' address and the move's amount`() {
        val record = SavingsMoveRecord(
            id = "move",
            direction = SavingsMoveDirection.ToSavings,
            mintUrl = mintUrl,
            quoteId = "melt",
            address = savingsAddress,
            amount = 10_000,
            createdAtEpochMillis = 1,
            state = SavingsMoveRecord.State.Committed,
        )
        val records = listOf(record)
        assertTrue(records.isPayout("a".repeat(64), savingsAddress.uppercase(), 10_000))
        assertFalse(records.isPayout("a".repeat(64), savingsAddress, 9_999))
        assertFalse(records.isPayout("a".repeat(64), depositAddress, 10_000))
        assertTrue(listOf(record.copy(txid = "b".repeat(64))).isPayout("b".repeat(64), null, 1))
        // A move to Spending pays out nothing to Savings.
        assertFalse(listOf(record.copy(direction = SavingsMoveDirection.ToSpending)).isPayout("a".repeat(64), savingsAddress, 10_000))
    }

    // --- History -------------------------------------------------------------------

    @Test
    fun `a move to Spending is one row, pending until the ecash is issued`() {
        val txid = "f".repeat(64)
        val record = committed(SavingsMoveDirection.ToSpending, quoteId = "deposit-1", address = depositAddress, amount = 20_000, txid = txid)
        val payment = savingsRow(txid, TransactionType.Outgoing, 20_000, depositAddress, confirmations = 1, fee = 250)
        val deposit = deposit("deposit-1", 20_000, TransactionStatus.Pending)
        val other = ecashRow("other")

        val pending = project(listOf(deposit, other), listOf(payment), listOf(record), confirmations = 3)
        assertEquals(listOf("move-${record.id}", "other"), pending.map { it.id }.sortedBy { it != "move-${record.id}" })
        val row = pending.first { it.savingsMove != null }
        assertEquals(TransactionStatus.Pending, row.status)
        assertEquals("Pending", row.statusNote)
        assertEquals(TransactionType.Outgoing, row.type)
        assertEquals(TransactionKind.Onchain, row.kind)
        assertEquals(250L, row.fee)
        assertEquals(txid, row.savingsMove!!.txid)
        assertEquals(3, row.savingsMove!!.requiredConfirmations)
        assertEquals(1, row.savingsMove!!.confirmations)
        assertTrue(row.savingsMove!!.isTransactionKnown)

        // Issued: done, and the mint's cut is its fee.
        val done = project(listOf(deposit.copy(status = TransactionStatus.Completed, amount = 19_900)), listOf(payment), listOf(record))
            .single()
        assertEquals(TransactionStatus.Completed, done.status)
        assertNull(done.statusNote)
        assertEquals(100L, done.savingsMove!!.mintFee)
        assertEquals(350L, done.fee)
    }

    @Test
    fun `a draft hides only its unfunded address`() {
        val draft = SavingsMoveRecord(
            id = "draft",
            direction = SavingsMoveDirection.ToSpending,
            mintUrl = mintUrl,
            quoteId = "deposit-1",
            address = depositAddress,
            createdAtEpochMillis = 1,
        )
        val unfunded = deposit("deposit-1", 0, TransactionStatus.Pending).copy(isUnfundedAddress = true)
        assertEquals(emptyList<WalletTransaction>(), project(listOf(unfunded), emptyList(), listOf(draft)))
        // Money that reached it anyway keeps its row.
        val funded = deposit("deposit-1", 5_000, TransactionStatus.Pending)
        assertEquals(listOf(funded.id), project(listOf(funded), emptyList(), listOf(draft)).map { it.id })
    }

    @Test
    fun `a move to Savings is done at the first confirmation, failed when the melt failed`() {
        val record = committed(SavingsMoveDirection.ToSavings, quoteId = "melt-1", address = savingsAddress, amount = 10_000)
        val melt = melt("melt-1", 10_000, TransactionStatus.Completed, fee = 120)

        val waiting = project(listOf(melt), emptyList(), listOf(record)).single()
        assertEquals(TransactionStatus.Pending, waiting.status)
        assertFalse(waiting.savingsMove!!.isTransactionKnown)
        assertEquals(120L, waiting.savingsMove!!.networkFee)
        assertEquals(1, waiting.savingsMove!!.requiredConfirmations)

        val unconfirmed = savingsRow("1".repeat(64), TransactionType.Incoming, 10_000, savingsAddress, confirmations = 0)
        val seen = project(listOf(melt), listOf(unconfirmed), listOf(record)).single()
        assertEquals(TransactionStatus.Pending, seen.status)
        assertEquals("1".repeat(64), seen.savingsMove!!.txid)

        val confirmed = project(listOf(melt), listOf(unconfirmed.confirmed(1)), listOf(record)).single()
        assertEquals(TransactionStatus.Completed, confirmed.status)

        val failed = project(listOf(melt.copy(status = TransactionStatus.Failed)), emptyList(), listOf(record)).single()
        assertEquals(TransactionStatus.Failed, failed.status)
    }

    @Test
    fun `a melt's payment proof stands in for the transaction id`() {
        val record = committed(SavingsMoveDirection.ToSavings, quoteId = "melt-1", address = savingsAddress, amount = 10_000)
        val proof = "ab".repeat(32)
        val row = project(listOf(melt("melt-1", 10_000, TransactionStatus.Completed).copy(preimage = proof)), emptyList(), listOf(record))
            .single()
        assertEquals(proof, row.savingsMove!!.txid)
    }

    @Test
    fun `Bitcoin sent by hand to the wallet's own deposit address is one row`() {
        val send = savingsRow("2".repeat(64), TransactionType.Outgoing, 30_000, "bitcoin:${depositAddress.uppercase()}", confirmations = 2)
        val deposit = deposit("deposit-9", 30_000, TransactionStatus.Completed)
        val rows = project(listOf(deposit), listOf(send), emptyList())
        val row = rows.single()
        assertEquals("move-${"2".repeat(64)}", row.id)
        assertEquals(SavingsMoveDirection.ToSpending, row.savingsMove!!.direction)
        assertEquals(TransactionStatus.Completed, row.status)
    }

    @Test
    fun `a melt by hand to Savings' own address is one row only for the same amount`() {
        val melt = melt("melt-9", 8_000, TransactionStatus.Completed)
        val receive = savingsRow("3".repeat(64), TransactionType.Incoming, 8_000, savingsAddress, confirmations = 1)
        val row = project(listOf(melt), listOf(receive), emptyList()).single()
        assertEquals(SavingsMoveDirection.ToSavings, row.savingsMove!!.direction)
        assertEquals(TransactionStatus.Completed, row.status)

        val otherAmount = receive.copy(amount = 7_999)
        assertEquals(2, project(listOf(melt), listOf(otherAmount), emptyList()).size)
    }

    @Test
    fun `ordinary payments are left alone`() {
        val send = savingsRow("4".repeat(64), TransactionType.Outgoing, 1_000, savingsAddress, confirmations = 1)
        val received = ecashRow("ecash")
        val rows = project(listOf(received), listOf(send), emptyList())
        assertEquals(2, rows.size)
        assertTrue(rows.none { it.savingsMove != null })
    }

    // --- Storage ---------------------------------------------------------------------

    @Test
    fun `records keep committed moves past the limit and Receive never hands out a move's quote`() {
        var records = emptyList<SavingsMoveRecord>()
        records = records.upserting(committed(SavingsMoveDirection.ToSpending, "keep", depositAddress, 1).copy(id = "keep"))
        repeat(SavingsMoveRecord.LIMIT + 5) { index ->
            records = records.upserting(
                SavingsMoveRecord("d$index", SavingsMoveDirection.ToSpending, mintUrl, "q$index", depositAddress, createdAtEpochMillis = 1),
            )
        }
        assertEquals(SavingsMoveRecord.LIMIT, records.size)
        assertTrue(records.any { it.id == "keep" })
        assertEquals("d${SavingsMoveRecord.LIMIT + 4}", records.first().id)

        val quotes = listOf(depositQuote("move-quote", updated = 20), depositQuote("receive-quote", updated = 10))
        val moves = listOf(committed(SavingsMoveDirection.ToSpending, "move-quote", depositAddress, 1))
        assertEquals("move-quote", findReusableOnchainAddress(quotes, mintUrl, nowEpochSeconds = 0)?.id)
        assertEquals(
            "receive-quote",
            findReusableOnchainAddress(quotes, mintUrl, nowEpochSeconds = 0, excluding = moves.moveMintQuoteIds)?.id,
        )
    }

    // --- The screen's rules -------------------------------------------------------------

    @Test
    fun `an amount over the source says what is available`() = runBlocking {
        val h = harness(savings = 5_000)
        val flow = SavingsMoveFlow(SavingsMoveDirection.ToSpending, h.service(), h.scope, AmountDisplayContext(), { "$it sat" })
        flow.open()
        flow.type("6000")
        assertTrue(flow.exceedsAvailable)
        assertFalse(flow.canContinue)
        assertEquals("Not enough in Savings. 5000 sat available", flow.shortfallNote)
        flow.type("4000")
        assertTrue(flow.canContinue)

        val payout = SavingsMoveFlow(SavingsMoveDirection.ToSavings, h.service(), h.scope, AmountDisplayContext(), { "$it sat" })
        payout.open()
        assertEquals("Not enough in Spending. 50000 sat available", payout.shortfallNote)
        h.scope.cancel()
    }

    @Test
    fun `the mint's limits block the move`() = runBlocking {
        val h = harness(mints = listOf(mint(limits = OnchainSatLimits(mintMin = 10_000, meltMax = 20_000))))
        val service = h.service()
        val limits = service.limits(SavingsMoveDirection.ToSpending, mintUrl)
        assertEquals("Less than this mint's minimum of 10000 sat.", limits.problem(5_000) { "$it sat" })
        assertNull(limits.problem(10_000) { "$it sat" })
        assertEquals(
            "More than this mint's maximum of 20000 sat.",
            service.limits(SavingsMoveDirection.ToSavings, mintUrl).problem(20_001) { "$it sat" },
        )

        val flow = SavingsMoveFlow(SavingsMoveDirection.ToSpending, service, h.scope, AmountDisplayContext(), { "$it sat" })
        flow.open()
        flow.type("5000")
        flow.continueToReview()
        withTimeout(5_000) { while (flow.isPlanning || flow.plan == null) delay(10) }
        assertNotNull(flow.limitProblem)
        assertFalse(flow.canMove)
        flow.move()
        assertEquals(0, h.wallet.sentDrafts.size)
        h.scope.cancel()
    }

    @Test
    fun `the flow moves once and reports moving`() = runBlocking {
        val h = harness()
        val flow = SavingsMoveFlow(SavingsMoveDirection.ToSpending, h.service(), h.scope, AmountDisplayContext(), { "$it sat" })
        flow.open()
        flow.type("20000")
        flow.continueToReview()
        withTimeout(5_000) { while (flow.isPlanning || flow.plan == null) delay(10) }
        assertTrue(flow.canMove)
        flow.move()
        flow.move()
        withTimeout(5_000) { while (flow.outcome == null) delay(10) }
        assertTrue(flow.outcome is SavingsMoveOutcome.Moving)
        assertEquals(SavingsMoveFlow.Step.Status, flow.step)
        assertEquals(1, h.wallet.sentDrafts.size)
        h.scope.cancel()
    }

    // --- Helpers -----------------------------------------------------------------------

    private fun project(
        cashu: List<WalletTransaction>,
        onchain: List<WalletTransaction>,
        records: List<SavingsMoveRecord>,
        confirmations: Int? = null,
    ) = SavingsMoveProjection.project(cashu, onchain, records, OnchainNetwork.Signet) { confirmations }

    private fun committed(
        direction: SavingsMoveDirection,
        quoteId: String,
        address: String,
        amount: Long,
        txid: String? = null,
    ) = SavingsMoveRecord(
        id = "record-$quoteId",
        direction = direction,
        mintUrl = mintUrl,
        quoteId = quoteId,
        address = address,
        amount = amount,
        createdAtEpochMillis = 1_000,
        state = SavingsMoveRecord.State.Committed,
        txid = txid,
    )

    private fun savingsRow(
        txid: String,
        type: TransactionType,
        amount: Long,
        address: String,
        confirmations: Int,
        fee: Long = 0,
    ) = WalletTransaction(
        id = "onchain:$txid",
        amount = amount,
        type = type,
        kind = TransactionKind.Onchain,
        dateEpochMillis = 2_000,
        status = if (confirmations > 0) TransactionStatus.Completed else TransactionStatus.Pending,
        invoice = address,
        preimage = txid,
        fee = fee,
        onchainRail = OnchainRailDetails(txid = txid, network = "signet", confirmations = confirmations),
    )

    private fun WalletTransaction.confirmed(confirmations: Int) = copy(
        status = TransactionStatus.Completed,
        onchainRail = onchainRail!!.copy(confirmations = confirmations),
    )

    private fun deposit(quoteId: String, amount: Long, status: TransactionStatus) = WalletTransaction(
        id = "tx-$quoteId",
        amount = amount,
        type = TransactionType.Incoming,
        kind = TransactionKind.Onchain,
        dateEpochMillis = 3_000,
        status = status,
        mintUrl = mintUrl,
        invoice = depositAddress,
        quoteId = quoteId,
    )

    private fun melt(quoteId: String, amount: Long, status: TransactionStatus, fee: Long = 0) = WalletTransaction(
        id = "tx-$quoteId",
        amount = amount,
        type = TransactionType.Outgoing,
        kind = TransactionKind.Onchain,
        dateEpochMillis = 3_000,
        status = status,
        mintUrl = mintUrl,
        invoice = savingsAddress,
        quoteId = quoteId,
        fee = fee,
    )

    private fun ecashRow(id: String) = WalletTransaction(
        id = id,
        amount = 10,
        type = TransactionType.Incoming,
        kind = TransactionKind.Ecash,
        dateEpochMillis = 500,
        status = TransactionStatus.Completed,
    )

    private fun onchainTx(txid: String, direction: OnchainDirection, amount: Long, address: String) = OnchainTransaction(
        txid = txid,
        direction = direction,
        amountSat = amount,
        feeSat = 200,
        feeRateSatPerVb = 2.0,
        confirmationHeight = null,
        confirmationTimeEpochSeconds = null,
        lastSeenEpochSeconds = 1_800_000_000,
        counterpartyAddress = address,
        signalsReplaceable = true,
    )

    private fun depositQuote(id: String, updated: Long) = MintQuoteInfo(
        id = id,
        request = depositAddress,
        amount = null,
        paymentMethod = PaymentMethodKind.Onchain,
        state = MintQuoteState.Unpaid,
        expiryEpochSeconds = null,
        mintUrl = mintUrl,
        updatedAtEpochSeconds = updated,
    )
}
