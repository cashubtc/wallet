package com.cashu.me.history

import com.cashu.me.format.IcuDatePatternsRule
import com.cashu.me.model.MintInfo
import com.cashu.me.model.MintTransferLeg
import com.cashu.me.model.TransactionKind
import com.cashu.me.model.TransactionStatus
import com.cashu.me.model.TransactionType
import com.cashu.me.model.WalletTransaction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class TransactionDisplayTest {
    // Detail rows carry a date, which needs ICU.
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
        assertEquals("Reclaimed", TransactionDisplay.statusText(reclaimed))
        assertEquals("Reclaimed", reclaimed.displayStatusText)
        val failedPayment = transaction(kind = TransactionKind.Lightning, type = TransactionType.Outgoing)
            .copy(status = TransactionStatus.Failed)
        assertEquals(false, failedPayment.isReclaimedEcash)
        assertTrue(failedPayment.showsFailure)
        assertEquals("Failed", TransactionDisplay.statusText(failedPayment))
    }

    @Test
    fun pendingLightningPaymentIsNotTitledPaidUntilItSettles() {
        val pending = transaction(kind = TransactionKind.Lightning, type = TransactionType.Outgoing, invoice = "lnbc1test")
            .copy(status = TransactionStatus.Pending)
        assertTrue(pending.isPendingLightningPayment)
        assertEquals("Lightning payment", TransactionDisplay.title(pending))
        assertEquals("Pending", TransactionDisplay.statusText(pending))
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
        assertEquals("Paid", TransactionDisplay.statusText(transaction))
        assertEquals("lnbc1test", TransactionDisplay.qrContent(transaction))

        // Detail canon: monochrome Status row first, Date second, Fee when > 0.
        // Payment proof is retained as a useful receipt detail.
        val fields = TransactionDisplay.detailFields(transaction)
        assertEquals("Status", fields.first().label)
        assertEquals("Date", fields[1].label)
        assertTrue(fields.any { it.label == "Fee" && it.value == "2 sat" })
        assertTrue(
            fields.any {
                it.label == "Payment Proof" &&
                    it.value == "01234567…abcdef" &&
                    it.copyValue == paymentProof
            },
        )
    }

    @Test
    fun incomingEcashHistoryDisplaysSettledFee() {
        // Incoming CDK rows carry the fee recorded by settlement. History must
        // render that value directly rather than any earlier receive preview.
        val transaction = transaction(
            kind = TransactionKind.Ecash,
            type = TransactionType.Incoming,
            fee = 7,
        )

        val fields = TransactionDisplay.detailFields(transaction)

        assertTrue(fields.any { it.label == "Fee" && it.value == "7 sat" })
        assertTrue(fields.none { it.label == "Fee" && it.value == "3 sat" })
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
        assertEquals("Expired", TransactionDisplay.statusText(expired))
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
        assertEquals("Pending", TransactionDisplay.statusText(inMempool))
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
        val fields = TransactionDisplay.detailFields(received)
        assertTrue(fields.any { it.label == "Address" && it.copyValue == "bc1qreceived" })
        assertTrue(fields.any { it.label == "Transaction ID" && it.copyValue == "txid" })
    }

    @Test
    fun onchainPreimageIsShownAsTransactionId() {
        val transaction = transaction(
            kind = TransactionKind.Onchain,
            type = TransactionType.Outgoing,
            invoice = "bc1qaddress",
            preimage = "txid",
        )

        val fields = TransactionDisplay.detailFields(transaction)

        assertEquals("Bitcoin sent", TransactionDisplay.title(transaction))
        // A mint withdrawal reads like a wallet send (onchain-wallet.md §8).
        assertTrue(fields.any { it.label == "To" && it.value == "bc1qaddress" })
        assertTrue(fields.any { it.label == "Transaction ID" && it.value == "txid" })
    }

    @Test
    fun bitcoinSendReceiptsShareRowsWhicheverRailPaid() {
        val mintSend = transaction(
            kind = TransactionKind.Onchain,
            type = TransactionType.Outgoing,
            invoice = "bc1qaddress",
            preimage = "txid",
        ).copy(fee = 300, mintUrl = "https://mint.example")
        val walletSend = mintSend.copy(
            onchainRail = com.cashu.me.model.OnchainRailDetails(txid = "txid", network = "bitcoin", confirmations = 0, feeRateSatPerVb = 2.0),
        )
        // The source shows only in From (onchain-wallet.md §2); no "Private" row.
        val shared = listOf("Amount", "To", "Network fee", "Total", "From", "Status", "Date")
        val mintLabels = TransactionDisplay.detailFields(mintSend, showsPrivacy = true).map { it.label }
        val walletLabels = TransactionDisplay.detailFields(walletSend, showsPrivacy = true).map { it.label }
        assertEquals(shared + "Transaction ID", mintLabels)
        assertEquals(shared + listOf("Fee rate", "Transaction ID"), walletLabels)
        assertEquals(
            "Spending · mint.example",
            TransactionDisplay.detailFields(mintSend, showsPrivacy = true).single { it.label == "From" }.value,
        )
        assertEquals("Savings", TransactionDisplay.detailFields(walletSend).single { it.label == "From" }.value)
        // A Cashu-only wallet has one source: its receipt names the mint.
        assertEquals("mint.example", TransactionDisplay.detailFields(mintSend).single { it.label == "From" }.value)
        assertEquals(TransactionDisplay.title(mintSend), TransactionDisplay.title(walletSend))
    }

    @Test
    fun bitcoinReceiveReceiptsShareRowsWhicheverSourceGotIt() {
        val deposit = transaction(
            kind = TransactionKind.Onchain,
            type = TransactionType.Incoming,
            invoice = "bc1qreceived",
            preimage = "txid",
        ).copy(status = TransactionStatus.Completed, mintUrl = "https://mint.example")
        val own = deposit.copy(
            mintUrl = null,
            onchainRail = com.cashu.me.model.OnchainRailDetails(
                txid = "txid", network = "bitcoin", confirmations = 3, blockHeight = 840_000,
            ),
        )
        // Same rows, same order as iOS (onchain-wallet.md §8); the amount is the hero.
        val shared = listOf("Address", "To", "Status", "Date")
        assertEquals(
            shared + "Transaction ID",
            TransactionDisplay.detailFields(deposit, showsPrivacy = true).map { it.label },
        )
        assertEquals(
            shared + listOf("Block height", "Transaction ID"),
            TransactionDisplay.detailFields(own, showsPrivacy = true).map { it.label },
        )
        assertEquals(
            "Spending · mint.example",
            TransactionDisplay.detailFields(deposit, showsPrivacy = true).single { it.label == "To" }.value,
        )
        assertEquals("Savings", TransactionDisplay.detailFields(own).single { it.label == "To" }.value)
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
    fun memoAppearsInHistoryDetailsOnlyWhenPresent() {
        val withMemo = transaction(
            kind = TransactionKind.Ecash,
            type = TransactionType.Incoming,
            memo = "Coffee from Alice",
        )
        val withoutMemo = withMemo.copy(memo = null)

        assertTrue(
            TransactionDisplay.detailFields(withMemo)
                .any { it.label == "Memo" && it.value == "Coffee from Alice" },
        )
        assertTrue(TransactionDisplay.detailFields(withoutMemo).none { it.label == "Memo" })
    }

    /**
     * A transfer's detail names its two mints and nothing about the Lightning
     * payment that carried it: no Mint row, no payment proof, no description.
     */
    @Test
    fun transferDetailNamesBothMintsAndHidesThePaymentPlumbing() {
        val transfer = transaction(
            kind = TransactionKind.Lightning,
            type = TransactionType.Outgoing,
            preimage = "0123456789abcdef0123456789abcdef",
            fee = 2,
        ).copy(
            transfer = MintTransferLeg(
                recordId = "transfer",
                sourceMintUrl = "https://source.example",
                destinationMintUrl = "https://destination.example",
                destinationQuoteId = "mint-quote",
            ),
        )

        val fields = TransactionDisplay.detailFields(transfer) { url ->
            if (url == "https://source.example") "Source" else "Destination"
        }

        assertEquals(listOf("Status", "Date", "Fee", "From", "To"), fields.map { it.label })
        assertEquals("Completed", fields.first().value)
        assertEquals(listOf("Source", "Destination"), fields.takeLast(2).map { it.value })
        assertTrue(fields.none { it.copyValue != null })
        assertEquals(
            listOf("Status", "Date", "From", "To"),
            TransactionDisplay.detailFields(transfer.copy(fee = 0)).map { it.label },
        )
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

    /** While a transfer is in flight its Status says which leg is outstanding. */
    @Test
    fun transferStatusNamesTheOutstandingLeg() {
        val transfer = transaction(kind = TransactionKind.Lightning, type = TransactionType.Outgoing).copy(
            transfer = MintTransferLeg("transfer", "https://source.example", "https://destination.example", "mint-quote"),
        )

        assertEquals("Completed", TransactionDisplay.statusText(transfer))
        assertEquals(
            "Arriving at Destination",
            TransactionDisplay.statusText(
                transfer.copy(status = TransactionStatus.Pending, statusNote = "Arriving at Destination"),
            ),
        )
        assertEquals("Pending", TransactionDisplay.statusText(transfer.copy(status = TransactionStatus.Pending)))
        assertEquals("Failed", TransactionDisplay.statusText(transfer.copy(status = TransactionStatus.Failed)))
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
