package com.cashu.me.Core

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import com.cashu.me.Models.P2PKKeyInfo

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

        fun normalizeP2PKPublicKeyForSend(pubkey: String?): String? {
            val trimmed = pubkey?.trim()?.lowercase().orEmpty()
            if (trimmed.isEmpty()) return null

            val isHex = trimmed.all { it in '0'..'9' || it in 'a'..'f' }
            if (trimmed.length == 64 && isHex) {
                return "02$trimmed"
            }

            require(
                trimmed.length == 66 &&
                    (trimmed.startsWith("02") || trimmed.startsWith("03")) &&
                    isHex,
            ) {
                "Invalid P2PK pubkey. Use a 66-character hex key with 02/03 prefix."
            }
            return trimmed
        }

        fun normalizeP2PKPublicKeyForComparison(pubkey: String): String {
            val trimmed = pubkey.trim().lowercase()
            return if (trimmed.length == 66 && (trimmed.startsWith("02") || trimmed.startsWith("03"))) {
                trimmed.drop(2)
            } else {
                trimmed
            }
        }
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
