package com.cashu.me.Core.CDK

import com.cashu.me.Core.Wallet.walletMessage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MintRestoreSafetyTest {
    private val mint = "https://mint.example"
    private fun saga(kind: String, url: String = mint) = """{"kind":"$kind","mint_url":"$url"}"""

    @Test fun unrelatedSendDoesNotBlockIssueCounterRecovery() {
        assertTrue(mintRestoreAllowed(listOf(saga("send", "https://other.example"), saga("mint")), mint, false))
    }
    @Test fun sameMintInputOperationsRemainProtected() {
        for (kind in listOf("send", "melt", "swap", "receive", "unknown")) {
            assertFalse(mintRestoreAllowed(listOf(saga(kind, "https://MINT.example/")), mint, false))
        }
        assertFalse(mintRestoreAllowed(listOf(saga("mint")), mint, true))
    }
    @Test fun malformedJournalFailsClosed() {
        for (json in listOf("invalid", "{}", """{"kind":"mint"}""")) {
            assertFalse(mintRestoreAllowed(listOf(json), mint, false))
        }
    }

    private val tokenId = "11111111-1111-4111-8111-111111111111"
    private val secondTokenId = "22222222-2222-4222-8222-222222222222"
    private fun send(id: String = tokenId, state: String = "token_created", type: String = "send", unit: String = "sat", url: String = mint) =
        """{"id":"$id","kind":"send","mint_url":"$url","unit":"$unit","state":{"type":"$type","state":"$state"}}"""
    private fun proof(owner: String? = tokenId, state: String = "PENDING_SPENT", url: String = mint) = MintRestoreProof(url, owner, state)
    private fun failure(sagas: List<String>, proofs: List<MintRestoreProof>) =
        runCatching { checkMintRestore(sagas, mint, proofs) }.exceptionOrNull()

    @Test fun unclaimedEcashIsTheNamedReasonRestoreWaits() {
        val failure = failure(
            listOf(send(), send(secondTokenId), saga("mint"), saga("melt", "https://other.example")),
            listOf(proof(), proof(secondTokenId), proof(null, "UNSPENT"), proof("elsewhere", "RESERVED", "https://other.example")),
        )
        assertTrue("Unexpected failure: $failure", failure is MintRestoreBlockedByPendingEcash)
        failure as MintRestoreBlockedByPendingEcash
        assertEquals(mint, failure.mintUrl)
        assertEquals("sat", failure.unit)
        assertEquals(listOf(tokenId, secondTokenId), failure.operationIds)
        assertEquals("You have unclaimed ecash from this mint. Reclaim it or wait until it's claimed, then try again.", failure.message)
        assertEquals(failure.message, failure.walletMessage.text)
    }

    @Test fun anyOtherHoldKeepsTheGenericBarrier() {
        val cases = listOf(
            // An unfinished send, a melt, or a malformed journal entry beside the token.
            listOf(send(), send(secondTokenId, "proofs_reserved")) to listOf(proof()),
            listOf(send(), send(secondTokenId, "rolling_back")) to listOf(proof()),
            listOf(send(), send(secondTokenId, "token_created", type = "rollback")) to listOf(proof()),
            listOf(send(), saga("melt")) to listOf(proof()),
            listOf(send(), "invalid") to listOf(proof()),
            // Proofs the token does not own, or not in the state a created token leaves.
            listOf(send()) to listOf(proof(), proof(null, "RESERVED")),
            listOf(send()) to listOf(proof(), proof(secondTokenId)),
            listOf(send()) to listOf(proof(state = "RESERVED")),
            listOf(send()) to listOf(proof(state = "PENDING")),
            // Tokens in two units cannot open one recovery screen.
            listOf(send(), send(secondTokenId, unit = "usd")) to listOf(proof(), proof(secondTokenId)),
            // Nothing pending to manage.
            emptyList<String>() to listOf(proof(null, "RESERVED")),
        )
        for ((sagas, proofs) in cases) {
            val failure = failure(sagas, proofs)
            assertTrue("Expected the generic barrier for $sagas / $proofs, got $failure", failure is IllegalStateException && failure !is MintRestoreBlockedByPendingEcash)
        }
    }

    @Test fun reclaimedTokenProofsDoNotHoldRestore() {
        // CDK leaves a revoked send's inputs SPENT with their operation still set;
        // restore never stores spent proofs, so they need no protection.
        assertEquals(null, failure(listOf(saga("mint")), listOf(proof(state = "SPENT"), proof(null, "UNSPENT"))))
    }

    @Test fun restoreProceedsWithoutHolds() {
        assertEquals(null, failure(listOf(saga("mint"), send(url = "https://other.example")), listOf(proof(null, "UNSPENT"), proof(url = "https://other.example"))))
    }
}
