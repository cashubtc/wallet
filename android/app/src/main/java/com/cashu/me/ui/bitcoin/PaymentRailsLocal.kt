package com.cashu.me.ui.bitcoin

import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.mutableStateOf
import com.cashu.me.Core.Rails.Onchain.OnchainRailState
import com.cashu.me.Core.Rails.PaymentRailRegistry
import com.cashu.me.Core.WalletManager
import com.cashu.me.Core.WalletState

/**
 * The app's rails, provided once by the shell. Null in previews and component
 * tests, where every screen is the Cashu-only wallet it was before rails.
 */
val LocalPaymentRails = staticCompositionLocalOf<PaymentRailRegistry?> { null }

/**
 * The wallet as Home, History and the receipt show it: one balance and one
 * history across rails. Falls back to the ecash wallet when there are no rails.
 */
@Composable
fun collectUnifiedWalletState(walletManager: WalletManager): State<WalletState> {
    val rails = LocalPaymentRails.current
    return (rails?.unifiedWalletState ?: walletManager.state).collectAsState()
}

/** The on-chain rail's state, or null when the app has no on-chain rail. */
@Composable
fun collectOnchainRailState(): State<OnchainRailState?> {
    val rail = LocalPaymentRails.current?.onchain ?: return remember { mutableStateOf(null) }
    return rail.state.collectAsState()
}
