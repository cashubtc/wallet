package com.cashu.me.wallet

import com.cashu.me.model.PaymentMethodKind
import com.cashu.me.wallet.WalletManagerHarness.Companion.MintUrl
import com.cashu.me.wallet.WalletManagerHarness.Companion.withWallet
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the wallet does on its own after it was opened, while the user can already use it. */
class WalletManagerStartupTest {
    @Test
    fun `deleting the wallet waits for the maintenance step that is running and ends the rest`() = withWallet {
        addMint(OtherMintUrl)
        val events = CopyOnWriteArrayList<String>()
        gateway.onRepositoryClosed = { events += "closed" }
        val held = HeldCall()
        gateway.beforeSagaRecovery = { mintUrl ->
            held.invoke()
            events += mintUrl
        }
        val launched = relaunched(runStartupMaintenance = true)
        launched.initialize()
        held.awaitEntered()

        val deletion = screen.async { launched.deleteWallet() }
        settle()
        assertEquals(emptyList<String>(), events)
        held.release()
        withTimeout(WalletManagerHarness.TimeoutMs) { deletion.await() }
        settle()

        assertEquals(listOf(MintUrl, "closed"), events)
        assertTrue(walletStore.loadMints().isEmpty())
    }

    @Test
    fun `a mint that cannot be reached does not keep the others from being recovered`() = withWallet {
        addMint(OtherMintUrl)
        val recovered = CopyOnWriteArrayList<String>()
        gateway.beforeSagaRecovery = { mintUrl ->
            if (mintUrl == MintUrl) throw IOException("offline")
            recovered += mintUrl
        }
        val quote = manager.createMintQuote(40, PaymentMethodKind.Bolt11).id
        gateway.markMintQuotePaid(quote)

        val launched = relaunched(runStartupMaintenance = true)
        launched.initialize()

        // The last step issues what was paid while the app was closed.
        withTimeout(WalletManagerHarness.TimeoutMs) { launched.state.first { it.balance == 540L } }
        assertTrue(OtherMintUrl in recovered)
    }

    private companion object {
        const val OtherMintUrl = "https://second.test"
    }
}
