package com.cashu.me.ui.receive.nfc

import com.cashu.me.Core.NfcReceive.NfcReceivePhase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TapReceiveLookTest {
    @Test
    fun `each NFC phase maps to Tap's look`() {
        assertEquals(TapReceiveLook.Hidden, NfcReceivePhase.Unavailable.tapReceiveLook())
        assertEquals(TapReceiveLook.NfcOff, NfcReceivePhase.Disabled.tapReceiveLook())
        assertEquals(TapReceiveLook.NeedsAmount, NfcReceivePhase.NeedsAmount.tapReceiveLook())
        assertEquals(TapReceiveLook.NeedsDefaultMint, NfcReceivePhase.NeedsDefaultMint.tapReceiveLook())
        assertEquals(TapReceiveLook.Ready, NfcReceivePhase.Waiting.tapReceiveLook())
        // Between two sessions the line keeps what it showed.
        assertNull(NfcReceivePhase.Inactive.tapReceiveLook())
    }

    @Test
    fun `a transfer keeps the ready look under its overlay`() {
        listOf(
            NfcReceivePhase.Connected,
            NfcReceivePhase.Receiving,
            NfcReceivePhase.Validating,
            NfcReceivePhase.Redeeming,
            NfcReceivePhase.Converting,
            NfcReceivePhase.Success,
            NfcReceivePhase.Failure,
        ).forEach { phase -> assertEquals(TapReceiveLook.Ready, phase.tapReceiveLook()) }
    }

    @Test
    fun `before the first session the look comes from the hardware and the amount`() {
        assertEquals(TapReceiveLook.Hidden, tapReceiveLookBeforeSession(NfcReceivePhase.Unavailable, hasAmount = true))
        assertEquals(TapReceiveLook.NfcOff, tapReceiveLookBeforeSession(NfcReceivePhase.Disabled, hasAmount = true))
        assertEquals(TapReceiveLook.Ready, tapReceiveLookBeforeSession(NfcReceivePhase.Inactive, hasAmount = true))
        assertEquals(TapReceiveLook.NeedsAmount, tapReceiveLookBeforeSession(NfcReceivePhase.Inactive, hasAmount = false))
    }

    @Test
    fun `each look says what to do in a short line`() {
        assertEquals("Ask the sender to hold their phone near yours", TapReceiveLook.Ready.supportingLine())
        assertEquals("NFC is off.", TapReceiveLook.NfcOff.supportingLine())
        assertEquals("Add a mint to receive by NFC", TapReceiveLook.NeedsDefaultMint.supportingLine())
        // The page's own button asks for the amount.
        assertNull(TapReceiveLook.NeedsAmount.supportingLine())
        assertNull(TapReceiveLook.Hidden.supportingLine())
    }
}
