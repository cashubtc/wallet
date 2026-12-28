package com.cashu.me.ui.receive

import com.cashu.me.Core.Wallet.ReceiveFeeFailure
import com.cashu.me.Core.Wallet.WalletMessage
import com.cashu.me.Models.TokenInfo
import com.cashu.me.ui.components.DetailFee
import com.cashu.me.ui.components.PaymentStatusFacts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** What receiving a token says about its fee, before the claim and after it. */
class TokenReviewFactsTest {
    private fun review(fee: Long?, failure: ReceiveFeeFailure? = null) = TokenReview(
        token = "cashuBfixture",
        info = TokenInfo(amount = 5_001, mint = "https://mint.example", unit = "sat", memo = null, proofCount = 3),
        fee = fee,
        p2pkLock = P2PKLockState.Unlocked,
        feeFailure = failure,
    )

    private fun format(amount: Long) = "₿$amount"

    @Test
    fun theLineOverReceiveSaysWhatTheMintTakesAndFromHowMuch() {
        assertEquals("₿5001 minus a ₿1 fee", receiveCost(review(fee = 1), ::format))
    }

    @Test
    fun aFeeNotYetKnownIsSaidAndOnlyAKnownZeroIsNot() {
        assertEquals("Checking the fee…", receiveCost(null, ::format))
        assertNull(receiveCost(review(fee = 0), ::format))
        // The warning in the amount's place says it couldn't be fetched.
        assertNull(receiveCost(review(fee = null, failure = ReceiveFeeFailure.entries.first()), ::format))
    }

    private fun claimFacts(status: TokenClaimStatus, review: TokenReview? = null): PaymentStatusFacts =
        tokenClaimFacts(status, review, format = { amount, unit -> "$amount $unit" }, mintName = { "Demo mint" })

    @Test
    fun whileItClaimsTheAmountIsWhatTheReviewSaidWillArrive() {
        assertEquals(
            PaymentStatusFacts(amount = "5000 sat", to = "Demo mint", fee = DetailFee.Amount("1 sat", isNetwork = false)),
            claimFacts(TokenClaimStatus.Claiming, review(fee = 1)),
        )
        assertEquals(PaymentStatusFacts.None, claimFacts(TokenClaimStatus.Claiming))
    }

    @Test
    fun onceClaimedItIsWhatTheMintCreditedAndTook() {
        assertEquals(
            listOf("To Demo mint, 7 sat fee"),
            claimFacts(TokenClaimStatus.Claimed(amount = 4_994, fee = 7, unit = "sat", mint = "https://mint.example"))
                .lines(amountIsShown = true, failed = false),
        )
        assertEquals(
            listOf("To Demo mint"),
            claimFacts(TokenClaimStatus.Claimed(amount = 5_001, fee = 0, unit = "sat", mint = "https://mint.example"))
                .lines(amountIsShown = true, failed = false),
        )
    }

    @Test
    fun aClaimThatFailedSaysWhatDidNotArriveAndNoFee() {
        val failed = TokenClaimStatus.Failed(
            message = WalletMessage("Mint unavailable."),
            amount = 5_000, fee = 1, unit = "sat", mint = "https://mint.example",
        )
        assertEquals(
            listOf("5000 sat to Demo mint"),
            claimFacts(failed).lines(amountIsShown = false, failed = true),
        )
    }
}
