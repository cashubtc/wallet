package com.cashu.me.Core.Rails.Onchain

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Reads an on-chain mint's network from the mint itself (§1 "Network"): the
 * address of one of its on-chain mint quotes, through [OnchainNetwork.detect].
 * [depositAddress] reuses an unpaid on-chain quote as Receive does and only
 * creates one when there is none, so the address Receive later shows is the
 * same one. A detected network is cached per mint URL ([store]); a mint that
 * couldn't be read (offline, or an address that fails its checksum) is asked
 * again next time, and until then it doesn't turn the rail on.
 */
class OnchainMintNetworkDetector(
    /** The address of an unpaid on-chain mint quote at the mint. */
    private val depositAddress: suspend (mintUrl: String) -> String,
    /** The cache: [OnchainRailActivation.mintKey] → [OnchainNetwork.raw]. */
    private val cached: () -> Map<String, String>,
    private val store: (mintUrl: String, network: OnchainNetwork) -> Unit,
    /** Logs a mint that couldn't be asked; it is asked again later. */
    private val onError: (Throwable) -> Unit = {},
) {
    private val mutex = Mutex()

    /** Detects every mint in [mintUrls] not cached yet, one at a time. Returns what it found. */
    suspend fun detect(mintUrls: List<String>): Map<String, OnchainNetwork> = mutex.withLock {
        val found = LinkedHashMap<String, OnchainNetwork>()
        for (mintUrl in mintUrls.distinctBy(OnchainRailActivation::mintKey)) {
            if (OnchainRailActivation.mintKey(mintUrl) in cached()) continue
            val network = try {
                OnchainNetwork.detectForMint(depositAddress(mintUrl), mintUrl)
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (error: Throwable) {
                onError(error)
                null
            } ?: continue
            store(mintUrl, network)
            found[mintUrl] = network
        }
        found
    }
}
