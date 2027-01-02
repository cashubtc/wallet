package com.cashu.me.nostr

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.cashudevkit.NpubCashClient
import org.cashudevkit.NpubCashClientInterface

/** The service's transport boundary, allowing lifecycle tests without network or native FFI. */
internal interface NPCClient : AutoCloseable {
    suspend fun getQuotes(): List<NPCQuote>
    suspend fun setMintUrl(mintUrl: String): String
}

/**
 * Offloads all CDK NpubCashClient FFI work (construction, quote polling, mint updates)
 * onto [ioDispatcher]. NPCService's scope runs on Dispatchers.Main.immediate, and UniFFI
 * polls Rust futures on the resuming coroutine's thread; running directly on Main can
 * block the UI thread and trigger an ANR.
 */
internal class CdkNPCClient(
    private val baseUrl: String,
    private val secretKey: String,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val clientFactory: (String, String) -> NpubCashClientInterface = { url, key ->
        NpubCashClient(baseUrl = url, nostrSecretKey = key)
    },
) : NPCClient {
    private val clientLock = Any()
    private var client: NpubCashClientInterface? = null
    private var closed = false

    private fun getOrCreateClient(): NpubCashClientInterface = synchronized(clientLock) {
        check(!closed) { "NpubCashClient is closed" }
        client ?: clientFactory(baseUrl, secretKey).also { client = it }
    }

    override suspend fun getQuotes(): List<NPCQuote> = withContext(ioDispatcher) {
        getOrCreateClient().getQuotes(since = null).map(NPCService::fromCdkQuote)
    }

    override suspend fun setMintUrl(mintUrl: String): String = withContext(ioDispatcher) {
        val response = getOrCreateClient().setMintUrl(mintUrl = mintUrl)
        if (response.error) error("Failed to change mint.")
        response.mintUrl ?: mintUrl
    }

    override fun close() {
        val toClose = synchronized(clientLock) {
            closed = true
            client.also { client = null }
        }
        (toClose as? AutoCloseable)?.close()
    }
}
