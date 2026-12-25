package com.cashu.me.wallet

import com.cashu.me.Core.BusyDisk
import com.cashu.me.Core.Protocols.StorageKeys
import com.cashu.me.test.fixtures.FakeWalletGateway.Companion.FixedMnemonic
import com.cashu.me.wallet.WalletAreaFixture.Companion.MintUrl
import com.cashu.me.wallet.WalletAreaFixture.Companion.OtherMintUrl
import com.cashu.me.wallet.WalletAreaFixture.Companion.withArea
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WalletLifecycleTest {
    private val maintenanceStarts = mutableListOf<Boolean>()

    @Test
    fun `a first launch asks for a wallet`() = withArea {
        walletStore.removeAllWalletData()
        lane.update { WalletState() }

        lifecycle().initialize()

        assertTrue(state.isRuntimeReady)
        assertTrue(state.needsOnboarding)
        assertEquals(listOf(false), maintenanceStarts)
    }

    @Test
    fun `a wallet that does not open shows its stored balance and can be tried again`() = withArea {
        secureStorage.saveString(StorageKeys.secureWalletMnemonic, FixedMnemonic)
        lane.update { WalletState() }
        val lifecycle = lifecycle()
        gateway.openFailure = IllegalStateException("The database is busy.")

        lifecycle.initialize()

        assertEquals(500L, state.balance)
        assertFalse(state.isRuntimeReady)
        assertNotNull(state.startupFailure)
        assertEquals(emptyList<Boolean>(), maintenanceStarts)

        gateway.openFailure = null
        lifecycle.initialize()

        assertTrue(state.isRuntimeReady)
        assertNull(state.startupFailure)
        assertEquals(listOf(true), maintenanceStarts)
    }

    @Test
    fun `a replacement that fails leaves the previous wallet open`() = withArea {
        secureStorage.saveString(StorageKeys.secureWalletMnemonic, FixedMnemonic)
        settingsManager.onboardingCompleted = true
        val lifecycle = lifecycle(
            object : WalletScopedComponent {
                override suspend fun clearAfterInstall() = error("The next wallet could not be set up.")
            },
        )

        val replacement = runCatching { lifecycle.createNewWalletFromMnemonic(OtherMnemonic) }

        assertEquals("The next wallet could not be set up.", replacement.exceptionOrNull()?.message)
        assertEquals(FixedMnemonic, secureStorage.loadString(StorageKeys.secureWalletMnemonic))
        assertFalse(secureStorage.contains(DurableWalletReplacement.KEY))
        assertEquals(listOf(MintUrl), state.mints.map { it.url })
        assertTrue(state.isRuntimeReady)
        // And it takes operations again.
        mints.addMint(OtherMintUrl)
        assertEquals(listOf(MintUrl, OtherMintUrl), walletStore.loadMints().map { it.url })
    }

    @Test
    fun `a replacement is committed only when what it stored is on disk`() = withArea {
        secureStorage.saveString(StorageKeys.secureWalletMnemonic, FixedMnemonic)
        var disk: BusyDisk? = null
        val lifecycle = lifecycle(
            object : WalletScopedComponent {
                override suspend fun clearAfterInstall() {
                    disk = busyWalletDisk()
                    walletStore.activeMintURL = OtherMintUrl
                }
            },
        )

        val replacement = scope.async { lifecycle.createNewWalletFromMnemonic(OtherMnemonic) }
        eventually { disk != null }
        delay(50)
        assertTrue("Installing" in checkNotNull(secureStorage.loadString(DurableWalletReplacement.KEY)))
        checkNotNull(disk).release()

        replacement.await()
        assertFalse(secureStorage.contains(DurableWalletReplacement.KEY))
        assertEquals(OtherMintUrl, walletStoreAfterKill.activeMintURL)
    }

    @Test
    fun `restoring the same seed keeps what the wallet holds`() = withArea {
        secureStorage.saveString(StorageKeys.secureWalletMnemonic, FixedMnemonic)

        lifecycle().initializeRestoredWallet("  ${FixedMnemonic.uppercase()} ")

        assertEquals(500L, state.balance)
        assertFalse(secureStorage.contains(DurableWalletReplacement.KEY))
    }

    private fun WalletAreaFixture.lifecycle(vararg extra: WalletScopedComponent): WalletLifecycle {
        val components = walletScopedRegistry(
            closeRepository = gateway::closeWalletRepository,
            nwcManager = nwcManager,
            stopWalletJobs = {},
            secureStorage = secureStorage,
            databasePathManager = databasePathManager,
            cashuRequestStore = cashuRequestStore,
            walletStore = walletStore,
            settingsManager = settingsManager,
            p2pkKeyStore = p2pkKeyStore,
            nostrService = nostrService,
            npcService = npcService,
            nostrMintBackupService = mintBackup,
            cashuRequestListener = null,
        ).components
        return WalletLifecycle(
            lane = lane,
            ledger = ledger,
            operations = operations,
            secureStorage = secureStorage,
            walletStore = walletStore,
            settingsManager = settingsManager,
            nostrService = nostrService,
            npcService = npcService,
            databasePathManager = databasePathManager,
            gateway = gateway,
            walletScopedRegistry = { WalletScopedRegistry(components + extra) },
            forgetCheckedMints = mints::forgetCheckedMints,
            startMaintenance = { maintenanceStarts += it },
            backUpMints = {},
            startNwc = false,
            externalServicesEnabled = false,
        )
    }

    private companion object {
        const val OtherMnemonic = "zoo zoo zoo zoo zoo zoo zoo zoo zoo zoo zoo wrong"
    }
}
