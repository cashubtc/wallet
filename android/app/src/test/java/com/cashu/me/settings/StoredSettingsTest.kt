package com.cashu.me.settings

import android.content.Context
import com.cashu.me.model.P2PKKeyInfo
import com.cashu.me.nostr.NPCService
import com.cashu.me.rails.PaymentPrivacy
import com.cashu.me.storage.DataStorePreferenceStore
import com.cashu.me.storage.PreferenceSnapshot
import com.cashu.me.wallet.DeviceScopedStore
import com.cashu.me.wallet.PersistentStore
import com.cashu.me.wallet.PersistentStore.Kind
import com.cashu.me.wallet.TestContext
import com.cashu.me.wallet.WalletScopedComponent
import com.cashu.me.wallet.WalletScopedFixture
import com.cashu.me.wallet.deviceScopedStores
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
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
        setting("settings.useBitcoinSymbol", true, { useBitcoinSymbol }, { copy(useBitcoinSymbol = false) }, false),
        setting("settings.showFiatBalance", false, { showFiatBalance }, { copy(showFiatBalance = true) }, true),
        setting("settings.bitcoinPriceCurrency", "USD", { bitcoinPriceCurrency }, { copy(bitcoinPriceCurrency = "EUR") }, "EUR"),
        setting("settings.checkSentTokens", true, { checkSentTokens }, { copy(checkSentTokens = false) }, false),
        setting("settings.useWebsockets", true, { useWebsockets }, { copy(useWebsockets = false) }, false),
        setting("settings.enablePaymentRequests", true, { enablePaymentRequests }, { copy(enablePaymentRequests = false) }, false),
        setting(
            "settings.receivePaymentRequestsAutomatically", true,
            { receivePaymentRequestsAutomatically }, { copy(receivePaymentRequestsAutomatically = false) }, false,
        ),
        setting("settings.showP2PKButtonInDrawer", false, { showP2PKButtonInDrawer }, { copy(showP2PKButtonInDrawer = true) }, true),
        setting("settings.checkIncomingInvoices", true, { checkIncomingInvoices }, { copy(checkIncomingInvoices = false) }, false),
        setting(
            "settings.periodicallyCheckIncomingInvoices", true,
            { periodicallyCheckIncomingInvoices }, { copy(periodicallyCheckIncomingInvoices = false) }, false,
        ),
        setting("settings.nostrRelays", relays, { nostrRelays }, { copy(nostrRelays = listOf("wss://r")) }, "[\"wss://r\"]", listOf("wss://r")),
        Pin("settings.nostrSignerType", "SEED", { nostrSignerType }, { nostrSignerType = "PRIVATE_KEY" }, "PRIVATE_KEY"),
        setting("settings.nostrMintBackupEnabled", true, { nostrMintBackupEnabled }, { copy(nostrMintBackupEnabled = false) }, false),
        setting("settings.amountDisplayPrimary", "fiat", { amountDisplayPrimary }, { copy(amountDisplayPrimary = "sats") }, "sats"),
        setting("settings.homeBalancePrimary", "sats", { homeBalancePrimary }, { copy(homeBalancePrimary = "fiat") }, "fiat"),
        setting("settings.homeBalanceUnit", "sat", { homeBalanceUnit }, { copy(homeBalanceUnit = "usd") }, "usd"),
        setting("settings.hideBalances", false, { hideBalances }, { copy(hideBalances = true) }, true),
        setting("settings.sentryEnabled", false, { sentryEnabled }, { copy(sentryEnabled = true) }, true),
        setting("settings.appLockEnabled", false, { appLockEnabled }, { copy(appLockEnabled = true) }, true),
        // Savings (docs/product/onchain-wallet.md): the remembered sources and the switch are the device's.
        setting(
            "settings.sendPrivacyPreference", PaymentPrivacy.Private,
            { sendPrivacyPreference }, { copy(sendPrivacyPreference = PaymentPrivacy.Standard) }, "standard", PaymentPrivacy.Standard,
        ),
        setting(
            "settings.receivePrivacyPreference", PaymentPrivacy.Private,
            { receivePrivacyPreference }, { copy(receivePrivacyPreference = PaymentPrivacy.Standard) }, "standard", PaymentPrivacy.Standard,
        ),
        Pin(
            "settings.onchain.savingsEnabled", null,
            { settings.onchainSavingsEnabled }, { update { copy(onchainSavingsEnabled = false) } }, "false", false,
        ),
        Pin(
            "settings.onchain.networkOverride", null,
            { settings.onchainNetworkOverride }, { update { copy(onchainNetworkOverride = "signet") } }, "signet",
        ),
        // …and these follow the wallet.
        setting(
            "settings.onchain.retainedNetworks", emptySet<String>(),
            { onchainRetainedNetworks }, { copy(onchainRetainedNetworks = setOf("signet", "bitcoin")) },
            "[\"bitcoin\",\"signet\"]", setOf("bitcoin", "signet"),
        ),
        setting(
            "settings.onchain.fundedNetworks", emptySet<String>(),
            { onchainFundedNetworks }, { copy(onchainFundedNetworks = setOf("signet")) }, "[\"signet\"]", setOf("signet"),
        ),
        setting(
            "settings.onchain.mintNetworks", emptyMap<String, String>(),
            { onchainMintNetworks }, { copy(onchainMintNetworks = mapOf("mint" to "signet")) },
            "{\"mint\":\"signet\"}", mapOf("mint" to "signet"),
        ),
        setting(
            "settings.onchain.probeQuoteIds", emptySet<String>(),
            { onchainProbeQuoteIds }, { copy(onchainProbeQuoteIds = setOf("q")) }, "[\"q\"]", setOf("q"),
        ),
        setting(
            "settings.onchain.pendingBroadcasts", emptySet<String>(),
            { onchainPendingBroadcasts }, { copy(onchainPendingBroadcasts = setOf("signet:t")) }, "[\"signet:t\"]", setOf("signet:t"),
        ),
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

    /** The pin of a setting that is published. */
    private fun setting(
        key: String,
        absent: Any,
        read: SettingsState.() -> Any,
        change: SettingsState.() -> SettingsState,
        stored: Any,
        value: Any = stored,
    ) = Pin(key, absent, { settings.read() }, { update(change) }, stored, value)

    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private lateinit var context: TestContext
    private lateinit var store: SettingsStore
    /** The file as the next launch finds it, not what this process remembers. */
    private val disk get() = DataStorePreferenceStore(killed(), "settings_store")

    @Before
    fun setUp() {
        context = TestContext(temporaryFolder.newFolder())
        store = SettingsStore(context)
    }

    private fun killed(): TestContext = runBlocking {
        store.awaitSaved()
        context.killed()
    }

    private fun put(key: String, value: Any?) =
        DataStorePreferenceStore(context, "settings_store").restore(PreferenceSnapshot(setOf(key), listOfNotNull(value).associateBy { key }))

    @Test
    fun everySettingHasItsDefaultUntilItIsWritten() {
        pins.forEach { pin -> assertEquals(pin.key, pin.absent, pin.read(store)) }
        assertEquals(true, store.settings.checkPendingOnStartup)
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
            assertEquals(pin.key, pin.value, pin.read(SettingsStore(killed())))
        }
        put("settings.checkPendingOnStartup", false)
        assertEquals(false, store.settings.checkPendingOnStartup)
    }

    @Test
    fun thePublishedSettingsStartFromWhatIsStored() {
        val defaults = SettingsManager(store).state.value
        assertEquals(relays, defaults.nostrRelays)
        assertEquals("USD", defaults.bitcoinPriceCurrency)

        pins.forEach { pin -> put(pin.key, pin.stored) }
        put("settings.checkPendingOnStartup", false)
        val settings = SettingsManager(store).state.value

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
    fun aChangeStartsFromWhatIsStoredAndWritesOnlyWhatIsDifferent() {
        val manager = SettingsManager(store)
        store.nostrSignerType = "PRIVATE_KEY"

        manager.update { copy(useWebsockets = false, homeBalanceUnit = "sat") }

        assertEquals(mapOf("settings.nostrSignerType" to "PRIVATE_KEY", "settings.useWebsockets" to false), disk.all())
        assertEquals("PRIVATE_KEY", manager.state.value.nostrSignerType)
        assertEquals(false, manager.state.value.useWebsockets)
    }

    @Test
    fun theFiatSettingsAndTheirPriceSettingsChangeTogether() {
        val manager = SettingsManager(store)
        manager.setShowFiatBalance(true)
        manager.setBitcoinPriceCurrency("chf")
        manager.setBitcoinPriceCurrency("not a currency")

        assertEquals(
            mapOf(
                "settings.showFiatBalance" to true,
                "price.enabled" to true,
                "settings.bitcoinPriceCurrency" to "CHF",
                "price.currencyCode" to "CHF",
            ),
            disk.all(),
        )
        assertEquals("CHF", manager.state.value.bitcoinPriceCurrency)
    }

    @Test
    fun anAmountOrderThatIsNotKnownShowsFiat() {
        put("settings.amountDisplayPrimary", "other")
        put("settings.homeBalancePrimary", " SATS ")
        val settings = SettingsManager(store).state.value
        assertEquals("fiat", settings.amountDisplayPrimary)
        assertEquals("sats", settings.homeBalancePrimary)
    }

    @Test
    fun emptiedRelaysStayEmptyAndUnreadableOnesAreTheDefaults() {
        store.update { copy(nostrRelays = emptyList()) }
        assertEquals("[]", disk.string("settings.nostrRelays"))
        assertEquals(emptyList<String>(), store.settings.nostrRelays)
        put("settings.nostrRelays", "not a list")
        assertEquals(relays, store.settings.nostrRelays)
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
        store.update { copy(showFiatBalance = true, bitcoinPriceCurrency = "CHF") }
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
            settingsState = SettingsManager(store).state,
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

    @Test
    fun aCustomOnchainServerIsStoredPerNetworkAndPublished() {
        val manager = SettingsManager(store)
        manager.setOnchainServer("signet", "esplora|https://example.org/api")
        assertEquals(mapOf("settings.onchain.server.signet" to "esplora|https://example.org/api"), disk.all())
        assertEquals(mapOf("signet" to "esplora|https://example.org/api"), SettingsManager(SettingsStore(killed())).state.value.onchainServers)
        manager.setOnchainServer("signet", null)
        assertEquals(emptyMap<String, Any>(), disk.all())
    }

    @Test
    fun theSharedPrivacyValueOfAnEarlierVersionMovesIntoBothDirections() {
        put("settings.privatePaymentsDefault", false)
        // The next launch, which finds it.
        context = killed()
        store = SettingsStore(context)
        val settings = SettingsManager(store).state.value
        assertEquals(PaymentPrivacy.Standard, settings.sendPrivacyPreference)
        assertEquals(PaymentPrivacy.Standard, settings.receivePrivacyPreference)
        assertEquals(
            mapOf("settings.sendPrivacyPreference" to "standard", "settings.receivePrivacyPreference" to "standard"),
            disk.all(),
        )
    }

    /** `WalletScopedStoresTest` proves that these two lists name every key. */
    @Test
    fun everyStoredSettingIsPinned() {
        val stores = WalletScopedFixture(temporaryFolder.newFolder()).registry.components
            .flatMap(WalletScopedComponent::stores) + deviceScopedStores.map(DeviceScopedStore::store)
        val settings = stores.filter { it.kind == Kind.Key && it.preferenceFile == "settings_store" && !it.isPrefix }
        val pinned = pins.map(Pin::key).filterNot { it.startsWith("price.cached") } +
            // Only ever read.
            "settings.checkPendingOnStartup" +
            listOf("settings.p2pkKeys", "settings.p2pkPendingDeletionIds")
        // Only ever cleared: an older version wrote it.
        assertEquals(pinned.toSet() + "cashuRequests.processedNIP17Ids.v1", settings.map(PersistentStore::name).toSet())
    }
}
