package com.cashu.me.wallet

import com.cashu.me.Core.Protocols.StorageKeys
import com.cashu.me.nostr.NostrSignerType
import com.cashu.me.wallet.WalletManager.WalletReplacementSnapshot
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** What deleting and replacing a wallet do to every registered and every device-scoped store. */
class WalletScopedRegistryTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private lateinit var fixture: WalletScopedFixture
    private lateinit var walletScoped: List<PersistentStore>
    private val deviceScoped = deviceScopedStores.map(DeviceScopedStore::store)

    @Before
    fun setUp() {
        walletScoped = WalletScopedFixture(temporaryFolder.newFolder())
            .registry.components.flatMap(WalletScopedComponent::stores)
            .filter { it.kind != PersistentStore.Kind.DerivedFile }
        fixture = WalletScopedFixture(temporaryFolder.newFolder())
        fixture.fill(walletScoped + deviceScoped)
    }

    @Test
    fun deletingClearsEveryWalletScopedStoreAndNoOther() = runBlocking {
        val device = fixture.values(deviceScoped)
        assertEquals(walletScoped.toSet(), fixture.values(walletScoped).keys)

        fixture.registry.pause(WalletBoundary.Delete)
        fixture.registry.delete()

        assertEquals(emptyMap<PersistentStore, Any>(), fixture.values(walletScoped))
        assertEquals(device, fixture.values(deviceScoped))
    }

    @Test
    fun replacingClearsPreferencesBeforeTheNextWalletAndSecretsOnceItIsCommitted() = runBlocking {
        val device = fixture.values(deviceScoped)
        val registry = fixture.registry

        registry.pause(WalletBoundary.Replace)
        val snapshot = registry.snapshot("previous seed")
        registry.clearBeforeInstall(restoring = true)

        // The seed is overwritten and the journal moves the database files.
        val replacedByInstalling = walletScoped.filter {
            it.kind == PersistentStore.Kind.File || it == PersistentStore.secret(StorageKeys.secureWalletMnemonic)
        }.toSet()
        val keptUntilCommit = setOf(
            PersistentStore.secret(StorageKeys.secureNostrPrivateKey),
            PersistentStore.secretPrefix("settings.p2pk."),
        )
        val startingValues = mapOf<PersistentStore, Any>(
            PersistentStore.key("settings_store", StorageKeys.walletRestoreIncomplete) to true,
            PersistentStore.key("settings_store", StorageKeys.settingsNostrSignerType) to NostrSignerType.Seed.rawValue,
        )
        val left = fixture.values(walletScoped)
        assertEquals(replacedByInstalling + keptUntilCommit + startingValues.keys, left.keys)
        assertEquals(startingValues, left.filterKeys(startingValues::containsKey))

        registry.clearAfterInstall()
        registry.discard(snapshot)

        assertEquals(replacedByInstalling + startingValues.keys, fixture.values(walletScoped).keys)
        assertEquals(device, fixture.values(deviceScoped))
    }

    @Test
    fun rollingBackPutsEveryWalletScopedStoreBack() = runBlocking {
        // The journal records the NWC settings by name.
        val stores = walletScoped + deviceScoped - PersistentStore.keyPrefix("settings_store", StorageKeys.nwcDataPrefix)
        val before = fixture.values(stores)
        val registry = fixture.registry

        registry.pause(WalletBoundary.Replace)
        val journal = Json.encodeToString(
            registry.snapshot(fixture.secrets.values[StorageKeys.secureWalletMnemonic]),
        )
        registry.clearBeforeInstall(restoring = false)
        fixture.secrets.values[StorageKeys.secureWalletMnemonic] = "next seed"
        registry.clearAfterInstall()
        registry.restore(Json.decodeFromString<WalletReplacementSnapshot>(journal))

        assertEquals(before, fixture.values(stores))
    }

    @Test
    fun discardingKeepsANostrKeyImportedAfterTheReplacement() = runBlocking {
        val registry = fixture.registry
        val snapshot = registry.snapshot("previous seed")
        fixture.secrets.values[StorageKeys.secureNostrPrivateKey] = "imported later"

        registry.discard(snapshot)

        assertEquals("imported later", fixture.secrets.values[StorageKeys.secureNostrPrivateKey])
    }

    @Test
    fun aSeedThatCannotBeDeletedStopsTheDeletionBeforeTheDatabase() {
        val registry = fixture.registry
        val before = fixture.values(walletScoped)
        fixture.secrets.failingDelete = StorageKeys.secureWalletMnemonic

        assertThrows(IllegalStateException::class.java) { runBlocking { registry.delete() } }

        val nwc = setOf(StorageKeys.nwcEnabled, StorageKeys.nwcSelectedMint, StorageKeys.nwcBudgetSats, StorageKeys.secureNwcConnectionUri)
        assertEquals(before.filterKeys { it.name !in nwc }, fixture.values(walletScoped).filterKeys { it.name !in nwc })
    }

    @Test
    fun theRepositoryClosesLastAndOnlyReplacingStopsWalletJobs() = runBlocking {
        fixture.registry.pause(WalletBoundary.Delete)
        assertEquals(listOf("close repository"), fixture.events)

        fixture.events.clear()
        fixture.registry.pause(WalletBoundary.Replace)
        assertEquals(listOf("stop wallet jobs", "close repository"), fixture.events)
    }

    @Test
    fun everyStepRunsInOrderExceptPauseAndStopsAtTheFirstFailure() {
        val calls = mutableListOf<String>()
        class Component(private val name: String, private val failing: String? = null) : WalletScopedComponent {
            private fun call(step: String) {
                calls += "$step $name"
                check(step != failing) { "$name failed" }
            }
            override suspend fun pause(boundary: WalletBoundary) = call("pause")
            override suspend fun delete() = call("delete")
            override suspend fun clearBeforeInstall(restoring: Boolean) = call("clear")
            override suspend fun restoreStorage(snapshot: WalletReplacementSnapshot) = call("storage")
            override suspend fun restoreService(snapshot: WalletReplacementSnapshot) = call("service")
            override suspend fun reload() = call("reload")
        }
        val registry = WalletScopedRegistry(listOf(Component("a"), Component("b", failing = "delete"), Component("c")))
        val snapshot = fixture.registry.snapshot(null)

        runBlocking {
            registry.pause(WalletBoundary.Replace)
            registry.clearBeforeInstall(restoring = false)
            registry.restore(snapshot)
        }
        assertThrows(IllegalStateException::class.java) { runBlocking { registry.delete() } }

        assertEquals(
            listOf(
                "pause c", "pause b", "pause a",
                "clear a", "clear b", "clear c",
                "storage a", "storage b", "storage c",
                "service a", "service b", "service c",
                "reload a", "reload b", "reload c",
                "delete a", "delete b",
            ),
            calls,
        )
    }
}
