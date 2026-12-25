package com.cashu.me.settings

import com.cashu.me.model.P2PKKeyInfo
import com.cashu.me.wallet.MemorySecureStorage
import com.cashu.me.wallet.TestContext
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** What needs CDK to derive a key is in P2PKStorageTransactionInstrumentedTest. */
class P2PKKeyStoreTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private val key = P2PKKeyInfo(id = "key", publicKey = "02${"a".repeat(64)}", label = "Old")
    private val metadata = RecordingMetadataStore(listOf(key))
    private val keyStore by lazy {
        P2PKKeyStore(SettingsStore(TestContext(temporaryFolder.root)), MemorySecureStorage(), metadata)
    }
    private val shownLabel get() = keyStore.state.value.p2pkKeys.single().label

    @Test
    fun changesRunInTheOrderTheyWereAskedFor() = runBlocking {
        val changes = (1..50).map { number -> keyStore.change { setP2PKKeyNickname(key.id, "Name $number") } }

        changes.forEach { it.await().getOrThrow() }

        assertEquals((1..50).map { "Name $it" }, metadata.savedLabels)
        assertEquals("Name 50", shownLabel)
    }

    @Test
    fun aChangeIsSavedAfterItsScreenHasClosed() = runBlocking {
        val diskIsBusy = CountDownLatch(1)
        metadata.beforeSave = { diskIsBusy.await() }
        val change = keyStore.change { setP2PKKeyNickname(key.id, "New") }
        val screen = launch(Dispatchers.Default, CoroutineStart.UNDISPATCHED) { change.await() }

        screen.cancelAndJoin()
        assertEquals("Old", shownLabel)
        diskIsBusy.countDown()
        change.await().getOrThrow()

        assertEquals(listOf("New"), metadata.savedLabels)
        assertEquals("New", shownLabel)
    }

    @Test
    fun aChangeThatIsNotSavedIsNotShownAndDoesNotStopTheNext() = runBlocking {
        metadata.beforeSave = { error("The disk is full.") }
        val failed = keyStore.change { setP2PKKeyNickname(key.id, "Lost") }.await()
        assertTrue(failed.isFailure)
        assertEquals("Old", shownLabel)

        metadata.beforeSave = {}
        keyStore.change { setP2PKKeyNickname(key.id, "New") }.await().getOrThrow()
        assertEquals("New", shownLabel)
    }

    @Test
    fun markingAKeyUsedIsNotCutShortByACancelledPayment() = runBlocking {
        var recordedThePayment = false
        val claim = launch(start = CoroutineStart.UNDISPATCHED) {
            keyStore.markP2PKKeysUsed(listOf(key.publicKey))
            recordedThePayment = true
        }
        claim.cancelAndJoin()

        assertEquals(1, metadata.savedLabels.size)
        assertTrue(recordedThePayment)
    }

    @Test
    fun printingAKeyLeavesOutItsPrivateKey() {
        val secret = "5".repeat(64)
        val printed = listOf(
            PrimaryP2PKKey(key.publicKey, secret),
            LegacySettingsSecretParser.p2pkKeys(
                """[{"id":"key","publicKey":"${key.publicKey}","privateKey":"$secret"}]""",
            ).single().also { assertEquals(secret, it.privateKey) },
            LegacySettingsSecretMigration(listOf(key), pendingLegacySecrets = mapOf(key.id to secret)),
            keyStore.state.value,
        ).joinToString()

        assertTrue(key.publicKey in printed)
        assertFalse(secret in printed)
    }

    private class RecordingMetadataStore(initial: List<P2PKKeyInfo>) : P2PKMetadataStore {
        @Volatile override var keys = initial
        @Volatile override var pendingDeletionIds: Set<String> = emptySet()
        @Volatile var beforeSave: () -> Unit = {}
        val savedLabels = CopyOnWriteArrayList<String>()

        override fun saveKeys(keys: List<P2PKKeyInfo>, preservingLegacySecrets: Map<String, String>) {
            beforeSave()
            savedLabels += keys.map { it.label }
            this.keys = keys
        }
    }
}
