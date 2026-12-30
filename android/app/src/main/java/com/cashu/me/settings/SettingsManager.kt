package com.cashu.me.settings

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import com.cashu.me.diagnostics.SentryService
import com.cashu.me.format.AmountDisplayPrimary
import com.cashu.me.format.HomeBalanceCycle
import com.cashu.me.format.HomeBalanceStep
import com.cashu.me.mints.MintDiscoverySettings
import com.cashu.me.model.P2PKKeyInfo
import com.cashu.me.nostr.NostrSignerType
import com.cashu.me.rails.PaymentPrivacy
import com.cashu.me.rails.onchain.OnchainRailActivation
import com.cashu.me.storage.PreferenceSnapshot

/** Why [SettingsManager.addRelay] accepted or rejected a relay URL. */
sealed interface RelayAddResult {
    /** Accepted; [relay] is the trimmed value that was stored. */
    data class Added(val relay: String) : RelayAddResult

    /** Rejected; [message] is user-facing. */
    data class Rejected(val message: String) : RelayAddResult

    companion object {
        const val InvalidScheme = "Relay URL must start with ws:// or wss://"
        const val Duplicate = "Relay already added"
    }
}

/** Nostr speaks over WebSockets only; anything else can never connect. */
fun isSupportedRelayScheme(relay: String): Boolean {
    val trimmed = relay.trim()
    return trimmed.startsWith("wss://", ignoreCase = true) ||
        trimmed.startsWith("ws://", ignoreCase = true)
}

/**
 * Decides whether a typed relay can join [existing]. Free-standing so it is
 * unit-testable without a `Context` — mirrors iOS `NostrRelaysSettingsSection.addRelay`
 * plus `SettingsManager.addNostrRelay`'s case-insensitive duplicate rule.
 *
 * Returns null for blank input, which the submit control already disables.
 */
fun validateNostrRelay(candidate: String, existing: List<String>): RelayAddResult? {
    val trimmed = candidate.trim()
    if (trimmed.isEmpty()) return null
    if (!isSupportedRelayScheme(trimmed)) return RelayAddResult.Rejected(RelayAddResult.InvalidScheme)
    if (existing.any { it.equals(trimmed, ignoreCase = true) }) {
        return RelayAddResult.Rejected(RelayAddResult.Duplicate)
    }
    return RelayAddResult.Added(trimmed)
}

/** The settings store's part of the replacement journal, with which device keys to delete at the end. */
@kotlinx.serialization.Serializable
internal data class SettingsWalletScopedSnapshot(
    val preferences: PreferenceSnapshot,
    val p2pkKeys: List<P2PKKeyInfo>,
    val pendingP2PKDeletionIds: Set<String> = emptySet(),
)

class SettingsManager(
    private val settingsStore: SettingsStore,
) : MintDiscoverySettings {
    companion object {
        /** The relay list a fresh install starts with, and what "reset" restores. */
        val defaultNostrRelays: List<String> get() = SettingsStore.defaultNostrRelays

        // Every code here must be one Coinbase's spot price endpoint answers.
        val supportedFiatCurrencies = listOf(
            "USD", "EUR", "AED", "ARS", "AUD", "BRL", "CAD", "CHF", "CLP", "CNY",
            "COP", "CZK", "DKK", "EGP", "GBP", "HKD", "HUF", "IDR", "ILS", "INR",
            "JPY", "KES", "KRW", "MXN", "MYR", "NGN", "NZD", "NOK", "PEN", "PHP",
            "PKR", "PLN", "RON", "RUB", "SAR", "SEK", "SGD", "THB", "TRY", "TWD",
            "UAH", "VND", "ZAR",
        )
    }

    init {
        settingsStore.migrateLegacyPrivacyPreference()
    }

    private val mutableState = MutableStateFlow(settingsStore.settings)
    val state: StateFlow<SettingsState> = mutableState.asStateFlow()

    override val useWebsockets: Boolean get() = state.value.useWebsockets
    override val nostrRelays: List<String> get() = state.value.nostrRelays

    // Wired by AppContainer (same pattern as NPCService.quoteClaimHandler).
    var sentryService: SentryService? = null
    var claimEligibleHeldPayments: (() -> Unit)? = null

    /**
     * Changes settings that need nothing else: `update { copy(useWebsockets = false) }`.
     * What [change] makes different is published at once, and saved even if the
     * screen closes.
     */
    @Synchronized
    fun update(change: SettingsState.() -> SettingsState) {
        mutableState.value = settingsStore.update(change)
    }

    /** Returns once the settings are on disk. */
    internal suspend fun awaitSaved() = settingsStore.awaitSaved()

    fun setShowFiatBalance(value: Boolean) {
        settingsStore.priceEnabled = value
        update { copy(showFiatBalance = value) }
    }

    fun setReceivePaymentRequestsAutomatically(value: Boolean) {
        val previous = state.value.receivePaymentRequestsAutomatically
        update { copy(receivePaymentRequestsAutomatically = value) }
        if (value && !previous) {
            claimEligibleHeldPayments?.invoke()
        }
    }

    // Mirrors Swift SettingsManager.sentryEnabled didSet: persist, then start/stop the SDK on change.
    fun setSentryEnabled(value: Boolean) {
        val previous = settingsStore.settings.sentryEnabled
        update { copy(sentryEnabled = value) }
        if (value == previous) return
        if (value) sentryService?.initialize() else sentryService?.shutdown()
    }

    fun setBitcoinPriceCurrency(value: String) {
        val normalized = value.uppercase()
        if (normalized !in supportedFiatCurrencies) return
        settingsStore.priceCurrencyCode = normalized
        update { copy(bitcoinPriceCurrency = normalized) }
    }

    /**
     * What Send starts with next time. Saved from Settings, and when a
     * payment is submitted with the switch flipped (§1): flipping alone
     * changes only that payment.
     */
    fun setSendPrivacyPreference(value: PaymentPrivacy) {
        if (state.value.sendPrivacyPreference == value) return
        update { copy(sendPrivacyPreference = value) }
    }

    /**
     * What Receive starts with next time. Saved from Settings, and when the
     * shown request is copied or shared or a payment to it arrives (§1).
     */
    fun setReceivePrivacyPreference(value: PaymentPrivacy) {
        if (state.value.receivePrivacyPreference == value) return
        update { copy(receivePrivacyPreference = value) }
    }

    /** Marks [quoteId] as a network-detection probe: hidden from History and polling (§1). */
    fun markOnchainProbeQuote(quoteId: String) {
        if (quoteId in state.value.onchainProbeQuoteIds) return
        update { copy(onchainProbeQuoteIds = onchainProbeQuoteIds + quoteId) }
    }

    /** Receive showed the probe's address: from now on it is an ordinary deposit address. */
    fun releaseOnchainProbeQuote(quoteId: String) {
        if (quoteId !in state.value.onchainProbeQuoteIds) return
        update { copy(onchainProbeQuoteIds = onchainProbeQuoteIds - quoteId) }
    }

    /** Caches the network read from [mintUrl]'s deposit address (§1 "Network"). */
    fun setOnchainMintNetwork(mintUrl: String, networkRaw: String) {
        val key = OnchainRailActivation.mintKey(mintUrl)
        if (state.value.onchainMintNetworks[key] == networkRaw) return
        update { copy(onchainMintNetworks = onchainMintNetworks + (key to networkRaw)) }
    }

    /** [encoded] null returns the network to its default server. */
    fun setOnchainServer(networkRaw: String, encoded: String?) = publishing {
        settingsStore.setOnchainServer(networkRaw, encoded)
    }

    fun setOnchainSavingsEnabled(enabled: Boolean?) = update { copy(onchainSavingsEnabled = enabled) }

    fun setOnchainNetworkOverride(networkRaw: String?) = update { copy(onchainNetworkOverride = networkRaw) }

    /** Remembers that this wallet holds on-chain funds or history on [networkRaw]. */
    fun retainOnchainNetwork(networkRaw: String) {
        if (networkRaw in state.value.onchainRetainedNetworks) return
        update { copy(onchainRetainedNetworks = onchainRetainedNetworks + networkRaw) }
    }

    /** Records whether this wallet holds on-chain funds on [networkRaw] now. */
    fun setOnchainNetworkFunded(networkRaw: String, funded: Boolean) {
        if ((networkRaw in state.value.onchainFundedNetworks) == funded) return
        update {
            copy(onchainFundedNetworks = if (funded) onchainFundedNetworks + networkRaw else onchainFundedNetworks - networkRaw)
        }
    }

    /** Records or clears an unresolved on-chain broadcast ("network:txid"). */
    fun setOnchainPendingBroadcast(networkRaw: String, txid: String, pending: Boolean) {
        val entry = "$networkRaw:$txid"
        if ((entry in state.value.onchainPendingBroadcasts) == pending) return
        update {
            copy(onchainPendingBroadcasts = if (pending) onchainPendingBroadcasts + entry else onchainPendingBroadcasts - entry)
        }
    }

    fun setAmountDisplayPrimary(value: String) =
        update { copy(amountDisplayPrimary = AmountDisplayPrimary.fromRaw(value).rawValue) }

    /**
     * Lands the home balance tap cycle on [step]. Primary and private mode are
     * written in one update, so leaving private never emits a fiat frame on
     * the way back to bitcoin.
     */
    fun applyHomeBalanceStep(step: HomeBalanceStep) = update {
        val target = HomeBalanceCycle.settings(step, keeping = AmountDisplayPrimary.fromRaw(homeBalancePrimary))
        copy(homeBalancePrimary = target.primary.rawValue, hideBalances = target.hidden)
    }

    /**
     * Adds a relay, reporting why it was rejected instead of silently no-opping.
     * Null means the input was blank and nothing happened.
     */
    fun addRelay(relay: String): RelayAddResult? {
        val result = validateNostrRelay(relay, settingsStore.settings.nostrRelays)
        if (result is RelayAddResult.Added) {
            update { copy(nostrRelays = nostrRelays + result.relay) }
        }
        return result
    }

    fun removeRelay(relay: String) = update { copy(nostrRelays = nostrRelays.filterNot { it == relay }) }

    fun resetNostrRelaysToDefault() = update { copy(nostrRelays = defaultNostrRelays) }

    fun resetWalletScopedData() = publishing { settingsStore.clearWalletScopedData() }

    var onboardingCompleted: Boolean
        get() = settingsStore.onboardingCompleted
        set(value) {
            settingsStore.onboardingCompleted = value
        }

    val hasOnboardingCompletionMarker: Boolean
        get() = settingsStore.hasOnboardingCompletionMarker

    var walletRestoreIncomplete: Boolean
        get() = settingsStore.walletRestoreIncomplete
        set(value) { settingsStore.walletRestoreIncomplete = value }

    internal fun snapshotWalletScopedData(): PreferenceSnapshot = settingsStore.snapshotWalletScopedData()

    internal fun prepareForWalletReplacement() = publishing {
        settingsStore.clearWalletScopedData()
        settingsStore.nostrSignerType = NostrSignerType.Seed.rawValue
    }

    internal fun restoreWalletScopedData(snapshot: PreferenceSnapshot) = publishing {
        settingsStore.restoreWalletScopedData(snapshot)
    }

    @Synchronized
    private fun publishing(change: () -> Unit) {
        change()
        mutableState.value = settingsStore.settings
    }
}
