package com.cashu.me.Core.Rails.Onchain

import com.cashu.me.Core.BitcoinAddressValidator
import com.cashu.me.Core.PaymentRequestParser
import java.net.URI

/**
 * The Bitcoin network the on-chain rail runs on, with its default chain server
 * and block explorer (docs/product/onchain-wallet.md §1, "Network").
 *
 * [raw] is the stored value and the per-network database name; never rename it.
 */
enum class OnchainNetwork(val raw: String) {
    Bitcoin("bitcoin"),
    Signet("signet"),
    Testnet("testnet"),
    Regtest("regtest");

    /** BIP44 coin type of the BIP84 path: 0 on bitcoin, 1 everywhere else. */
    val coinType: Int get() = if (this == Bitcoin) 0 else 1

    /** Name shown in Settings → Bitcoin → Advanced. */
    val displayName: String
        get() = when (this) {
            Bitcoin -> "Bitcoin"
            Signet -> "Signet (Mutinynet)"
            Testnet -> "Testnet"
            Regtest -> "Regtest"
        }

    /** The server used until the user sets their own. Regtest has none. */
    val defaultServer: OnchainChainServer?
        get() = when (this) {
            Bitcoin -> OnchainChainServer.Esplora("https://mempool.space/api")
            Signet -> OnchainChainServer.Esplora("https://mutinynet.com/api")
            Testnet -> OnchainChainServer.Esplora("https://mempool.space/testnet/api")
            Regtest -> null
        }

    /** Public explorer for "View in explorer"; regtest has none. */
    val explorerWebBase: String?
        get() = when (this) {
            Bitcoin -> "https://mempool.space"
            Signet -> "https://mutinynet.com"
            Testnet -> "https://mempool.space/testnet"
            Regtest -> null
        }

    fun explorerTransactionUrl(txid: String): String? = explorerWebBase?.let { "$it/tx/$txid" }

    fun explorerAddressUrl(address: String): String? = explorerWebBase?.let { "$it/address/$address" }

    /**
     * Whether [address] (bare or a `bitcoin:` URI) is a well-formed address of
     * this network. Testnet and signet share their prefixes, as they do on the
     * chain itself; BDK checks again when a payment is built.
     */
    fun accepts(address: String): Boolean {
        val normalized = PaymentRequestParser.normalizeBitcoinRequest(address)
        if (!BitcoinAddressValidator.isValidAddress(normalized)) return false
        val lower = normalized.lowercase()
        return when (this) {
            Bitcoin -> lower.startsWith("bc1") || normalized.startsWith("1") || normalized.startsWith("3")
            Signet, Testnet -> lower.startsWith("tb1") || normalized.first() in TestBase58Prefixes
            Regtest -> lower.startsWith("bcrt1") || normalized.first() in TestBase58Prefixes
        }
    }

    companion object {
        private val TestBase58Prefixes = setOf('m', 'n', '2')

        fun fromRaw(raw: String?): OnchainNetwork? = entries.firstOrNull { it.raw == raw?.lowercase() }

        /**
         * The network an on-chain mint settles on, from its host (iOS
         * `bitcoinNetwork(for:)`, Android `CdkWalletGatewayImpl.bitcoinNetworkFor`).
         */
        fun forMintUrl(mintUrl: String): OnchainNetwork {
            val host = runCatching { URI.create(mintUrl.trim()).host.orEmpty().lowercase() }.getOrDefault("")
            return when {
                host == "onchain.cashudevkit.org" || "signet" in host || "mutinynet" in host -> Signet
                "regtest" in host -> Regtest
                "testnet" in host -> Testnet
                else -> Bitcoin
            }
        }
    }
}
