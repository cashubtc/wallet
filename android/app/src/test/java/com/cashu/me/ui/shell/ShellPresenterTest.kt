package com.cashu.me.ui.shell

import com.cashu.me.Core.Navigation.CashuRoute
import com.cashu.me.Core.Navigation.DeepLinkResult
import com.cashu.me.Models.PendingReceiveToken
import com.cashu.me.ui.navigation.Routes
import com.cashu.me.ui.navigation.TopTab
import com.cashu.me.ui.send.SendEcashDraft
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ShellPresenterTest {
    private var ready = true
    private val navigation = mutableListOf<Any>()
    private val presenter = ShellPresenter(
        isRuntimeReady = { ready },
        openTab = { navigation += it },
        openRoute = { navigation += it },
    )

    // region Opening

    @Test
    fun openingASurfaceReplacesTheOneThatIsUp() {
        openFlow(WalletFlow.Send)
        openScanner()
        assertEquals(ShellPresentation.Scanner(ScannerTarget.Auto), presenter.presentation)
        assertNull(presenter.flow)

        openReceiveDetail()
        assertEquals(ShellPresentation.ReceiveDetail(Token), presenter.presentation)
        assertNull(presenter.scannerTarget)
    }

    @Test
    fun aClosedWalletOpensNoPaymentSurface() {
        ready = false

        openFlow(WalletFlow.Send)
        openReceiveDetail()
        assertEquals(ShellPresentation.None, presenter.presentation)

        // The camera needs nothing from the wallet.
        openScanner()
        presenter.onScanned(Token)
        assertEquals(ShellPresentation.None, presenter.presentation)
    }

    @Test
    fun aFlowOpensInItsOwnSheetHeightWithTheBackdropDrawn() {
        openFlow(WalletFlow.SendEcash)
        assertFalse(presenter.flowUsesCompactSheet)
        assertTrue(presenter.isFlowBackdropVisible)

        presenter.setFlowUsesCompactSheet(WalletFlow.SendEcash, true)
        presenter.swapFlow(WalletFlow.ReceiveLightning)
        assertFalse(presenter.flowUsesCompactSheet)

        presenter.setFlowUsesCompactSheet(WalletFlow.SendEcash, true)
        assertFalse("A flow on its way out no longer sizes the sheet", presenter.flowUsesCompactSheet)
    }

    // endregion

    // region Leaving the flow sheet

    @Test
    fun aHandoffOpensItsPageOnlyOnceTheSheetHasGone() {
        openFlow(WalletFlow.ReceiveEcash)
        presenter.handoff.request(FlowHandoffDestination.ReceiveDetail(Token)) { startSheetDown() }
        assertEquals(WalletFlow.ReceiveEcash, presenter.flow)

        presenter.onFlowDismissed()

        assertEquals(ShellPresentation.ReceiveDetail(Token), presenter.presentation)
    }

    @Test
    fun aHandoffToAPageOrTabLeavesNoSurfaceUp() {
        openFlow(WalletFlow.ReceiveEcash)
        presenter.handoff.request(FlowHandoffDestination.NavRoute("request/1")) { startSheetDown() }
        dismissFlow()
        openFlow(WalletFlow.Send)
        presenter.handoff.request(FlowHandoffDestination.NavTab(TopTab.History)) { startSheetDown() }
        dismissFlow()

        assertEquals(listOf("request/1", TopTab.History), navigation)
        assertEquals(ShellPresentation.None, presenter.presentation)
    }

    @Test
    fun aFlowOpenedBehindTheClosingSheetWaitsForThatSheetToLeaveComposition() {
        openFlow(WalletFlow.Send)
        startSheetDown()
        openFlow(WalletFlow.ReceiveEcash)
        assertEquals("The closing sheet keeps its content", WalletFlow.Send, presenter.flow)

        presenter.onFlowDismissed()
        assertEquals("The old, hidden sheet must not be reused", ShellPresentation.None, presenter.presentation)

        presenter.onFlowSheetGone()
        assertEquals(WalletFlow.ReceiveEcash, presenter.flow)
        assertFalse(presenter.handoff.sheetClosing)
    }

    @Test
    fun nothingInterruptsAFlowThatWaitsForTheOldSheetToGo() {
        openFlow(WalletFlow.Send)
        startSheetDown()
        openFlow(WalletFlow.ReceiveEcash)
        presenter.onFlowDismissed()

        assertNull(presenter.presentNext(pendingInterrupts(Held, TokenLink), locked = false))

        presenter.onFlowSheetGone()
        assertEquals(WalletFlow.ReceiveEcash, presenter.flow)
    }

    @Test
    fun aPressOnTheTabsReplacesThePageThatWaited() {
        openFlow(WalletFlow.ReceiveEcash)
        presenter.handoff.request(FlowHandoffDestination.ReceiveDetail(Token)) { startSheetDown() }
        presenter.handoff.cancel()
        openScanner()

        presenter.onFlowDismissed()

        assertEquals(ShellPresentation.Scanner(ScannerTarget.Auto), presenter.presentation)
    }

    @Test
    fun aSecondDismissalReportDoesNotCloseWhatOpenedNext() {
        openFlow(WalletFlow.Send)
        presenter.handoff.request(FlowHandoffDestination.Scanner(ScannerTarget.Auto)) { startSheetDown() }
        presenter.onFlowDismissed()

        presenter.onFlowDismissed()

        assertEquals(ScannerTarget.Auto, presenter.scannerTarget)
    }

    @Test
    fun aCaughtSheetStaysUpAndDropsThePageThatWaited() {
        openFlow(WalletFlow.ReceiveEcash)
        presenter.handoff.request(FlowHandoffDestination.ReceiveDetail(Token)) { startSheetDown() }
        assertFalse(presenter.isFlowBackdropVisible)

        presenter.onFlowBackdropChanged(true)
        assertTrue(presenter.isFlowBackdropVisible)
        dismissFlow()

        assertEquals(ShellPresentation.None, presenter.presentation)
    }

    @Test
    fun aPayloadReadAsTheSheetClosesLeavesTheCloseStanding() {
        openFlow(WalletFlow.Contactless)
        startSheetDown()

        presenter.swapToSendUnlessClosing(Request)
        assertEquals(WalletFlow.Contactless, presenter.flow)

        dismissFlow()
        presenter.swapToSendUnlessClosing(Request)
        presenter.swapFlow(WalletFlow.Send)
        assertEquals("A flow that is gone swaps nothing", ShellPresentation.None, presenter.presentation)
        assertNull(presenter.sendPrefill)
    }

    @Test
    fun aPayloadReadInAnOpenFlowSwapsToSendFilledIn() {
        openFlow(WalletFlow.Contactless)

        presenter.swapToSendUnlessClosing(Request)

        assertEquals(WalletFlow.Send, presenter.flow)
        assertEquals(Request, presenter.sendPrefill)
        presenter.onSendPrefillTaken()
        assertNull(presenter.sendPrefill)
    }

    // endregion

    // region Dismiss lock

    @Test
    fun aFreshSurfaceStartsUnlocked() {
        openFlow(WalletFlow.Send)
        presenter.setDismissLocked(ShellPresentation.Flow(WalletFlow.Send), true)
        assertTrue(presenter.isDismissLocked)

        presenter.swapFlow(WalletFlow.Contactless)

        assertFalse(presenter.isDismissLocked)
    }

    @Test
    fun aSurfaceOnItsWayOutCannotLockOrUnlockTheOneThatIsUp() {
        openFlow(WalletFlow.BitchatPay)
        presenter.swapFlow(WalletFlow.Send)
        presenter.setDismissLocked(ShellPresentation.Flow(WalletFlow.Send), true)

        presenter.setDismissLocked(ShellPresentation.Flow(WalletFlow.BitchatPay), false)
        assertTrue(presenter.isDismissLocked)

        dismissFlow()
        openReceiveDetail()
        presenter.setDismissLocked(ShellPresentation.Flow(WalletFlow.Send), true)
        assertFalse(presenter.isDismissLocked)
    }

    // endregion

    // region Scanner

    @Test
    fun aScannedTokenOpensTheClaimPage() {
        openScanner()
        presenter.onScanned("  $Token\n")

        assertEquals(ShellPresentation.ReceiveDetail(Token), presenter.presentation)
    }

    @Test
    fun aScannedPayableOpensSendFilledIn() {
        openScanner()
        presenter.onScanned(Request)

        assertEquals(WalletFlow.Send, presenter.flow)
        assertEquals(Request, presenter.sendPrefill)
    }

    @Test
    fun aScannedMintUrlOpensTheMintsTab() {
        openScanner()
        presenter.onScanned("https://mint.example")

        assertEquals(ShellPresentation.None, presenter.presentation)
        assertEquals(listOf(TopTab.Mints), navigation)
        assertEquals("https://mint.example", presenter.mintPrefill)
        presenter.onMintPrefillTaken()
        assertNull(presenter.mintPrefill)
    }

    @Test
    fun aKeyScanReturnsToSendEcashWithItsDraftAndTheKey() {
        startKeyScan()
        // Whatever the code holds, the lock field judges it.
        presenter.onScanned(" $Token ")

        assertEquals(WalletFlow.SendEcash, presenter.flow)
        assertEquals(Token, presenter.p2pkPrefill)
        assertEquals(Draft, presenter.sendEcashDraft)
        presenter.onP2pkPrefillTaken()
        assertNull(presenter.p2pkPrefill)
    }

    @Test
    fun cancelingAKeyScanReturnsToSendEcashWithItsDraft() {
        startKeyScan()
        presenter.closeScanner()

        assertEquals(WalletFlow.SendEcash, presenter.flow)
        assertEquals(Draft, presenter.sendEcashDraft)
        assertNull(presenter.p2pkPrefill)
    }

    @Test
    fun sendEcashOpenedFromSendForgetsAnOldDraft() {
        startKeyScan()
        presenter.closeScanner()
        presenter.swapFlow(WalletFlow.Send)

        presenter.swapToSendEcash()

        assertEquals(WalletFlow.SendEcash, presenter.flow)
        assertNull(presenter.sendEcashDraft)
    }

    @Test
    fun aClosedScannerAnswersNothing() {
        openScanner()
        presenter.closeScanner()
        assertEquals(ShellPresentation.None, presenter.presentation)

        presenter.onScanned(Token)
        presenter.onP2pkKey("02key")
        presenter.closeScanner()

        assertEquals(ShellPresentation.None, presenter.presentation)
        assertNull(presenter.p2pkPrefill)
    }

    @Test
    fun everyScannerOpeningIsANewSessionAndTheLeavingOneKeepsItsTarget() {
        openScanner()
        val first = presenter.scannerSession
        presenter.closeScanner()
        assertEquals(first, presenter.scannerSession)

        startKeyScan()
        assertEquals(first + 1, presenter.scannerSession)
        presenter.closeScanner()
        assertEquals(ScannerTarget.P2pkLock, presenter.lastScannerTarget)
    }

    // endregion

    // region Interrupts

    @Test
    fun aHeldPaymentOpensItsClaimPageOnceTheShellIsIdle() {
        val pending = pendingInterrupts(Held, null)
        val held = ShellInterrupt.HeldPayment(Held.token)

        openFlow(WalletFlow.Send)
        assertNull(presenter.presentNext(pending, locked = false))
        dismissFlow()
        openScanner()
        assertNull(presenter.presentNext(pending, locked = false))
        presenter.closeScanner()
        openReceiveDetail()
        assertNull(presenter.presentNext(pending, locked = false))
        presenter.closeReceiveDetail()
        assertNull(presenter.presentNext(pending, locked = true))
        ready = false
        assertNull(presenter.presentNext(pending, locked = false))
        ready = true

        assertEquals(held, presenter.presentNext(pending, locked = false))
        assertEquals(Held.token, presenter.receiveDetailToken)
    }

    @Test
    fun aHeldPaymentGoesBeforeALinkAndTheLinkWaitsForItToClose() {
        assertEquals(
            ShellInterrupt.HeldPayment(Held.token),
            presenter.presentNext(pendingInterrupts(Held, TokenLink), locked = false),
        )
        assertNull(presenter.presentNext(pendingInterrupts(null, TokenLink), locked = false))

        presenter.closeReceiveDetail()

        assertEquals(
            ShellInterrupt.DeepLink(TokenLink),
            presenter.presentNext(pendingInterrupts(null, TokenLink), locked = false),
        )
        assertEquals(Token, presenter.receiveDetailToken)
    }

    @Test
    fun paymentLinksOpenTheirSurface() {
        openLink(CashuRoute.Send, Request)
        assertEquals(WalletFlow.Send, presenter.flow)
        assertEquals(Request, presenter.sendPrefill)
        dismissFlow()

        openLink(CashuRoute.Receive, " ")
        assertEquals("A link without a token opens the paste sheet", WalletFlow.ReceiveEcash, presenter.flow)
        dismissFlow()

        openLink(CashuRoute.Contactless)
        assertEquals(WalletFlow.Contactless, presenter.flow)
        dismissFlow()

        openLink(CashuRoute.Scanner)
        assertEquals(ScannerTarget.Auto, presenter.scannerTarget)
    }

    @Test
    fun linksThatOnlyMoveTheTabsOpenAtOnceEvenPastAWaitingPayment() {
        openFlow(WalletFlow.Send)
        val link = DeepLinkResult(CashuRoute.Mints, "https://mint.example")

        assertEquals(
            ShellInterrupt.DeepLink(link),
            presenter.presentNext(pendingInterrupts(Held, link), locked = true),
        )

        assertEquals(WalletFlow.Send, presenter.flow)
        assertEquals("https://mint.example", presenter.mintPrefill)
        openLink(CashuRoute.Main)
        openLink(CashuRoute.History)
        openLink(CashuRoute.Settings)
        assertEquals(listOf(TopTab.Mints, TopTab.Home, TopTab.History, Routes.SETTINGS), navigation)
    }

    // endregion

    // region Losing the wallet

    @Test
    fun losingTheWalletClosesItsSurfacesAndForgetsWhatWaitedOnThem() {
        openFlow(WalletFlow.ReceiveEcash)
        presenter.setDismissLocked(ShellPresentation.Flow(WalletFlow.ReceiveEcash), true)
        presenter.handoff.request(FlowHandoffDestination.ReceiveDetail(Token)) { startSheetDown() }
        ready = false
        presenter.onRuntimeLost()
        presenter.onFlowSheetGone()
        assertEquals(ShellPresentation.None, presenter.presentation)
        assertFalse(presenter.isDismissLocked)

        ready = true
        openFlow(WalletFlow.Send)
        dismissFlow()
        assertEquals("The old wallet's page must not open", ShellPresentation.None, presenter.presentation)

        openReceiveDetail()
        presenter.onRuntimeLost()
        assertEquals(ShellPresentation.None, presenter.presentation)
    }

    @Test
    fun losingTheWalletLeavesTheScannerUp() {
        openScanner()
        presenter.onRuntimeLost()

        assertEquals(ScannerTarget.Auto, presenter.scannerTarget)
    }

    // endregion

    private fun openFlow(flow: WalletFlow) = presenter.openFromTabs(FlowHandoffDestination.Flow(flow))

    private fun openScanner() = presenter.openFromTabs(FlowHandoffDestination.Scanner(ScannerTarget.Auto))

    private fun openReceiveDetail() = presenter.openFromTabs(FlowHandoffDestination.ReceiveDetail(Token))

    private fun openLink(route: CashuRoute, payload: String? = null) {
        val link = DeepLinkResult(route, payload)
        assertEquals(
            ShellInterrupt.DeepLink(link),
            presenter.presentNext(pendingInterrupts(null, link), locked = false),
        )
    }

    private fun startSheetDown() = presenter.onFlowBackdropChanged(false)

    /** The sheet slides away and leaves composition. */
    private fun dismissFlow() {
        startSheetDown()
        presenter.onFlowDismissed()
        if (presenter.flow == null) presenter.onFlowSheetGone()
    }

    private fun startKeyScan() {
        openFlow(WalletFlow.SendEcash)
        presenter.scanP2pkKey(Draft) { startSheetDown() }
        presenter.onFlowDismissed()
        presenter.onFlowSheetGone()
        assertEquals(ScannerTarget.P2pkLock, presenter.scannerTarget)
    }

    private companion object {
        const val Token = "cashuA-test-token"
        const val Request = "creqa-test-request"
        val TokenLink = DeepLinkResult(CashuRoute.Receive, Token)
        val Held = PendingReceiveToken(
            tokenId = "held",
            token = "cashuA-held-token",
            amount = 21,
            dateEpochMillis = 1,
            mintUrl = "https://mint.example",
            processedId = "event",
        )
        val Draft = SendEcashDraft(amount = "21", mintUrl = null, unit = null, p2pkOn = true, p2pkInput = "")
    }
}
