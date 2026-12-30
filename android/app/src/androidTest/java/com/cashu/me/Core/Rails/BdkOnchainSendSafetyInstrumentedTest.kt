package com.cashu.me.Core.Rails

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.cashu.me.Core.Rails.Onchain.BdkChainClient
import com.cashu.me.Core.Rails.Onchain.BdkOnchainWalletService
import com.cashu.me.Core.Rails.Onchain.OnchainChainServer
import com.cashu.me.Core.Rails.Onchain.OnchainNetwork
import com.cashu.me.Core.Rails.Onchain.OnchainOutpoint
import com.cashu.me.Core.Rails.Onchain.OnchainSendDraft
import com.cashu.me.Core.Rails.Onchain.OnchainWalletException
import java.io.File
import kotlinx.coroutines.runBlocking
import org.bitcoindevkit.Address
import org.bitcoindevkit.FullScanRequest
import org.bitcoindevkit.Network
import org.bitcoindevkit.SyncRequest
import org.bitcoindevkit.Transaction
import org.bitcoindevkit.Update
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The real BDK wallet, offline, with a stand-in chain server that fails on
 * cue (code review 2026-12-10): unconfirmed coins from others are never
 * spent, an unclear broadcast keeps its coins and resends the same bytes, a
 * refusal releases them, and frozen coins survive a database rebuild.
 *
 * Coins come from hand-built unconfirmed transactions applied as a mempool
 * sync would; nothing touches the network.
 */
@RunWith(AndroidJUnit4::class)
class BdkOnchainSendSafetyInstrumentedTest {
    private val abandonAbout = List(11) { "abandon" }.joinToString(" ") + " about"
    private val elsewhere = "tb1qw508d6qejxtdg4y5r3zarvary0c5xw7kxpjzsx"
    private val now = 1_800_000_000L

    /** A chain server whose broadcast and lookups do what the test says. */
    private class ScriptedServer : BdkChainClient() {
        var broadcastError: Throwable? = null
        var lookup: () -> Boolean = { false }
        val broadcasts = mutableListOf<ByteArray>()

        override fun fullScan(request: FullScanRequest, stopGap: Int): Update = error("offline")
        override fun sync(request: SyncRequest): Update = error("offline")
        override fun broadcast(transaction: Transaction) {
            broadcasts += transaction.serialize()
            broadcastError?.let { throw it }
        }
        override fun hasTransaction(txid: String): Boolean = lookup()
        override fun feeEstimates(): Map<Int, Double> = emptyMap()
        override fun height(): Int = 0
        override fun genesisHash(): String = OnchainNetwork.Signet.genesisHash
        override fun close() = Unit
    }

    private fun wallet(server: ScriptedServer, file: File? = null) = BdkOnchainWalletService(
        network = OnchainNetwork.Signet,
        server = OnchainChainServer.Esplora("https://example.invalid/api"),
        databaseFile = file,
        mnemonic = { abandonAbout },
        openClient = { server },
        nowEpochSeconds = { now },
    )

    /**
     * A minimal legacy-serialized transaction: one input from [prevTxid]:[vout]
     * (unsigned; the wallet never verifies scripts of applied transactions)
     * and one output of [sat] to [address].
     */
    private fun tx(prevTxidLE: ByteArray, vout: Int, sat: Long, address: String): ByteArray {
        val script = Address(address, Network.SIGNET).use { it.scriptPubkey().toBytes() }
        val out = java.io.ByteArrayOutputStream()
        fun le(value: Long, bytes: Int) = repeat(bytes) { out.write(((value shr (8 * it)) and 0xff).toInt()) }
        le(2, 4) // version
        out.write(1) // one input
        out.write(prevTxidLE)
        le(vout.toLong(), 4)
        out.write(0) // empty scriptSig
        le(0xfffffffdL, 4) // RBF sequence
        out.write(1) // one output
        le(sat, 8)
        out.write(script.size)
        out.write(script)
        le(0, 4) // locktime
        return out.toByteArray()
    }

    /** 50 000 sat from someone else to our first address, still unconfirmed. */
    private suspend fun receiveUnconfirmed(service: BdkOnchainWalletService) {
        val incoming = tx(ByteArray(32) { 7 }, 0, 50_000, service.peekAddress(change = false, index = 0))
        service.applyUnconfirmedForTest(incoming, now - 600)
    }

    /**
     * 49 000 sat of our own unconfirmed change (trusted), from a made-up
     * outside coin, as the iOS test records it. A child of the incoming coin
     * would read better, but BDK 3.2 leaves a child out of the canonical set
     * when it is applied after its unconfirmed parent.
     */
    private suspend fun unconfirmedChange(service: BdkOnchainWalletService): OnchainOutpoint {
        val own = tx(ByteArray(32) { 9 }, 0, 49_000, service.peekAddress(change = true, index = 0))
        service.applyUnconfirmedForTest(own, now - 300)
        return OnchainOutpoint(Transaction(own).use { it.computeTxid().use { id -> id.toString() } }, 0)
    }

    private fun draft(amount: Long, sendMax: Boolean = false) =
        OnchainSendDraft(address = elsewhere, amountSat = amount, sendMax = sendMax, feeRateSatPerVb = 2.0)

    @Test
    fun unconfirmedCoinsFromOthersAreNeverSpent() = runBlocking {
        val service = wallet(ScriptedServer())
        try {
            service.open()
            receiveUnconfirmed(service)
            assertEquals(50_000L, service.balance().untrustedPendingSat)
            listOf(draft(10_000), draft(0, sendMax = true)).forEach { attempt ->
                try {
                    service.preview(attempt)
                    fail("an unconfirmed incoming coin must not fund a payment")
                } catch (shortfall: OnchainWalletException.InsufficientFunds) {
                    // expected
                }
            }
            val coin = service.utxos().single()
            assertFalse(coin.isSpendable)
            try {
                service.preview(draft(10_000).copy(coins = listOf(coin.outpoint)))
                fail("coin control can't pick it either")
            } catch (unavailable: OnchainWalletException.CoinsUnavailable) {
                // expected
            }
        } finally {
            service.close()
        }
    }

    @Test
    fun ownUnconfirmedChangeIsSpendableAndPinned() = runBlocking {
        val service = wallet(ScriptedServer())
        try {
            service.open()
            receiveUnconfirmed(service)
            val change = unconfirmedChange(service)
            assertEquals(49_000L, service.balance().trustedPendingSat)
            val preview = service.preview(draft(10_000))
            assertEquals(listOf(change), preview.inputs)
            val max = service.preview(draft(0, sendMax = true))
            assertEquals(49_000L - max.feeSat, max.amountSat)
        } finally {
            service.close()
        }
    }

    @Test
    fun anUnclearBroadcastKeepsTheCoinsAndResendsTheSameTransaction() = runBlocking {
        val server = ScriptedServer().apply { broadcastError = java.io.IOException("timeout") }
        val service = wallet(server)
        try {
            service.open()
            receiveUnconfirmed(service)
            unconfirmedChange(service)
            val preview = service.preview(draft(10_000))
            val pinned = draft(10_000).copy(coins = preview.inputs, maxFeeSat = preview.feeSat, expectedAmountSat = 10_000)
            val txid = try {
                service.send(pinned)
                fail("expected possibly sent")
                ""
            } catch (possiblySent: OnchainWalletException.PossiblySent) {
                possiblySent.txid
            }
            // Reserved: that coin is spent and can't fund another payment;
            // only the pending payment's own change is left.
            assertFalse(service.utxos().any { it.outpoint in preview.inputs })
            try {
                service.preview(draft(45_000))
                fail("the reserved coin must not fund another payment")
            } catch (shortfall: OnchainWalletException.InsufficientFunds) {
                // expected
            }
            try {
                service.send(pinned)
                fail("the same quote can't be paid twice")
            } catch (changed: OnchainWalletException.QuoteChanged) {
                // expected
            }
            server.broadcastError = null
            assertEquals(txid, service.confirmBroadcast(txid).txid)
            assertEquals(2, server.broadcasts.size)
            assertArrayEquals(server.broadcasts[0], server.broadcasts[1])
        } finally {
            service.close()
        }
    }

    @Test
    fun aConfirmedRefusalReleasesTheCoins() = runBlocking {
        val refusal = org.bitcoindevkit.EsploraException.HttpResponse(400.toUShort(), "bad-txns")
        val server = ScriptedServer().apply {
            broadcastError = refusal
            lookup = { false }
        }
        val service = wallet(server)
        try {
            service.open()
            receiveUnconfirmed(service)
            unconfirmedChange(service)
            val preview = service.preview(draft(10_000))
            try {
                service.send(draft(10_000).copy(coins = preview.inputs, maxFeeSat = preview.feeSat))
                fail("expected a refusal")
            } catch (rejected: OnchainWalletException.BroadcastRejected) {
                // expected
            }
            assertEquals(preview.inputs, service.preview(draft(10_000)).inputs)
        } finally {
            service.close()
        }
    }

    @Test
    fun frozenCoinsSurviveARebuild() = runBlocking {
        val file = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "bdk-frozen-test.sqlite")
        file.delete()
        val service = wallet(ScriptedServer(), file)
        try {
            service.open()
            receiveUnconfirmed(service)
            val change = unconfirmedChange(service)
            service.setFrozen(change, frozen = true)
            service.rebuildDatabaseForTest()
            assertTrue(change.id in service.frozenOutpointsForTest())
        } finally {
            service.close()
            file.delete()
        }
    }

    @Test
    fun repeatedPreviewsDoNotAdvanceChangeAddressGap() = runBlocking {
        val service = wallet(ScriptedServer())
        try {
            service.open()
            receiveUnconfirmed(service)
            unconfirmedChange(service)
            // Change index 0 holds the coin this send spends, so the send's
            // change belongs at index 1, the first unused one.
            val firstChangeAddress = service.peekAddress(change = true, index = 1)
            // 25 previews exceed BDK's stop gap of 20; if previews leaked change
            // indices, the subsequent send's change would sit beyond the stop gap.
            repeat(25) {
                service.preview(draft(10_000))
            }
            val preview = service.preview(draft(10_000))
            service.send(draft(10_000).copy(coins = preview.inputs, maxFeeSat = preview.feeSat, expectedAmountSat = 10_000))
            val changeOutputs = service.utxos().filter { it.isChange }
            assertEquals(1, changeOutputs.size)
            assertEquals(firstChangeAddress, changeOutputs.single().address)
        } finally {
            service.close()
        }
    }
}
