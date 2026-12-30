package com.cashu.me.settings

import android.content.Context
import kotlin.reflect.KProperty
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.nullable
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import com.cashu.me.format.AmountDisplayPrimary
import com.cashu.me.format.PriceSettingsStore
import com.cashu.me.model.P2PKKeyInfo
import com.cashu.me.rails.PaymentPrivacy
import com.cashu.me.rails.onchain.OnchainNetwork
import com.cashu.me.storage.DataStorePreferenceStore
import com.cashu.me.storage.PreferenceSnapshot
import com.cashu.me.storage.StorageKeys

/**
 * The settings that are published, each declared here once: the key it is stored
 * under, its type, and its value when nothing is stored.
 */
@Serializable
data class SettingsState(
    @SerialName(StorageKeys.settingsUseBitcoinSymbol)
    val useBitcoinSymbol: Boolean = true,
    @SerialName(StorageKeys.settingsShowFiatBalance)
    val showFiatBalance: Boolean = false,
    @SerialName(StorageKeys.settingsBitcoinPriceCurrency)
    val bitcoinPriceCurrency: String = "USD",
    @SerialName(StorageKeys.settingsCheckPendingOnStartup)
    val checkPendingOnStartup: Boolean = true,
    @SerialName(StorageKeys.settingsCheckSentTokens)
    val checkSentTokens: Boolean = true,
    @SerialName(StorageKeys.settingsUseWebsockets)
    val useWebsockets: Boolean = true,
    @SerialName(StorageKeys.settingsEnablePaymentRequests)
    val enablePaymentRequests: Boolean = true,
    @SerialName(StorageKeys.settingsReceivePaymentRequestsAutomatically)
    val receivePaymentRequestsAutomatically: Boolean = true,
    @SerialName(StorageKeys.settingsShowP2PKButtonInDrawer)
    val showP2PKButtonInDrawer: Boolean = false,
    @SerialName(StorageKeys.settingsAmountDisplayPrimary)
    @Serializable(with = StoredAmountDisplayPrimary::class)
    val amountDisplayPrimary: String = "fiat",
    @SerialName(StorageKeys.settingsHomeBalancePrimary)
    @Serializable(with = StoredAmountDisplayPrimary::class)
    val homeBalancePrimary: String = "sats",
    @SerialName(StorageKeys.settingsHomeBalanceUnit)
    val homeBalanceUnit: String = "sat",
    /**
     * Private mode for the home balance and the History list. A device
     * preference like [homeBalancePrimary], so it is not wallet-scoped.
     */
    @SerialName(StorageKeys.settingsHideBalances)
    val hideBalances: Boolean = false,
    @SerialName(StorageKeys.settingsSentryEnabled)
    val sentryEnabled: Boolean = false,
    @SerialName(StorageKeys.settingsAppLockEnabled)
    val appLockEnabled: Boolean = false,
    @SerialName(StorageKeys.settingsCheckIncomingInvoices)
    val checkIncomingInvoices: Boolean = true,
    @SerialName(StorageKeys.settingsPeriodicallyCheckIncomingInvoices)
    val periodicallyCheckIncomingInvoices: Boolean = true,
    @SerialName(StorageKeys.settingsNostrSignerType)
    val nostrSignerType: String = "SEED",
    /**
     * The configured relay list. Defaults are seeded only when the key has never
     * been written — an explicitly emptied list persists as `[]` and stays empty,
     * so removing your last relay actually sticks. Every consumer already reports
     * "no relays configured" rather than failing silently.
     */
    @SerialName(StorageKeys.settingsNostrRelays)
    @Serializable(with = StoredNostrRelays::class)
    val nostrRelays: List<String> = SettingsStore.defaultNostrRelays,
    @SerialName(StorageKeys.settingsNostrMintBackupEnabled)
    val nostrMintBackupEnabled: Boolean = true,
    /** The privacy Send starts with; Settings → Savings → Sending (docs/product/onchain-wallet.md §1). */
    @SerialName(StorageKeys.settingsSendPrivacyPreference)
    @Serializable(with = StoredPrivacy::class)
    val sendPrivacyPreference: PaymentPrivacy = PaymentPrivacy.Private,
    /** The privacy Receive's on-chain address starts with; … → Receiving. */
    @SerialName(StorageKeys.settingsReceivePrivacyPreference)
    @Serializable(with = StoredPrivacy::class)
    val receivePrivacyPreference: PaymentPrivacy = PaymentPrivacy.Private,
    /**
     * Network raw name → encoded custom server (Settings → Savings → Server).
     * One key per network, under [StorageKeys.settingsOnchainServerPrefix], so
     * it is read and written by [SettingsStore] itself.
     */
    @Transient
    val onchainServers: Map<String, String> = emptyMap(),
    /** The Settings → Savings switch (null = never touched, which means on). */
    @SerialName(StorageKeys.settingsOnchainSavingsEnabled)
    @Serializable(with = StoredOptionalBoolean::class)
    val onchainSavingsEnabled: Boolean? = null,
    /** Debug builds only: developer network override. */
    @SerialName(StorageKeys.settingsOnchainNetworkOverride)
    val onchainNetworkOverride: String? = null,
    @SerialName(StorageKeys.settingsOnchainRetainedNetworks)
    @Serializable(with = StoredStringSet::class)
    val onchainRetainedNetworks: Set<String> = emptySet(),
    /** Networks whose on-chain wallet held a balance at its last sync: never hidden. */
    @SerialName(StorageKeys.settingsOnchainFundedNetworks)
    @Serializable(with = StoredStringSet::class)
    val onchainFundedNetworks: Set<String> = emptySet(),
    /** Each on-chain mint's network, read from its deposit address: mint key → network raw name. */
    @SerialName(StorageKeys.settingsOnchainMintNetworks)
    @Serializable(with = StoredStringMap::class)
    val onchainMintNetworks: Map<String, String> = emptyMap(),
    /** Quotes created only to read a mint's network: never shown until Receive uses them. */
    @SerialName(StorageKeys.settingsOnchainProbeQuoteIds)
    @Serializable(with = StoredStringSet::class)
    val onchainProbeQuoteIds: Set<String> = emptySet(),
    /** Wallet-scoped: signed on-chain broadcasts whose outcome is still unknown ("network:txid"). */
    @SerialName(StorageKeys.settingsOnchainPendingBroadcasts)
    @Serializable(with = StoredStringSet::class)
    val onchainPendingBroadcasts: Set<String> = emptySet(),
)

/** Anything but "standard" reads private: the default, and the safe side. */
private object StoredPrivacy : KSerializer<PaymentPrivacy> {
    override val descriptor = PrimitiveSerialDescriptor("PaymentPrivacy", PrimitiveKind.STRING)
    override fun serialize(encoder: Encoder, value: PaymentPrivacy) =
        encoder.encodeString(PrivacyPreferences.encode(value))
    override fun deserialize(decoder: Decoder) = PrivacyPreferences.decode(decoder.decodeString())
}

/** "true" or "false" as text; null removes the key. Anything else counts as nothing stored. */
private object StoredOptionalBoolean : KSerializer<Boolean?> {
    override val descriptor = PrimitiveSerialDescriptor("OptionalBoolean", PrimitiveKind.STRING).nullable
    override fun serialize(encoder: Encoder, value: Boolean?) =
        if (value == null) encoder.encodeNull() else encoder.encodeString(value.toString())
    override fun deserialize(decoder: Decoder): Boolean? = decoder.decodeString().toBooleanStrictOrNull()
}

/** A sorted JSON list as text. A text that cannot be read counts as empty. */
private object StoredStringSet : KSerializer<Set<String>> {
    private val list = ListSerializer(String.serializer())
    override val descriptor = PrimitiveSerialDescriptor("StringSet", PrimitiveKind.STRING)
    override fun serialize(encoder: Encoder, value: Set<String>) =
        encoder.encodeString(Json.encodeToString(list, value.sorted()))
    override fun deserialize(decoder: Decoder): Set<String> =
        runCatching { Json.decodeFromString(list, decoder.decodeString()).toSet() }.getOrDefault(emptySet())
}

/** A JSON object of texts, sorted by key. A text that cannot be read counts as empty. */
private object StoredStringMap : KSerializer<Map<String, String>> {
    private val map = MapSerializer(String.serializer(), String.serializer())
    override val descriptor = PrimitiveSerialDescriptor("StringMap", PrimitiveKind.STRING)
    override fun serialize(encoder: Encoder, value: Map<String, String>) =
        encoder.encodeString(Json.encodeToString(map, value.toSortedMap()))
    override fun deserialize(decoder: Decoder): Map<String, String> =
        runCatching { Json.decodeFromString(map, decoder.decodeString()) }.getOrDefault(emptyMap())
}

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

/** An order that is not known reads as fiat first. */
private object StoredAmountDisplayPrimary : KSerializer<String> {
    override val descriptor = PrimitiveSerialDescriptor("AmountDisplayPrimary", PrimitiveKind.STRING)
    override fun serialize(encoder: Encoder, value: String) = encoder.encodeString(value)
    override fun deserialize(decoder: Decoder) = AmountDisplayPrimary.fromRaw(decoder.decodeString()).rawValue
}

/** The list as JSON text. A text that cannot be read counts as nothing stored. */
private object StoredNostrRelays : KSerializer<List<String>> {
    private val list = ListSerializer(String.serializer())
    override val descriptor = PrimitiveSerialDescriptor("NostrRelays", PrimitiveKind.STRING)
    override fun serialize(encoder: Encoder, value: List<String>) =
        encoder.encodeString(Json.encodeToString(list, value))
    override fun deserialize(decoder: Decoder): List<String> {
        val stored = decoder.decodeString()
        return runCatching { Json.decodeFromString(list, stored) }.getOrDefault(SettingsStore.defaultNostrRelays)
    }
}

/** A value that is stored but not in [SettingsState]. */
private class Pref<T>(private val read: () -> T, private val write: (T) -> Unit) {
    operator fun getValue(store: Any?, property: KProperty<*>): T = read()
    operator fun setValue(store: Any?, property: KProperty<*>, value: T) = write(value)
}

interface NostrSignerSettings {
    var nostrSignerType: String

    /** Returns once the signer is on disk, and throws when that fails. Not for the main thread. */
    fun commitNostrSignerType(value: String) { nostrSignerType = value }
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

        /** What a screen shows of the device keys. The keys themselves are secrets. */
        internal val p2pkDataKeys = setOf(
            StorageKeys.settingsP2PKKeys,
            StorageKeys.settingsP2PKPendingDeletionIds,
        )

        /** Reset with the wallet. Every other key here is device-scoped. */
        internal val walletScopedKeys = setOf(
            StorageKeys.settingsEnablePaymentRequests,
            StorageKeys.settingsReceivePaymentRequestsAutomatically,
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
        ) + p2pkDataKeys

        /** Every network a custom on-chain server can be stored for. */
        private val onchainNetworkNames: List<String> = OnchainNetwork.entries.map { it.raw }
    }

    private val store = DataStorePreferenceStore(context.applicationContext, storeName)
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    internal fun <T> withReadSnapshot(block: () -> T): T = store.withReadSnapshot(block)

    internal suspend fun awaitSaved() = store.awaitSaved()

    /** The published settings as they are stored now. */
    internal val settings: SettingsState
        get() = store.withReadSnapshot {
            store.decode(SettingsState.serializer()).copy(
                onchainServers = onchainNetworkNames.mapNotNull { network ->
                    onchainServer(network)?.let { network to it }
                }.toMap(),
            )
        }

    /** Changes the settings as they are stored now, and writes the ones that [change] makes different. */
    @Synchronized
    internal fun update(change: SettingsState.() -> SettingsState): SettingsState {
        val stored = settings
        store.putChanges(SettingsState.serializer(), stored, stored.change())
        return settings
    }

    /** Written also when it is the default: a replaced wallet starts with the signer from its seed. */
    override var nostrSignerType: String
        get() = settings.nostrSignerType
        set(value) = store.putString(StorageKeys.settingsNostrSignerType, value)

    override fun commitNostrSignerType(value: String) =
        store.commit { putString(StorageKeys.settingsNostrSignerType, value) }

    /** Settings → Savings → Server, per network raw name; absent uses the network's default. */
    fun onchainServer(networkRaw: String): String? =
        store.string(StorageKeys.settingsOnchainServer(networkRaw))

    /** [encoded] null returns the network to its default server. */
    fun setOnchainServer(networkRaw: String, encoded: String?) =
        store.putString(StorageKeys.settingsOnchainServer(networkRaw), encoded)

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

    override val showFiatBalance: Boolean get() = settings.showFiatBalance
    override val bitcoinPriceCurrency: String get() = settings.bitcoinPriceCurrency

    var onboardingCompleted by booleanPref(StorageKeys.onboardingCompleted) { false }
    val hasOnboardingCompletionMarker: Boolean get() = StorageKeys.onboardingCompleted in store.keys()
    var walletRestoreIncomplete by booleanPref(StorageKeys.walletRestoreIncomplete) { false }

    var nostrMintBackupLastBackupDate by optionalLongPref(StorageKeys.walletNostrMintBackupLastBackupDate)

    var nwcEnabled by booleanPref(StorageKeys.nwcEnabled) { false }
    var nwcSelectedMint by stringPref(StorageKeys.nwcSelectedMint) { null }
    var nwcBudgetSats by optionalLongPref(StorageKeys.nwcBudgetSats, storesNull = true)

    val p2pkKeys: List<P2PKKeyInfo>
        get() = loadList(StorageKeys.settingsP2PKKeys, P2PKKeyInfo.serializer())

    // What is stored of the device keys has to be on disk before anything else
    // happens to a key, so these writes wait for that.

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
                store.commit { remove(StorageKeys.settingsP2PKPendingDeletionIds) }
            } else {
                saveList(StorageKeys.settingsP2PKPendingDeletionIds, String.serializer(), value.sorted())
            }
        }

    internal fun clearP2PKData() = store.commit { p2pkDataKeys.forEach(::remove) }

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

    // Until they are written, the price follows the fiat settings.
    override var priceEnabled by booleanPref(StorageKeys.priceEnabled) { showFiatBalance }
    override var priceCurrencyCode: String
        get() = storedPriceCurrency ?: bitcoinPriceCurrency
        set(value) { storedPriceCurrency = value.uppercase() }
    private var storedPriceCurrency by stringPref(StorageKeys.priceCurrencyCode) { null }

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

    private fun booleanPref(key: String, default: () -> Boolean) =
        Pref({ store.boolean(key, default()) }, { store.putBoolean(key, it) })

    private fun stringPref(key: String, default: () -> String?) =
        Pref({ store.string(key) ?: default() }, { store.putString(key, it) })

    /** With [storesNull], null is stored as [Long.MIN_VALUE] and does not remove the key. */
    private fun optionalLongPref(key: String, storesNull: Boolean = false) = Pref<Long?>(
        { store.long(key, Long.MIN_VALUE).takeIf { it != Long.MIN_VALUE } },
        { if (it == null && !storesNull) store.remove(key) else store.putLong(key, it ?: Long.MIN_VALUE) },
    )

    private fun <T> loadList(key: String, serializer: KSerializer<T>): List<T> {
        val raw = store.string(key) ?: return emptyList()
        return runCatching { json.decodeFromString(ListSerializer(serializer), raw) }.getOrDefault(emptyList())
    }

    private fun <T> saveList(key: String, serializer: KSerializer<T>, values: List<T>) =
        store.commit { putString(key, json.encodeToString(ListSerializer(serializer), values)) }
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
) {
    /** Leaves the private key out of logs and crash reports. */
    override fun toString(): String = "P2PKSettingsRecord(id=$id, publicKey=$publicKey)"
}

internal data class LegacyP2PKKeyRecord(
    val metadata: P2PKKeyInfo,
    val privateKey: String,
    val shouldRewriteMetadata: Boolean,
) {
    val hasLegacySecret: Boolean get() = privateKey.isNotBlank()

    /** Leaves the private key out of logs and crash reports. */
    override fun toString(): String = "LegacyP2PKKeyRecord(metadata=$metadata)"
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
