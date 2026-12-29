package com.cashu.me.wallet

import com.cashu.me.model.PaymentMethodKind
import com.cashu.me.wallet.WalletAreaFixture.Companion.MintUrl
import com.cashu.me.wallet.WalletAreaFixture.Companion.OtherMintUrl
import com.cashu.me.wallet.WalletAreaFixture.Companion.withArea
import org.junit.Assert.assertEquals
import org.junit.Test

class CashuRequestPaymentCoordinatorTest {
    private val topUps = mutableListOf<Long>()

    @Test
    fun `a mint that holds enough pays without a top-up`() = withArea {
        val outcome = coordinator().acquireAndPayCashuPaymentRequest("creqA", 100, MintUrl)

        assertEquals(CashuRequestAcquireResult.Paid(null), outcome)
        assertEquals(emptyList<Long>(), topUps)
        assertEquals(400L, state.balance)
    }

    @Test
    fun `a top-up is measured against what the mint holds now`() = withArea {
        hold(OtherMintUrl, 100)
        // The list still says 100.
        gateway.setBalance(OtherMintUrl, 60)

        coordinator().acquireAndPayCashuPaymentRequest("creqA", 100, OtherMintUrl)

        assertEquals(listOf(40L), topUps)
        assertEquals(0L, gateway.totalBalance(OtherMintUrl))
        // The top-up and its fee.
        assertEquals(458L, gateway.totalBalance(MintUrl))
        assertEquals(458L, state.balance)
    }

    @Test
    fun `a mint whose fee cannot be read is topped up by the amount alone`() = withArea {
        coordinator(inputFeePpk = { error("offline") }).acquireAndPayCashuPaymentRequest("creqA", 100, OtherMintUrl)

        assertEquals(listOf(100L), topUps)
    }

    private fun WalletAreaFixture.coordinator(inputFeePpk: suspend (String) -> Long? = { 0 }) = CashuRequestPaymentCoordinator(
        lane = lane,
        ledger = ledger,
        operations = operations,
        ecash = gateway,
        melts = gateway,
        activeMintInputFeePpk = inputFeePpk,
        mints = mints,
        createTopUpQuote = { amount, mintUrl ->
            topUps += amount
            gateway.createMintQuote(amount, PaymentMethodKind.Bolt11, mintUrl)
        },
        issueMintQuote = { quoteId, _ ->
            if (gateway.checkMintQuote(quoteId).mintableAmount > 0) gateway.mintTokens(quoteId)
            gateway.checkMintQuote(quoteId)
        },
        melt = MeltCoordinator(lane, ledger, operations, gateway)::melt,
    )
}
