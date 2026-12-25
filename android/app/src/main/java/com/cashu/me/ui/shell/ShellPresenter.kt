package com.cashu.me.ui.shell

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.cashu.me.Core.Navigation.CashuRoute
import com.cashu.me.Core.Navigation.DeepLinkResult
import com.cashu.me.Core.PaymentRequestDecodeResult
import com.cashu.me.Core.PaymentRequestDecoder
import com.cashu.me.Core.TokenParser
import com.cashu.me.Models.PendingReceiveToken
import com.cashu.me.ui.navigation.Routes
import com.cashu.me.ui.navigation.TopTab
import com.cashu.me.ui.send.SendEcashDraft

internal enum class ScannerTarget { Auto, P2pkLock }

internal fun shouldProvideP2pkQuickActions(target: ScannerTarget): Boolean =
    target == ScannerTarget.P2pkLock

/** The one surface the shell shows over its tabs. */
internal sealed interface ShellPresentation {
    /** Just the tabs, or a page pushed on them. */
    data object None : ShellPresentation

    /** A money flow in the modal sheet ([WalletFlowSheetHost]). */
    data class Flow(val flow: WalletFlow) : ShellPresentation

    /**
     * The full-screen "Receive Ecash" page (iOS ReceiveTokenDetailView via
     * .fullScreenCover): every token that arrives from outside the paste flow
     * (scanner, cashu: link, a token pasted into Send) lands here.
     */
    data class ReceiveDetail(val token: String) : ShellPresentation

    data class Scanner(val target: ScannerTarget) : ShellPresentation
}

/** A surface nobody opened from the shell, which has to wait for its turn. */
internal sealed interface ShellInterrupt {
    /** An incoming payment that needs the user's approval. */
    data class HeldPayment(val token: String) : ShellInterrupt

    data class DeepLink(val link: DeepLinkResult) : ShellInterrupt
}

/**
 * What waits to open, first in line first: a payment that already arrived goes
 * before a link. Each stays with its owner (the request listener, the
 * navigation manager) until [ShellPresenter.presentNext] opens it, so nothing
 * is lost if the shell goes away while it waits.
 */
internal fun pendingInterrupts(
    heldPayment: PendingReceiveToken?,
    deepLink: DeepLinkResult?,
): List<ShellInterrupt> = listOfNotNull(
    heldPayment?.let { ShellInterrupt.HeldPayment(it.token) },
    deepLink?.let(ShellInterrupt::DeepLink),
)

/**
 * Owns which surface the shell shows, and every rule about what may open when.
 *
 * At most one surface is up. Moving between money flows swaps the open sheet's
 * content; leaving the sheet for anything else goes through [handoff], which
 * waits for the sheet to finish sliding away. Surfaces the user did not ask
 * for wait until the shell is idle ([presentNext]).
 *
 * A plain holder: the composable draws [presentation] and reports back.
 */
@Stable
internal class ShellPresenter(
    private val isRuntimeReady: () -> Boolean,
    private val openTab: (TopTab) -> Unit,
    private val openRoute: (String) -> Unit,
) {
    var presentation by mutableStateOf<ShellPresentation>(ShellPresentation.None)
        private set

    val flow: WalletFlow? get() = (presentation as? ShellPresentation.Flow)?.flow
    val receiveDetailToken: String? get() = (presentation as? ShellPresentation.ReceiveDetail)?.token
    val scannerTarget: ScannerTarget? get() = (presentation as? ShellPresentation.Scanner)?.target

    /** Whether money is moving on the surface that is up, so it must stay. */
    var isDismissLocked by mutableStateOf(false)
        private set

    val handoff = WalletFlowHandoffCoordinator()

    var flowUsesCompactSheet by mutableStateOf(true)
        private set
    var isFlowBackdropVisible by mutableStateOf(false)
        private set

    /** Whether anything hides the tabs' current page. */
    val coversTabs: Boolean get() = presentation != ShellPresentation.None

    /**
     * Counts scanner openings. The scanner's exit animation keeps it composed
     * briefly, so a fast reopen can reuse that composition; the count keys its
     * one-shot scan state back to fresh (iOS viewWillAppear re-arm parity).
     */
    var scannerSession by mutableIntStateOf(0)
        private set

    /** The latest scanner target, for the scanner still on its way out. */
    var lastScannerTarget by mutableStateOf(ScannerTarget.Auto)
        private set

    // What a flow opens with, kept until that flow has taken it.
    var sendPrefill by mutableStateOf<String?>(null)
        private set
    var mintPrefill by mutableStateOf<String?>(null)
        private set
    var p2pkPrefill by mutableStateOf<String?>(null)
        private set

    /** Send Ecash's entry state, parked while the sheet yields to the camera. */
    var sendEcashDraft by mutableStateOf<SendEcashDraft?>(null)
        private set

    /** See [onFlowDismissed]. */
    private var flowAfterClose: WalletFlow? = null

    private fun show(next: ShellPresentation) {
        if (next == presentation) return
        presentation = next
        // A fresh surface starts unlocked, whatever the last one left behind.
        isDismissLocked = false
        val flow = (next as? ShellPresentation.Flow)?.flow
        flowUsesCompactSheet = flow?.wrapsContent != false
        isFlowBackdropVisible = flow != null
        if (next is ShellPresentation.Scanner) {
            scannerSession += 1
            lastScannerTarget = next.target
        }
    }

    // region Opening

    private fun openFlow(flow: WalletFlow) {
        if (isRuntimeReady()) show(ShellPresentation.Flow(flow))
    }

    private fun openReceiveDetail(token: String) {
        if (isRuntimeReady()) show(ShellPresentation.ReceiveDetail(token))
    }

    private fun openSend(payload: String) {
        if (!isRuntimeReady()) return
        sendPrefill = payload
        openFlow(WalletFlow.Send)
    }

    private fun openMints(payload: String) {
        mintPrefill = payload
        openTab(TopTab.Mints)
    }

    private fun open(destination: FlowHandoffDestination) {
        when (destination) {
            is FlowHandoffDestination.Scanner -> show(ShellPresentation.Scanner(destination.target))
            is FlowHandoffDestination.ReceiveDetail -> openReceiveDetail(destination.token)
            is FlowHandoffDestination.NavRoute -> openRoute(destination.route)
            is FlowHandoffDestination.NavTab -> openTab(destination.tab)
            is FlowHandoffDestination.Flow -> openFlow(destination.flow)
        }
    }

    /**
     * Opens what the user pressed on the tabs. While a flow sheet slides away
     * for a hand-off, the screen behind takes presses (see
     * [WalletFlowSheetHost]). What a press opens then waits for the sheet to
     * go, in place of the page that was waiting, rather than opening under (or
     * into) the sheet still on its way down.
     */
    fun openFromTabs(destination: FlowHandoffDestination) {
        if (flow != null && handoff.sheetClosing) handoff.park(destination) else open(destination)
    }

    // endregion

    // region The open flow

    /** Swaps the open sheet to another flow. */
    fun swapFlow(next: WalletFlow) {
        if (flow != null) show(ShellPresentation.Flow(next))
    }

    /** Swaps the open sheet to Send, filled in with [payload]. */
    fun swapToSend(payload: String) {
        if (flow == null) return
        sendPrefill = payload
        swapFlow(WalletFlow.Send)
    }

    /**
     * [swapToSend] for a payload the flow read on its own time (a paste routed
     * after a typing pause, an NFC tag). It can land as the sheet closes; the
     * close stands.
     */
    fun swapToSendUnlessClosing(payload: String) {
        if (!handoff.sheetClosing) swapToSend(payload)
    }

    fun swapToSendEcash() {
        sendEcashDraft = null
        swapFlow(WalletFlow.SendEcash)
    }

    /**
     * The camera renders in the activity window, underneath the sheet's dialog
     * window, so Send Ecash parks its entry state and yields the sheet before
     * scanning a lock key. [closeScanner] brings it back.
     */
    fun scanP2pkKey(draft: SendEcashDraft, close: () -> Unit) {
        sendEcashDraft = draft
        handoff.request(FlowHandoffDestination.Scanner(ScannerTarget.P2pkLock), close)
    }

    /** [reporter] may be leaving or gone; only the flow that is up sizes the sheet. */
    fun setFlowUsesCompactSheet(reporter: WalletFlow, compact: Boolean) {
        if (reporter == flow) flowUsesCompactSheet = compact
    }

    /** [reporter] may be leaving or gone; only the surface that is up locks itself. */
    fun setDismissLocked(reporter: ShellPresentation, locked: Boolean) {
        if (reporter == presentation) isDismissLocked = locked
    }

    /**
     * False from the frame the sheet starts down, true again if it is caught
     * and pulled back up.
     */
    fun onFlowBackdropChanged(visible: Boolean) {
        isFlowBackdropVisible = visible
        if (visible) handoff.sheetShown() else handoff.sheetClosing = true
    }

    /**
     * The sheet finished sliding away, so whatever waited on it opens now. A
     * flow waits once more, for [onFlowSheetGone]: set in the frame the old
     * flow cleared, it would reuse the old, hidden sheet instead of a fresh one.
     */
    fun onFlowDismissed() {
        if (flow != null) show(ShellPresentation.None)
        handoff.completeDismissal { destination ->
            if (destination is FlowHandoffDestination.Flow) flowAfterClose = destination.flow else open(destination)
        }
    }

    /** No flow is up and its sheet has left composition. */
    fun onFlowSheetGone() {
        handoff.sheetClosing = false
        isFlowBackdropVisible = false
        val next = flowAfterClose ?: return
        flowAfterClose = null
        openFlow(next)
    }

    fun onSendPrefillTaken() {
        sendPrefill = null
    }

    fun onMintPrefillTaken() {
        mintPrefill = null
    }

    fun onP2pkPrefillTaken() {
        p2pkPrefill = null
    }

    // endregion

    // region Full-screen surfaces

    fun closeReceiveDetail() {
        if (receiveDetailToken != null) show(ShellPresentation.None)
    }

    /**
     * Canceling a key scan returns to the Send Ecash sheet it yielded from (the
     * parked draft restores the entry state); anything else lands back on
     * whatever screen is beneath.
     */
    fun closeScanner() {
        val target = scannerTarget ?: return
        show(ShellPresentation.None)
        if (target == ScannerTarget.P2pkLock) openFlow(WalletFlow.SendEcash)
    }

    /**
     * A key for the ecash lock, scanned or picked, reopens Send Ecash. The
     * sheet judges validity on return, its one check for every key.
     */
    fun onP2pkKey(key: String) {
        if (scannerTarget == null) return
        show(ShellPresentation.None)
        if (!isRuntimeReady()) return
        p2pkPrefill = key
        openFlow(WalletFlow.SendEcash)
    }

    /**
     * The scanner closes before its payload opens, so no live camera shows
     * behind. A code it caught after closing opens nothing.
     */
    fun onScanned(payload: String) {
        val trimmed = payload.trim()
        when (scannerTarget) {
            null -> return
            ScannerTarget.P2pkLock -> return onP2pkKey(trimmed)
            ScannerTarget.Auto -> show(ShellPresentation.None)
        }
        val token = TokenParser.extractToken(trimmed)
        when {
            // Tokens read as a brand-new full screen, never the sheet (iOS scanner parity).
            token != null -> openReceiveDetail(token)
            isMintUrl(trimmed) -> openMints(trimmed)
            else -> openSend(trimmed)
        }
    }

    private fun isMintUrl(payload: String): Boolean =
        payload.startsWith("https://", ignoreCase = true) &&
            PaymentRequestDecoder.decode(
                payload,
                includeCashuPaymentRequests = true,
                preferCashuPaymentRequests = true,
            ) == PaymentRequestDecodeResult.Unrecognized

    // endregion

    // region Interrupts

    /**
     * Opens the first of [pending] that may open now, and returns it so its
     * owner can let go of it.
     *
     * Payment surfaces wait until the shell is idle: an unprompted one must
     * never stack on, or replace, a story in progress. Other links only move
     * the tabs, so they open at once.
     */
    fun presentNext(pending: List<ShellInterrupt>, locked: Boolean): ShellInterrupt? {
        val isIdle = shellIsIdleForInterrupt(
            isRuntimeReady = isRuntimeReady(),
            receiveDetailVisible = receiveDetailToken != null,
            flowActive = flow != null || flowAfterClose != null,
            scannerVisible = scannerTarget != null,
            locked = locked,
        )
        val next = pending.firstOrNull { isIdle || !it.opensPaymentSurface } ?: return null
        when (next) {
            is ShellInterrupt.HeldPayment -> openReceiveDetail(next.token)
            is ShellInterrupt.DeepLink -> openDeepLink(next.link)
        }
        return next
    }

    // Scanner belongs here: its overlay renders in the activity window and
    // would mount underneath an open sheet's dialog window.
    private val ShellInterrupt.opensPaymentSurface: Boolean
        get() = when (this) {
            is ShellInterrupt.HeldPayment -> true
            is ShellInterrupt.DeepLink -> when (link.route) {
                CashuRoute.Receive, CashuRoute.Send, CashuRoute.Contactless, CashuRoute.Scanner -> true
                CashuRoute.Main, CashuRoute.History, CashuRoute.Mints, CashuRoute.Settings -> false
            }
        }

    private fun openDeepLink(link: DeepLinkResult) {
        val payload = link.payload.orEmpty()
        when (link.route) {
            // A bare cashu: link carries no token, so it opens the paste sheet.
            CashuRoute.Receive ->
                if (payload.isNotBlank()) openReceiveDetail(payload) else openFlow(WalletFlow.ReceiveEcash)
            CashuRoute.Send -> openSend(payload)
            CashuRoute.Mints -> openMints(payload)
            CashuRoute.Main -> openTab(TopTab.Home)
            CashuRoute.History -> openTab(TopTab.History)
            CashuRoute.Settings -> openRoute(Routes.SETTINGS)
            CashuRoute.Scanner -> show(ShellPresentation.Scanner(ScannerTarget.Auto))
            CashuRoute.Contactless -> openFlow(WalletFlow.Contactless)
        }
    }

    /**
     * The wallet closed (a replacement, a failed start): its flows go with it,
     * and so does anything still waiting to follow them. The scanner holds
     * nothing of the wallet's and stays.
     */
    fun onRuntimeLost() {
        flowAfterClose = null
        handoff.completeDismissal { }
        if (flow != null || receiveDetailToken != null) show(ShellPresentation.None)
    }

    // endregion
}
