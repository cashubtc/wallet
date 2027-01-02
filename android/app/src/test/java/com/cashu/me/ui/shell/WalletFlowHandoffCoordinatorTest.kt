package com.cashu.me.ui.shell

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WalletFlowHandoffCoordinatorTest {
    @Test
    fun destinationDispatchesOnlyAfterSheetDismissalCompletes() {
        val events = mutableListOf<Any>()
        val coordinator = WalletFlowHandoffCoordinator()

        coordinator.request(FlowHandoffDestination.Scanner(ScannerTarget.Auto)) {
            events += "close-sheet"
        }

        assertEquals(listOf<Any>("close-sheet"), events)

        coordinator.completeDismissal { events += it }

        assertEquals(
            listOf("close-sheet", FlowHandoffDestination.Scanner(ScannerTarget.Auto)),
            events,
        )
    }

    @Test
    fun completedHandoffIsConsumedExactlyOnceWithPayloadIntact() {
        val dispatched = mutableListOf<FlowHandoffDestination>()
        val coordinator = WalletFlowHandoffCoordinator()

        coordinator.request(FlowHandoffDestination.ReceiveDetail("cashuAeyJ0b2tlbiI")) {}
        repeat(2) {
            coordinator.completeDismissal { dispatched += it }
        }

        assertEquals(
            listOf<FlowHandoffDestination>(
                FlowHandoffDestination.ReceiveDetail("cashuAeyJ0b2tlbiI"),
            ),
            dispatched,
        )
    }

    @Test
    fun secondRequestBeforeDismissalReplacesTheFirst() {
        val dispatched = mutableListOf<FlowHandoffDestination>()
        val coordinator = WalletFlowHandoffCoordinator()

        coordinator.request(FlowHandoffDestination.Scanner(ScannerTarget.Auto)) {}
        coordinator.request(FlowHandoffDestination.Scanner(ScannerTarget.P2pkLock)) {}
        coordinator.completeDismissal { dispatched += it }

        assertEquals(
            listOf<FlowHandoffDestination>(
                FlowHandoffDestination.Scanner(ScannerTarget.P2pkLock),
            ),
            dispatched,
        )
    }

    @Test
    fun requestLandingAsTheSheetClosesLeavesTheCloseStanding() {
        val events = mutableListOf<Any>()
        val coordinator = WalletFlowHandoffCoordinator()

        // A plain close has started; a late routing result then asks to hand off.
        coordinator.sheetClosing = true
        coordinator.request(FlowHandoffDestination.ReceiveDetail("cashuAeyJ0b2tlbiI")) {
            events += "close-sheet"
        }
        coordinator.completeDismissal { events += it }

        assertEquals(emptyList<Any>(), events)
    }

    @Test
    fun sheetCaughtOnItsWayDownTakesRequestsAgain() {
        val dispatched = mutableListOf<FlowHandoffDestination>()
        val coordinator = WalletFlowHandoffCoordinator()

        coordinator.sheetClosing = true
        coordinator.sheetClosing = false
        coordinator.request(FlowHandoffDestination.Scanner(ScannerTarget.Auto)) {}
        coordinator.completeDismissal { dispatched += it }

        assertEquals(
            listOf<FlowHandoffDestination>(FlowHandoffDestination.Scanner(ScannerTarget.Auto)),
            dispatched,
        )
    }

    @Test
    fun aHandOffCaughtAndPulledBackUpDropsItsPageAndCountsTheReturn() {
        val dispatched = mutableListOf<FlowHandoffDestination>()
        val coordinator = WalletFlowHandoffCoordinator()

        coordinator.sheetShown()
        assertEquals(0, coordinator.sheetReturns)

        coordinator.request(FlowHandoffDestination.ReceiveDetail("cashuAeyJ0b2tlbiI")) {}
        coordinator.sheetClosing = true
        coordinator.sheetShown()

        assertEquals(1, coordinator.sheetReturns)
        assertFalse(coordinator.sheetClosing)

        // The next close is a plain one: the dropped page must not open.
        coordinator.sheetClosing = true
        coordinator.completeDismissal { dispatched += it }

        assertEquals(emptyList<FlowHandoffDestination>(), dispatched)
    }

    @Test
    fun aPressBehindTheSheetOnItsWayDownCancelsTheWaitingPage() {
        val dispatched = mutableListOf<FlowHandoffDestination>()
        val coordinator = WalletFlowHandoffCoordinator()

        coordinator.request(FlowHandoffDestination.Scanner(ScannerTarget.Auto)) {}
        coordinator.sheetClosing = true
        assertTrue(coordinator.handingOff)

        coordinator.cancel()
        assertFalse(coordinator.handingOff)
        coordinator.completeDismissal { dispatched += it }

        assertEquals(emptyList<FlowHandoffDestination>(), dispatched)
    }

    @Test
    fun cancelBeforeTheSheetStartsDownLeavesTheHandOffStanding() {
        val dispatched = mutableListOf<FlowHandoffDestination>()
        val coordinator = WalletFlowHandoffCoordinator()

        coordinator.request(FlowHandoffDestination.Scanner(ScannerTarget.Auto)) {}
        coordinator.cancel()
        coordinator.completeDismissal { dispatched += it }

        assertEquals(
            listOf<FlowHandoffDestination>(FlowHandoffDestination.Scanner(ScannerTarget.Auto)),
            dispatched,
        )
    }

    @Test
    fun whatThePressOpensReplacesTheWaitingPage() {
        val dispatched = mutableListOf<FlowHandoffDestination>()
        val coordinator = WalletFlowHandoffCoordinator()

        coordinator.request(FlowHandoffDestination.ReceiveDetail("cashuAeyJ0b2tlbiI")) {}
        coordinator.sheetClosing = true
        coordinator.cancel()
        coordinator.park(FlowHandoffDestination.Flow(WalletFlow.Send))
        coordinator.completeDismissal { dispatched += it }

        assertEquals(
            listOf<FlowHandoffDestination>(FlowHandoffDestination.Flow(WalletFlow.Send)),
            dispatched,
        )
    }

    @Test
    fun aRevealedPageIsInPlaceBeforeTheSheetSlidesOffIt() {
        val events = mutableListOf<Any>()
        val coordinator = WalletFlowHandoffCoordinator()

        coordinator.reveal(open = { events += "page" }, close = { events += "close-sheet" })
        coordinator.sheetClosing = true

        assertEquals(listOf<Any>("page", "close-sheet"), events)
        assertTrue(coordinator.handingOff)

        // A press on the page has nothing waiting to cancel, and the page
        // keeps taking presses until the sheet has gone.
        coordinator.cancel()
        assertTrue(coordinator.handingOff)
        coordinator.completeDismissal { events += it }

        assertEquals(listOf<Any>("page", "close-sheet"), events)
        assertFalse(coordinator.handingOff)
    }

    @Test
    fun aPageMadeAsTheSheetClosesLeavesTheCloseStanding() {
        val events = mutableListOf<Any>()
        val coordinator = WalletFlowHandoffCoordinator()

        coordinator.sheetClosing = true
        coordinator.reveal(open = { events += "page" }, close = { events += "close-sheet" })

        assertEquals(emptyList<Any>(), events)
    }

    @Test
    fun aPlainCloseIsNoHandOff() {
        val coordinator = WalletFlowHandoffCoordinator()

        coordinator.sheetClosing = true

        assertFalse(coordinator.handingOff)
    }

    @Test
    fun plainDismissalDispatchesNothing() {
        val dispatched = mutableListOf<FlowHandoffDestination>()

        WalletFlowHandoffCoordinator().completeDismissal { dispatched += it }

        assertEquals(emptyList<FlowHandoffDestination>(), dispatched)
    }
}
