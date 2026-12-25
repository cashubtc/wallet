package com.cashu.me.Core

import android.content.Context
import com.cashu.me.Core.PersistentStore.Kind
import com.cashu.me.Models.P2PKKeyInfo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * What the settings look like on disk. Installed wallets already hold these
 * keys, values and defaults, so a change here loses somebody's settings.
 */
class StoredSettingsTest {
    private class Pin(
        val key: String,
        /** What the app reads when nothing is stored. */
        val absent: Any?,
        val read: SettingsStore.() -> Any?,
        val write: SettingsStore.() -> Unit,
        /** What [write] leaves under [key]. */
        val stored: Any,
        /** What [read] makes of [stored]. */
        val value: Any? = stored,
    )

    private val relays = listOf("wss://relay.damus.io", "wss://nos.lol", "wss://relay.primal.net")

    private val pins = listOf(
        Pin("settings.useBitcoinSymbol", true, { useBitcoinSymbol }, { useBitcoinSymbol = false }, false),
        Pin("settings.showFiatBalance", false, { showFiatBalance }, { showFiatBalance = true }, true),
        Pin("settings.bitcoinPriceCurrency", "USD", { bitcoinPriceCurrency }, { bitcoinPriceCurrency = "EUR" }, "EUR"),
        Pin("settings.checkSentTokens", true, { checkSentTokens }, { checkSentTokens = false }, false),
        Pin("settings.useWebsockets", true, { useWebsockets }, { useWebsockets = false }, false),
        Pin("settings.enablePaymentRequests", true, { enablePaymentRequests }, { enablePaymentRequests = false }, false),
        Pin(
            "settings.receivePaymentRequestsAutomatically", true,
            { receivePaymentRequestsAutomatically }, { receivePaymentRequestsAutomatically = false }, false,
        ),
        Pin("settings.showP2PKButtonInDrawer", false, { showP2PKButtonInDrawer }, { showP2PKButtonInDrawer = true }, true),
        Pin("settings.checkIncomingInvoices", true, { checkIncomingInvoices }, { checkIncomingInvoices = false }, false),
        Pin(
            "settings.periodicallyCheckIncomingInvoices", true,
            { periodicallyCheckIncomingInvoices }, { periodicallyCheckIncomingInvoices = false }, false,
        ),
        Pin("settings.nostrRelays", relays, { nostrRelays }, { nostrRelays = listOf("wss://r") }, "[\"wss://r\"]", listOf("wss://r")),
        Pin("settings.nostrSignerType", "SEED", { nostrSignerType }, { nostrSignerType = "PRIVATE_KEY" }, "PRIVATE_KEY"),
        Pin("settings.nostrMintBackupEnabled", true, { nostrMintBackupEnabled }, { nostrMintBackupEnabled = false }, false),
        Pin("settings.amountDisplayPrimary", "fiat", { amountDisplayPrimary }, { amountDisplayPrimary = "sats" }, "sats"),
        Pin("settings.homeBalancePrimary", "sats", { homeBalancePrimary }, { homeBalancePrimary = "fiat" }, "fiat"),
        Pin("settings.homeBalanceUnit", "sat", { homeBalanceUnit }, { homeBalanceUnit = "usd" }, "usd"),
        Pin("settings.hideBalances", false, { hideBalances }, { hideBalances = true }, true),
        Pin("settings.sentryEnabled", false, { sentryEnabled }, { sentryEnabled = true }, true),
        Pin("settings.appLockEnabled", false, { appLockEnabled }, { appLockEnabled = true }, true),
        Pin("cashu.local.onboardingCompleted", false, { onboardingCompleted }, { onboardingCompleted = true }, true),
        Pin("wallet.restoreIncomplete", false, { walletRestoreIncomplete }, { walletRestoreIncomplete = true }, true),
        Pin(
            "wallet.nostrMintBackup.lastBackupDate", null,
            { nostrMintBackupLastBackupDate }, { nostrMintBackupLastBackupDate = 7 }, 7L,
        ),
        Pin("nwc.enabled", false, { nwcEnabled }, { nwcEnabled = true }, true),
        Pin("nwc.selectedMint", null, { nwcSelectedMint }, { nwcSelectedMint = "mint" }, "mint"),
        Pin("nwc.budgetSats", null, { nwcBudgetSats }, { nwcBudgetSats = 21 }, 21L),
        Pin("price.currencyCode", "USD", { priceCurrencyCode }, { priceCurrencyCode = "eur" }, "EUR"),
        Pin("price.enabled", false, { priceEnabled }, { priceEnabled = true }, true),
        Pin("price.cachedBTC.EUR", null, { cachedPrice("eur") }, { setCachedPrice(2.5, "eur") }, "2.5", 2.5),
        Pin("price.cachedBTCDate.EUR", null, { cachedPriceDate("eur") }, { setCachedPriceDate(9, "eur") }, 9L),
    )

    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private lateinit var context: Context
    private lateinit var store: SettingsStore
    private lateinit var disk: DataStorePreferenceStore

    @Before
    fun setUp() {
        context = TestContext(temporaryFolder.newFolder())
        store = SettingsStore(context)
        disk = DataStorePreferenceStore(context, "settings_store")
    }

    private fun put(key: String, value: Any?) =
        disk.restore(PreferenceSnapshot(setOf(key), listOfNotNull(value).associateBy { key }))

    @Test
    fun everySettingHasItsDefaultUntilItIsWritten() {
        pins.forEach { pin -> assertEquals(pin.key, pin.absent, pin.read(store)) }
        assertEquals(true, store.checkPendingOnStartup)
        assertEquals("Reading a default must not write it", emptyMap<String, Any>(), disk.all())
    }

    @Test
    fun everySettingIsStoredUnderItsKeyAsItsValue() {
        val expected = mutableMapOf<String, Any>()
        pins.forEach { pin ->
            pin.write(store)
            expected[pin.key] = pin.stored
            assertEquals(pin.key, expected, disk.all())
            assertEquals(pin.key, pin.value, pin.read(store))
        }
    }

    @Test
    fun everySettingIsReadFromWhatIsStored() {
        pins.forEach { pin ->
            put(pin.key, pin.stored)
            assertNotEquals(pin.key, pin.absent, pin.read(store))
            assertEquals(pin.key, pin.value, pin.read(SettingsStore(context)))
        }
        put("settings.checkPendingOnStartup", false)
        assertEquals(false, store.checkPendingOnStartup)
    }

    @Test
    fun thePublishedSettingsStartFromWhatIsStored() {
        val defaults = SettingsManager(store, MemorySecureStorage()).state.value
        assertEquals(relays, defaults.nostrRelays)
        assertEquals("USD", defaults.bitcoinPriceCurrency)

        pins.forEach { pin -> put(pin.key, pin.stored) }
        put("settings.checkPendingOnStartup", false)
        val settings = SettingsManager(store, MemorySecureStorage()).state.value

        assertEquals(false, settings.useBitcoinSymbol)
        assertEquals(true, settings.showFiatBalance)
        assertEquals("EUR", settings.bitcoinPriceCurrency)
        assertEquals(false, settings.checkPendingOnStartup)
        assertEquals(false, settings.checkSentTokens)
        assertEquals(false, settings.useWebsockets)
        assertEquals(false, settings.enablePaymentRequests)
        assertEquals(false, settings.receivePaymentRequestsAutomatically)
        assertEquals(true, settings.showP2PKButtonInDrawer)
        assertEquals("sats", settings.amountDisplayPrimary)
        assertEquals("fiat", settings.homeBalancePrimary)
        assertEquals("usd", settings.homeBalanceUnit)
        assertEquals(true, settings.hideBalances)
        assertEquals(true, settings.sentryEnabled)
        assertEquals(true, settings.appLockEnabled)
        assertEquals(false, settings.checkIncomingInvoices)
        assertEquals(false, settings.periodicallyCheckIncomingInvoices)
        assertEquals("PRIVATE_KEY", settings.nostrSignerType)
        assertEquals(listOf("wss://r"), settings.nostrRelays)
        assertEquals(false, settings.nostrMintBackupEnabled)
    }

    @Test
    fun anAmountOrderThatIsNotKnownShowsFiat() {
        put("settings.amountDisplayPrimary", "other")
        put("settings.homeBalancePrimary", " SATS ")
        val settings = SettingsManager(store, MemorySecureStorage()).state.value
        assertEquals("fiat", settings.amountDisplayPrimary)
        assertEquals("sats", settings.homeBalancePrimary)
    }

    @Test
    fun emptiedRelaysStayEmptyAndUnreadableOnesAreTheDefaults() {
        store.nostrRelays = emptyList()
        assertEquals("[]", disk.string("settings.nostrRelays"))
        assertEquals(emptyList<String>(), store.nostrRelays)
        put("settings.nostrRelays", "not a list")
        assertEquals(relays, store.nostrRelays)
    }

    @Test
    fun whatAnAbsentOptionalSettingLooksLike() {
        store.nostrMintBackupLastBackupDate = 7
        store.nostrMintBackupLastBackupDate = null
        store.nwcSelectedMint = "mint"
        store.nwcSelectedMint = null
        store.nwcBudgetSats = 21
        store.nwcBudgetSats = null
        assertEquals(mapOf<String, Any>("nwc.budgetSats" to Long.MIN_VALUE), disk.all())
        assertNull(store.nwcBudgetSats)
    }

    @Test
    fun thePriceSettingsFollowTheFiatSettingsUntilTheyAreWritten() {
        store.showFiatBalance = true
        store.bitcoinPriceCurrency = "CHF"
        assertEquals(true, store.priceEnabled)
        assertEquals("CHF", store.priceCurrencyCode)
        store.priceEnabled = false
        store.priceCurrencyCode = "GBP"
        assertEquals(false, store.priceEnabled)
        assertEquals("GBP", store.priceCurrencyCode)
    }

    @Test
    fun theKeysOfP2pkAndTheirPendingRemovals() {
        assertEquals(emptyList<P2PKKeyInfo>(), store.p2pkKeys)
        assertEquals(emptySet<String>(), store.p2pkPendingDeletionIds)

        store.saveP2PKKeys(
            listOf(
                P2PKKeyInfo("a", "02aa", "Name", createdAtEpochMillis = 1, used = true, usedCount = 2),
                P2PKKeyInfo("b", "02bb", "P2PK key", createdAtEpochMillis = 3),
            ),
            preservingLegacySecrets = mapOf("b" to "legacy"),
        )
        store.p2pkPendingDeletionIds = setOf("b", "a")

        assertEquals(setOf("settings.p2pkKeys", "settings.p2pkPendingDeletionIds"), disk.keys())
        assertEquals(
            Json.parseToJsonElement(
                """[{"id":"a","publicKey":"02aa","label":"Name","createdAtEpochMillis":1,"used":true,"usedCount":2,"privateKey":null},
                    {"id":"b","publicKey":"02bb","label":"P2PK key","createdAtEpochMillis":3,"used":false,"usedCount":0,"privateKey":"legacy"}]""",
            ),
            Json.parseToJsonElement(disk.string("settings.p2pkKeys")!!),
        )
        assertEquals("[\"a\",\"b\"]", disk.string("settings.p2pkPendingDeletionIds"))

        store.p2pkPendingDeletionIds = emptySet()
        assertEquals(setOf("settings.p2pkKeys"), disk.keys())
    }

    @Test
    fun theLightningAddressSettings() {
        val prefs = context.getSharedPreferences("npc_store", Context.MODE_PRIVATE)
        fun state() = NPCService(
            prefs = prefs,
            settingsState = SettingsManager(store, MemorySecureStorage()).state,
            scope = CoroutineScope(Dispatchers.Unconfined),
        ).state.value
        state().run {
            assertEquals(false, isEnabled)
            assertEquals(true, automaticClaim)
            assertNull(selectedMintUrl)
            assertNull(lastCheckEpochMillis)
        }
        prefs.edit().putBoolean("npc.enabled", true).putBoolean("npc.automaticClaim", false)
            .putString("npc.selectedMint", "mint").putLong("npc.lastCheck", 5).commit()
        state().run {
            assertEquals(true, isEnabled)
            assertEquals(false, automaticClaim)
            assertEquals("mint", selectedMintUrl)
            assertEquals(5L, lastCheckEpochMillis)
        }
    }

    /** `WalletScopedStoresTest` proves that these two lists name every key. */
    @Test
    fun everyStoredSettingIsPinned() {
        val stores = WalletScopedFixture(temporaryFolder.newFolder()).registry.components
            .flatMap(WalletScopedComponent::stores) + deviceScopedStores.map(DeviceScopedStore::store)
        val settings = stores.filter { it.kind == Kind.Key && it.preferenceFile == "settings_store" && !it.isPrefix }
        val pinned = pins.map(Pin::key).filterNot { it.startsWith("price.cached") } +
            listOf("settings.p2pkKeys", "settings.p2pkPendingDeletionIds")
        // Only ever cleared: an older version wrote it.
        assertEquals(pinned.toSet() + "cashuRequests.processedNIP17Ids.v1", settings.map(PersistentStore::name).toSet())
    }
}
