package com.cashu.me.Core

import java.util.Base64
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import com.cashu.me.Core.Protocols.StorageKeys
import com.cashu.me.Models.PendingReceiveToken
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CashuRequestListenerTest {
    @Test
    fun paymentPayloadBuildsCashuATokenAndPreservesRequestId() {
        val result = CashuRequestListener.paymentPayloadToToken(
            """
            {
              "id": "request-1",
              "memo": "Thanks",
              "mint": "https://mint.example.com",
              "unit": "sat",
              "proofs": [{"amount":1,"id":"keyset","secret":"secret","C":"commitment"}]
            }
            """.trimIndent(),
        )

        assertEquals("request-1", result.requestId)
        assertTrue(result.token.startsWith("cashuA"))
        val payload = String(Base64.getUrlDecoder().decode(result.token.removePrefix("cashuA")), Charsets.UTF_8)
        val fields = Json.parseToJsonElement(payload).jsonObject
        val entry = fields["token"]!!.jsonArray.first().jsonObject
        assertEquals("https://mint.example.com", entry["mint"]!!.jsonPrimitive.content)
        assertEquals("sat", fields["unit"]!!.jsonPrimitive.content)
        assertEquals("Thanks", fields["memo"]!!.jsonPrimitive.content)
        assertEquals(1, entry["proofs"]!!.jsonArray.size)
    }

    @Test
    fun automaticClaimRequiresOptInAndPreviouslyTrustedMint() {
        assertFalse(CashuRequestListener.shouldAutoClaim(autoClaimEnabled = false, mintKnown = false))
        assertFalse(CashuRequestListener.shouldAutoClaim(autoClaimEnabled = false, mintKnown = true))
        assertFalse(CashuRequestListener.shouldAutoClaim(autoClaimEnabled = true, mintKnown = false))
        assertTrue(CashuRequestListener.shouldAutoClaim(autoClaimEnabled = true, mintKnown = true))
    }

    @Test
    fun heldAutomaticClaimRequiresListenerOwnershipAndKnownMint() {
        assertFalse(
            CashuRequestListener.shouldClaimHeldPayment(
                autoClaimEnabled = false,
                listenerHeld = true,
                mintKnown = true,
                locked = false,
            ),
        )
        assertFalse(
            CashuRequestListener.shouldClaimHeldPayment(
                autoClaimEnabled = true,
                listenerHeld = false,
                mintKnown = true,
                locked = false,
            ),
        )
        assertFalse(
            CashuRequestListener.shouldClaimHeldPayment(
                autoClaimEnabled = true,
                listenerHeld = true,
                mintKnown = false,
                locked = false,
            ),
        )
        assertTrue(
            CashuRequestListener.shouldClaimHeldPayment(
                autoClaimEnabled = true,
                listenerHeld = true,
                mintKnown = true,
                locked = false,
            ),
        )
    }

    @Test
    fun heldPaymentStillTimeLockedIsNotAutoClaimed() {
        assertFalse(
            CashuRequestListener.shouldClaimHeldPayment(
                autoClaimEnabled = true,
                listenerHeld = true,
                mintKnown = true,
                locked = true,
            ),
        )
    }

    @Test
    fun timeLockedPaymentIsKeptWithoutAnApprovalPromptUntilItUnlocks() {
        val now = 1_800_000_000_000L
        val held = PendingReceiveToken(
            tokenId = "held",
            token = "cashuAheld",
            amount = 1_000,
            dateEpochMillis = now,
            mintUrl = "https://mint.example.com",
            unit = "eur",
            cashuRequestId = "request-1",
            processedId = "event-1",
        )

        // An ordinary held payment asks for a decision now.
        assertTrue(CashuRequestListener.promptsForApproval(held, nowEpochMillis = now))
        // A time-locked one has nothing to decide until it unlocks.
        val timeLocked = held.copy(unlocksAtEpochMillis = now + 3 * 86_400_000)
        assertFalse(CashuRequestListener.promptsForApproval(timeLocked, nowEpochMillis = now))
        assertTrue(
            CashuRequestListener.promptsForApproval(
                timeLocked,
                nowEpochMillis = now + 3 * 86_400_000,
            ),
        )
    }

    @Test
    fun transientFailuresRemainRetryable() {
        assertFalse(
            CashuRequestListener.shouldMarkProcessed(
                CashuRequestListener.ClaimOutcome.TransientFailure,
            ),
        )
        assertTrue(
            CashuRequestListener.shouldMarkProcessed(
                CashuRequestListener.ClaimOutcome.Held,
            ),
        )
        assertTrue(
            CashuRequestListener.shouldMarkProcessed(
                CashuRequestListener.ClaimOutcome.Claimed,
            ),
        )
        assertTrue(
            CashuRequestListener.shouldMarkProcessed(
                CashuRequestListener.ClaimOutcome.Unclaimable,
            ),
        )
    }

    @Test
    fun listenerUsesFixedSevenDayLookback() {
        val now = 2_000_000L

        assertEquals(
            now - CashuRequestListener.LookbackWindowSeconds,
            CashuRequestListener.lookbackSince(now),
        )
    }

    @Test
    fun processedGiftWrapsAreClearedAtWalletBoundary() {
        assertTrue(StorageKeys.walletProcessedNip17GiftWraps in StorageKeys.walletBoundaryKeys)
    }

    @Test
    fun transientGiftWrapCanRetryButTerminalGiftWrapIsPersistentlyDeduplicated() {
        var stored = emptyList<String>()
        val tracker = ProcessedNip17EventTracker(
            load = { stored },
            save = { stored = it },
        )
        tracker.reload()

        assertTrue(tracker.begin("retryable"))
        tracker.finish("retryable", terminalOutcome = false)
        assertTrue(tracker.begin("retryable"))

        tracker.finish("retryable", terminalOutcome = true)
        assertEquals(listOf("retryable"), stored)
        assertFalse(tracker.begin("retryable"))

        val reloaded = ProcessedNip17EventTracker(
            load = { stored },
            save = { stored = it },
        )
        reloaded.reload()
        assertFalse(reloaded.begin("retryable"))
    }

    @Test
    fun concurrentRelayDuplicateIsSuppressedAndProcessedHistoryIsBounded() {
        var stored = emptyList<String>()
        val tracker = ProcessedNip17EventTracker(
            load = { stored },
            save = { stored = it },
            maxProcessedIds = 2,
        )
        tracker.reload()

        assertTrue(tracker.begin("event-1"))
        assertFalse(tracker.begin("event-1"))
        tracker.finish("event-1", terminalOutcome = true)
        assertTrue(tracker.begin("event-2"))
        tracker.finish("event-2", terminalOutcome = true)
        assertTrue(tracker.begin("event-3"))
        tracker.finish("event-3", terminalOutcome = true)

        assertEquals(listOf("event-2", "event-3"), stored)
        assertTrue(tracker.begin("event-1"))
        assertFalse(tracker.begin("event-2"))
    }
}
