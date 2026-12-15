package com.cashu.me.Core.Rails.Onchain

import com.cashu.me.Models.MintInfo
import com.cashu.me.Models.MintUrlIdentity
import com.cashu.me.Models.PaymentMethodKind

/**
 * Whether the on-chain rail is available, and on which network (§1,
 * "Automatic availability"). Pure: the rail feeds it wallet and settings state.
 */
object OnchainRailActivation {

    data class Input(
        /** False until the seed and wallet runtime are ready. */
        val walletReady: Boolean,
        val mints: List<MintInfo>,
        /**
         * Each on-chain mint's network as read from its deposit address,
         * keyed by [mintKey]. A mint missing here doesn't activate the rail.
         */
        val mintNetworks: Map<String, OnchainNetwork> = emptyMap(),
        /** Settings → Bitcoin → Advanced → Network, when the user overrode it. */
        val networkOverride: OnchainNetwork? = null,
        /** Debug builds only: "Use on-chain without an on-chain mint". */
        val debugForcedNetwork: OnchainNetwork? = null,
        /** Networks whose BDK wallet has held a balance or history (kept per wallet). */
        val retainedNetworks: Set<OnchainNetwork> = emptySet(),
        /** Networks whose BDK wallet holds a balance now (as of its last sync). */
        val fundedNetworks: Set<OnchainNetwork> = emptySet(),
        /** Settings → Bitcoin → Server per network, when the user set one. */
        val customServers: Map<OnchainNetwork, OnchainChainServer> = emptyMap(),
    )

    enum class Reason {
        /** A held mint advertises NUT-04/05 `onchain`. */
        OnchainMint,

        /** No on-chain mint now, but this wallet holds funds or history there: funds are never hidden. */
        RetainedFunds,

        /** Debug toggle. */
        DebugForced,

        /** Cashu-only wallet: no switch, no Bitcoin settings, no chain server traffic. */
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
            get() = network != null && reason in setOf(Reason.OnchainMint, Reason.RetainedFunds, Reason.DebugForced)
    }

    /** True when [mint] advertises the on-chain method for minting or melting. */
    fun isOnchainMint(mint: MintInfo): Boolean =
        mint.supportedMintMethods.orEmpty().contains(PaymentMethodKind.Onchain) ||
            mint.supportedMeltMethods.orEmpty().contains(PaymentMethodKind.Onchain)

    /**
     * The debug switch ("Use on-chain without an on-chain mint") has no network
     * of its own: it uses Advanced → Network, and Automatic (no mint to
     * follow) means Signet. Any stored value just means the switch is on.
     */
    fun debugForcedNetwork(storedSwitch: String?, networkOverride: OnchainNetwork?): OnchainNetwork? =
        if (storedSwitch == null) null else networkOverride ?: OnchainNetwork.Signet

    /** How a mint URL keys [Input.mintNetworks] and the stored cache. */
    fun mintKey(mintUrl: String): String =
        MintUrlIdentity.comparisonKey(mintUrl) ?: MintUrlIdentity.normalized(mintUrl)

    fun decide(input: Input): Decision {
        if (!input.walletReady) return Decision(Reason.WalletNotReady, null, null)
        input.debugForcedNetwork?.let { forced ->
            return Decision(Reason.DebugForced, forced, serverFor(forced, input))
        }
        val onchainMints = input.mints.filter(::isOnchainMint)
        if (onchainMints.isNotEmpty()) {
            // The user's explicit choice in Settings → Bitcoin → Advanced wins.
            input.networkOverride?.let { return Decision(Reason.OnchainMint, it, serverFor(it, input)) }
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
        val retained = input.networkOverride?.takeIf { it in input.retainedNetworks || it in input.fundedNetworks }
            ?: input.fundedNetworks.minByOrNull { it.ordinal }
            ?: input.retainedNetworks.minByOrNull { it.ordinal }
        if (retained != null) return Decision(Reason.RetainedFunds, retained, serverFor(retained, input))
        if (onchainMints.isNotEmpty()) return Decision(Reason.DetectingNetwork, null, null)
        return Decision(Reason.NoOnchainMint, null, null)
    }

    private fun serverFor(network: OnchainNetwork, input: Input): OnchainChainServer? =
        input.customServers[network] ?: network.defaultServer
}
