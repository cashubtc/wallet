package com.cashu.me.Core

import com.cashu.me.Models.MintInfo
import com.cashu.me.Models.PaymentMethodKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MintSelectionTest {
    @Test
    fun meltSelectionPrefersActiveWhenAffordable() {
        val active = mint("https://active.example", balance = 50)
        val larger = mint("https://larger.example", balance = 100)

        assertEquals(active, meltMint(listOf(larger, active), active = active))
    }

    @Test
    fun meltSelectionPrefersTheChosenMintOverActiveWhileItCanPay() {
        val chosen = mint("https://chosen.example", balance = 50)
        val active = mint("https://active.example", balance = 60)
        val larger = mint("https://larger.example", balance = 100)

        assertEquals(chosen, meltMint(listOf(larger, active, chosen), selected = chosen, active = active))

        val empty = chosen.copy(balance = 5)
        assertEquals(active, meltMint(listOf(larger, active, empty), selected = empty, active = active))
    }

    @Test
    fun meltSelectionFallsBackToLargestAffordableMint() {
        val active = mint("https://active.example", balance = 10)
        val larger = mint("https://larger.example", balance = 100)
        val smaller = mint("https://smaller.example", balance = 50)

        assertEquals(larger, meltMint(listOf(active, smaller, larger), active = active))
    }

    @Test
    fun meltSelectionBreaksBalanceTiesByName() {
        val beta = mint("https://beta.example", name = "Beta", balance = 50)
        val alpha = mint("https://alpha.example", name = "alpha", balance = 50)
        val poor = mint("https://poor.example", name = "Aardvark", balance = 5)

        assertEquals(alpha, meltMint(listOf(poor, beta, alpha)))
    }

    @Test
    fun meltSelectionFiltersByPaymentMethodAndKeepsActiveWhenAffordable() {
        val active = mint("https://active.example", balance = 40, meltMethods = listOf(PaymentMethodKind.Onchain))
        val lightningOnly = mint("https://ln.example", balance = 100, meltMethods = listOf(PaymentMethodKind.Bolt11))

        assertEquals(
            active,
            selectMintForMeltPayment(
                mints = listOf(lightningOnly, active),
                selectedMintUrl = null,
                activeMintUrl = active.url,
                paymentMethod = PaymentMethodKind.Onchain,
                minimumAmount = 25,
            ),
        )
    }

    @Test
    fun meltSelectionReturnsNullWithoutCompatibleMint() {
        assertNull(
            selectMintForMeltPayment(
                mints = listOf(mint("https://ln.example", balance = 100, meltMethods = listOf(PaymentMethodKind.Bolt11))),
                selectedMintUrl = null,
                activeMintUrl = null,
                paymentMethod = PaymentMethodKind.Onchain,
                minimumAmount = 25,
            ),
        )
    }

    /** A 25 sat Lightning payment, which every mint here can make. */
    private fun meltMint(mints: List<MintInfo>, selected: MintInfo? = null, active: MintInfo? = null) =
        selectMintForMeltPayment(
            mints = mints,
            selectedMintUrl = selected?.url,
            activeMintUrl = active?.url,
            paymentMethod = PaymentMethodKind.Bolt11,
            minimumAmount = 25,
        )

    private fun mint(
        url: String,
        name: String = url.substringAfter("//").substringBefore("."),
        balance: Long,
        meltMethods: List<PaymentMethodKind> = listOf(PaymentMethodKind.Bolt11, PaymentMethodKind.Bolt12, PaymentMethodKind.Onchain),
    ) = MintInfo(
        url = url,
        name = name,
        balance = balance,
        supportedMeltMethods = meltMethods,
    )
}
