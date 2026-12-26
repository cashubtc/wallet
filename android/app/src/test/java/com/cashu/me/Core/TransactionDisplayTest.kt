package com.cashu.me.Core

import com.cashu.me.Models.MintInfo
import com.cashu.me.Models.MintTransferLeg
import com.cashu.me.Models.TransactionKind
import com.cashu.me.Models.TransactionStatus
import com.cashu.me.Models.TransactionType
import com.cashu.me.Models.WalletTransaction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class TransactionDisplayTest {
    // Details carries a date, which needs ICU.
    @get:Rule
    val icu = IcuDatePatternsRule()

    @Test
    fun failedOutgoingPaymentsSayTheyFailed() {
        for (kind in listOf(TransactionKind.Lightning, TransactionKind.Onchain)) {
            val failed = transaction(kind = kind, type = TransactionType.Outgoing)
                .copy(status = TransactionStatus.Failed)
            assertEquals("Payment failed", TransactionDisplay.title(failed))
        }
    }

    @Test
    fun reclaimedEcashReadsAsReclaimedNotFailed() {
        // CDK closes a reclaimed send as failed; the ecash is back in the wallet.
        val reclaimed = transaction(kind = TransactionKind.Ecash, type = TransactionType.Outgoing)
            .copy(status = TransactionStatus.Failed)
        assertTrue(reclaimed.isReclaimedEcash)
        assertEquals(false, reclaimed.showsFailure)
        assertEquals("Ecash reclaimed", TransactionDisplay.title(reclaimed))
        assertEquals("Reclaimed", reclaimed.displayStatusText)
        val failedPayment = transaction(kind = TransactionKind.Lightning, type = TransactionType.Outgoing)
            .copy(status = TransactionStatus.Failed)
        assertEquals(false, failedPayment.isReclaimedEcash)
        assertTrue(failedPayment.showsFailure)
        assertEquals("Failed", failedPayment.displayStatusText)
    }

    @Test
    fun pendingLightningPaymentIsNotTitledPaidUntilItSettles() {
        val pending = transaction(kind = TransactionKind.Lightning, type = TransactionType.Outgoing, invoice = "lnbc1test")
            .copy(status = TransactionStatus.Pending)
        assertTrue(pending.isPendingLightningPayment)
        assertEquals("Lightning payment", TransactionDisplay.title(pending))
        assertEquals("Pending", pending.displayStatusText)
        assertTrue("The muted amount marks it pending", pending.isUnsettled)
        assertEquals("Lightning paid", TransactionDisplay.title(pending.copy(status = TransactionStatus.Completed)))
        assertEquals("Payment failed", TransactionDisplay.title(pending.copy(status = TransactionStatus.Failed)))
        val invoice = transaction(kind = TransactionKind.Lightning, type = TransactionType.Incoming)
            .copy(status = TransactionStatus.Pending)
        assertEquals(false, invoice.isPendingLightningPayment)
    }

    @Test
    fun outgoingLightningTransactionUsesPaymentLabels() {
        val paymentProof = "0123456789abcdef0123456789abcdef"
        val transaction = transaction(
            kind = TransactionKind.Lightning,
            type = TransactionType.Outgoing,
            invoice = "lnbc1test",
            preimage = paymentProof,
            fee = 2,
        )

        assertEquals("Lightning paid", TransactionDisplay.title(transaction))
        assertEquals("lnbc1test", TransactionDisplay.qrContent(transaction))

        // The proof of payment is kept for support, on Details.
        val proof = detailRow(transaction, "Payment Proof")
        assertEquals("01234567…abcdef", proof?.value)
        assertEquals(paymentProof, proof?.fullValue)
        assertEquals(true, proof?.copyable)
    }

    @Test
    fun unpaidInvoiceTitlesAsInvoiceUntilPaid() {
        val unpaid = transaction(
            kind = TransactionKind.Lightning,
            type = TransactionType.Incoming,
            invoice = "lnbc1test",
        ).copy(status = TransactionStatus.Pending, isUnpaidInvoice = true)

        assertEquals("Lightning invoice", TransactionDisplay.title(unpaid))
        assertEquals("Lightning received", TransactionDisplay.title(unpaid.copy(isUnpaidInvoice = false)))
    }

    @Test
    fun expiredInvoiceRetiresQrAndReadsExpired() {
        val expired = transaction(
            kind = TransactionKind.Lightning,
            type = TransactionType.Incoming,
            invoice = "lnbc1test",
        ).copy(status = TransactionStatus.Expired, isUnpaidInvoice = true)

        assertEquals("Lightning invoice", TransactionDisplay.title(expired))
        assertEquals("Expired", expired.displayStatusText)
        assertTrue(!TransactionDisplay.showsQr(expired))
        assertEquals(null, TransactionDisplay.copyableContent(expired))
    }

    @Test
    fun settledArtifactsAreNotScannableButEcashKeepsCopyReceipt() {
        val settledEcash = transaction(
            kind = TransactionKind.Ecash,
            type = TransactionType.Outgoing,
            token = "cashu-token",
        )
        assertTrue(!TransactionDisplay.showsQr(settledEcash))
        assertEquals("cashu-token", TransactionDisplay.copyableContent(settledEcash))

        val pendingEcash = settledEcash.copy(status = TransactionStatus.Pending)
        assertTrue(TransactionDisplay.showsQr(pendingEcash))

        val pendingIncomingEcash = pendingEcash.copy(type = TransactionType.Incoming)
        assertTrue(!TransactionDisplay.showsQr(pendingIncomingEcash))
        assertEquals(null, TransactionDisplay.copyableContent(pendingIncomingEcash))

        val reusableOffer = transaction(
            kind = TransactionKind.Lightning,
            type = TransactionType.Incoming,
            invoice = "lno1offer",
        )
        assertTrue(!TransactionDisplay.showsQr(reusableOffer))
        assertEquals(null, TransactionDisplay.copyableContent(reusableOffer))
    }

    @Test
    fun confirmedOnchainReceiveRetiresQrAndKeepsAddressInDetails() {
        val pending = transaction(
            kind = TransactionKind.Onchain,
            type = TransactionType.Incoming,
            invoice = "bc1qreceived",
        ).copy(status = TransactionStatus.Pending, isUnfundedAddress = true)
        assertTrue(TransactionDisplay.showsQr(pending))
        assertEquals("bc1qreceived", TransactionDisplay.copyableContent(pending))
        assertEquals("Bitcoin address", TransactionDisplay.qrLabel(pending))
        assertEquals("Copied Bitcoin address", TransactionDisplay.qrCopiedMessage(pending))

        // Once money is seen the address is no longer handed out: no QR, but
        // the receipt keeps checking while it is open.
        val inMempool = pending.copy(isUnfundedAddress = false, amount = 2_317, quoteId = "q",
            statusNote = "Pending")
        assertTrue(!TransactionDisplay.showsQr(inMempool))
        assertTrue(TransactionDisplay.monitorsWhileOpen(inMempool))
        assertEquals("Pending", inMempool.displayStatusText)
        // Not received until the ecash is in the wallet: the row says so in place of its time.
        assertEquals("Receiving Bitcoin", TransactionDisplay.title(inMempool))
        assertEquals("Pending", TransactionDisplay.rowSubtitle(inMempool, "5 min ago"))
        assertEquals("5 min ago", TransactionDisplay.rowSubtitle(pending, "5 min ago"))

        val received = pending.copy(
            status = TransactionStatus.Completed,
            preimage = "txid",
        )
        assertTrue(!TransactionDisplay.showsQr(received))
        assertEquals(null, TransactionDisplay.copyableContent(received))
        assertEquals("bc1qreceived", detailRow(received, "Address")?.fullValue)
        assertEquals("txid", detailRow(received, "Transaction ID")?.fullValue)
    }

    @Test
    fun onchainPreimageIsShownAsTransactionId() {
        val transaction = transaction(
            kind = TransactionKind.Onchain,
            type = TransactionType.Outgoing,
            invoice = "bc1qaddress",
            preimage = "txid",
        )

        assertEquals("Bitcoin sent", TransactionDisplay.title(transaction))
        assertEquals("bc1qaddress", detailRow(transaction, "Address")?.value)
        assertEquals("txid", detailRow(transaction, "Transaction ID")?.value)
        assertEquals(null, detailRow(transaction, "Payment Proof"))
    }

    @Test
    fun tokenTakesPrecedenceForQrContent() {
        val transaction = transaction(
            kind = TransactionKind.Ecash,
            type = TransactionType.Outgoing,
            token = "cashu-token",
            invoice = "request",
        )

        assertEquals("cashu-token", TransactionDisplay.qrContent(transaction))
        assertEquals("Ecash token", TransactionDisplay.qrLabel(transaction))
        assertEquals("Copied ecash token", TransactionDisplay.qrCopiedMessage(transaction))
    }

    @Test
    fun aMemoIsQuotedOnTheReceiptOnlyWhenPresent() {
        val withMemo = transaction(
            kind = TransactionKind.Ecash,
            type = TransactionType.Incoming,
            memo = "Coffee from Alice",
        )

        assertEquals("Coffee from Alice", withMemo.displayDescription)
        assertEquals(null, withMemo.copy(memo = null).displayDescription)
    }

    /** A transfer is titled by where the ecash went, as the wallet names that mint. */
    @Test
    fun transferTitleNamesTheDestinationMint() {
        val transfer = transaction(kind = TransactionKind.Lightning, type = TransactionType.Outgoing).copy(
            transfer = MintTransferLeg("transfer", "https://source.example", "https://destination.example", "mint-quote"),
        )
        val mints = listOf(
            MintInfo(url = "https://source.example", name = "Source"),
            // Spelled as the wallet stored it, not as the record did.
            MintInfo(url = "https://Destination.example/", name = "  Destination Mint "),
        )

        assertEquals("Transfer to Destination Mint", TransactionDisplay.title(transfer, mints))
    }

    /**
     * A destination the wallet no longer holds is named by its host, never by
     * a raw URL (iOS `MintInfo.displayName`), and a blank name counts as none.
     */
    @Test
    fun transferTitleFallsBackToTheDestinationHost() {
        val transfer = transaction(kind = TransactionKind.Lightning, type = TransactionType.Outgoing).copy(
            transfer = MintTransferLeg("transfer", "https://source.example", "https://destination.example:3338/v1", "q"),
        )

        assertEquals("Transfer to destination.example", TransactionDisplay.title(transfer))
        assertEquals(
            "Transfer to destination.example",
            TransactionDisplay.title(
                transfer,
                listOf(MintInfo(url = "https://destination.example:3338/v1", name = " ")),
            ),
        )
        // Only a row with a transfer leg is retitled.
        assertEquals("Lightning paid", TransactionDisplay.title(transfer.copy(transfer = null), emptyList()))
    }

    @Test
    fun paymentCodesFollowDirectionAndLifecycleForEveryRail() {
        TransactionKind.entries.forEach { kind ->
            TransactionType.entries.forEach { direction ->
                TransactionStatus.entries.forEach { status ->
                    val tx = transaction(kind = kind, type = direction,
                        token = if (kind == TransactionKind.Ecash) "cashu-token" else null,
                        invoice = if (kind == TransactionKind.Ecash) null else "one-shot-request",
                    ).copy(status = status)
                    // An incoming deposit address keeps its QR only while
                    // unfunded (covered above); a funded one is never reused.
                    val expected = status == TransactionStatus.Pending &&
                        if (kind == TransactionKind.Lightning) true
                        else direction == TransactionType.Outgoing
                    assertEquals("$kind $direction $status", expected, TransactionDisplay.showsQr(tx))
                }
            }
        }
    }

    @Test
    fun settledAndFailedOfferReceiptsRetireWhilePendingOutgoingArtifactsRemainAvailable() {
        val offer = transaction(kind = TransactionKind.Lightning, type = TransactionType.Incoming,
            invoice = "LNO1offer")
        assertTrue(!TransactionDisplay.showsQr(offer))
        assertTrue(!TransactionDisplay.showsQr(offer.copy(status = TransactionStatus.Failed)))
        assertTrue(TransactionDisplay.showsQr(offer.copy(type = TransactionType.Outgoing,
            status = TransactionStatus.Pending)))
    }

    private fun detailRow(transaction: WalletTransaction, label: String) =
        TransactionTechnicalDetails.sections(transaction).flatMap { it.rows }.firstOrNull { it.label == label }

    private fun transaction(
        kind: TransactionKind,
        type: TransactionType,
        token: String? = null,
        invoice: String? = null,
        preimage: String? = null,
        fee: Long = 0,
        memo: String? = null,
    ) = WalletTransaction(
        id = "tx",
        amount = 10,
        type = type,
        kind = kind,
        dateEpochMillis = 1_700_000_000,
        status = TransactionStatus.Completed,
        mintUrl = "https://mint.example.com",
        preimage = preimage,
        token = token,
        invoice = invoice,
        fee = fee,
        memo = memo,
    )
}
