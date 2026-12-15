package com.cashu.me.Core

import android.content.Context
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import com.cashu.me.Core.Protocols.StorageKeys
import com.cashu.me.Core.Rails.PaymentPrivacy
import com.cashu.me.Models.P2PKKeyInfo

interface NostrSignerSettings {
    var nostrSignerType: String
}

class SettingsStore(
    context: Context,
    storeName: String = "settings_store",
) : NostrSignerSettings, PriceSettingsStore {
    companion object {
        val defaultNostrRelays = listOf(
            "wss://relay.damus.io",
            "wss://nos.lol",
            "wss://relay.primal.net",
        )
    }

    private val store = DataStorePreferenceStore(context.applicationContext, storeName)
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    internal fun <T> withReadSnapshot(block: () -> T): T = store.withReadSnapshot(block)

    var useBitcoinSymbol: Boolean
        get() = store.boolean(StorageKeys.settingsUseBitcoinSymbol, true)
        set(value) = store.putBoolean(StorageKeys.settingsUseBitcoinSymbol, value)

    override var showFiatBalance: Boolean
        get() = store.boolean(StorageKeys.settingsShowFiatBalance, false)
        set(value) = store.putBoolean(StorageKeys.settingsShowFiatBalance, value)

    override var bitcoinPriceCurrency: String
        get() = store.string(StorageKeys.settingsBitcoinPriceCurrency) ?: "USD"
        set(value) = store.putString(StorageKeys.settingsBitcoinPriceCurrency, value)

    var checkPendingOnStartup: Boolean
        get() = store.boolean(StorageKeys.settingsCheckPendingOnStartup, true)
        set(value) = store.putBoolean(StorageKeys.settingsCheckPendingOnStartup, value)

    var checkSentTokens: Boolean
        get() = store.boolean(StorageKeys.settingsCheckSentTokens, true)
        set(value) = store.putBoolean(StorageKeys.settingsCheckSentTokens, value)

    var useWebsockets: Boolean
        get() = store.boolean(StorageKeys.settingsUseWebsockets, true)
        set(value) = store.putBoolean(StorageKeys.settingsUseWebsockets, value)

    var enablePaymentRequests: Boolean
        get() = store.boolean(StorageKeys.settingsEnablePaymentRequests, true)
        set(value) = store.putBoolean(StorageKeys.settingsEnablePaymentRequests, value)

    var receivePaymentRequestsAutomatically: Boolean
        get() = store.boolean(StorageKeys.settingsReceivePaymentRequestsAutomatically, true)
        set(value) = store.putBoolean(StorageKeys.settingsReceivePaymentRequestsAutomatically, value)

    var showP2PKButtonInDrawer: Boolean
        get() = store.boolean(StorageKeys.settingsShowP2PKButtonInDrawer, false)
        set(value) = store.putBoolean(StorageKeys.settingsShowP2PKButtonInDrawer, value)

    var amountDisplayPrimary: String
        get() = store.string(StorageKeys.settingsAmountDisplayPrimary) ?: "fiat"
        set(value) = store.putString(StorageKeys.settingsAmountDisplayPrimary, value)

    var homeBalancePrimary: String
        get() = store.string(StorageKeys.settingsHomeBalancePrimary) ?: "sats"
        set(value) = store.putString(StorageKeys.settingsHomeBalancePrimary, value)

    var homeBalanceUnit: String
        get() = store.string(StorageKeys.settingsHomeBalanceUnit) ?: "sat"
        set(value) = store.putString(StorageKeys.settingsHomeBalanceUnit, value)

    /**
     * Private mode for the home balance and the History list. A device
     * preference like [homeBalancePrimary], so it is not wallet-scoped.
     */
    var hideBalances: Boolean
        get() = store.boolean(StorageKeys.settingsHideBalances, false)
        set(value) = store.putBoolean(StorageKeys.settingsHideBalances, value)

    /** The privacy Send starts with (docs/product/onchain-wallet.md §1); private by default. */
    var sendPrivacyPreference: PaymentPrivacy
        get() = PrivacyPreferences.decode(store.string(StorageKeys.settingsSendPrivacyPreference))
        set(value) = store.putString(StorageKeys.settingsSendPrivacyPreference, PrivacyPreferences.encode(value))

    /** The privacy Receive's on-chain address starts with; private by default. */
    var receivePrivacyPreference: PaymentPrivacy
        get() = PrivacyPreferences.decode(store.string(StorageKeys.settingsReceivePrivacyPreference))
        set(value) = store.putString(StorageKeys.settingsReceivePrivacyPreference, PrivacyPreferences.encode(value))

    /**
     * Moves the one Boolean both directions shared into each direction's own
     * preference (only where that one isn't set yet), then removes it.
     */
    fun migrateLegacyPrivacyPreference() {
        val legacy = store.all()[StorageKeys.settingsPrivatePaymentsDefault] as? Boolean ?: return
        val migration = PrivacyPreferences.migrate(
            send = store.string(StorageKeys.settingsSendPrivacyPreference),
            receive = store.string(StorageKeys.settingsReceivePrivacyPreference),
            legacyPrivate = legacy,
        )
        store.putString(StorageKeys.settingsSendPrivacyPreference, migration.send)
        store.putString(StorageKeys.settingsReceivePrivacyPreference, migration.receive)
        store.remove(StorageKeys.settingsPrivatePaymentsDefault)
    }

    /** Network-detection probe quotes, hidden until Receive shows them. */
    var onchainProbeQuoteIds: Set<String>
        get() = loadList(StorageKeys.settingsOnchainProbeQuoteIds, String.serializer()).toSet()
        set(value) {
            if (value.isEmpty()) {
                store.remove(StorageKeys.settingsOnchainProbeQuoteIds)
            } else {
                saveList(StorageKeys.settingsOnchainProbeQuoteIds, String.serializer(), value.sorted())
            }
        }

    /** Each on-chain mint's detected network: mint key → network raw name. */
    var onchainMintNetworks: Map<String, String>
        get() = store.string(StorageKeys.settingsOnchainMintNetworks)?.let { raw ->
            runCatching { json.decodeFromString(MintNetworksSerializer, raw) }.getOrNull()
        }.orEmpty()
        set(value) {
            if (value.isEmpty()) {
                store.remove(StorageKeys.settingsOnchainMintNetworks)
            } else {
                store.putString(StorageKeys.settingsOnchainMintNetworks, json.encodeToString(MintNetworksSerializer, value.toSortedMap()))
            }
        }

    /** Settings → Bitcoin → Server, per network raw name; absent uses the network's default. */
    fun onchainServer(networkRaw: String): String? =
        store.string(StorageKeys.settingsOnchainServerPrefix + networkRaw)

    fun setOnchainServer(networkRaw: String, encoded: String?) {
        val key = StorageKeys.settingsOnchainServerPrefix + networkRaw
        if (encoded == null) store.remove(key) else store.putString(key, encoded)
    }

    /** User preference from Settings → Savings → "Enable savings"; null = default/automatic. */
    var onchainSavingsEnabled: Boolean?
        get() = when (store.string(StorageKeys.settingsOnchainSavingsEnabled)) {
            "true" -> true
            "false" -> false
            else -> null
        }
        set(value) = if (value == null) {
            store.remove(StorageKeys.settingsOnchainSavingsEnabled)
        } else {
            store.putString(StorageKeys.settingsOnchainSavingsEnabled, value.toString())
        }

    var onchainNetworkOverride: String?
        get() = store.string(StorageKeys.settingsOnchainNetworkOverride)
        set(value) = if (value == null) {
            store.remove(StorageKeys.settingsOnchainNetworkOverride)
        } else {
            store.putString(StorageKeys.settingsOnchainNetworkOverride, value)
        }

    var onchainRetainedNetworks: Set<String>
        get() = loadList(StorageKeys.settingsOnchainRetainedNetworks, String.serializer()).toSet()
        set(value) {
            if (value.isEmpty()) {
                store.remove(StorageKeys.settingsOnchainRetainedNetworks)
            } else {
                saveList(StorageKeys.settingsOnchainRetainedNetworks, String.serializer(), value.sorted())
            }
        }

    var onchainFundedNetworks: Set<String>
        get() = loadList(StorageKeys.settingsOnchainFundedNetworks, String.serializer()).toSet()
        set(value) {
            if (value.isEmpty()) {
                store.remove(StorageKeys.settingsOnchainFundedNetworks)
            } else {
                saveList(StorageKeys.settingsOnchainFundedNetworks, String.serializer(), value.sorted())
            }
        }

    /** Wallet-scoped: signed on-chain broadcasts whose outcome is still unknown ("network:txid"). */
    var onchainPendingBroadcasts: Set<String>
        get() = loadList(StorageKeys.settingsOnchainPendingBroadcasts, String.serializer()).toSet()
        set(value) {
            if (value.isEmpty()) {
                store.remove(StorageKeys.settingsOnchainPendingBroadcasts)
            } else {
                saveList(StorageKeys.settingsOnchainPendingBroadcasts, String.serializer(), value.sorted())
            }
        }

    var sentryEnabled: Boolean
        get() = store.boolean(StorageKeys.settingsSentryEnabled, false)
        set(value) = store.putBoolean(StorageKeys.settingsSentryEnabled, value)

    var appLockEnabled: Boolean
        get() = store.boolean(StorageKeys.settingsAppLockEnabled, false)
        set(value) = store.putBoolean(StorageKeys.settingsAppLockEnabled, value)

    var onboardingCompleted: Boolean
        get() = store.boolean(StorageKeys.onboardingCompleted, false)
        set(value) = store.putBoolean(StorageKeys.onboardingCompleted, value)

    var walletRestoreIncomplete: Boolean
        get() = store.boolean(StorageKeys.walletRestoreIncomplete, false)
        set(value) = store.putBoolean(StorageKeys.walletRestoreIncomplete, value)

    val hasOnboardingCompletionMarker: Boolean
        get() = StorageKeys.onboardingCompleted in store.keys()

    var checkIncomingInvoices: Boolean
        get() = store.boolean(StorageKeys.settingsCheckIncomingInvoices, true)
        set(value) = store.putBoolean(StorageKeys.settingsCheckIncomingInvoices, value)

    var periodicallyCheckIncomingInvoices: Boolean
        get() = store.boolean(StorageKeys.settingsPeriodicallyCheckIncomingInvoices, true)
        set(value) = store.putBoolean(StorageKeys.settingsPeriodicallyCheckIncomingInvoices, value)

    override var nostrSignerType: String
        get() = store.string(StorageKeys.settingsNostrSignerType) ?: "SEED"
        set(value) = store.putString(StorageKeys.settingsNostrSignerType, value)

    /**
     * The configured relay list. Defaults are seeded only when the key has never
     * been written — an explicitly emptied list persists as `[]` and stays empty,
     * so removing your last relay actually sticks. Every consumer already reports
     * "no relays configured" rather than failing silently.
     */
    var nostrRelays: List<String>
        get() {
            val raw = store.string(StorageKeys.settingsNostrRelays) ?: return defaultNostrRelays
            return runCatching {
                json.decodeFromString(ListSerializer(String.serializer()), raw)
            }.getOrDefault(defaultNostrRelays)
        }
        set(value) = saveList(StorageKeys.settingsNostrRelays, String.serializer(), value)

    var nostrMintBackupEnabled: Boolean
        get() = store.boolean(StorageKeys.settingsNostrMintBackupEnabled, true)
        set(value) = store.putBoolean(StorageKeys.settingsNostrMintBackupEnabled, value)

    var nostrMintBackupLastBackupDate: Long?
        get() = store.long(StorageKeys.walletNostrMintBackupLastBackupDate, Long.MIN_VALUE)
            .takeIf { it != Long.MIN_VALUE }
        set(value) = if (value == null) {
            store.remove(StorageKeys.walletNostrMintBackupLastBackupDate)
        } else {
            store.putLong(StorageKeys.walletNostrMintBackupLastBackupDate, value)
        }

    var nwcEnabled: Boolean
        get() = store.boolean(StorageKeys.nwcEnabled, false)
        set(value) = store.putBoolean(StorageKeys.nwcEnabled, value)

    var nwcSelectedMint: String?
        get() = store.string(StorageKeys.nwcSelectedMint)
        set(value) = store.putString(StorageKeys.nwcSelectedMint, value)

    var nwcBudgetSats: Long?
        get() = store.long(StorageKeys.nwcBudgetSats, Long.MIN_VALUE)
            .takeIf { it != Long.MIN_VALUE }
        set(value) = if (value == null) {
            store.putLong(StorageKeys.nwcBudgetSats, Long.MIN_VALUE)
        } else {
            store.putLong(StorageKeys.nwcBudgetSats, value)
        }

    var p2pkKeys: List<P2PKKeyInfo>
        get() = loadList(StorageKeys.settingsP2PKKeys, P2PKKeyInfo.serializer())
        set(value) = saveP2PKKeys(value)

    internal fun saveP2PKKeys(
        keys: List<P2PKKeyInfo>,
        preservingLegacySecrets: Map<String, String> = emptyMap(),
    ) {
        val records = keys.map { key ->
            P2PKSettingsRecord(
                id = key.id,
                publicKey = key.publicKey,
                label = key.label,
                createdAtEpochMillis = key.createdAtEpochMillis,
                used = key.used,
                usedCount = key.usedCount,
                privateKey = preservingLegacySecrets[key.id],
            )
        }
        saveList(StorageKeys.settingsP2PKKeys, P2PKSettingsRecord.serializer(), records)
    }

    internal var p2pkPendingDeletionIds: Set<String>
        get() = loadList(StorageKeys.settingsP2PKPendingDeletionIds, String.serializer()).toSet()
        set(value) {
            if (value.isEmpty()) {
                store.remove(StorageKeys.settingsP2PKPendingDeletionIds)
            } else {
                saveList(StorageKeys.settingsP2PKPendingDeletionIds, String.serializer(), value.sorted())
            }
        }

    internal fun loadP2PKKeysWithLegacySecrets(): List<LegacyP2PKKeyRecord> =
        LegacySettingsSecretParser.p2pkKeys(store.string(StorageKeys.settingsP2PKKeys))

    internal fun clearLegacyNwcPrototypeSettings() {
        store.removeKeys(
            listOf(
                StorageKeys.legacySettingsEnableNwc,
                StorageKeys.legacySettingsNwcConnections,
            ),
        )
    }

    internal fun snapshotWalletScopedData(): PreferenceSnapshot = store.snapshot(walletScopedKeys)

    internal fun restoreWalletScopedData(snapshot: PreferenceSnapshot) {
        store.restore(snapshot)
    }

    fun clearWalletScopedData() {
        store.removeKeys(walletScopedKeys)
        store.removePrefix(listOf(StorageKeys.nwcDataPrefix))
    }

    fun resetNostrRelaysToDefault() {
        nostrRelays = defaultNostrRelays
    }

    override var priceEnabled: Boolean
        get() = store.boolean(StorageKeys.priceEnabled, showFiatBalance)
        set(value) = store.putBoolean(StorageKeys.priceEnabled, value)

    override var priceCurrencyCode: String
        get() = store.string(StorageKeys.priceCurrencyCode) ?: bitcoinPriceCurrency
        set(value) = store.putString(StorageKeys.priceCurrencyCode, value.uppercase())

    override fun cachedPrice(currency: String): Double? {
        val normalized = currency.uppercase()
        val key = StorageKeys.priceCachedBTC(normalized)
        store.string(key)?.toDoubleOrNull()?.let {
            store.removeKeys(listOf(StorageKeys.priceCachedBTC))
            return it
        }

        val legacy = store.string(StorageKeys.priceCachedBTC)?.toDoubleOrNull() ?: return null
        store.putString(key, legacy.toString())
        store.removeKeys(listOf(StorageKeys.priceCachedBTC))
        return legacy
    }

    override fun setCachedPrice(price: Double, currency: String) {
        val normalized = currency.uppercase()
        store.putString(StorageKeys.priceCachedBTC(normalized), price.toString())
    }

    override fun cachedPriceDate(currency: String): Long? {
        val normalized = currency.uppercase()
        val key = StorageKeys.priceCachedBTCDate(normalized)
        val dated = store.long(key, Long.MIN_VALUE)
        if (dated != Long.MIN_VALUE) {
            store.removeKeys(listOf(StorageKeys.priceCachedBTCDate))
            return dated
        }
        val legacy = store.long(StorageKeys.priceCachedBTCDate, Long.MIN_VALUE)
        if (legacy == Long.MIN_VALUE) return null
        store.putLong(key, legacy)
        store.removeKeys(listOf(StorageKeys.priceCachedBTCDate))
        return legacy
    }

    override fun setCachedPriceDate(epochMillis: Long, currency: String) {
        val normalized = currency.uppercase()
        store.putLong(StorageKeys.priceCachedBTCDate(normalized), epochMillis)
    }

    private fun <T> loadList(key: String, serializer: KSerializer<T>): List<T> {
        val raw = store.string(key) ?: return emptyList()
        return runCatching { json.decodeFromString(ListSerializer(serializer), raw) }.getOrDefault(emptyList())
    }

    private fun <T> saveList(key: String, serializer: KSerializer<T>, values: List<T>) {
        store.putString(key, json.encodeToString(ListSerializer(serializer), values))
    }

    private val walletScopedKeys = setOf(
        StorageKeys.settingsEnablePaymentRequests,
        StorageKeys.settingsReceivePaymentRequestsAutomatically,
        StorageKeys.settingsP2PKKeys,
        StorageKeys.settingsP2PKPendingDeletionIds,
        StorageKeys.settingsNostrSignerType,
        StorageKeys.settingsNostrMintBackupEnabled,
        StorageKeys.cashuRequestsProcessedNip17Ids,
        StorageKeys.walletNostrMintBackupLastBackupDate,
        StorageKeys.nwcEnabled,
        StorageKeys.nwcSelectedMint,
        StorageKeys.nwcBudgetSats,
        StorageKeys.onboardingCompleted,
        StorageKeys.walletRestoreIncomplete,
        // Follows the seed: another wallet's on-chain history must not keep
        // the rail on.
        StorageKeys.settingsOnchainRetainedNetworks,
        StorageKeys.settingsOnchainFundedNetworks,
        StorageKeys.settingsOnchainMintNetworks,
        StorageKeys.settingsOnchainProbeQuoteIds,
        StorageKeys.settingsOnchainPendingBroadcasts,
    )
}

private val MintNetworksSerializer = MapSerializer(String.serializer(), String.serializer())

/**
 * The stored form of the per-direction privacy preferences and the migration
 * from the shared Boolean that preceded them (pure, unit tested).
 */
internal object PrivacyPreferences {
    private const val Private = "private"
    private const val Standard = "standard"

    fun encode(privacy: PaymentPrivacy): String = if (privacy.isPrivate) Private else Standard

    /** Anything but "standard" reads private: the default, and the safe side. */
    fun decode(raw: String?): PaymentPrivacy = if (raw == Standard) PaymentPrivacy.Standard else PaymentPrivacy.Private

    data class Migration(val send: String, val receive: String)

    /** A direction already set keeps its value; an unset one takes the legacy Boolean. */
    fun migrate(send: String?, receive: String?, legacyPrivate: Boolean): Migration {
        val legacy = encode(PaymentPrivacy.of(legacyPrivate))
        return Migration(send = send ?: legacy, receive = receive ?: legacy)
    }
}

@Serializable
private data class P2PKSettingsRecord(
    val id: String,
    val publicKey: String,
    val label: String,
    val createdAtEpochMillis: Long,
    val used: Boolean,
    val usedCount: Int,
    val privateKey: String? = null,
)

internal data class LegacyP2PKKeyRecord(
    val metadata: P2PKKeyInfo,
    val privateKey: String,
    val shouldRewriteMetadata: Boolean,
) {
    val hasLegacySecret: Boolean get() = privateKey.isNotBlank()
}

internal object LegacySettingsSecretParser {
    private val json = Json { ignoreUnknownKeys = true }

    fun p2pkKeys(raw: String?): List<LegacyP2PKKeyRecord> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            json.parseToJsonElement(raw).jsonArray.mapNotNull { element ->
                val fields = element.jsonObject
                val publicKey = fields.string("publicKey") ?: return@mapNotNull null
                val id = fields.string("id") ?: java.util.UUID.randomUUID().toString()
                val hasLabel = "label" in fields
                val hasCreatedAt = "createdAtEpochMillis" in fields
                val metadata = P2PKKeyInfo(
                    id = id,
                    publicKey = publicKey,
                    label = fields.string("label") ?: "P2PK key",
                    createdAtEpochMillis = fields.long("createdAtEpochMillis") ?: System.currentTimeMillis(),
                    used = fields.boolean("used") ?: false,
                    usedCount = fields.long("usedCount")?.toInt() ?: 0,
                )
                LegacyP2PKKeyRecord(
                    metadata = metadata,
                    privateKey = fields.string("privateKey").orEmpty(),
                    shouldRewriteMetadata = !hasLabel || !hasCreatedAt || "privateKey" in fields,
                )
            }
        }.getOrDefault(emptyList())
    }

    private fun Map<String, JsonElement>.string(key: String): String? =
        get(key)?.jsonPrimitive?.contentOrNull

    private fun Map<String, JsonElement>.long(key: String): Long? =
        get(key)?.jsonPrimitive?.longOrNull

    private fun Map<String, JsonElement>.boolean(key: String): Boolean? =
        get(key)?.jsonPrimitive?.booleanOrNull
}
