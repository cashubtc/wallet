package com.cashu.me.Core.Rails.Onchain

import com.cashu.me.Models.MintInfo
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

    fun decide(input: Input): Decision {
        if (!input.walletReady) return Decision(Reason.WalletNotReady, null, null)
        input.debugForcedNetwork?.let { forced ->
            return Decision(Reason.DebugForced, forced, serverFor(forced, input))
        }
        val onchainMint = input.mints.firstOrNull(::isOnchainMint)
        if (onchainMint != null) {
            // The user's explicit choice in Settings → Bitcoin → Advanced wins.
            input.networkOverride?.let { return Decision(Reason.OnchainMint, it, serverFor(it, input)) }
            val mintNetworks = input.mints.filter(::isOnchainMint).map { OnchainNetwork.forMintUrl(it.url) }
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
        // The mint is gone, but the coins are not: keep showing them, a
        // network that holds a balance before one with only history.
        val retained = input.networkOverride?.takeIf { it in input.retainedNetworks || it in input.fundedNetworks }
            ?: input.fundedNetworks.minByOrNull { it.ordinal }
            ?: input.retainedNetworks.minByOrNull { it.ordinal }
        if (retained != null) return Decision(Reason.RetainedFunds, retained, serverFor(retained, input))
        return Decision(Reason.NoOnchainMint, null, null)
    }

    private fun serverFor(network: OnchainNetwork, input: Input): OnchainChainServer? =
        input.customServers[network] ?: network.defaultServer
}
