package com.cashu.me.Core

import com.cashu.me.Core.CDK.SagaRecoveryReport
import com.cashu.me.Core.WalletAreaFixture.Companion.OtherMintUrl
import com.cashu.me.Core.WalletAreaFixture.Companion.withArea
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WalletMaintenanceTest {
    private var sweeps = 0

    @Test
    fun `coming to the foreground looks for payments once`() = withArea {
        val maintenance = maintenance()

        maintenance.onAppEnteredForeground()
        eventually { gateway.sagaRecoveryCalls.get() == 1 && sweeps == 1 }
        maintenance.onAppEnteredForeground()
        eventually { gateway.sagaRecoveryCalls.get() == 2 }

        // The invoices were just checked; the melts cost nothing to look at.
        assertEquals(1, sweeps)
        maintenance.stop()
    }

    @Test
    fun `nothing is asked before the wallet is open`() = withArea {
        lane.update { copy(isRuntimeReady = false) }
        val maintenance = maintenance()

        maintenance.onAppEnteredForeground()
        repeat(20) { yield() }

        assertEquals(0, sweeps)
        assertEquals(0, gateway.sagaRecoveryCalls.get())
        maintenance.stop()
    }

    @Test
    fun `startup shows what a recovered payment changed`() = withArea {
        hold(OtherMintUrl, 100)
        val maintenance = maintenance(recover = { mintUrl ->
            if (mintUrl == OtherMintUrl) gateway.setBalance(OtherMintUrl, 130)
            SagaRecoveryReport(recovered = if (mintUrl == OtherMintUrl) 1 else 0, compensated = 0, skipped = 0, failed = 0)
        })
        lane.update { copy(transactionUpdateVersion = 1) }

        maintenance.startDeferredStartupMaintenance(hasStoredWallet = true)
        eventually { sweeps == 1 }
        maintenance.stop()

        assertEquals(630L, state.balance)
        assertTrue(android.util.Log.ERRORS.isEmpty())
    }

    @Test
    fun `a new wallet has nothing to catch up on`() = withArea {
        val maintenance = maintenance()

        maintenance.startDeferredStartupMaintenance(hasStoredWallet = false)
        maintenance.stop()

        assertEquals(0, sweeps)
        assertNull(state.startupFailure)
    }

    private fun WalletAreaFixture.maintenance(
        recover: suspend (String) -> SagaRecoveryReport = { SagaRecoveryReport(0, 0, 0, 0) },
    ): WalletMaintenance {
        val melts = MeltCoordinator(lane, ledger, operations, gateway)
        val transfers = MintTransferCoordinator(
            lane, ledger, operations, walletStore, mintQuotes = gateway, melts = gateway,
            melt = melts::meltForMintTransfer, issueMintQuote = { false },
        )
        val ecash = EcashTokenCoordinator(
            lane, ledger, operations, walletStore, cashuRequestStore, settingsManager, receivedPayments, gateway, mints,
        )
        val quotes = MintQuoteCoordinator(
            lane, ledger, operations, walletStore, cashuRequestStore, receivedPayments, gateway,
            recoverIncompleteSagas = recover, useWebsockets = { false }, trackReceivedMint = { _, _ -> },
            reconcileReceivedAccounts = {}, noteTransferIssued = {}, failEndedTransfers = { sweeps++ }, backUpMints = {},
        )
        return WalletMaintenance(
            lane, ledger, operations, ecash, melts, quotes, transfers, npcService, nwcManager,
            recoverIncompleteSagas = recover, startNwc = false,
        )
    }
}
