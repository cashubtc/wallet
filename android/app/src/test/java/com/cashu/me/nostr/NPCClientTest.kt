package com.cashu.me.nostr

import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import org.cashudevkit.NpubCashClientInterface
import org.cashudevkit.NpubCashQuote
import org.cashudevkit.NpubCashUserResponse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

class NPCClientTest {
    @Test
    fun cdkNpcClientOffloadsConstructionAndFfiCallsToIoDispatcher() = runBlocking {
        val callerThread = Thread.currentThread().name
        val ioExecutor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "npc-io-test-worker")
        }
        val ioDispatcher = ioExecutor.asCoroutineDispatcher()
        val constructedOn = AtomicReference<String>()
        val getQuotesOn = AtomicReference<String>()
        val setMintOn = AtomicReference<String>()
        val closed = AtomicBoolean(false)

        val fakeNative = object : NpubCashClientInterface, AutoCloseable {
            override suspend fun getQuotes(since: ULong?): List<NpubCashQuote> {
                getQuotesOn.set(Thread.currentThread().name)
                return emptyList()
            }

            override suspend fun getMissingQuotes(quoteIds: List<String>): List<NpubCashQuote> = emptyList()

            override suspend fun getUserInfo(): NpubCashUserResponse =
                NpubCashUserResponse(error = false, mintUrl = null, pubkey = "", lockQuote = false)

            override suspend fun setMintUrl(mintUrl: String): NpubCashUserResponse {
                setMintOn.set(Thread.currentThread().name)
                return NpubCashUserResponse(error = false, mintUrl = mintUrl, pubkey = "", lockQuote = false)
            }

            override suspend fun setQuoteLocking(lockQuotes: Boolean): NpubCashUserResponse =
                NpubCashUserResponse(error = false, mintUrl = null, pubkey = "", lockQuote = lockQuotes)

            override fun close() {
                closed.set(true)
            }
        }

        val client = CdkNPCClient(
            baseUrl = "https://npubx.cash",
            secretKey = "nsec1test",
            ioDispatcher = ioDispatcher,
            clientFactory = { _, _ ->
                constructedOn.set(Thread.currentThread().name)
                fakeNative
            },
        )

        try {
            assertEquals(null, constructedOn.get())
            assertEquals(emptyList<NPCQuote>(), client.getQuotes())
            assertEquals("https://testnut.cashu.space", client.setMintUrl("https://testnut.cashu.space"))

            assertTrue(constructedOn.get()?.startsWith("npc-io-test-worker") == true)
            assertTrue(getQuotesOn.get()?.startsWith("npc-io-test-worker") == true)
            assertTrue(setMintOn.get()?.startsWith("npc-io-test-worker") == true)
            assertNotEquals(callerThread, constructedOn.get())
            assertNotEquals(callerThread, getQuotesOn.get())
            assertNotEquals(callerThread, setMintOn.get())
        } finally {
            client.close()
            ioDispatcher.close()
            ioExecutor.shutdownNow()
        }

        assertTrue(closed.get())
    }
}
