package com.cashu.me.Core

import com.cashu.me.Models.SendTokenResult

/** The wallet calls sending ecash makes. [WalletManager] in the app, a fake in tests. */
interface SendEcashFlowWallet {
    suspend fun unitBalance(mintUrl: String, unit: String): Long?

    suspend fun sendTokens(amount: Long, memo: String?, p2pkPubkey: String?, mintUrl: String?, unit: String = "sat"): SendTokenResult

    suspend fun checkSentTokenClaim(token: String, mintUrl: String, unit: String = "sat"): Boolean
}
