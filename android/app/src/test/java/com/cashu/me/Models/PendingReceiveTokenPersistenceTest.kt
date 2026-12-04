package com.cashu.me.Models

import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PendingReceiveTokenPersistenceTest {
    private val json = Json { encodeDefaults = true }

    @Test
    fun distinctTokensWithTheSamePrefixSurviveSaveAndReload() {
        val prefix = "cashuA" + "a".repeat(80)
        val first = pendingReceiveToken(null).copy(token = prefix + "first", tokenId = prefix.take(64))
        val second = first.copy(token = prefix + "second")
        val saved = PendingReceiveToken.upsert(listOf(first), second)
        val restored = json.decodeFromString<List<PendingReceiveToken>>(json.encodeToString(saved))
        assertEquals(listOf(first.token, second.token), restored.map { it.token })
        org.junit.Assert.assertNotEquals(restored[0].id, restored[1].id)
    }

    @Test
    fun receivingTheSameLegacyTokenAgainUpdatesWithoutDuplicatingIt() {
        val legacy = pendingReceiveToken(null)
        val saved = PendingReceiveToken.upsert(listOf(legacy), legacy.copy(memo = "Updated"))
        assertEquals(1, saved.size)
        assertEquals("Updated", saved.single().memo)
        assertEquals(PendingReceiveToken.idFor(legacy.token), saved.single().id)
    }

    @Test
    fun memoSurvivesPersistenceRoundTrip() {
        val original = pendingReceiveToken(memo = "Coffee from Alice")

        val restored = json.decodeFromString<PendingReceiveToken>(
            json.encodeToString(original),
        )

        assertEquals("Coffee from Alice", restored.memo)
        assertEquals(original, restored)
    }

    @Test
    fun legacyPendingReceiveWithoutMemoDefaultsToAbsent() {
        val restored = json.decodeFromString<PendingReceiveToken>(
            """
            {
              "tokenId": "pending",
              "token": "cashuAtoken",
              "amount": 21,
              "dateEpochMillis": 100,
              "mintUrl": "https://mint.example.com",
              "unit": "sat"
            }
            """.trimIndent(),
        )

        assertNull(restored.memo)
    }

    @Test
    fun unlockMomentSurvivesPersistenceAndSaysWhetherItIsStillLocked() {
        val unlocksAt = 1_800_259_320_000L
        val original = pendingReceiveToken(memo = null).copy(unlocksAtEpochMillis = unlocksAt)

        val restored = json.decodeFromString<PendingReceiveToken>(json.encodeToString(original))

        assertEquals(unlocksAt, restored.unlocksAtEpochMillis)
        assertTrue(restored.isLocked(nowEpochMillis = unlocksAt - 1))
        // At the unlock moment itself it can be claimed.
        assertFalse(restored.isLocked(nowEpochMillis = unlocksAt))
        assertFalse(restored.isLocked(nowEpochMillis = unlocksAt + 1))
    }

    @Test
    fun entrySavedBeforeTimeLockedEcashHasNoUnlockMomentAndIsNotLocked() {
        // The wallet store's own JSON settings, on an entry written by an
        // earlier version.
        val storeJson = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        val restored = storeJson.decodeFromString<List<PendingReceiveToken>>(
            """
            [{
              "tokenId": "pending",
              "token": "cashuAtoken",
              "amount": 21,
              "dateEpochMillis": 100,
              "mintUrl": "https://mint.example.com",
              "unit": "sat",
              "cashuRequestId": "request-1",
              "processedId": "event-1",
              "memo": "Coffee"
            }]
            """.trimIndent(),
        ).single()

        assertNull(restored.unlocksAtEpochMillis)
        assertFalse(restored.isLocked(nowEpochMillis = 0))
        assertEquals("Coffee", restored.memo)
    }

    @Test
    fun keepingTheSameTimeLockedTokenAgainKeepsItsUnlockMoment() {
        val kept = pendingReceiveToken(memo = null).copy(unlocksAtEpochMillis = 5_000)
        val saved = PendingReceiveToken.upsert(emptyList(), kept)
        assertEquals(5_000L, saved.single().unlocksAtEpochMillis)
    }

    private fun pendingReceiveToken(memo: String?) = PendingReceiveToken(
        tokenId = "pending",
        token = "cashuAtoken",
        amount = 21,
        dateEpochMillis = 100,
        mintUrl = "https://mint.example.com",
        unit = "sat",
        memo = memo,
    )
}
