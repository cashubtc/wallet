package com.cashu.me.ui.shell

import androidx.compose.runtime.Composable
import com.cashu.me.App.AppContainer
import com.cashu.me.ui.bitchat.BitchatNearbySheet
import com.cashu.me.ui.bitcoin.SavingsMoveScreen
import com.cashu.me.ui.mints.ConnectMintContext
import com.cashu.me.ui.mints.ConnectMintSheetContent
import com.cashu.me.ui.mints.MintTransferScreen
import com.cashu.me.ui.navigation.TopTab
import com.cashu.me.ui.navigation.cashuRequestDetailRouteFor
import com.cashu.me.ui.receive.ReceiveEcashScreen
import com.cashu.me.ui.receive.ReceiveLightningScreen
import com.cashu.me.ui.send.ContactlessPayView
import com.cashu.me.ui.send.SendEcashScreen
import com.cashu.me.ui.send.UnifiedSendScreen

/**
 * The screen for [flow] inside the flow sheet. [close] plays the sheet's hide
 * animation. Anything else a screen asks for goes to the [presenter].
 */
@Composable
internal fun WalletFlowContent(
    flow: WalletFlow,
    close: () -> Unit,
    container: AppContainer,
    presenter: ShellPresenter,
) {
    val handoff = presenter.handoff
    val openAutoScanner = { handoff.request(FlowHandoffDestination.Scanner(ScannerTarget.Auto), close) }
    val openReceiveToken = { token: String -> handoff.request(FlowHandoffDestination.ReceiveDetail(token), close) }
    val onCompactSheetChanged = { compact: Boolean -> presenter.setFlowUsesCompactSheet(flow, compact) }
    val onDismissLockChanged = { locked: Boolean ->
        presenter.setDismissLocked(ShellPresentation.Flow(flow), locked)
    }
    when (flow) {
        WalletFlow.ReceiveEcash -> ReceiveEcashScreen(
            walletManager = container.walletManager,
            settingsManager = container.settingsManager,
            nostrService = container.nostrService,
            cashuRequestStore = container.cashuRequestStore,
            onOpenRequest = { id ->
                handoff.request(FlowHandoffDestination.NavRoute(cashuRequestDetailRouteFor(id)), close)
            },
            onClose = close,
            // Universal scanner (Send parity): auto-routes whatever it reads.
            onScan = openAutoScanner,
            // A pasted/scanned token opens the full-screen claim page — same
            // destination Send bounces a token to (iOS ReceiveTokenDetailView).
            onOpenReceiveToken = openReceiveToken,
            // A payable pasted into Receive is really a Send — swap the sheet
            // content to the Send flow, pre-filled (inverse of onOpenReceiveToken).
            onSendPayable = presenter::swapToSendUnlessClosing,
            // Bitcoin opens the mint's Lightning / on-chain receive dialog.
            onReceiveBitcoin = { presenter.swapFlow(WalletFlow.ReceiveLightning) },
            onCompactSheetChanged = onCompactSheetChanged,
            sheetClosing = handoff.sheetClosing,
            sheetReturns = handoff.sheetReturns,
        )

        WalletFlow.ReceiveLightning -> ReceiveLightningScreen(
            walletManager = container.walletManager,
            npcService = container.npcService,
            cashuRequestStore = container.cashuRequestStore,
            settingsManager = container.settingsManager,
            priceService = container.priceService,
            onClose = close,
            onCompactSheetChanged = onCompactSheetChanged,
        )

        WalletFlow.Send -> UnifiedSendScreen(
            walletManager = container.walletManager,
            settingsManager = container.settingsManager,
            priceService = container.priceService,
            onClose = close,
            onScan = openAutoScanner,
            // Android has no system NFC sheet — the Material reader is
            // another flow face, so Tap is a content swap, not a teardown.
            onContactless = { presenter.swapFlow(WalletFlow.Contactless) },
            // Bitchat's radar is another face of the open sheet, like Tap.
            onBitchat = { presenter.swapFlow(WalletFlow.BitchatPay) },
            onSendEcash = presenter::swapToSendEcash,
            // A token pasted into Send is a receive: bounce it to the
            // full-screen claim page (iOS SendRoute.receiveToken →
            // fullScreenCover), closing the Send sheet.
            onOpenReceiveToken = openReceiveToken,
            onReceive = { presenter.swapFlow(WalletFlow.ReceiveEcash) },
            prefilledPayload = presenter.sendPrefill,
            onPrefilledConsumed = presenter::onSendPrefillTaken,
            onCompactSheetChanged = onCompactSheetChanged,
            mintDiscoveryManager = container.mintDiscoveryManager,
            allowCleartextLocalTestMints = container.runtimePolicy.allowCleartextLocalTestMints,
            onDismissLockChanged = onDismissLockChanged,
            onViewHistory = { handoff.request(FlowHandoffDestination.NavTab(TopTab.History), close) },
            // Funding the one mint that can pay an amountless invoice is a
            // flow swap inside the open sheet, like Send → Send Ecash.
            onTransferToMint = { mintUrl, invoice ->
                presenter.swapFlow(WalletFlow.Transfer(openedFromMintUrl = mintUrl, pendingInvoice = invoice))
            },
            sheetClosing = handoff.sheetClosing,
        )

        WalletFlow.SendEcash -> SendEcashScreen(
            walletManager = container.walletManager,
            settingsManager = container.settingsManager,
            p2pkKeyStore = container.p2pkKeyStore,
            priceService = container.priceService,
            onClose = close,
            onScanP2pk = { draft -> presenter.scanP2pkKey(draft, close) },
            initialDraft = presenter.sendEcashDraft,
            prefilledP2pkKey = presenter.p2pkPrefill,
            onPrefilledP2pkConsumed = presenter::onP2pkPrefillTaken,
            onDismissLockChanged = onDismissLockChanged,
        )

        WalletFlow.Contactless -> ContactlessPayView(
            walletManager = container.walletManager,
            appLockManager = container.appLockManager,
            onCompactSheetChanged = onCompactSheetChanged,
            onDone = close,
            // A read bolt11 is a Send: swap the sheet content, pre-filled.
            onLightningRequest = presenter::swapToSendUnlessClosing,
            onDismissLockChanged = onDismissLockChanged,
            // A tag touched as the sheet closes pays nothing; the close stands.
            acceptsReads = { !handoff.sheetClosing },
        )

        WalletFlow.BitchatPay -> BitchatNearbySheet(
            coordinator = container.bitchatPaymentCoordinator,
            walletManager = container.walletManager,
            settingsManager = container.settingsManager,
            priceService = container.priceService,
            onBack = { presenter.swapFlow(WalletFlow.Send) },
            onClose = close,
            onDismissLockChanged = onDismissLockChanged,
            onCompactSheetChanged = onCompactSheetChanged,
        )

        is WalletFlow.Transfer -> MintTransferScreen(
            walletManager = container.walletManager,
            settingsManager = container.settingsManager,
            priceService = container.priceService,
            onClose = close,
            openedFromMintUrl = flow.openedFromMintUrl,
            onDismissLockChanged = onDismissLockChanged,
            // Back to Send on the invoice, now that a mint can pay it.
            onPayInvoice = flow.pendingInvoice?.let { invoice -> { presenter.swapToSend(invoice) } },
        )

        is WalletFlow.SavingsMove -> SavingsMoveScreen(
            direction = flow.direction,
            settingsManager = container.settingsManager,
            priceService = container.priceService,
            onClose = close,
            onViewHistory = { handoff.request(FlowHandoffDestination.NavTab(TopTab.History), close) },
            onDismissLockChanged = onDismissLockChanged,
        )

        WalletFlow.ConnectMint -> ConnectMintSheetContent(
            walletManager = container.walletManager,
            settingsManager = container.settingsManager,
            mintDiscoveryManager = container.mintDiscoveryManager,
            context = ConnectMintContext.AddMint,
            allowCleartextLocalTestMints = container.runtimePolicy.allowCleartextLocalTestMints,
            // The CTA was singular ("Add mint") — one mint satisfies it.
            onMintAdded = close,
        )
    }
}
