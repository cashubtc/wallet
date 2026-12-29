package com.cashu.me.bitchat.ble

/**
 * Decides when a new GATT client link starts service discovery.
 *
 * A GATT connection runs one request at a time, so discovery waits for the answer to the MTU
 * request. Some stacks never answer that one, so after a while discovery starts without it. When
 * the answer does arrive later, the discovery sent in between may have been dropped by the stack
 * without a callback: unless its result is in, it has to be sent again.
 *
 * Each function returns true when discovery must be started now.
 */
internal class GattDiscoveryGate {
    private var started = false
    private var mtuAnswered = false
    private var discovered = false

    /** The MTU request could not be sent, or has not been answered in time. */
    @Synchronized
    fun onMtuUnavailable(): Boolean {
        if (started || mtuAnswered) return false
        started = true
        return true
    }

    @Synchronized
    fun onMtuAnswered(): Boolean {
        // The peer can change the MTU again later; only the first answer ends the request.
        if (mtuAnswered) return false
        mtuAnswered = true
        if (discovered) return false
        started = true
        return true
    }

    @Synchronized
    fun onDiscovered() {
        discovered = true
    }
}
