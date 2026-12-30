package com.cashu.me.storage

import com.cashu.me.model.TransactionKind
import com.cashu.me.model.TransactionStatus
import com.cashu.me.model.TransactionType
import com.cashu.me.model.WalletTransaction
import com.cashu.me.quotes.OnchainDepositStatus
import com.cashu.me.wallet.TestContext
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * What an on-chain deposit's stage looks like on disk. The stage is stored
 * under its class name, and installed wallets already hold these names: one
 * that no longer reads takes the whole cached history with it.
 */
class StoredTransactionsTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private val stored = mapOf(
        """{"type":"com.cashu.me.quotes.OnchainDepositStatus.Waiting"}""" to OnchainDepositStatus.Waiting,
        """{"type":"com.cashu.me.quotes.OnchainDepositStatus.Expired"}""" to OnchainDepositStatus.Expired,
        """{"type":"com.cashu.me.quotes.OnchainDepositStatus.InMempool","amount":2317}""" to OnchainDepositStatus.InMempool(2_317),
        """{"type":"com.cashu.me.quotes.OnchainDepositStatus.Confirming","amount":2317,"confirmations":3}""" to
            OnchainDepositStatus.Confirming(2_317, confirmations = 3),
        """{"type":"com.cashu.me.quotes.OnchainDepositStatus.Adding","amount":2317}""" to OnchainDepositStatus.Adding(2_317),
        """{"type":"com.cashu.me.quotes.OnchainDepositStatus.Retrying","amount":2317,"needsAttention":true}""" to
            OnchainDepositStatus.Retrying(2_317, needsAttention = true),
        """{"type":"com.cashu.me.quotes.OnchainDepositStatus.Received","amount":2317}""" to OnchainDepositStatus.Received(2_317),
    )

    @Test
    fun everyDepositStageIsReadFromWhatIsStoredAndWrittenBackTheSame() = runBlocking {
        val text = stored.keys.joinToString(",", "[", "]", transform = ::row)
        val context = TestContext(temporaryFolder.root)
        val preferences = DataStorePreferenceStore(context, "wallet_store")
        preferences.putString("wallet.transactions", text)
        val wallet = WalletStore(context)

        val transactions = wallet.loadTransactions()

        assertEquals(stored.values.map(::transaction), transactions)
        preferences.putString("wallet.transactions", null)
        wallet.saveTransactions(transactions)
        wallet.awaitSaved()
        assertEquals(text, DataStorePreferenceStore(context.killed(), "wallet_store").string("wallet.transactions"))
    }

    @Test
    fun everyDepositStageIsCovered() {
        val status = OnchainDepositStatus::class.java
        assertEquals(
            status.declaredClasses.filter(status::isAssignableFrom).toSet(),
            stored.values.map { it.javaClass }.toSet(),
        )
    }

    private fun transaction(deposit: OnchainDepositStatus) = WalletTransaction(
        id = "deposit",
        amount = 2_317,
        type = TransactionType.Incoming,
        kind = TransactionKind.Onchain,
        dateEpochMillis = 100,
        status = TransactionStatus.Pending,
        statusNote = "Pending",
        onchainDeposit = deposit,
        mintUrl = "https://mint.example",
        invoice = "bc1qdeposit",
        quoteId = "quote",
    )

    private fun row(deposit: String) =
        """{"id":"deposit","amount":2317,"type":"Incoming","kind":"Onchain","dateEpochMillis":100,"memo":null,""" +
            """"status":"Pending","statusNote":"Pending","onchainDeposit":$deposit,"mintUrl":"https://mint.example",""" +
            """"preimage":null,"token":null,"invoice":"bc1qdeposit","fee":0,"unit":"sat","sagaId":null,"quoteId":"quote",""" +
            """"cashuRequestId":null,"isPendingReceiveToken":false,"isUnpaidInvoice":false,"isUnfundedAddress":false,""" +
            """"paymentMethod":null,"transfer":null}"""
}
