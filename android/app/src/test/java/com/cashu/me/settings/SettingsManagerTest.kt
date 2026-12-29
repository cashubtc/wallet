package com.cashu.me.settings

import com.cashu.me.format.AmountDisplayPrimary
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
