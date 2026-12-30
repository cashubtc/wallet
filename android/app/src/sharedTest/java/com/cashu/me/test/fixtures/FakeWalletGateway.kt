package com.cashu.me.test.fixtures

import com.cashu.me.cdk.CrossMintQuotes
import com.cashu.me.cdk.ForeignNfcSettlement
import com.cashu.me.cdk.MeltConfirmation
import com.cashu.me.cdk.NfcReceiveReceipt
import com.cashu.me.cdk.NwcServiceHandle
import com.cashu.me.cdk.SagaRecoveryReport
import com.cashu.me.cdk.WalletGateway
import com.cashu.me.model.MeltPaymentResult
import com.cashu.me.model.MeltQuoteInfo
import com.cashu.me.model.MeltQuoteState
import com.cashu.me.model.MeltSettlement
import com.cashu.me.model.MintInfo
import com.cashu.me.model.MintQuoteInfo
import com.cashu.me.model.MintQuoteState
import com.cashu.me.model.NutSupport
import com.cashu.me.model.PaymentMethodKind
import com.cashu.me.model.RestoreMintResult
import com.cashu.me.model.SendTokenResult
import com.cashu.me.model.TokenInfo
import com.cashu.me.model.TransactionKind
import com.cashu.me.model.TransactionStatus
import com.cashu.me.model.TransactionType
import com.cashu.me.model.WalletTransaction
import com.cashu.me.nfc.ContactlessSendCallbacks
import com.cashu.me.nfc.completeContactlessSend
import com.cashu.me.nostr.NPCQuote
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import org.cashudevkit.PendingMelt

/**
 * Stateful deterministic native-wallet replacement for app-level
 * instrumentation and for JVM tests of the wallet manager. Tests drive quote
 * transitions explicitly; it starts no timers and performs no network or relay
 * calls.
 */
class FakeWalletGateway(
    initialBalances: Map<String, Long> = emptyMap(),
    initialTransactions: List<WalletTransaction> = emptyList(),
    private val supportedMintMethods: List<PaymentMethodKind> = listOf(PaymentMethodKind.Bolt11),
    private val supportedUnits: List<String> = listOf("sat"),
    private val supportsAmountlessBolt11Melt: Boolean? = null,
) : WalletGateway {
    private val sequence = AtomicInteger(1)
    private val walletUrls = linkedSetOf<String>()
    private val walletUnits = linkedMapOf<String, MutableSet<String>>()
    private val mintInfo = linkedMapOf<String, MintInfo>()
    private val balances = initialBalances.toMutableMap()
    private val nonSatBalances = mutableMapOf<Pair<String, String>, Long>()
    var lastSentMint: String? = null
        private set
    var lastSentUnit: String? = null
        private set
    var lastSentAmount: Long? = null
        private set
    var beforeNPCMint: suspend () -> Unit = {}
    var beforeMeltQuote: suspend () -> Unit = {}
    var lastMeltQuoteAmountSats: Long? = null
    var beforeMeltPayment: suspend () -> Unit = {}
    /** Set to have the next melts accepted for asynchronous settlement. */
    var pendingMelt: PendingMelt? = null
    var beforeSagaRecovery: suspend (mintUrl: String) -> Unit = {}
    var onRepositoryClosed: () -> Unit = {}
    /** The repository does not open while this is set. */
    var openFailure: Throwable? = null
    /** Override the settled fee to exercise refunds of the quote reserve. */
    var meltFeePaidOverride: Long? = null
    var beforeSend: suspend () -> Unit = {}
    /** CDK's transaction id for the next sends; without one the wallet cannot keep the token. */
    var sentTransactionId: String? = null
    var beforeReclaim: suspend () -> Unit = {}
    var beforeReceive: suspend () -> Unit = {}
    var beforeMintTokens: suspend () -> Unit = {}
    var beforeDepositRecovery: suspend () -> Unit = {}
    /** The deposit address every new on-chain mint quote names. */
    var onchainDepositAddress: String = "bcrt1qdeterministicuitestaddress"
    var beforePayRequest: suspend () -> Unit = {}
    var beforeRemoveWallets: suspend () -> Unit = {}
    var beforeMintInfo: suspend () -> Unit = {}
    var pendingSendClaimed = false
    private val transactions = initialTransactions.toMutableList()
    private val mintQuotes = linkedMapOf<String, MutableStateFlow<MintQuoteInfo>>()
    private val meltQuotes = linkedMapOf<String, MeltQuoteInfo>()
    private var repositoryOpen = false

    var receiveCandidates = emptyList<com.cashu.me.cdk.ReceiveRecoveryCandidate>()
    var receiveRecoveryCalls = 0
    val depositRecoveryCalls = AtomicInteger()
    override suspend fun recoverDepositKey(request: com.cashu.me.wallet.DepositRecoveryRequest): com.cashu.me.wallet.DepositRecoveryLookup {
        depositRecoveryCalls.incrementAndGet()
        beforeDepositRecovery()
        return com.cashu.me.wallet.DepositRecoveryLookup(
            MintQuoteInfo(id = request.quoteId, request = "test-invoice", amount = 21,
                paymentMethod = request.method, state = MintQuoteState.Paid, expiryEpochSeconds = null,
                mintUrl = request.mintUrl, unit = request.unit, amountPaid = 21),
            hasSigningKey = false,
        )
    }
    var metadataFetches = 0
    var metadataFailure: Throwable? = null
    var onMetadataFetch: (() -> Unit)? = null
    var beforeStoredAccountBalance: (suspend () -> Unit)? = null
    /** Called each time the wallet goes through the accounts it was given, once it has read their balances. */
    var onStoredAccountsUsed: (() -> Unit)? = null
    var nextFailure: Throwable? = null
    var nextCloseFailure: Throwable? = null
    var removeWalletFailure: Throwable? = null
    val latestMintQuoteId: String?
        get() = mintQuotes.keys.lastOrNull()

    suspend fun setUnitBalance(mintUrl: String, unit: String, amount: Long) {
        ensureWallet(mintUrl, unit)
        if (unit.equals("sat", ignoreCase = true)) setBalance(mintUrl, amount)
        else nonSatBalances[normalize(mintUrl) to unit] = amount
    }

    fun setBalance(mintUrl: String, amount: Long) {
        balances[normalize(mintUrl)] = amount
    }

    fun addTransaction(transaction: WalletTransaction) {
        transactions.removeAll { it.id == transaction.id }
        transactions += transaction
    }

    fun addStoredMintQuote(quote: MintQuoteInfo) { mintQuotes[quote.id] = MutableStateFlow(quote) }

    fun markMintQuotePaid(quoteId: String, amountPaid: Long? = null) {
        val flow = checkNotNull(mintQuotes[quoteId]) { "Unknown fake quote $quoteId" }
        val current = flow.value
        flow.value = current.copy(
            state = MintQuoteState.Paid,
            amountPaid = amountPaid ?: current.amount ?: 0,
        )
    }

    private fun failIfRequested() {
        nextFailure?.let {
            nextFailure = null
            throw it
        }
    }

    override suspend fun initializeLogging(level: String) = Unit

    override suspend fun generateMnemonic(): String = FixedMnemonic

    override suspend fun mnemonicEntropy(mnemonic: String): ByteArray =
        ByteArray(32) { index -> (index + 1).toByte() }

    override suspend fun validateMnemonic(mnemonic: String): Boolean =
        mnemonic.trim().split(Regex("\\s+")).size in setOf(12, 24)

    override suspend fun openWalletRepository(mnemonic: String, databasePath: String) {
        openFailure?.let { throw it }
        repositoryOpen = true
    }

    override suspend fun closeWalletRepository() {
        nextCloseFailure?.let { failure ->
            nextCloseFailure = null
            throw failure
        }
        repositoryOpen = false
        onRepositoryClosed()
    }

    override suspend fun hasWallets(): Boolean = walletUrls.isNotEmpty()

    override suspend fun backupMints(relays: List<String>, client: String) = Unit

    override suspend fun fetchMintBackup(relays: List<String>, timeoutSecs: ULong): List<String> =
        walletUrls.toList()

    override suspend fun ensureWallet(mintUrl: String, unit: String) {
        check(repositoryOpen) { "Fake wallet repository is not open." }
        val normalized = normalize(mintUrl)
        walletUrls += normalized
        walletUnits.getOrPut(normalized) { linkedSetOf() } += unit.trim().lowercase()
        balances.putIfAbsent(normalized, 0)
        mintInfo.putIfAbsent(normalized, defaultMint(normalized))
    }

    override suspend fun removeWallets(mintUrl: String): Boolean {
        beforeRemoveWallets()
        removeWalletFailure?.let { throw it }
        failIfRequested()
        val normalized = normalize(mintUrl)
        if (walletUnits[normalized].isNullOrEmpty()) return false
        walletUrls -= normalized
        walletUnits -= normalized
        mintInfo -= normalized
        balances -= normalized
        return true
    }

    override suspend fun fetchMintInfo(mintUrl: String): MintInfo? {
        beforeMintInfo()
        metadataFetches++
        onMetadataFetch?.invoke()
        metadataFailure?.let { throw it }
        failIfRequested()
        check(repositoryOpen) { "Fake wallet repository is not open." }
        val normalized = normalize(mintUrl)
        return mintInfo.getOrPut(normalized) { defaultMint(normalized) }
    }

    override suspend fun restoreMint(mintUrl: String): RestoreMintResult {
        val normalized = normalize(mintUrl)
        return RestoreMintResult(
            mintUrl = normalized,
            mintName = mintInfo[normalized]?.name ?: "Test Mint",
            spent = 0,
            unspent = balances[normalized] ?: 0,
            pending = 0,
        )
    }

    override suspend fun storedAccounts(): List<com.cashu.me.cdk.WalletAccountReference> {
        val accounts = walletUnits.flatMap { (url, units) ->
            units.map { com.cashu.me.cdk.WalletAccountReference(url, it) }
        } + transactions.mapNotNull { tx -> tx.mintUrl?.let { com.cashu.me.cdk.WalletAccountReference(it, tx.unit) } }
        readsBalances = false
        return object : List<com.cashu.me.cdk.WalletAccountReference> by accounts {
            override fun iterator() = accounts.iterator().also { if (readsBalances) onStoredAccountsUsed?.invoke() }
        }
    }

    private var readsBalances = false

    override suspend fun storedAccountBalance(account: com.cashu.me.cdk.WalletAccountReference): Long {
        beforeStoredAccountBalance?.invoke()
        readsBalances = true
        return unitBalance(account.mintUrl, account.unit)
    }

    override suspend fun totalBalance(mintUrl: String): Long =
        balances[normalize(mintUrl)] ?: 0

    override suspend fun unitBalance(mintUrl: String, unit: String): Long =
        if (unit.equals("sat", ignoreCase = true)) totalBalance(mintUrl) else nonSatBalances[normalize(mintUrl) to unit] ?: 0

    override suspend fun createMintQuote(
        amount: Long?,
        method: PaymentMethodKind,
        mintUrl: String,
        unit: String,
        description: String?,
    ): MintQuoteInfo {
        failIfRequested()
        val id = "mint-quote-${sequence.getAndIncrement()}"
        val quote = MintQuoteInfo(
            id = id,
            request = when (method) {
                PaymentMethodKind.Onchain -> onchainDepositAddress
                PaymentMethodKind.Bolt11 -> "lnbc${amount ?: 0}n1deterministicuitest"
                PaymentMethodKind.Bolt12 -> "lno1deterministicuitest"
            },
            amount = amount,
            paymentMethod = method,
            state = MintQuoteState.Unpaid,
            expiryEpochSeconds = System.currentTimeMillis() / 1000 + 3_600,
            mintUrl = normalize(mintUrl),
            unit = unit,
            description = description.takeIf { method == PaymentMethodKind.Bolt12 },
        )
        mintQuotes[id] = MutableStateFlow(quote)
        return quote
    }

    override suspend fun storedMintQuote(quoteId: String): MintQuoteInfo? = mintQuotes[quoteId]?.value

    override suspend fun checkMintQuote(quoteId: String): MintQuoteInfo =
        checkNotNull(mintQuotes[quoteId]) { "Unknown fake quote $quoteId" }.value

    // Fails while collected and never at the call, like the real subscription.
    override fun subscribeToMintQuote(quoteId: String): Flow<Unit> = flow {
        emitAll(checkNotNull(mintQuotes[quoteId]) { "Unknown fake quote $quoteId" }.map { })
    }

    override suspend fun listUnissuedMintQuotes(): List<MintQuoteInfo> =
        mintQuotes.values.map { it.value }.filter { it.state != MintQuoteState.Issued }

    override suspend fun mintTokens(quoteId: String): Long {
        beforeMintTokens()
        val flow = checkNotNull(mintQuotes[quoteId]) { "Unknown fake quote $quoteId" }
        val quote = flow.value
        check(quote.state == MintQuoteState.Paid) { "Fake quote has not been paid." }
        val credited = (quote.amountPaid.takeIf { it > 0 } ?: quote.amount ?: 0) - quote.amountIssued
        val mintUrl = checkNotNull(quote.mintUrl)
        setUnitBalance(mintUrl, quote.unit, unitBalance(mintUrl, quote.unit) + credited)
        transactions += WalletTransaction(
            id = "mint-payment-${sequence.getAndIncrement()}",
            quoteId = quote.id,
            amount = credited,
            type = TransactionType.Incoming,
            kind = if (quote.paymentMethod == PaymentMethodKind.Onchain) {
                TransactionKind.Onchain
            } else {
                TransactionKind.Lightning
            },
            dateEpochMillis = System.currentTimeMillis(),
            status = TransactionStatus.Completed,
            mintUrl = mintUrl,
            invoice = quote.request,
            unit = quote.unit,
        )
        flow.value = quote.copy(
            state = MintQuoteState.Issued,
            amountIssued = quote.amountIssued + credited,
        )
        return credited
    }

    override suspend fun mintNPCQuote(quote: NPCQuote, p2pkPubkey: String?): Long {
        beforeNPCMint()
        val mintUrl = normalize(checkNotNull(quote.mintUrl))
        balances[mintUrl] = (balances[mintUrl] ?: 0) + quote.amount
        addTransaction(WalletTransaction(id = quote.id, quoteId = quote.id, amount = quote.amount,
            type = TransactionType.Incoming, kind = TransactionKind.Lightning,
            dateEpochMillis = System.currentTimeMillis(), status = TransactionStatus.Completed,
            mintUrl = mintUrl))
        return quote.amount
    }

    override suspend fun createMeltQuote(
        request: String,
        amountSats: Long?,
        preferredMintURL: String?,
    ): MeltQuoteInfo {
        beforeMeltQuote()
        failIfRequested()
        lastMeltQuoteAmountSats = amountSats
        val mintUrl = normalize(preferredMintURL ?: walletUrls.first())
        val quote = MeltQuoteInfo(
            id = "melt-quote-${sequence.getAndIncrement()}",
            mintUrl = mintUrl,
            // An invoice this fake issued carries that quote's amount, as a
            // real one would.
            amount = amountSats ?: unpaidMintQuote(request)?.value?.amount ?: 21,
            feeReserve = 2,
            paymentMethod = if (request.startsWith("bitcoin", ignoreCase = true)) {
                PaymentMethodKind.Onchain
            } else {
                PaymentMethodKind.Bolt11
            },
            state = MeltQuoteState.Unpaid,
            expiryEpochSeconds = System.currentTimeMillis() / 1000 + 3_600,
            request = request,
        )
        meltQuotes[quote.id] = quote
        return quote
    }

    override suspend fun listMeltQuotes(): List<MeltQuoteInfo> = meltQuotes.values.toList()

    override suspend fun meltTokens(
        quoteId: String,
        mintUrl: String?,
        reviewedFees: com.cashu.me.model.MeltPreparationFees?,
    ): MeltConfirmation {
        beforeMeltPayment()
        failIfRequested()
        val quote = checkNotNull(meltQuotes[quoteId]) { "Unknown fake melt quote $quoteId" }
        val feePaid = meltFeePaidOverride ?: quote.feeReserve
        check(feePaid in 0..quote.feeReserve) { "Settled fee must fit the quote reserve." }
        val total = quote.amount + feePaid
        check((balances[quote.mintUrl] ?: 0) >= total) { "Insufficient balance." }
        balances[quote.mintUrl] = checkNotNull(balances[quote.mintUrl]) - total
        meltQuotes[quoteId] = quote.copy(state = MeltQuoteState.Paid)
        // Paying an invoice this fake issued settles that quote, which is what
        // moves ecash between two held mints.
        quote.request?.let(::unpaidMintQuote)?.let { markMintQuotePaid(it.value.id) }
        transactions += WalletTransaction(
            id = "melt-payment-${sequence.getAndIncrement()}",
            quoteId = quote.id,
            amount = quote.amount,
            type = TransactionType.Outgoing,
            kind = if (quote.paymentMethod == PaymentMethodKind.Onchain) {
                TransactionKind.Onchain
            } else {
                TransactionKind.Lightning
            },
            dateEpochMillis = System.currentTimeMillis(),
            status = TransactionStatus.Completed,
            mintUrl = quote.mintUrl,
            fee = feePaid,
            invoice = quote.request,
        )
        return MeltConfirmation(
            result = MeltPaymentResult(
                preimage = "deterministic-preimage",
                amount = quote.amount,
                feePaid = feePaid,
                mintUrl = quote.mintUrl,
                paymentMethod = quote.paymentMethod,
                request = quote.request,
                settlement = if (pendingMelt == null) MeltSettlement.Settled else MeltSettlement.Pending,
            ),
            pendingMelt = pendingMelt,
        )
    }

    override suspend fun checkMeltQuoteStatus(quoteId: String, mintUrl: String?): MeltQuoteInfo =
        checkNotNull(meltQuotes[quoteId]) { "Unknown fake melt quote $quoteId" }

    override suspend fun createMaxCrossMintQuotes(sourceMintUrl: String, destinationMintUrl: String): CrossMintQuotes {
        failIfRequested()
        val amount = totalBalance(sourceMintUrl) - 2
        check(amount > 0) { "Insufficient balance." }
        val mintQuote = createMintQuote(amount, PaymentMethodKind.Bolt11, destinationMintUrl, "sat", null)
        return CrossMintQuotes(
            mintQuote = mintQuote,
            meltQuote = createMeltQuote(mintQuote.request, null, sourceMintUrl),
            inputFee = 0,
        )
    }

    override suspend fun meltAllUnspentSkippingSwap(quoteId: String, mintUrl: String, expectedInputFee: Long): MeltConfirmation =
        meltTokens(quoteId, mintUrl)

    override suspend fun removeUnusedQuotes(mintQuoteId: String, meltQuoteId: String?): Boolean {
        if (meltQuoteId != null && meltQuotes[meltQuoteId]?.state == MeltQuoteState.Paid) return false
        mintQuotes -= mintQuoteId
        if (meltQuoteId != null) meltQuotes -= meltQuoteId
        return true
    }

    // This fake settles a melt within the call, so a quote still unpaid was
    // never attempted.
    override suspend fun meltEndedUnpaid(meltQuoteId: String?): Boolean =
        meltQuoteId != null && meltQuotes[meltQuoteId]?.state == MeltQuoteState.Unpaid

    private fun unpaidMintQuote(request: String) = mintQuotes.values.lastOrNull {
        it.value.request == request && it.value.state == MintQuoteState.Unpaid
    }

    override suspend fun receiveRecoveryCandidates() = receiveCandidates
    override suspend fun recoverReceiveAccount(candidate: com.cashu.me.cdk.ReceiveRecoveryCandidate): SagaRecoveryReport {
        receiveRecoveryCalls++
        failIfRequested()
        return SagaRecoveryReport(0, 0, 0, 0)
    }

    val sagaRecoveryCalls = AtomicInteger()
    override suspend fun recoverIncompleteSagas(mintUrl: String): SagaRecoveryReport {
        sagaRecoveryCalls.incrementAndGet()
        beforeSagaRecovery(mintUrl)
        return SagaRecoveryReport(recovered = 0, compensated = 0, skipped = 0, failed = 0)
    }

    override suspend fun sendEcashToken(
        amount: Long,
        memo: String?,
        p2pkPubkey: String?,
        mintUrl: String,
        unit: String,
        p2pkSigningKeys: List<String>,
    ): SendTokenResult {
        beforeSend()
        failIfRequested()
        val normalized = normalize(mintUrl)
        val fee = 1L
        check(unitBalance(normalized, unit) >= amount + fee) { "Insufficient balance." }
        setUnitBalance(normalized, unit, unitBalance(normalized, unit) - amount - fee)
        lastSentMint = normalized
        lastSentUnit = unit
        lastSentAmount = amount
        return SendTokenResult(
            token = DeterministicToken,
            fee = fee,
            transactionId = sentTransactionId,
        )
    }

    override suspend fun sendContactlessToken(
        amount: Long,
        mintUrl: String,
        p2pkSigningKeys: List<String>,
        callbacks: ContactlessSendCallbacks,
    ): SendTokenResult = completeContactlessSend(
        approve = { callbacks.approve(amount) },
        confirm = { sendEcashToken(amount, null, null, mintUrl, "sat", p2pkSigningKeys) },
        cancel = {},
        reclaim = { setBalance(mintUrl, totalBalance(mintUrl) + amount) },
        deliver = { callbacks.deliver(it.token) },
    )

    override suspend fun receiveEcashToken(
        tokenString: String,
        p2pkSigningKeys: List<String>,
    ): Long {
        beforeReceive()
        failIfRequested()
        val mintUrl = walletUrls.firstOrNull() ?: normalize(TestMintUrl)
        ensureWallet(mintUrl)
        val credited = 25L
        balances[mintUrl] = (balances[mintUrl] ?: 0) + credited
        transactions += WalletTransaction(
            id = "ecash-receive-${sequence.getAndIncrement()}",
            amount = credited,
            type = TransactionType.Incoming,
            kind = TransactionKind.Ecash,
            dateEpochMillis = System.currentTimeMillis(),
            status = TransactionStatus.Completed,
            mintUrl = mintUrl,
            token = tokenString,
        )
        return credited
    }

    override suspend fun receiveNfcEcashToken(
        tokenString: String,
        p2pkSigningKeys: List<String>,
    ): NfcReceiveReceipt = NfcReceiveReceipt(
        amountReceived = receiveEcashToken(tokenString, p2pkSigningKeys),
        transactionId = "nfc-${sequence.getAndIncrement()}",
    )

    override suspend fun settleForeignNfcToken(
        tokenString: String,
        settlementMintUrl: String,
    ): ForeignNfcSettlement = ForeignNfcSettlement(
        amountReceived = receiveEcashToken(tokenString, emptyList()),
        transactionId = "nfc-settlement-${sequence.getAndIncrement()}",
        feePaid = 1,
        sourceMintUrl = TestMintUrl,
        settlementMintUrl = normalize(settlementMintUrl),
    )

    override suspend fun previewReceiveToken(tokenString: String): com.cashu.me.model.ReceiveTokenPreview =
        com.cashu.me.model.ReceiveTokenPreview(
            checkNotNull(TokenInfo.parse(tokenString)), 0,
        )

    override suspend fun activeMintInputFeePpk(mintUrl: String): Long? = 0

    override suspend fun estimateCashuPaymentRequestFee(amountSats: Long, mintUrl: String): Long = 0

    // Despite the gateway method's historical name, true means proofs are
    // spent. App-synthesized send rows use this path rather than a saga check.
    override suspend fun checkTokenSpendable(token: String, mintUrl: String): Boolean =
        if (lastSentAmount != null) pendingSendClaimed else true

    var afterListTransactions: suspend () -> Unit = {}
    override suspend fun listTransactions(
        unitsByMint: Map<String, List<String>>,
    ): List<WalletTransaction> = transactions.toList().also { afterListTransactions() }

    override suspend fun listPendingSendOperationIds(mintUrl: String, unit: String): List<String> = emptyList()

    override suspend fun checkPendingSendClaimed(mintUrl: String, operationId: String, unit: String): Boolean {
        failIfRequested()
        if (pendingSendClaimed) {
            for (index in transactions.indices) {
                if (transactions[index].sagaId == operationId) {
                    transactions[index] = transactions[index].copy(status = TransactionStatus.Completed)
                }
            }
        }
        return pendingSendClaimed
    }

    override suspend fun revokePendingSend(mintUrl: String, operationId: String, unit: String): Long {
        beforeReclaim()
        val amount = lastSentAmount ?: return 0
        lastSentAmount = null
        setUnitBalance(mintUrl, unit, unitBalance(mintUrl, unit) + amount)
        return amount
    }

    override suspend fun mintUnissuedQuotes(mintUrl: String, unit: String): Long = 0

    override suspend fun pendingSendTokenFromSaga(operationId: String): String? = null

    override suspend fun payCashuPaymentRequest(
        encoded: String,
        customAmountSats: Long?,
        preferredMintURL: String?,
    ) {
        beforePayRequest()
        val mintUrl = normalize(preferredMintURL ?: walletUrls.first())
        val amount = customAmountSats ?: 21
        check((balances[mintUrl] ?: 0) >= amount) { "Insufficient balance." }
        balances[mintUrl] = checkNotNull(balances[mintUrl]) - amount
    }

    override suspend fun createOrRestoreNwcService(
        mintUrl: String,
        relays: List<String>,
        seed: ByteArray,
        clientSecretKey: String?,
        maxPaymentMsat: ULong?,
    ): NwcServiceHandle = FakeNwcServiceHandle(
        "nostr+walletconnect://" + "01".repeat(32) + "?relay=wss%3A%2F%2Frelay.test&secret=" +
            (clientSecretKey ?: sequence.getAndIncrement().toString(16).padStart(64, '0')),
    )

    private fun defaultMint(url: String): MintInfo = MintInfo(
        url = url,
        supportedMintMethods = supportedMintMethods,
        units = supportedUnits,
        mintUnits = supportedUnits,
        supportsAmountlessBolt11Melt = supportsAmountlessBolt11Melt,
        name = if (url == TestMintUrl) "Nutshell UI Test Mint" else "Test Mint",
        description = "Deterministic instrumented-test mint",
        nutSupport = NutSupport(
            tokenStateCheck = true,
            restoreFromSeed = true,
            p2pk = true,
        ),
    )

    private fun normalize(url: String): String = url.trim().trimEnd('/')

    companion object {
        const val TestMintUrl = "https://mint.test"
        const val FixedMnemonic =
            "abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon about"
        // Each token holds proofs of 16, 8 and 1 sat, the 25 sat `receiveEcashToken`
        // credits. The app refuses a token without a positive value.
        const val DeterministicToken =
            "cashuAeyJ0b2tlbiI6W3sibWludCI6Imh0dHBzOi8vbWludC50ZXN0IiwicHJvb2ZzIjpbeyJhbW91bnQiOjE2LCJpZCI6Ij" +
            "AwMTEyMjMzNDQ1NTY2NzciLCJzZWNyZXQiOiJ1aS10ZXN0LTE2IiwiQyI6IjAyNzliZTY2N2VmOWRjYmJhYzU1YTA2Mjk1Y2" +
            "U4NzBiMDcwMjliZmNkYjJkY2UyOGQ5NTlmMjgxNWIxNmY4MTc5OCJ9LHsiYW1vdW50Ijo4LCJpZCI6IjAwMTEyMjMzNDQ1NT" +
            "Y2NzciLCJzZWNyZXQiOiJ1aS10ZXN0LTgiLCJDIjoiMDI3OWJlNjY3ZWY5ZGNiYmFjNTVhMDYyOTVjZTg3MGIwNzAyOWJmY2" +
            "RiMmRjZTI4ZDk1OWYyODE1YjE2ZjgxNzk4In0seyJhbW91bnQiOjEsImlkIjoiMDAxMTIyMzM0NDU1NjY3NyIsInNlY3JldC" +
            "I6InVpLXRlc3QtMSIsIkMiOiIwMjc5YmU2NjdlZjlkY2JiYWM1NWEwNjI5NWNlODcwYjA3MDI5YmZjZGIyZGNlMjhkOTU5Zj" +
            "I4MTViMTZmODE3OTgifV19XX0"
        const val UnknownMintDeterministicToken =
            "cashuAeyJ0b2tlbiI6W3sibWludCI6Imh0dHBzOi8vbWludC5taW5pYml0cy5jYXNoIiwicHJvb2ZzIjpbeyJhbW91bnQiOj" +
            "E2LCJpZCI6IjAwMTEyMjMzNDQ1NTY2NzciLCJzZWNyZXQiOiJ1aS10ZXN0LTE2IiwiQyI6IjAyNzliZTY2N2VmOWRjYmJhYz" +
            "U1YTA2Mjk1Y2U4NzBiMDcwMjliZmNkYjJkY2UyOGQ5NTlmMjgxNWIxNmY4MTc5OCJ9LHsiYW1vdW50Ijo4LCJpZCI6IjAwMT" +
            "EyMjMzNDQ1NTY2NzciLCJzZWNyZXQiOiJ1aS10ZXN0LTgiLCJDIjoiMDI3OWJlNjY3ZWY5ZGNiYmFjNTVhMDYyOTVjZTg3MG" +
            "IwNzAyOWJmY2RiMmRjZTI4ZDk1OWYyODE1YjE2ZjgxNzk4In0seyJhbW91bnQiOjEsImlkIjoiMDAxMTIyMzM0NDU1NjY3Ny" +
            "IsInNlY3JldCI6InVpLXRlc3QtMSIsIkMiOiIwMjc5YmU2NjdlZjlkY2JiYWM1NWEwNjI5NWNlODcwYjA3MDI5YmZjZGIyZG" +
            "NlMjhkOTU5ZjI4MTViMTZmODE3OTgifV19XX0"
        const val MemoDeterministicToken =
            "cashuAeyJ0b2tlbiI6W3sibWludCI6Imh0dHBzOi8vbWludC5taW5pYml0cy5jYXNoIiwicHJvb2ZzIjpbeyJhbW91bnQiOj" +
            "E2LCJpZCI6IjAwMTEyMjMzNDQ1NTY2NzciLCJzZWNyZXQiOiJ1aS10ZXN0LTE2IiwiQyI6IjAyNzliZTY2N2VmOWRjYmJhYz" +
            "U1YTA2Mjk1Y2U4NzBiMDcwMjliZmNkYjJkY2UyOGQ5NTlmMjgxNWIxNmY4MTc5OCJ9LHsiYW1vdW50Ijo4LCJpZCI6IjAwMT" +
            "EyMjMzNDQ1NTY2NzciLCJzZWNyZXQiOiJ1aS10ZXN0LTgiLCJDIjoiMDI3OWJlNjY3ZWY5ZGNiYmFjNTVhMDYyOTVjZTg3MG" +
            "IwNzAyOWJmY2RiMmRjZTI4ZDk1OWYyODE1YjE2ZjgxNzk4In0seyJhbW91bnQiOjEsImlkIjoiMDAxMTIyMzM0NDU1NjY3Ny" +
            "IsInNlY3JldCI6InVpLXRlc3QtMSIsIkMiOiIwMjc5YmU2NjdlZjlkY2JiYWM1NWEwNjI5NWNlODcwYjA3MDI5YmZjZGIyZG" +
            "NlMjhkOTU5ZjI4MTViMTZmODE3OTgifV19XSwidW5pdCI6InNhdCIsIm1lbW8iOiJDb2ZmZWUgZnJvbSBBbGljZSJ9"
    }
}

private class FakeNwcServiceHandle(override val connectionUri: String) : NwcServiceHandle {
    private var running = false

    override suspend fun start() {
        running = true
    }

    override suspend fun stop() {
        running = false
    }

    override suspend fun isRunning(): Boolean = running

    override suspend fun close() {
        running = false
    }
}
