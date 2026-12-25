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

data class SettingsState(
    val useBitcoinSymbol: Boolean = true,
    val showFiatBalance: Boolean = false,
    val bitcoinPriceCurrency: String = "USD",
    val checkPendingOnStartup: Boolean = true,
    val checkSentTokens: Boolean = true,
    val useWebsockets: Boolean = true,
    val enablePaymentRequests: Boolean = true,
    val receivePaymentRequestsAutomatically: Boolean = true,
    val showP2PKButtonInDrawer: Boolean = false,
    val amountDisplayPrimary: String = "fiat",
    val homeBalancePrimary: String = "sats",
    val homeBalanceUnit: String = "sat",
    val hideBalances: Boolean = false,
    val sentryEnabled: Boolean = false,
    val appLockEnabled: Boolean = false,
    val checkIncomingInvoices: Boolean = true,
    val periodicallyCheckIncomingInvoices: Boolean = true,
    val nostrSignerType: String = "SEED",
    val nostrRelays: List<String> = emptyList(),
    val nostrMintBackupEnabled: Boolean = true,
)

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

    private val mutableState = MutableStateFlow(loadState())
    val state: StateFlow<SettingsState> = mutableState.asStateFlow()

    override val useWebsockets: Boolean get() = state.value.useWebsockets
    override val nostrRelays: List<String> get() = state.value.nostrRelays

    // Wired by AppContainer (same pattern as NPCService.quoteClaimHandler).
    var sentryService: SentryService? = null
    var claimEligibleHeldPayments: (() -> Unit)? = null

    fun setUseBitcoinSymbol(value: Boolean) = update { settingsStore.useBitcoinSymbol = value }
    fun setShowFiatBalance(value: Boolean) = update {
        settingsStore.showFiatBalance = value
        settingsStore.priceEnabled = value
    }
    fun setUseWebsockets(value: Boolean) = update { settingsStore.useWebsockets = value }
    fun setCheckIncomingInvoices(value: Boolean) = update { settingsStore.checkIncomingInvoices = value }
    fun setPeriodicallyCheckIncomingInvoices(value: Boolean) = update {
        settingsStore.periodicallyCheckIncomingInvoices = value
    }
    fun setCheckSentTokens(value: Boolean) = update { settingsStore.checkSentTokens = value }
    fun setEnablePaymentRequests(value: Boolean) = update { settingsStore.enablePaymentRequests = value }
    fun setReceivePaymentRequestsAutomatically(value: Boolean) {
        val previous = state.value.receivePaymentRequestsAutomatically
        update {
            settingsStore.receivePaymentRequestsAutomatically = value
        }
        if (value && !previous) {
            claimEligibleHeldPayments?.invoke()
        }
    }
    fun setShowP2PKButtonInDrawer(value: Boolean) = update { settingsStore.showP2PKButtonInDrawer = value }
    // Mirrors Swift SettingsManager.sentryEnabled didSet: persist, then start/stop the SDK on change.
    fun setSentryEnabled(value: Boolean) {
        val previous = settingsStore.sentryEnabled
        update { settingsStore.sentryEnabled = value }
        if (value == previous) return
        if (value) sentryService?.initialize() else sentryService?.shutdown()
    }
    fun setAppLockEnabled(value: Boolean) = update { settingsStore.appLockEnabled = value }
    fun setBitcoinPriceCurrency(value: String) = update {
        val normalized = value.uppercase()
        if (normalized in supportedFiatCurrencies) {
            settingsStore.bitcoinPriceCurrency = normalized
            settingsStore.priceCurrencyCode = normalized
        }
    }
    fun setAmountDisplayPrimary(value: String) = update {
        settingsStore.amountDisplayPrimary = AmountDisplayPrimary.fromRaw(value).rawValue
    }
    fun setHomeBalanceUnit(unit: String) = update { settingsStore.homeBalanceUnit = unit }

    /**
     * Lands the home balance tap cycle on [step]. Primary and private mode are
     * written in one update, so leaving private never emits a fiat frame on
     * the way back to bitcoin.
     */
    fun applyHomeBalanceStep(step: HomeBalanceStep) = update {
        val target = HomeBalanceCycle.settings(
            step,
            keeping = AmountDisplayPrimary.fromRaw(settingsStore.homeBalancePrimary),
        )
        settingsStore.homeBalancePrimary = target.primary.rawValue
        settingsStore.hideBalances = target.hidden
    }

    /**
     * Adds a relay, reporting why it was rejected instead of silently no-opping.
     * Null means the input was blank and nothing happened.
     */
    fun addRelay(relay: String): RelayAddResult? {
        val result = validateNostrRelay(relay, settingsStore.nostrRelays)
        if (result is RelayAddResult.Added) {
            update { settingsStore.nostrRelays = settingsStore.nostrRelays + result.relay }
        }
        return result
    }

    fun removeRelay(relay: String) = update {
        settingsStore.nostrRelays = settingsStore.nostrRelays.filterNot { it == relay }
    }

    fun resetNostrRelaysToDefault() = update {
        settingsStore.resetNostrRelaysToDefault()
    }

    fun setNostrMintBackupEnabled(value: Boolean) = update {
        settingsStore.nostrMintBackupEnabled = value
    }

    fun resetWalletScopedData() = update {
        settingsStore.clearWalletScopedData()
    }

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

    internal fun prepareForWalletReplacement() = update {
        settingsStore.clearWalletScopedData()
        settingsStore.nostrSignerType = NostrSignerType.Seed.rawValue
    }

    internal fun restoreWalletScopedData(snapshot: PreferenceSnapshot) = update {
        settingsStore.restoreWalletScopedData(snapshot)
    }

    private fun update(block: () -> Unit) {
        block()
        mutableState.value = loadState()
    }

    private fun loadState(): SettingsState = settingsStore.withReadSnapshot {
        SettingsState(
            useBitcoinSymbol = settingsStore.useBitcoinSymbol,
            showFiatBalance = settingsStore.showFiatBalance,
            bitcoinPriceCurrency = settingsStore.bitcoinPriceCurrency,
            checkPendingOnStartup = settingsStore.checkPendingOnStartup,
            checkSentTokens = settingsStore.checkSentTokens,
            useWebsockets = settingsStore.useWebsockets,
            enablePaymentRequests = settingsStore.enablePaymentRequests,
            receivePaymentRequestsAutomatically = settingsStore.receivePaymentRequestsAutomatically,
            showP2PKButtonInDrawer = settingsStore.showP2PKButtonInDrawer,
            amountDisplayPrimary = AmountDisplayPrimary.fromRaw(settingsStore.amountDisplayPrimary).rawValue,
            homeBalancePrimary = AmountDisplayPrimary.fromRaw(settingsStore.homeBalancePrimary).rawValue,
            homeBalanceUnit = settingsStore.homeBalanceUnit,
            hideBalances = settingsStore.hideBalances,
            sentryEnabled = settingsStore.sentryEnabled,
            appLockEnabled = settingsStore.appLockEnabled,
            checkIncomingInvoices = settingsStore.checkIncomingInvoices,
            periodicallyCheckIncomingInvoices = settingsStore.periodicallyCheckIncomingInvoices,
            nostrSignerType = settingsStore.nostrSignerType,
            nostrRelays = settingsStore.nostrRelays,
            nostrMintBackupEnabled = settingsStore.nostrMintBackupEnabled,
        )
    }
}
