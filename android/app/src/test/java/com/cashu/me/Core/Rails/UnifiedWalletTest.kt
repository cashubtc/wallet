package com.cashu.me.Core.Rails

import com.cashu.me.Core.Rails.Cashu.cashuRailBalance
import com.cashu.me.Core.Rails.Onchain.OnchainBalance
import com.cashu.me.Core.Rails.Onchain.OnchainDirection
import com.cashu.me.Core.Rails.Onchain.OnchainNetwork
import com.cashu.me.Core.Rails.Onchain.OnchainRailActivation
import com.cashu.me.Core.Rails.Onchain.OnchainRailState
import com.cashu.me.Core.Rails.Onchain.OnchainTransaction
import com.cashu.me.Core.Rails.Onchain.railActivity
import com.cashu.me.Core.Rails.Onchain.railBalance
import com.cashu.me.Core.IcuDatePatternsRule
import com.cashu.me.Core.TransactionDisplay
import com.cashu.me.Core.WalletState
import com.cashu.me.Models.TransactionKind
import com.cashu.me.Models.TransactionStatus
import com.cashu.me.Models.TransactionType
import com.cashu.me.Models.WalletTransaction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class UnifiedWalletTest {
    @get:Rule
    val icu = IcuDatePatternsRule()

    private val now = 1_800_000_000_000L
    private val available = OnchainRailActivation.Decision(
        reason = OnchainRailActivation.Reason.OnchainMint,
        network = OnchainNetwork.Signet,
        server = OnchainNetwork.Signet.defaultServer,
    )

    private fun tx(
        txid: String,
        direction: OnchainDirection,
        amount: Long,
        height: Int? = null,
        seconds: Long = now / 1000,
        fee: Long? = null,
    ) = OnchainTransaction(
        txid = txid,
        direction = direction,
        amountSat = amount,
        feeSat = fee,
        feeRateSatPerVb = fee?.let { 2.0 },
        confirmationHeight = height,
        confirmationTimeEpochSeconds = height?.let { seconds },
        lastSeenEpochSeconds = if (height == null) seconds else null,
        counterpartyAddress = "tb1qw508d6qejxtdg4y5r3zarvary0c5xw7kxpjzsx",
        signalsReplaceable = true,
    )

    private fun ecash(id: String, millis: Long, amount: Long = 10) = WalletTransaction(
        id = id,
        amount = amount,
        type = TransactionType.Incoming,
        kind = TransactionKind.Ecash,
        dateEpochMillis = millis,
        status = TransactionStatus.Completed,
    )

    @Test
    fun `home balance adds confirmed and own unconfirmed change, not incoming unconfirmed`() {
        val wallet = WalletState(balance = 1_000, balancesByUnit = mapOf("sat" to 1_000, "usd" to 5))
        val onchain = OnchainRailState(
            decision = available,
            balance = OnchainBalance(confirmedSat = 50_000, trustedPendingSat = 2_000, untrustedPendingSat = 7_000),
        )
        val merged = UnifiedWallet.merge(wallet, onchain, now)
        assertEquals(53_000L, merged.balance)
        assertEquals(53_000L, merged.balancesByUnit["sat"])
        assertEquals(5L, merged.balancesByUnit["usd"])
        assertEquals(7_000L, onchain.railBalance().pendingIncomingSat)
    }

    @Test
    fun `an unavailable rail leaves the ecash wallet untouched`() {
        val wallet = WalletState(balance = 1_000, transactions = listOf(ecash("a", now)))
        val idle = OnchainRailState(balance = OnchainBalance(confirmedSat = 9))
        assertSame(wallet, UnifiedWallet.merge(wallet, idle, now))
    }

    @Test
    fun `history merges newest first and keeps ecash order on ties`() {
        val wallet = WalletState(
            transactions = listOf(ecash("e3", now), ecash("e2", now - 2_000), ecash("e1", now - 10_000)),
        )
        val onchain = OnchainRailState(
            decision = available,
            tipHeight = 100,
            transactions = listOf(
                tx("bb", OnchainDirection.Outgoing, 500, height = null, seconds = (now - 1_000) / 1000, fee = 141),
                tx("aa", OnchainDirection.Incoming, 9_000, height = 99, seconds = (now - 5_000) / 1000),
            ),
        )
        val merged = UnifiedWallet.merge(wallet, onchain, now).transactions
        assertEquals(listOf("e3", "onchain:bb", "e2", "onchain:aa", "e1"), merged.map { it.id })
    }

    @Test
    fun `on-chain rows read as the rail's own payments`() {
        val onchain = OnchainRailState(
            decision = available,
            tipHeight = 100,
            transactions = listOf(
                tx("in1", OnchainDirection.Incoming, 9_000, height = 99),
                tx("out1", OnchainDirection.Outgoing, 500, fee = 141),
                tx("old", OnchainDirection.Incoming, 1_000, height = 10),
            ),
        )
        val rows = UnifiedWallet.merge(WalletState(), onchain, now).transactions.associateBy { it.id }
        val incoming = rows.getValue("onchain:in1")
        val outgoing = rows.getValue("onchain:out1")
        val settled = rows.getValue("onchain:old")

        assertEquals("Bitcoin received", TransactionDisplay.title(incoming))
        assertEquals("Bitcoin sent", TransactionDisplay.title(outgoing))
        assertFalse(incoming.isPrivate)
        // One word while unconfirmed, then the date; the count is in the receipt.
        assertEquals("Today", TransactionDisplay.rowSubtitle(incoming, "Today"))
        assertEquals(2, incoming.onchainRail!!.confirmations)
        assertEquals(TransactionStatus.Completed, incoming.status)
        assertEquals("Pending", TransactionDisplay.rowSubtitle(outgoing, "Today"))
        assertEquals(TransactionStatus.Pending, outgoing.status)
        assertEquals("Today", TransactionDisplay.rowSubtitle(settled, "Today"))
        // Never treated as a mint deposit or a live request.
        assertFalse(incoming.isPendingOnchainDeposit)
        assertNull(incoming.mintQuoteIdForStatusRefresh)
        assertFalse(TransactionDisplay.showsQr(outgoing))
        assertTrue(outgoing.onchainRail!!.canSpeedUp)
        assertEquals("https://mutinynet.com/tx/out1", outgoing.onchainRail!!.explorerUrl)
    }

    @Test
    fun `the on-chain detail names Savings, fee, fee rate and confirmations`() {
        val onchain = OnchainRailState(
            decision = available,
            tipHeight = 100_020,
            transactions = listOf(tx("out1", OnchainDirection.Outgoing, 500, height = 100_000, fee = 141)),
        )
        val row = UnifiedWallet.merge(WalletState(), onchain, now).transactions.single()
        val fields = TransactionDisplay.detailFields(row).associate { it.label to it.value }
        assertFalse(fields.containsKey("Private"))
        assertEquals("Confirmed, 21 confirmations", fields["Status"])
        assertEquals("2 sat/vB", fields["Fee rate"])
        assertEquals("100,000", fields["Block height"])
        assertTrue(fields.containsKey("To"))
        assertTrue(fields.containsKey("Network fee"))
        assertEquals("Savings", fields["From"])
        assertEquals("out1", TransactionDisplay.detailFields(row).single { it.label == "Transaction ID" }.copyValue)
        val symbolFields = TransactionDisplay.detailFields(row, useBitcoinSymbol = true).associate { it.label to it.value }
        assertEquals("₿500", symbolFields["Amount"])
        assertEquals("₿141", symbolFields["Network fee"])
        assertEquals("Pending, 0 of 3 confirmations", TransactionDisplay.onchainStatusText(0))
        assertEquals("Confirmed, 2 of 3 confirmations", TransactionDisplay.onchainStatusText(2))
    }

    @Test
    fun `ecash receipts never gain a Private row`() {
        val row = ecash("e1", now)
        assertFalse(TransactionDisplay.detailFields(row).any { it.label == "Private" })
        assertFalse(TransactionDisplay.detailFields(row, showsPrivacy = true).any { it.label == "Private" })
    }

    @Test
    fun `a payment received to Savings is To Savings, at the wallet's own address`() {
        val onchain = OnchainRailState(
            decision = available,
            tipHeight = 120,
            transactions = listOf(tx("in1", OnchainDirection.Incoming, 500, height = 100)),
        )
        val row = UnifiedWallet.merge(WalletState(), onchain, now).transactions.single()
        val fields = TransactionDisplay.detailFields(row)
        assertEquals("Savings", fields.single { it.label == "To" }.value)
        assertFalse(fields.any { it.label == "Private" })
    }

    @Test
    fun `fee rates and confirmations read plainly`() {
        assertEquals("1.5 sat/vB", TransactionDisplay.formatFeeRate(1.5))
        assertEquals("12 sat/vB", TransactionDisplay.formatFeeRate(12.0))
        assertEquals("Unconfirmed", TransactionDisplay.onchainConfirmationsText(0))
        assertEquals("1 confirmation", TransactionDisplay.onchainConfirmationsText(1))
    }

    @Test
    fun `rail activity and the aggregated balance add the rails up`() {
        val onchain = OnchainRailState(
            decision = available,
            tipHeight = 100,
            balance = OnchainBalance(confirmedSat = 10_000),
            transactions = listOf(tx("aa", OnchainDirection.Incoming, 10_000, height = 100)),
        )
        val activity = onchain.railActivity(now)
        assertEquals(PaymentRailID.Onchain, activity.single().railId)
        assertEquals(1, activity.single().confirmations)
        val cashu = cashuRailBalance(WalletState(balance = 2_500))
        assertEquals(12_500L, (cashu + onchain.railBalance()).spendableSat)
        assertEquals(
            listOf("onchain:aa", "x"),
            UnifiedWallet.mergeActivity(
                listOf(
                    listOf(RailActivity("x", PaymentRailID.Cashu, RailActivityDirection.Incoming, 1, 0, now - 1_000_000, RailActivityStatus.Completed)),
                    activity,
                ),
            ).map { it.id },
        )
    }
}
