package com.cashu.me.wallet

import com.cashu.me.nostr.NPCQuote
import com.cashu.me.wallet.WalletAreaFixture.Companion.OtherMintUrl
import com.cashu.me.wallet.WalletAreaFixture.Companion.withArea
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LightningAddressClaimsTest {
    private val payment = NPCQuote(
        id = "address-payment", amount = 21, mintUrl = OtherMintUrl, state = "PAID", locked = false,
        createdAtEpochSeconds = 1, paidAtEpochSeconds = 2,
    )

    @Test
    fun `a payment is claimed once and its mint joins the list`() = withArea {
        val claims = claims()

        repeat(2) { assertTrue(claims.claimNPCQuote(payment, p2pkPubkey = null)) }

        assertEquals(521L, state.balance)
        assertEquals(OtherMintUrl, state.mints.last().url)
        assertEquals(listOf(21L), published.map { it.amount })
    }

    @Test
    fun `a payment that could not be claimed can be claimed later`() = withArea {
        val claims = claims()
        gateway.beforeNPCMint = { error("offline") }
        assertFalse(claims.claimNPCQuote(payment, p2pkPubkey = null))
        assertFalse(claims.isNPCQuoteProcessed(payment.id))

        gateway.beforeNPCMint = {}
        assertTrue(claims.claimNPCQuote(payment, p2pkPubkey = null))
        assertEquals(521L, state.balance)
    }

    @Test
    fun `a payment the mint has already issued is not tried again`() = withArea {
        val claims = claims()
        var attempts = 0
        gateway.beforeNPCMint = { attempts++; error("Quote already issued") }

        repeat(2) { assertTrue(claims.claimNPCQuote(payment, p2pkPubkey = null)) }

        assertEquals(1, attempts)
        assertEquals(listOf(payment.id), walletStore.loadProcessedNPCQuotes().toList())
        assertEquals(emptyList<ReceivedPaymentEvent>(), published)
    }

    private fun WalletAreaFixture.claims() = LightningAddressClaims(
        lane = lane,
        ledger = ledger,
        operations = operations,
        walletStore = walletStore,
        p2pkKeyStore = p2pkKeyStore,
        npcService = npcService,
        receivedPayments = receivedPayments,
        gateway = gateway,
        mints = mints,
    )
}
