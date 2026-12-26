package com.cashu.me.ui.components

import com.cashu.me.Core.CashuPaymentRequestRoute
import com.cashu.me.Core.DateDisplay
import com.cashu.me.Core.IcuDatePatternsRule
import com.cashu.me.Core.OnchainDepositStatus
import com.cashu.me.Models.MeltPaymentSummary
import com.cashu.me.Models.MintInfo
import com.cashu.me.Models.MintTransferLeg
import com.cashu.me.Models.PaymentMethodKind.Bolt11
import com.cashu.me.Models.PaymentMethodKind.Bolt12
import com.cashu.me.Models.PaymentMethodKind.Onchain
import com.cashu.me.Models.TransactionKind
import com.cashu.me.Models.TransactionStatus
import com.cashu.me.Models.TransactionType
import com.cashu.me.Models.WalletTransaction
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** The sentences payment screens say their facts in (iOS `DetailWordsTests`). */
class DetailWordsTest {
    @get:Rule
    val icu = IcuDatePatternsRule()

    // Who, from where, at what cost

    @Test
    fun `a payment says who got it and which mint paid, a line each`() {
        assertEquals(
            listOf("To Mia", "From Demo mint, ₿2 network fee"),
            DetailWords.parties(to = "Mia", from = "Demo mint", fee = DetailFee.Amount("₿2", isNetwork = true)),
        )
        assertEquals(listOf("To Demo mint"), DetailWords.parties(to = "Demo mint"))
        assertEquals(listOf("From Demo mint"), DetailWords.parties(from = "Demo mint"))
        assertEquals(emptyList<String>(), DetailWords.parties())
    }

    @Test
    fun `an amount that is not shown large leads the first line`() {
        assertEquals(
            listOf("₿2,100 to Mia", "From Demo mint"),
            DetailWords.parties(amount = "₿2,100", to = "Mia", from = "Demo mint"),
        )
        assertEquals(listOf("₿2,100 from Demo mint"), DetailWords.parties(amount = "₿2,100", from = "Demo mint"))
        assertEquals(listOf("₿2,100"), DetailWords.parties(amount = "₿2,100"))
    }

    @Test
    fun `a fee with nobody to name stands as its own sentence`() {
        assertEquals(listOf("₿1 fee"), DetailWords.parties(fee = DetailFee.Amount("₿1", isNetwork = false)))
        assertEquals(listOf("Fee unavailable"), DetailWords.parties(fee = DetailFee.Unavailable))
    }

    @Test
    fun `a name keeps its own case`() {
        assertEquals(listOf("To mint.example.com"), DetailWords.parties(to = "mint.example.com"))
        assertEquals(
            "mint.example.com holds too little, so it's topped up first.",
            DetailWords.requestMint(topUp(), target = "mint.example.com")?.text,
        )
    }

    // What it will cost

    @Test
    fun `the cost says the fee, then the total`() {
        assertEquals(
            "₿2 network fee, ₿2,102 in total",
            DetailWords.cost(DetailFee.Amount("₿2", isNetwork = true), total = "₿2,102"),
        )
        assertEquals(
            "Up to ₿5 network fee, ₿26 in total",
            DetailWords.cost(DetailFee.UpTo("₿5"), total = "₿26"),
        )
    }

    @Test
    fun `a total without the mint's fees says so`() {
        assertEquals(
            "Up to ₿5 network fee\n₿26 in total, plus mint fees",
            DetailWords.cost(DetailFee.UpTo("₿5"), total = "₿26", plusMintFees = true),
        )
    }

    @Test
    fun `a payment that costs nothing more says nothing`() {
        assertNull(DetailWords.cost(null))
        assertNull(DetailWords.cost(null, total = "₿2,100"))
    }

    @Test
    fun `a fee that is not known is said and never totalled`() {
        assertEquals("Checking the fee…", DetailWords.cost(DetailFee.Checking, total = "₿2,100"))
        assertEquals("Plus a network fee", DetailWords.cost(DetailFee.ToFollow, total = "₿2,100"))
        assertEquals("Fee unavailable", DetailWords.cost(DetailFee.Unavailable, total = "₿2,100"))
    }

    @Test
    fun `an unknown fee never reads as no fee`() {
        for (fee in listOf(DetailFee.Checking, DetailFee.ToFollow, DetailFee.Unavailable, DetailFee.UpTo("₿0"))) {
            val words = DetailWords.parties(from = "Demo mint", fee = fee).joinToString()
            assertTrue(words, words.contains("fee"))
            for (banned in listOf("Free", "free", "No fee", "no fee")) assertFalse(words, words.contains(banned))
        }
    }

    @Test
    fun `receiving says why less arrives`() {
        assertEquals("₿5,001 minus a ₿1 fee", DetailWords.deducted(fee = "₿1", gross = "₿5,001"))
    }

    @Test
    fun `a quote's reserve is a bound, and its total leaves the mint's fees out`() {
        val quote = MeltPaymentSummary(amount = 21, fee = 5, isUpperBound = true, excludesMintFees = true)
        assertEquals(DetailFee.UpTo("₿5"), quote.detailFee(::sats))
        assertEquals("Up to ₿5 network fee\n₿26 in total, plus mint fees", quote.cost(::sats))
        // A bound of zero is an estimate, not a promise, so it is still said.
        assertEquals(DetailFee.UpTo("₿0"), quote.copy(fee = 0).detailFee(::sats))
    }

    @Test
    fun `a settled fee is said unless it was zero, and an unknown one is never zero`() {
        val paid = MeltPaymentSummary(amount = 21, fee = 2, isUpperBound = false)
        assertEquals("₿2 network fee, ₿23 in total", paid.cost(::sats))
        assertNull(paid.copy(fee = 0).detailFee(::sats))
        assertNull(paid.copy(fee = 0).cost(::sats))
        assertEquals(DetailFee.Unavailable, paid.copy(fee = null).detailFee(::sats))
        assertEquals("Fee unavailable", paid.copy(fee = null).cost(::sats))
    }

    // Paying a Cashu Request

    private val held = MintInfo(url = "https://demo.example", name = "Demo mint", balance = 100)

    private fun topUp(target: String? = "https://demo.example", addsNewMint: Boolean = false, accepted: Int = 1) =
        CashuPaymentRequestRoute.AcquireThenPay(
            mintUrls = List(accepted) { "https://mint$it.example" },
            targetMintUrl = target,
            amountSats = 21,
            addsNewMint = addsNewMint,
        )

    @Test
    fun `a held mint that can pay needs no words`() {
        assertNull(DetailWords.requestMint(CashuPaymentRequestRoute.PayWithEcash(held, 21), target = null))
        assertNull(DetailWords.requestMint(null, target = null))
    }

    @Test
    fun `a request that needs its mint funded says what happens first`() {
        assertEquals(
            DetailWords.RequestMint("Demo mint holds too little, so it's topped up first."),
            DetailWords.requestMint(topUp(), target = "Demo mint"),
        )
        assertEquals(
            DetailWords.RequestMint("new.example is added to your wallet and topped up first."),
            DetailWords.requestMint(topUp(addsNewMint = true), target = "new.example"),
        )
        // It can be paid, so nothing is wrong.
        assertEquals(
            DetailWords.RequestMint("Paid over Lightning", isCaution = false),
            DetailWords.requestMint(CashuPaymentRequestRoute.PayBolt11Fallback("lnbc1"), target = null),
        )
    }

    @Test
    fun `several accepted mints ask for a choice`() {
        assertEquals(
            DetailWords.RequestMint("This request accepts 2 mints. Choose one to add."),
            DetailWords.requestMint(topUp(target = null, addsNewMint = true, accepted = 2), target = null),
        )
    }

    @Test
    fun `a request no held mint can pay is a caution`() {
        assertEquals(
            DetailWords.RequestMint("Add a mint to pay.", isCaution = true),
            DetailWords.requestMint(topUp(target = null, addsNewMint = true, accepted = 0), target = null),
        )
    }

    @Test
    fun `the status screen says what was done`() {
        assertEquals("Paid over Lightning", DetailWords.routeTaken(CashuPaymentRequestRoute.PayBolt11Fallback("lnbc1")))
        assertEquals("Added to your wallet first", DetailWords.routeTaken(topUp(addsNewMint = true)))
        assertEquals("Topped up first", DetailWords.routeTaken(topUp()))
        assertNull(DetailWords.routeTaken(CashuPaymentRequestRoute.PayWithEcash(held, 21)))
    }

    // A mint

    @Test
    fun `a mint says how money gets in and out`() {
        assertEquals(
            "Online. Pays and receives over Lightning.",
            DetailWords.mint("Online.", receives = listOf(Bolt11), pays = listOf(Bolt11, Bolt12)),
        )
        assertEquals(
            "Online. Pays and receives over Lightning and Bitcoin.",
            DetailWords.mint("Online.", receives = listOf(Bolt11, Onchain), pays = listOf(Bolt11, Onchain)),
        )
        assertEquals(
            "Online. Receives over Lightning and Bitcoin. Pays over Lightning.",
            DetailWords.mint("Online.", receives = listOf(Bolt11, Onchain), pays = listOf(Bolt11)),
        )
        assertEquals("Checking…", DetailWords.mint("Checking…", receives = emptyList(), pays = emptyList()))
        assertEquals(
            "Online. Receives over Lightning.",
            DetailWords.mint("Online.", receives = listOf(Bolt11), pays = emptyList()),
        )
    }

    // What happened, and when

    private fun receipt(
        type: TransactionType,
        kind: TransactionKind,
        status: TransactionStatus,
        change: WalletTransaction.() -> WalletTransaction = { this },
    ): String = DetailWords.receipt(
        WalletTransaction(id = "tx", amount = 21, type = type, kind = kind, dateEpochMillis = 0, status = status).change(),
        date = "Dec 25 at 6:04 PM",
    )

    @Test
    fun `a receipt says what happened, and when`() {
        val outgoing = TransactionType.Outgoing
        val incoming = TransactionType.Incoming
        val done = TransactionStatus.Completed
        assertEquals("Paid Dec 25 at 6:04 PM", receipt(outgoing, TransactionKind.Lightning, done))
        assertEquals("Paid Dec 25 at 6:04 PM", receipt(incoming, TransactionKind.Lightning, done))
        assertEquals("Claimed Dec 25 at 6:04 PM", receipt(incoming, TransactionKind.Ecash, done))
        assertEquals("Confirmed Dec 25 at 6:04 PM", receipt(incoming, TransactionKind.Onchain, done))
        assertEquals("Failed Dec 25 at 6:04 PM", receipt(outgoing, TransactionKind.Lightning, TransactionStatus.Failed))
        assertEquals(
            "Pending since Dec 25 at 6:04 PM",
            receipt(outgoing, TransactionKind.Lightning, TransactionStatus.Pending),
        )
        assertEquals(
            "Created Dec 25 at 6:04 PM, expired",
            receipt(incoming, TransactionKind.Lightning, TransactionStatus.Expired),
        )
    }

    /** The row's date is when the payment was made, so a state it reached later must not claim that date. */
    @Test
    fun `a later state follows the date instead of claiming it`() {
        val outgoing = TransactionType.Outgoing
        val done = TransactionStatus.Completed
        assertEquals("Sent Dec 25 at 6:04 PM, claimed", receipt(outgoing, TransactionKind.Ecash, done))
        assertEquals("Sent Dec 25 at 6:04 PM, confirmed", receipt(outgoing, TransactionKind.Onchain, done))
        // CDK closes a reclaimed send as failed; the ecash is back in the wallet.
        assertEquals(
            "Sent Dec 25 at 6:04 PM, reclaimed",
            receipt(outgoing, TransactionKind.Ecash, TransactionStatus.Failed),
        )
    }

    @Test
    fun `a transfer says which leg is outstanding`() {
        val leg = MintTransferLeg("r", "https://a.example", "https://b.example", "q")
        assertEquals(
            "Completed Dec 25 at 6:04 PM",
            receipt(TransactionType.Outgoing, TransactionKind.Lightning, TransactionStatus.Completed) { copy(transfer = leg) },
        )
        assertEquals(
            "Arriving at Harbor Mint since Dec 25 at 6:04 PM",
            receipt(TransactionType.Outgoing, TransactionKind.Lightning, TransactionStatus.Pending) {
                copy(transfer = leg, statusNote = "Arriving at Harbor Mint")
            },
        )
        assertEquals(
            "Pending since Dec 25 at 6:04 PM",
            receipt(TransactionType.Outgoing, TransactionKind.Lightning, TransactionStatus.Pending) { copy(transfer = leg) },
        )
    }

    @Test
    fun `an address says what it waits for until a deposit is seen`() {
        assertEquals(
            "Waiting for deposit since Dec 25 at 6:04 PM",
            receipt(TransactionType.Incoming, TransactionKind.Onchain, TransactionStatus.Pending) {
                copy(
                    quoteId = "q",
                    isUnfundedAddress = true,
                    statusNote = "Waiting for deposit",
                    onchainDeposit = OnchainDepositStatus.Waiting,
                )
            },
        )
        // Its stage is said under the amount already.
        assertEquals(
            "Dec 25 at 6:04 PM",
            receipt(TransactionType.Incoming, TransactionKind.Onchain, TransactionStatus.Pending) {
                copy(quoteId = "q", statusNote = "Pending", onchainDeposit = OnchainDepositStatus.InMempool(21))
            },
        )
    }

    @Test
    fun `a date carries its year only when it is not this one`() {
        fun millis(year: Int, month: Int, day: Int) =
            LocalDateTime.of(year, month, day, 18, 4).toInstant(ZoneOffset.UTC).toEpochMilli()
        val display = DateDisplay(locale = Locale.US, uses24HourClock = false, zone = ZoneOffset.UTC)
        val now = millis(2026, 12, 26)
        val thisYear = DetailWords.date(millis(2026, 3, 4), now, display)
        val lastYear = DetailWords.date(millis(2025, 3, 4), now, display)
        assertTrue(thisYear, thisYear.startsWith("Mar 4 at 6:04"))
        assertFalse(thisYear, thisYear.contains("2026"))
        assertTrue(lastYear, lastYear.contains("2025"))
    }

    // Out loud

    @Test
    fun `amounts in a line are spoken as words`() {
        assertEquals("From Demo mint, 2 sats network fee", DetailWords.spoken("From Demo mint, ₿2 network fee"))
        assertEquals(
            "1,234,567 sats network fee, 124,691,356 sats in total",
            DetailWords.spoken("₿1,234,567 network fee, ₿124,691,356 in total"),
        )
        assertEquals("5,001 sats minus a 1 sat fee", DetailWords.spoken("₿5,001 minus a ₿1 fee"))
        assertEquals("Runs nutshell 0.16.5.", DetailWords.spoken("Runs nutshell 0.16.5."))
    }

    @Test
    fun `two lines are spoken as one sentence`() {
        assertEquals(
            "Up to 5 sats network fee, 26 sats in total, plus mint fees",
            DetailWords.spoken("Up to ₿5 network fee\n₿26 in total, plus mint fees"),
        )
    }

    // The status screen

    @Test
    fun `the status screen says the amount only where it is not shown large`() {
        val facts = PaymentStatusFacts(
            amount = "₿2,100", to = "Mia", from = "Demo mint", fee = DetailFee.Amount("₿2", isNetwork = true),
        )
        assertEquals(
            listOf("To Mia", "From Demo mint, ₿2 network fee"),
            facts.lines(amountIsShown = true, failed = false),
        )
        assertEquals(
            listOf("₿2,100 to Mia", "From Demo mint, ₿2 network fee"),
            facts.lines(amountIsShown = false, failed = false),
        )
    }

    @Test
    fun `a payment that failed cost nothing`() {
        val facts = PaymentStatusFacts(
            amount = "₿2,100", to = "Mia", from = "Demo mint", fee = DetailFee.UpTo("₿2"),
            notes = listOf("Paid over Lightning"),
        )
        assertEquals(
            listOf("₿2,100 to Mia", "From Demo mint", "Paid over Lightning"),
            facts.lines(amountIsShown = false, failed = true),
        )
        assertEquals(emptyList<String>(), PaymentStatusFacts.None.lines(amountIsShown = true, failed = false))
    }

    @Test
    fun `the title's slot holds the amount unless there are words to read there`() {
        assertTrue(statusSlotShowsAmount(PaymentStatusPhase.Processing))
        assertTrue(statusSlotShowsAmount(PaymentStatusPhase.Success))
        assertFalse(statusSlotShowsAmount(PaymentStatusPhase.Processing, detail = "Adding mint…"))
        assertFalse(statusSlotShowsAmount(PaymentStatusPhase.Success, settlementPending = true))
        assertFalse(statusSlotShowsAmount(PaymentStatusPhase.Failure))
    }

    private fun sats(amount: Long) = "₿$amount"
}
