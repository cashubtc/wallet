package com.cashu.me.Core

import org.junit.Assert.assertEquals
import org.junit.Test

class SettingsManagerTest {
    @Test
    fun cashuRequestPrivacyDefaultsMatchIos() {
        val defaults = SettingsState()

        assertEquals(true, defaults.enablePaymentRequests)
        assertEquals(true, defaults.receivePaymentRequestsAutomatically)
        assertEquals(AmountDisplayPrimary.Sats.rawValue, defaults.homeBalancePrimary)
    }

    @Test
    fun balancesAreShownByDefault() {
        assertEquals(false, SettingsState().hideBalances)
    }
}
