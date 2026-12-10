package com.cashu.me.Core.Rails

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.cashu.me.Core.Platform.AndroidSecureStorage
import com.cashu.me.Core.SettingsManager
import com.cashu.me.Core.SettingsStore
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The Private switch's remembered value (§1) persists in DataStore, is shared
 * by Send, Receive and Settings → Bitcoin, and survives a relaunch. The
 * networks that keep the rail on follow the wallet, not the device.
 */
@RunWith(AndroidJUnit4::class)
class PrivatePaymentsDefaultInstrumentedTest {
    private val context: Context
        get() = InstrumentationRegistry.getInstrumentation().targetContext

    private fun storeName() = "private_default_${UUID.randomUUID()}"

    @Test
    fun privateByDefaultPersistsAcrossLaunches() {
        val name = storeName()
        val first = SettingsManager(SettingsStore(context, name), AndroidSecureStorage(context))
        assertTrue(first.state.value.privatePaymentsDefault)

        first.setPrivatePaymentsDefault(false)
        assertFalse(first.state.value.privatePaymentsDefault)

        // A fresh manager over the same store: what the next payment starts with.
        val relaunched = SettingsManager(SettingsStore(context, name), AndroidSecureStorage(context))
        assertFalse(relaunched.state.value.privatePaymentsDefault)
        relaunched.setPrivatePaymentsDefault(true)
        assertTrue(SettingsStore(context, name).privatePaymentsDefault)
    }

    @Test
    fun customServersAndOverridesPersistPerNetwork() {
        val name = storeName()
        val manager = SettingsManager(SettingsStore(context, name), AndroidSecureStorage(context))
        manager.setOnchainServer("signet", "electrum|ssl://electrum.example:50002")
        manager.setOnchainNetworkOverride("testnet")
        val reloaded = SettingsManager(SettingsStore(context, name), AndroidSecureStorage(context)).state.value
        assertEquals(mapOf("signet" to "electrum|ssl://electrum.example:50002"), reloaded.onchainServers)
        assertEquals("testnet", reloaded.onchainNetworkOverride)
        manager.setOnchainServer("signet", null)
        assertTrue(SettingsManager(SettingsStore(context, name), AndroidSecureStorage(context)).state.value.onchainServers.isEmpty())
    }

    @Test
    fun retainedNetworksAreClearedWithTheWallet() {
        val name = storeName()
        val store = SettingsStore(context, name)
        val manager = SettingsManager(store, AndroidSecureStorage(context))
        manager.retainOnchainNetwork("signet")
        manager.setPrivatePaymentsDefault(false)
        assertEquals(setOf("signet"), store.onchainRetainedNetworks)
        store.clearWalletScopedData()
        assertTrue(store.onchainRetainedNetworks.isEmpty())
        // A device preference, like the display settings: it stays.
        assertFalse(store.privatePaymentsDefault)
    }
}
