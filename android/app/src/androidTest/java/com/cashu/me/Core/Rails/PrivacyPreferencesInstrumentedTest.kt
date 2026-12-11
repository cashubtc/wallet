package com.cashu.me.Core.Rails

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.cashu.me.Core.DataStorePreferenceStore
import com.cashu.me.Core.Platform.AndroidSecureStorage
import com.cashu.me.Core.Protocols.StorageKeys
import com.cashu.me.Core.Rails.Onchain.OnchainRailActivation
import com.cashu.me.Core.SettingsManager
import com.cashu.me.Core.SettingsStore
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The remembered sources (§1, Settings → Savings → Defaults "Pay from" and
 * "Receive to") persist in DataStore, one per direction, survive a relaunch,
 * and take over the old shared value. The
 * networks that keep the rail on, and each mint's detected network, follow
 * the wallet, not the device.
 */
@RunWith(AndroidJUnit4::class)
class PrivacyPreferencesInstrumentedTest {
    private val context: Context
        get() = InstrumentationRegistry.getInstrumentation().targetContext

    private fun storeName() = "private_default_${UUID.randomUUID()}"

    @Test
    fun eachDirectionPersistsOnItsOwnAcrossLaunches() {
        val name = storeName()
        val first = SettingsManager(SettingsStore(context, name), AndroidSecureStorage(context))
        assertEquals(PaymentPrivacy.Private, first.state.value.sendPrivacyPreference)
        assertEquals(PaymentPrivacy.Private, first.state.value.receivePrivacyPreference)

        first.setSendPrivacyPreference(PaymentPrivacy.Standard)
        assertEquals(PaymentPrivacy.Standard, first.state.value.sendPrivacyPreference)
        // Receive keeps its own.
        assertEquals(PaymentPrivacy.Private, first.state.value.receivePrivacyPreference)

        // A fresh manager over the same store: what the next payment starts with.
        val relaunched = SettingsManager(SettingsStore(context, name), AndroidSecureStorage(context))
        assertEquals(PaymentPrivacy.Standard, relaunched.state.value.sendPrivacyPreference)
        relaunched.setReceivePrivacyPreference(PaymentPrivacy.Standard)
        relaunched.setSendPrivacyPreference(PaymentPrivacy.Private)
        val store = SettingsStore(context, name)
        assertEquals(PaymentPrivacy.Private, store.sendPrivacyPreference)
        assertEquals(PaymentPrivacy.Standard, store.receivePrivacyPreference)
    }

    @Test
    fun theOldSharedValueMovesIntoBothDirections() {
        val name = storeName()
        DataStorePreferenceStore(context, name).putBoolean(StorageKeys.settingsPrivatePaymentsDefault, false)
        val manager = SettingsManager(SettingsStore(context, name), AndroidSecureStorage(context))
        assertEquals(PaymentPrivacy.Standard, manager.state.value.sendPrivacyPreference)
        assertEquals(PaymentPrivacy.Standard, manager.state.value.receivePrivacyPreference)
        // Migrated once: the old key is gone, so a later change sticks.
        assertFalse(StorageKeys.settingsPrivatePaymentsDefault in DataStorePreferenceStore(context, name).keys())
        manager.setSendPrivacyPreference(PaymentPrivacy.Private)
        val relaunched = SettingsManager(SettingsStore(context, name), AndroidSecureStorage(context))
        assertEquals(PaymentPrivacy.Private, relaunched.state.value.sendPrivacyPreference)
        assertEquals(PaymentPrivacy.Standard, relaunched.state.value.receivePrivacyPreference)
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
        manager.setOnchainMintNetwork("https://mint.example/", "bitcoin")
        manager.markOnchainProbeQuote("probe-1")
        assertEquals(setOf("probe-1"), store.onchainProbeQuoteIds)
        manager.setSendPrivacyPreference(PaymentPrivacy.Standard)
        assertEquals(setOf("signet"), store.onchainRetainedNetworks)
        assertEquals(mapOf(OnchainRailActivation.mintKey("https://mint.example") to "bitcoin"), store.onchainMintNetworks)
        store.clearWalletScopedData()
        assertTrue(store.onchainRetainedNetworks.isEmpty())
        assertTrue(store.onchainMintNetworks.isEmpty())
        assertTrue(store.onchainProbeQuoteIds.isEmpty())
        // A device preference, like the display settings: it stays.
        assertEquals(PaymentPrivacy.Standard, store.sendPrivacyPreference)
    }
}
