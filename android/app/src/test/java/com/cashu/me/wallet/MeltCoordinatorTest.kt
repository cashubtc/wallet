package com.cashu.me.wallet

import com.cashu.me.cdk.MeltPaymentRecoveryException
import com.cashu.me.model.MeltProofSelection
import com.cashu.me.wallet.WalletAreaFixture.Companion.MintUrl
import com.cashu.me.wallet.WalletAreaFixture.Companion.OtherMintUrl
import com.cashu.me.wallet.WalletAreaFixture.Companion.withArea
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MeltCoordinatorTest {
    @Test
    fun `a payment whose outcome is open shows the ecash it holds`() = withArea {
        val melts = MeltCoordinator(lane, ledger, operations, gateway)
        val quote = melts.createMeltQuote("lnbc21n1invoice", preferredMintURL = MintUrl)
        gateway.beforeMeltPayment = {
            gateway.setBalance(MintUrl, 477)
            throw MeltPaymentRecoveryException(quote.id, operationId = null, unresolved = true)
        }

        val payment = runCatching { melts.meltTokens(quote.id) }
        assertTrue(payment.exceptionOrNull() is MeltPaymentRecoveryException)
        assertEquals(477L, state.balance)

        // The source leg of a transfer goes the same way.
        gateway.setBalance(MintUrl, 500)
        val leg = runCatching { melts.meltForMintTransfer(quote.id, MintUrl, MeltProofSelection.AllUnspentSkippingSwap(0)) }
        assertTrue(leg.exceptionOrNull() is MeltPaymentRecoveryException)
        assertEquals(477L, state.balance)
    }

    @Test
    fun `payments still open are asked about once the wallet is open`() = withArea {
        val melts = MeltCoordinator(lane, ledger, operations, gateway)
        hold(OtherMintUrl, 100)
        lane.update { copy(isRuntimeReady = false) }
        melts.syncPendingMeltQuotes()
        assertEquals(0, gateway.sagaRecoveryCalls.get())

        lane.update { copy(isRuntimeReady = true) }
        gateway.beforeSagaRecovery = { check(it != MintUrl) { "offline" } }
        melts.syncPendingMeltQuotes()

        // The mint that is offline does not keep the other from being asked.
        assertEquals(2, gateway.sagaRecoveryCalls.get())
    }
}
