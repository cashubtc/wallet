package com.cashu.me.Models

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PaymentMethodKindTest {
    @Test
    fun exposesIosParityFriendlyCopy() {
        assertEquals("Lightning invoice", PaymentMethodKind.Bolt11.friendlyTitle)
        assertEquals("Reusable invoice", PaymentMethodKind.Bolt12.friendlyTitle)
        assertEquals("On-chain address", PaymentMethodKind.Onchain.friendlyTitle)

        assertEquals("One-time, instant", PaymentMethodKind.Bolt11.friendlyDescriptor)
        assertEquals("Any amount, paid many times", PaymentMethodKind.Bolt12.friendlyDescriptor)
        assertEquals("Slower, for larger amounts", PaymentMethodKind.Onchain.friendlyDescriptor)

        assertEquals("Create invoice", PaymentMethodKind.Bolt11.createActionTitle)
        assertEquals("Create invoice", PaymentMethodKind.Bolt12.createActionTitle)
        assertEquals("Create address", PaymentMethodKind.Onchain.createActionTitle)
    }

    @Test
    fun amountlessRailsDoNotRequireMintAmount() {
        assertTrue(PaymentMethodKind.Bolt11.requiresMintAmount)
        assertFalse(PaymentMethodKind.Bolt12.requiresMintAmount)
        assertFalse(PaymentMethodKind.Onchain.requiresMintAmount)
    }
}
