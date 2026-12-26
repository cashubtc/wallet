package com.cashu.me.ui.components

import com.cashu.me.Core.CashuPaymentRequestRoute
import com.cashu.me.Core.DateDisplay
import com.cashu.me.Models.MeltPaymentSummary
import com.cashu.me.Models.PaymentMethodKind
import com.cashu.me.Models.TransactionKind
import com.cashu.me.Models.TransactionStatus
import com.cashu.me.Models.TransactionType
import com.cashu.me.Models.WalletTransaction
import java.time.Instant

/**
 * What a payment costs on top of its amount, as far as the wallet knows. A fee
 * known to be zero is null: nothing is said about it
 * (`docs/product/copy-guidance.md`, Zero-fee wording).
 */
sealed interface DetailFee {
    /** The fee inside a sentence: "₿2 network fee". */
    val words: String

    /** Still being worked out. Said out loud, so an unknown fee never reads as no fee. */
    data object Checking : DetailFee {
        override val words = "checking the fee…"
    }

    /**
     * What it costs, [fee] formatted with its unit. [isNetwork] when the money
     * travels over Lightning or Bitcoin; a mint's own charge is just a fee.
     */
    data class Amount(val fee: String, val isNetwork: Boolean) : DetailFee {
        override val words get() = if (isNetwork) "$fee network fee" else "$fee fee"
    }

    /** At most this much: the mint gives back what the network doesn't take. */
    data class UpTo(val fee: String) : DetailFee {
        override val words get() = "up to $fee network fee"
    }

    /** There will be a network fee, known only once the money has moved. */
    data object ToFollow : DetailFee {
        override val words = "plus a network fee"
    }

    data object Unavailable : DetailFee {
        override val words = "fee unavailable"
    }
}

/**
 * The short sentences payment screens say their facts in (DESIGN.md, The
 * Said-in-Words Rule). They live in one place so a review, the status screen
 * and the receipt word a fact the same way. iOS: `DetailWords`.
 */
object DetailWords {

    // Who, from where, at what cost

    /**
     * Who got the money and which mint it came from, a line each, with the fee
     * on the last one: "To Mia", then "From Demo mint, ₿2 network fee". Give
     * [amount] when the screen doesn't already show it large; it then leads
     * the first line: "₿2,100 to Mia".
     */
    fun parties(
        amount: String? = null,
        to: String? = null,
        from: String? = null,
        fee: DetailFee? = null,
    ): List<String> {
        val lines = mutableListOf<String>()
        if (to != null) lines += amount?.let { "$it to $to" } ?: "To $to"
        if (from != null) lines += if (amount != null && lines.isEmpty()) "$amount from $from" else "From $from"
        if (lines.isEmpty() && amount != null) lines += amount
        if (fee != null) {
            lines += lines.removeLastOrNull()?.let { "$it, ${fee.words}" } ?: sentence(fee.words)
        }
        return lines
    }

    /**
     * What pressing the button will cost: "₿2 network fee, ₿2,102 in total".
     * Null when it costs nothing more than the amount above. A total that
     * leaves out the mint's own fees says so, on a line of its own.
     */
    fun cost(fee: DetailFee?, total: String? = null, plusMintFees: Boolean = false): String? {
        val words = sentence((fee ?: return null).words)
        val saysTotal = total != null && (fee is DetailFee.Amount || fee is DetailFee.UpTo)
        return when {
            !saysTotal -> words
            plusMintFees -> "$words\n$total in total, plus mint fees"
            else -> "$words, $total in total"
        }
    }

    /**
     * Why less arrives than was sent, above the button that takes it in:
     * "₿5,001 minus a ₿1 fee".
     */
    fun deducted(fee: String, gross: String): String = "$gross minus a $fee fee"

    // Paying a Cashu Request

    /**
     * What a request's review says about the mint that pays it, when naming
     * that mint isn't enough. With [isCaution] nothing can be paid as it
     * stands, and the words take caution's ink.
     */
    data class RequestMint(val text: String, val isCaution: Boolean = false)

    /**
     * Null when a held mint can pay. [target] is the mint to add or top up, by
     * the name the pay button uses.
     */
    internal fun requestMint(route: CashuPaymentRequestRoute?, target: String?): RequestMint? = when (route) {
        is CashuPaymentRequestRoute.AcquireThenPay -> when {
            target != null -> RequestMint(
                if (route.addsNewMint) {
                    "$target is added to your wallet and topped up first."
                } else {
                    "$target holds too little, so it's topped up first."
                },
            )
            route.mintUrls.isEmpty() -> RequestMint("Add a mint to pay.", isCaution = true)
            else -> RequestMint("This request accepts ${route.mintUrls.size} mints. Choose one to add.")
        }
        is CashuPaymentRequestRoute.PayBolt11Fallback -> RequestMint(PAID_OVER_LIGHTNING)
        is CashuPaymentRequestRoute.PayWithEcash,
        is CashuPaymentRequestRoute.UnsupportedUnit,
        CashuPaymentRequestRoute.MissingAmount,
        null -> null
    }

    /**
     * The same on the status screen, after the line that names the mint. Null
     * when the payment took the ordinary way.
     */
    internal fun routeTaken(route: CashuPaymentRequestRoute?): String? = when (route) {
        is CashuPaymentRequestRoute.PayBolt11Fallback -> PAID_OVER_LIGHTNING
        is CashuPaymentRequestRoute.AcquireThenPay ->
            if (route.addsNewMint) "Added to your wallet first" else "Topped up first"
        is CashuPaymentRequestRoute.PayWithEcash,
        is CashuPaymentRequestRoute.UnsupportedUnit,
        CashuPaymentRequestRoute.MissingAmount,
        null -> null
    }

    private const val PAID_OVER_LIGHTNING = "Paid over Lightning"

    // A mint

    /**
     * Whether a mint answers, then how money gets in and out of it: "Online.
     * Pays and receives over Lightning."
     */
    fun mint(connection: String, receives: List<PaymentMethodKind>, pays: List<PaymentMethodKind>): String {
        val receivesOver = rails(receives)
        val paysOver = rails(pays)
        val sentences = mutableListOf(connection)
        if (receivesOver != null && receivesOver == paysOver) {
            sentences += "Pays and receives over $receivesOver."
        } else {
            if (receivesOver != null) sentences += "Receives over $receivesOver."
            if (paysOver != null) sentences += "Pays over $paysOver."
        }
        return sentences.joinToString(" ")
    }

    /** Both kinds of Lightning request are Lightning to the person paying. */
    private fun rails(methods: List<PaymentMethodKind>): String? = listOfNotNull(
        "Lightning".takeIf { methods.any { it != PaymentMethodKind.Onchain } },
        "Bitcoin".takeIf { PaymentMethodKind.Onchain in methods },
    ).joinToString(" and ").ifEmpty { null }

    // What somebody wrote

    /** A person's or a mint's own words, set apart from what the wallet says. */
    fun quoted(text: String): String = "“$text”"

    // What happened, and when

    /**
     * A receipt's first line. Its [date] is when the payment was made, so a
     * state reached later follows the date instead of claiming it: ecash sent
     * on Friday and claimed on Sunday reads "Sent Dec 25 at 6:04 PM, claimed".
     */
    fun receipt(transaction: WalletTransaction, date: String): String = when (transaction.status) {
        // A deposit that has been seen says its stage under its amount.
        TransactionStatus.Pending ->
            if (transaction.isPendingOnchainDeposit && transaction.onchainDeposit?.isSeen == true) {
                date
            } else {
                "${pendingState(transaction)} since $date"
            }
        TransactionStatus.Completed -> when {
            transaction.transfer != null -> "Completed $date"
            transaction.kind == TransactionKind.Lightning -> "Paid $date"
            transaction.type == TransactionType.Incoming ->
                if (transaction.kind == TransactionKind.Ecash) "Claimed $date" else "Confirmed $date"
            else -> if (transaction.kind == TransactionKind.Ecash) "Sent $date, claimed" else "Sent $date, confirmed"
        }
        TransactionStatus.Failed -> if (transaction.isReclaimedEcash) "Sent $date, reclaimed" else "Failed $date"
        TransactionStatus.Expired -> "Created $date, expired"
    }

    /**
     * A transfer says which leg is outstanding and an address what it waits
     * for, in the words of their History row.
     */
    private fun pendingState(transaction: WalletTransaction): String {
        val namesStage = transaction.transfer != null ||
            (transaction.kind == TransactionKind.Onchain && transaction.type == TransactionType.Incoming)
        return transaction.statusNote?.takeIf { namesStage } ?: "Pending"
    }

    /**
     * The day and time, with the year only when it isn't this one. Details has
     * the full date.
     */
    fun date(
        epochMillis: Long,
        nowMillis: Long = System.currentTimeMillis(),
        display: DateDisplay = DateDisplay(),
    ): String {
        fun yearOf(millis: Long) = Instant.ofEpochMilli(millis).atZone(display.zone).year
        return if (yearOf(epochMillis) == yearOf(nowMillis)) {
            "${display.monthDay(epochMillis)} at ${display.time(epochMillis)}"
        } else {
            display.dateAndTime(epochMillis)
        }
    }

    // Out loud

    /**
     * The words as TalkBack should say them. It reads a bare ₿ as nothing
     * useful, so "₿2 network fee" is spoken "2 sats network fee".
     */
    fun spoken(text: String): String = BitcoinAmount
        .replace(text) { match ->
            val amount = match.groupValues[1]
            "$amount ${if (amount == "1") "sat" else "sats"}"
        }
        .replace("\n", ", ")

    private val BitcoinAmount = Regex("""₿(\d+(?:[^\p{L}\d]\d+)*)""")

    private fun sentence(words: String): String = words.replaceFirstChar { it.uppercaseChar() }
}

// What the wallet knows, as a fee to say

/**
 * The fee in words, null once it is known that there was none. A quote's
 * reserve and a payment the mint is still settling are bounds, and a bound of
 * zero is still said.
 */
internal fun MeltPaymentSummary.detailFee(format: (Long) -> String): DetailFee? {
    val fee = fee ?: return DetailFee.Unavailable
    return when {
        isUpperBound -> DetailFee.UpTo(format(fee))
        fee == 0L -> null
        else -> DetailFee.Amount(format(fee), isNetwork = true)
    }
}

/**
 * The review's line above Pay. A quote's total leaves out what the mint
 * charges for the ecash it takes in, and says so.
 */
internal fun MeltPaymentSummary.cost(format: (Long) -> String): String? =
    DetailWords.cost(detailFee(format), total = total?.let(format), plusMintFees = excludesMintFees)
