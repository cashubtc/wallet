package com.cashu.me.Core

import com.cashu.me.Models.MintInfo
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** When a preference is in memory, when it is on disk, and what happens if it cannot be. */
class DataStorePreferenceStoreTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private lateinit var context: TestContext
    private lateinit var store: DataStorePreferenceStore

    @Before
    fun setUp() {
        context = TestContext(temporaryFolder.root)
        store = DataStorePreferenceStore(context, NAME)
    }

    private fun afterKill() = DataStorePreferenceStore(context.killed(), NAME)

    @Test
    fun aWriteIsReadAtOnceByEveryoneAndIsOnDiskOnceAwaited() = runBlocking {
        store.putString("key", "value")
        assertEquals("value", DataStorePreferenceStore(context, NAME).string("key"))

        store.awaitSaved()

        assertEquals("value", afterKill().string("key"))
    }

    @Test
    fun readsAndWritesDoNotWaitForTheDisk() = runBlocking {
        val busyDisk = BusyDisk(store)

        store.putString("key", "new")
        assertEquals("new", store.string("key"))
        assertNull("A write that is not on disk yet is not shown", store.string("committed"))

        busyDisk.release()
        store.awaitSaved()
        // The write that came in during the other one is not lost.
        assertEquals(mapOf("key" to "new", "committed" to "value"), afterKill().all())
        assertEquals(afterKill().all(), store.all())
    }

    @Test
    fun aWriteIsSavedWithoutAnyoneWaitingForIt() = runBlocking {
        val screen = launch(start = CoroutineStart.UNDISPATCHED) { store.putString("key", "value") }
        screen.cancelAndJoin()

        withTimeout(10_000) { while (afterKill().string("key") != "value") delay(5) }
    }

    @Test
    fun waitingForTheDiskIsNotCutShort() = runBlocking {
        val busyDisk = BusyDisk(store)
        store.putString("key", "value")
        val wentOn = CompletableDeferred<Map<String, Any>>()
        val work = launch(Dispatchers.Default, CoroutineStart.UNDISPATCHED) {
            store.awaitSaved()
            wentOn.complete(afterKill().all())
        }

        work.cancel()
        assertTrue(!wentOn.isCompleted)
        busyDisk.release()

        assertEquals("value", wentOn.await()["key"])
    }

    @Test
    fun aCommitThatFailsChangesNothing() {
        store.commit { putString("key", "old") }
        breakDisk()

        assertTrue(runCatching { store.commit { putString("key", "new") } }.isFailure)
        assertEquals("old", store.string("key"))

        repairDisk()
        store.commit { putString("key", "new") }
        assertEquals("new", store.string("key"))
        assertEquals("new", afterKill().string("key"))
    }

    @Test
    fun aWriteThatCannotBeSavedIsReportedAndSavedWithTheNextOne() = runBlocking {
        store.commit { putString("key", "old") }
        breakDisk()
        store.putString("key", "new")

        assertTrue(runCatching { store.awaitSaved() }.isFailure)
        assertEquals("new", store.string("key"))
        assertEquals("old", afterKill().string("key"))

        repairDisk()
        store.putBoolean("other", true)
        store.awaitSaved()
        assertEquals(mapOf("key" to "new", "other" to true), afterKill().all())
    }

    @Test
    fun aListIsDecodedOnceForEachTextThatIsStored() {
        val wallet = WalletStore(context, NAME)
        val other = WalletStore(context, NAME)
        wallet.saveProcessedNPCQuotes(listOf("first"))
        val read = wallet.loadProcessedNPCQuotes()
        assertEquals(listOf("first"), read)
        assertSame(read, wallet.loadProcessedNPCQuotes())

        // Written by somebody else, put back, and removed: never the old list.
        val snapshot = wallet.snapshotWalletScopedData()
        other.saveProcessedNPCQuotes(listOf("first", "second"))
        assertEquals(listOf("first", "second"), wallet.loadProcessedNPCQuotes())
        wallet.removeAllWalletData()
        assertEquals(emptyList<String>(), wallet.loadProcessedNPCQuotes())
        other.restoreWalletScopedData(snapshot)
        assertEquals(listOf("first"), wallet.loadProcessedNPCQuotes())
        assertNotSame(read, other.loadProcessedNPCQuotes())
    }

    @Test
    fun aMintThatIsRemovedLeavesTheListThatWasReadBefore() {
        val wallet = WalletStore(context, NAME)
        wallet.saveMints(listOf(MintInfo(url = "https://mint.test"), MintInfo(url = "https://other.test")))
        assertEquals(2, wallet.loadMints().size)
        wallet.setMintRemoved("https://mint.test", removed = true)
        assertEquals(listOf("https://other.test"), wallet.loadMints().map { it.url })
    }

    // DataStore writes to this file and then renames it.
    private val scratch get() = File(temporaryFolder.root, "datastore/$NAME.preferences_pb.tmp")

    private fun breakDisk() = assertTrue(File(scratch, "in the way").mkdirs())
    private fun repairDisk() = assertTrue(scratch.deleteRecursively())

    private companion object {
        const val NAME = "test_store"
    }
}

/** Keeps the file of [store] from being written until [release]. */
internal class BusyDisk(private val store: DataStorePreferenceStore) {
    private val entered = CountDownLatch(1)
    private val released = CountDownLatch(1)
    private val commit = CoroutineScope(Dispatchers.IO).async {
        store.commit {
            entered.countDown()
            released.await()
            putString("committed", "value")
        }
    }

    init {
        assertTrue(entered.await(10, TimeUnit.SECONDS))
    }

    suspend fun release() {
        released.countDown()
        commit.await()
    }
}
