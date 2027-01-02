package com.cashu.me.ui.restore

import com.cashu.me.model.RestoreMintResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The restore step owns the errors of the work it started, and only those. */
class RestoreProgressStateTest {
    private val first = "https://first.example"
    private val second = "https://second.example"

    private fun recovered(url: String) =
        RestoreMintResult(mintUrl = url, mintName = "Mint", spent = 0, unspent = 21, pending = 0)

    private fun CoroutineScope.state(
        vararg urls: String,
        restoreFromMint: suspend (String) -> RestoreMintResult,
    ) = RestoreProgressState(this, restoreFromMint, urls.toList())

    @Test
    fun aFailedMintIsReportedUntilTheNextAttemptStarts() = runBlocking {
        val retry = CompletableDeferred<RestoreMintResult>()
        var attempts = 0
        val state = state(first) {
            attempts += 1
            if (attempts == 1) error("Mint is offline") else retry.await()
        }

        state.restoreAll()
        assertEquals("Mint is offline", state.errorMessage)
        assertTrue(state.phases[first] is RestoreMintPhase.Failed)
        assertTrue(state.allSettled)

        state.retry(first)
        yield()
        assertNull(state.errorMessage)

        retry.complete(recovered(first))
        while (!state.allSettled) yield()
        assertNull(state.errorMessage)
        assertEquals(21L, state.totalRecovered)
    }

    @Test
    fun aLaterMintClearsTheEarlierFailureButNotItsRow() = runBlocking {
        val state = state(first, second) { url ->
            if (url == first) error("Mint is offline") else recovered(url)
        }

        state.restoreAll()

        assertNull(state.errorMessage)
        assertTrue(state.phases[first] is RestoreMintPhase.Failed)
        assertTrue(state.phases[second] is RestoreMintPhase.Recovered)
    }

    @Test
    fun leavingMidRestoreIsNotReportedAsAFailure() = runBlocking {
        val state = state(first) { CompletableDeferred<RestoreMintResult>().await() }
        val restore = launch(start = CoroutineStart.UNDISPATCHED) { state.restoreAll() }

        restore.cancel(CancellationException("Screen left"))
        restore.join()

        assertNull(state.errorMessage)
        assertEquals(RestoreMintPhase.Restoring, state.phases[first])
    }

    @Test
    fun aFailedFinishOffersContinueAgainAndTheNextTryClearsTheMessage() = runBlocking {
        val state = state(first) { recovered(it) }
        state.restoreAll()

        state.beginFinishing()
        assertTrue(state.finishing)
        assertNull(state.errorMessage)

        state.finishingFailed()
        assertFalse(state.finishing)
        assertEquals(
            "Couldn't finish restore. Your recovered wallet is still available. Try again.",
            state.errorMessage,
        )

        state.beginFinishing()
        assertTrue(state.finishing)
        assertNull(state.errorMessage)
    }

    @Test
    fun onlyTheWelcomeRestoreSendsPeopleToSettingsWhenNothingIsFound() = runBlocking {
        val state = state(first) { recovered(it).copy(unspent = 0) }
        state.restoreAll()

        assertEquals("No funds found on these mints.", state.subhead(inSettings = true))
        assertTrue(state.subhead.endsWith("continue and restore them in Settings."))
    }
}
