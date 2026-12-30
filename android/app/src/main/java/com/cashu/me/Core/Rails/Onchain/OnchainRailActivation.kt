package com.cashu.me.Core.Rails.Onchain

import com.cashu.me.Models.MintInfo
import com.cashu.me.Models.MintUrlIdentity
import com.cashu.me.Models.PaymentMethodKind

/**
 * Whether the on-chain rail is available, and on which network (§1,
 * "Availability"). Pure: the rail feeds it wallet and settings state.
 *
 * Savings is on by default, even without an on-chain mint: until the user
 * turns its switch off it opens on [Input.defaultNetwork] (Bitcoin mainnet in
 * release), or on a held on-chain mint's detected network. Turned off, it
 * stays off unless a network holds funds: funds are never hidden.
 */
object OnchainRailActivation {

    data class Input(
        /** False until the seed and wallet runtime are ready. */
        val walletReady: Boolean,
        /**
         * User preference from the Settings → Savings switch.
         * null = never touched (follows [savingsOnByDefault]);
         * true = explicitly on; false = explicitly off (ignored while funded).
         */
        val savingsEnabled: Boolean? = null,
        /**
         * What an untouched switch means. Always true in the app; deterministic
         * UI tests set it false so they never reach a real chain server.
         */
        val savingsOnByDefault: Boolean = true,
        val mints: List<MintInfo>,
        /**
         * Each on-chain mint's network as read from its deposit address,
         * keyed by [mintKey]. A mint missing here doesn't activate the rail.
         */
        val mintNetworks: Map<String, OnchainNetwork> = emptyMap(),
        /** Debug builds only: developer network override in Settings → Savings → Developer. */
        val networkOverride: OnchainNetwork? = null,
        /** Savings' network without an on-chain mint (Bitcoin mainnet in release). */
        val defaultNetwork: OnchainNetwork = OnchainNetwork.Bitcoin,
        /** Debug builds / tests only: forces availability on this network. */
        val debugForcedNetwork: OnchainNetwork? = null,
        /** Networks whose BDK wallet has held a balance or history (kept per wallet). */
        val retainedNetworks: Set<OnchainNetwork> = emptySet(),
        /** Networks whose BDK wallet holds a balance now (as of its last sync). */
        val fundedNetworks: Set<OnchainNetwork> = emptySet(),
        /** Settings → Savings → Server per network, when the user set one. */
        val customServers: Map<OnchainNetwork, OnchainChainServer> = emptyMap(),
    )

    enum class Reason {
        /** A held mint advertises NUT-04/05 `onchain`. */
        OnchainMint,

        /** User turned the Savings switch on in Settings → Savings. */
        UserEnabled,

        /** The switch was never touched and Savings is on by default. */
        DefaultOn,

        /** No on-chain mint now, but this wallet holds funds or history there: funds are never hidden. */
        RetainedFunds,

        /** Debug launch/test override. */
        DebugForced,

        /** User turned the Savings switch off and holds no balance. */
        Disabled,

        /** Savings starts off (deterministic tests) and no mint turns it on: no sync, no chain server traffic. */
        NoOnchainMint,

        /** An on-chain mint is held, but its network isn't known yet: no guessing. */
        DetectingNetwork,

        WalletNotReady,
    }

    data class Decision(
        val reason: Reason,
        val network: OnchainNetwork?,
        /** The server to use; null when the network has no default and none is set (regtest). */
        val server: OnchainChainServer?,
    ) {
        val isAvailable: Boolean
            get() = network != null &&
                reason in setOf(
                    Reason.OnchainMint,
                    Reason.UserEnabled,
                    Reason.DefaultOn,
                    Reason.RetainedFunds,
                    Reason.DebugForced,
                )
    }

    /** True when [mint] advertises the on-chain method for minting or melting. */
    fun isOnchainMint(mint: MintInfo): Boolean =
        mint.supportedMintMethods.orEmpty().contains(PaymentMethodKind.Onchain) ||
            mint.supportedMeltMethods.orEmpty().contains(PaymentMethodKind.Onchain)

    /** How a mint URL keys [Input.mintNetworks] and the stored cache. */
    fun mintKey(mintUrl: String): String =
        MintUrlIdentity.comparisonKey(mintUrl) ?: MintUrlIdentity.normalized(mintUrl)

    fun decide(input: Input): Decision {
        if (!input.walletReady) return Decision(Reason.WalletNotReady, null, null)
        input.debugForcedNetwork?.let { forced ->
            return Decision(Reason.DebugForced, forced, serverFor(forced, input))
        }
        // User explicitly turned Savings off: stay off unless funds exist.
        if (input.savingsEnabled == false) {
            if (input.fundedNetworks.isEmpty()) return Decision(Reason.Disabled, null, null)
            val fundedNetwork = input.networkOverride
                ?: input.fundedNetworks.minByOrNull { it.ordinal }
                ?: return Decision(Reason.Disabled, null, null)
            return Decision(Reason.RetainedFunds, fundedNetwork, serverFor(fundedNetwork, input))
        }
        val onchainMints = input.mints.filter(::isOnchainMint)
        val switchedOn = when (input.savingsEnabled) {
            true -> Reason.UserEnabled
            null -> Reason.DefaultOn.takeIf { input.savingsOnByDefault }
            false -> null
        }
        val hasActiveSource = switchedOn != null ||
            onchainMints.isNotEmpty() ||
            input.fundedNetworks.isNotEmpty() ||
            input.retainedNetworks.isNotEmpty()
        // Debug-only explicit developer network override wins whenever Savings is active.
        if (hasActiveSource && input.networkOverride != null) {
            val reason = when {
                onchainMints.isNotEmpty() -> Reason.OnchainMint
                switchedOn != null -> switchedOn
                else -> Reason.RetainedFunds
            }
            return Decision(reason, input.networkOverride, serverFor(input.networkOverride, input))
        }
        // Only mints whose network was read from their own address count.
        val mintNetworks = onchainMints.mapNotNull { input.mintNetworks[mintKey(it.url)] }
        if (mintNetworks.isNotEmpty()) {
            // Funds are never hidden: a mint on another network does not
            // replace a network that still holds coins. A held mint on a
            // funded network is preferred; otherwise the funded network.
            val funded = mintNetworks.firstOrNull { it in input.fundedNetworks }
                ?: input.fundedNetworks.minByOrNull { it.ordinal }
            if (funded != null && funded !in mintNetworks) {
                return Decision(Reason.RetainedFunds, funded, serverFor(funded, input))
            }
            val network = funded ?: mintNetworks.first()
            return Decision(Reason.OnchainMint, network, serverFor(network, input))
        }
        // The mint is gone (or its network isn't known yet), but the coins
        // are not: keep showing them, a network that holds a balance before
        // one with only history.
        val retained = input.fundedNetworks.minByOrNull { it.ordinal }
            ?: input.retainedNetworks.minByOrNull { it.ordinal }
        if (retained != null) return Decision(Reason.RetainedFunds, retained, serverFor(retained, input))
        if (switchedOn != null) {
            return Decision(switchedOn, input.defaultNetwork, serverFor(input.defaultNetwork, input))
        }
        if (onchainMints.isNotEmpty()) return Decision(Reason.DetectingNetwork, null, null)
        return Decision(Reason.NoOnchainMint, null, null)
    }

    private fun serverFor(network: OnchainNetwork, input: Input): OnchainChainServer? =
        input.customServers[network] ?: network.defaultServer
}
