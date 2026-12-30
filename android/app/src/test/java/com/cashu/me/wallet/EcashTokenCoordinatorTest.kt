package com.cashu.me.wallet

import com.cashu.me.cdk.ReceiveRecoveryCandidate
import com.cashu.me.model.PendingReceiveToken
import com.cashu.me.wallet.WalletAreaFixture.Companion.MintUrl
import com.cashu.me.wallet.WalletAreaFixture.Companion.OtherMintUrl
import com.cashu.me.wallet.WalletAreaFixture.Companion.withArea
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EcashTokenCoordinatorTest {
    @Test
    fun `a payment on a request is received once`() = withArea {
        val ecash = coordinator()

        assertEquals(25L, ecash.receiveCashuRequestPayment("token", requestId = "request"))
        assertEquals(0L, ecash.receiveCashuRequestPayment("token", requestId = "request"))

        assertEquals(525L, state.balance)
        assertEquals(listOf("request"), walletStore.loadProcessedCashuRequests())
        assertEquals(listOf(25L), published.map { it.amount })
    }

    @Test
    fun `a swap whose answer was lost is resumed and not sent again`() = withArea {
        var swaps = 0
        gateway.beforeReceive = {
            swaps++
            // The mint swapped the token; the wallet does not have the ecash yet.
            gateway.receiveCandidates = listOf(ReceiveRecoveryCandidate(OtherMintUrl, "sat"))
            error("The connection was lost.")
        }

        assertTrue(runCatching { coordinator().receiveTokens("token") }.isFailure)

        assertEquals(1, swaps)
        assertEquals(1, gateway.receiveRecoveryCalls)
        assertEquals(listOf(MintUrl, OtherMintUrl), state.mints.map { it.url })
        assertEquals(emptyList<ReceivedPaymentEvent>(), published)
    }

    @Test
    fun `every interrupted receipt is shown before any of them is recovered`() = withArea {
        walletStore.setMintRemoved("https://removed.test", removed = true)
        gateway.receiveCandidates = listOf(OtherMintUrl, "https://removed.test", "https://third.test").map { ReceiveRecoveryCandidate(it, "sat") }
        gateway.nextFailure = IllegalStateException("offline")

        coordinator().reconcileReceivedAccounts()

        assertEquals(listOf(MintUrl, OtherMintUrl, "https://third.test"), state.mints.map { it.url })
        // The first one failed, and the mint the user removed was not asked.
        assertEquals(2, gateway.receiveRecoveryCalls)
        assertEquals(emptyList<ReceivedPaymentEvent>(), published)
    }

    @Test
    fun `recovering receipts does not hold up a deletion`() = withArea {
        gateway.receiveCandidates = listOf(ReceiveRecoveryCandidate(OtherMintUrl, "sat"))

        val deletion = operations.walletOperation {
            val waiting = scope.launch { operations.gate.whileIdle { } }
            while (!operations.gate.isClosed) yield()
            coordinator().reconcileReceivedAccounts()
            waiting
        }
        deletion.join()

        assertEquals(0, gateway.receiveRecoveryCalls)
    }

    @Test
    fun `a sent token is kept under its transaction`() = withArea {
        gateway.sentTransactionId = "transaction"

        val sent = coordinator().sendTokens(21, memo = null, p2pkPubkey = null, mintUrl = null)

        assertEquals(mapOf("transaction" to sent.token), walletStore.loadSavedTokens())
        assertEquals(478L, state.balance)
    }

    @Test
    fun `a token is redeemed only when everything stored before is on disk`() = withArea {
        val disk = busyWalletDisk()
        walletStore.setMintRemoved(OtherMintUrl, removed = true)
        var onDisk: Boolean? = null
        gateway.beforeReceive = { onDisk = walletStoreAfterKill.isMintRemoved(OtherMintUrl) }

        val receive = scope.async { coordinator().receiveTokens("token") }
        delay(50)
        assertNull("The token was redeemed before the disk was ready", onDisk)
        disk.release()

        assertEquals(25L, receive.await())
        assertEquals(true, onDisk)
    }

    @Test
    fun `a token kept for later is on disk when the page closes`() = withArea {
        val disk = busyWalletDisk()
        val save = scope.launch { coordinator().savePendingReceiveToken(pending) }
        yield()
        save.cancel()
        assertFalse("The page closed before the token was on disk", save.isCompleted)

        disk.release()
        save.join()

        assertEquals(listOf(pending), walletStoreAfterKill.loadPendingReceiveTokens())
        assertEquals(listOf(pending), state.pendingReceiveTokens)
    }

    @Test
    fun `a token that cannot be kept for later is not in the list`() = withArea {
        val held = pending.copy(tokenId = PendingReceiveToken.idFor("held"), token = "held")
        coordinator().savePendingReceiveToken(held)
        breakWalletDisk()

        assertTrue(runCatching { coordinator().savePendingReceiveToken(pending) }.isFailure)
        assertTrue(runCatching { coordinator().savePendingReceiveToken(held.copy(memo = "new")) }.isFailure)
        assertEquals(listOf(held), state.pendingReceiveTokens)

        repairWalletDisk()
        coordinator().savePendingReceiveToken(pending)
        assertEquals(listOf(held, pending), walletStoreAfterKill.loadPendingReceiveTokens())
    }

    @Test
    fun `a sent token and a received payment survive a kill right after`() = withArea {
        gateway.sentTransactionId = "transaction"

        val sent = coordinator().sendTokens(21, memo = null, p2pkPubkey = null, mintUrl = null)
        assertEquals(mapOf("transaction" to sent.token), walletStoreAfterKill.loadSavedTokens())

        coordinator().receiveCashuRequestPayment("token", requestId = "request")
        assertEquals(listOf("request"), walletStoreAfterKill.loadProcessedCashuRequests())
    }

    private val pending = PendingReceiveToken(
        tokenId = PendingReceiveToken.idFor("token"),
        token = "token",
        amount = 25,
        dateEpochMillis = 1,
        mintUrl = MintUrl,
    )

    private fun WalletAreaFixture.coordinator() = EcashTokenCoordinator(
        lane = lane,
        ledger = ledger,
        operations = operations,
        walletStore = walletStore,
        cashuRequestStore = cashuRequestStore,
        p2pkKeyStore = p2pkKeyStore,
        receivedPayments = receivedPayments,
        gateway = gateway,
        mints = mints,
    )
}
