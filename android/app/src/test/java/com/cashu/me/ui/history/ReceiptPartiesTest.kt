package com.cashu.me.ui.history

import com.cashu.me.Models.MintTransferLeg
import com.cashu.me.Models.TransactionKind
import com.cashu.me.Models.TransactionStatus
import com.cashu.me.Models.TransactionType
import com.cashu.me.Models.WalletTransaction
import org.junit.Assert.assertEquals
import org.junit.Test

/** What a receipt says under its date: whose money, which mint, and the fee. */
class ReceiptPartiesTest {
    private fun transaction(
        kind: TransactionKind,
        type: TransactionType,
        fee: Long = 0,
        invoice: String? = null,
    ) = WalletTransaction(
        id = "tx", amount = 10, type = type, kind = kind, dateEpochMillis = 0,
        status = TransactionStatus.Completed, mintUrl = "https://mint.example.com", fee = fee, invoice = invoice,
    )

    private fun parties(transaction: WalletTransaction) = receiptParties(
        transaction = transaction,
        mintName = { url ->
            when (url) {
                "https://mint.example.com", "https://source.example" -> "Demo mint"
                else -> "Harbor Mint"
            }
        },
        formatFee = { "₿$it" },
    )

    @Test
    fun aPaymentNamesTheMintItLeftAndTheFeeItCost() {
        assertEquals(
            listOf("From Demo mint, ₿2 network fee"),
            parties(transaction(TransactionKind.Lightning, TransactionType.Outgoing, fee = 2, invoice = "lnbc1test")),
        )
    }

    @Test
    fun aFeeOfZeroIsNotSaid() {
        assertEquals(
            listOf("From Demo mint"),
            parties(transaction(TransactionKind.Lightning, TransactionType.Outgoing)),
        )
    }

    /** Incoming rows carry the fee their settlement recorded, which the mint took and not the network. */
    @Test
    fun whatAMintTookForEcashIsNotANetworkFee() {
        assertEquals(
            listOf("To Demo mint, ₿7 fee"),
            parties(transaction(TransactionKind.Ecash, TransactionType.Incoming, fee = 7)),
        )
        assertEquals(
            listOf("From Demo mint, ₿1 fee"),
            parties(transaction(TransactionKind.Ecash, TransactionType.Outgoing, fee = 1)),
        )
    }

    @Test
    fun anOnchainPaymentNamesItsAddressAndADepositDoesNot() {
        val address = "bc1qxy2kgdygjrsqtzq2n0yrf2493p83kkfjhx0wlh"
        assertEquals(
            listOf("To bc1qxy2k…hx0wlh", "From Demo mint, ₿141 network fee"),
            parties(transaction(TransactionKind.Onchain, TransactionType.Outgoing, fee = 141, invoice = address)),
        )
        // The address a deposit came in on is the wallet's own: it is on Details.
        assertEquals(
            listOf("To Demo mint"),
            parties(transaction(TransactionKind.Onchain, TransactionType.Incoming, invoice = address)),
        )
    }

    /** Both ends of a transfer are the user's own mints, and nothing is said of the payment that carried it. */
    @Test
    fun aTransferNamesBothMints() {
        val transfer = transaction(TransactionKind.Lightning, TransactionType.Outgoing, fee = 2).copy(
            preimage = "0123456789abcdef0123456789abcdef",
            transfer = MintTransferLeg("transfer", "https://source.example", "https://destination.example", "mint-quote"),
        )
        assertEquals(listOf("To Harbor Mint", "From Demo mint, ₿2 network fee"), parties(transfer))
        assertEquals(listOf("To Harbor Mint", "From Demo mint"), parties(transfer.copy(fee = 0)))
    }

    @Test
    fun aRowWithoutAMintStillSaysItsFee() {
        val unknown = transaction(TransactionKind.Lightning, TransactionType.Outgoing, fee = 2).copy(mintUrl = null)
        assertEquals(listOf("₿2 network fee"), parties(unknown))
        assertEquals(emptyList<String>(), parties(unknown.copy(fee = 0)))
    }
}
