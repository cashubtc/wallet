package com.cashu.me.bitchat

import com.cashu.me.bitchat.ble.GattDiscoveryGate
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GattDiscoveryGateTest {
    private val gate = GattDiscoveryGate()

    @Test
    fun `discovery starts once the MTU is agreed`() {
        assertTrue(gate.onMtuAnswered())
        assertFalse(gate.onMtuUnavailable())
        assertFalse(gate.onMtuAnswered())
    }

    @Test
    fun `discovery starts without an MTU answer`() {
        assertTrue(gate.onMtuUnavailable())
        assertFalse(gate.onMtuUnavailable())
    }

    @Test
    fun `a late MTU answer repeats a discovery that has no result`() {
        assertTrue(gate.onMtuUnavailable())
        assertTrue(gate.onMtuAnswered())
    }

    @Test
    fun `a late MTU answer leaves a finished discovery alone`() {
        assertTrue(gate.onMtuUnavailable())
        gate.onDiscovered()
        assertFalse(gate.onMtuAnswered())
    }
}
