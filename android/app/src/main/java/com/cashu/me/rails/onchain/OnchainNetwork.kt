package com.cashu.me.rails.onchain

import com.cashu.me.requests.BitcoinAddressChain
import com.cashu.me.requests.BitcoinAddressValidator
import com.cashu.me.requests.PaymentRequestParser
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

    /** Public explorer for "View in block explorer"; regtest has none. */
    val explorerWebBase: String?
        get() = when (this) {
            Bitcoin -> "https://mempool.space"
            Signet -> "https://mutinynet.com"
            Testnet -> "https://mempool.space/testnet"
            Regtest -> null
        }

    /** Expected block-0 hash used to verify a chain server matches this network. */
    val genesisHash: String
        get() = when (this) {
            Bitcoin -> "000000000019d6689c085ae165831e934ff763ae46a2a6c172b3f1b60a8ce26f"
            Signet -> "00000008819873e925422c1ff0f99f7cc9bbb232af63a077a480a3633bee1ef6"
            Testnet -> "000000000933ea01ad0ee984209779baaec3ced90fa3f408719526f8d77f4943"
            Regtest -> "0f9188f13cb7b2c71f2a335e3a4fc328bf5beb436012afca590b1a11466e2206"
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
         * The network an on-chain mint settles on, read from the address of
         * one of its on-chain mint quotes (§1 "Network";
         * `CI/fixtures/payment-routing-vectors.json` → `network`). A `bitcoin:`
         * scheme and query are ignored, case doesn't matter, and the checksum
         * must hold. `bc1`/`1`/`3` is bitcoin and `bcrt1` regtest; a test
         * prefix (`tb1`/`m`/`n`/`2`) can't tell signet from testnet, so only
         * there the mint's [host] decides: "testnet" in it is testnet,
         * anything else signet (mutinynet). Null when the address is invalid:
         * the rail stays off for that mint rather than guess.
         */
        fun detect(address: String, host: String): OnchainNetwork? {
            val normalized = PaymentRequestParser.normalizeBitcoinRequest(address)
            return when (BitcoinAddressValidator.chain(normalized)) {
                BitcoinAddressChain.Main -> Bitcoin
                BitcoinAddressChain.Regtest -> Regtest
                BitcoinAddressChain.Test -> if ("testnet" in host.lowercase()) Testnet else Signet
                null -> null
            }
        }

        /**
         * The network a mint call names (a BIP353 melt quote): the one read
         * from the mint's deposit address, or, only before that has run, a
         * guess from the hostname. Never used to turn the rail on.
         */
        fun forMintCalls(detected: OnchainNetwork?, mintUrl: String): OnchainNetwork {
            detected?.let { return it }
            val host = runCatching { URI.create(mintUrl.trim()).host.orEmpty().lowercase() }.getOrDefault("")
            return when {
                host == "onchain.cashudevkit.org" || "signet" in host || "mutinynet" in host -> Signet
                "regtest" in host -> Regtest
                "testnet" in host -> Testnet
                else -> Bitcoin
            }
        }

        /** [detect] with the host of [mintUrl]. */
        fun detectForMint(address: String, mintUrl: String): OnchainNetwork? =
            detect(address, host = runCatching { URI.create(mintUrl.trim()).host }.getOrNull().orEmpty())
    }
}
