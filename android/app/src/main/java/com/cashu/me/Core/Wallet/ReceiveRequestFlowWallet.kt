package com.cashu.me.Core

import com.cashu.me.Models.MintQuoteInfo
import com.cashu.me.Models.MintQuoteRetryStatus
import com.cashu.me.Models.PaymentMethodKind
import kotlinx.coroutines.flow.Flow

/** The wallet calls asking for a payment makes. [WalletManager] in the app, a fake in tests. */
interface ReceiveRequestFlowWallet {
    suspend fun createMintQuote(
        amount: Long?,
        method: PaymentMethodKind,
        unit: String = "sat",
        description: String? = null,
        targetMintUrl: String? = null,
    ): MintQuoteInfo

    suspend fun existingAmountlessBolt12Offer(
        unit: String,
        description: String? = null,
        targetMintUrl: String? = null,
    ): MintQuoteInfo?

    suspend fun existingOnchainMintQuote(targetMintUrl: String? = null): MintQuoteInfo?

    fun watchMintQuote(quoteId: String, confirmationOwner: ReceiveConfirmationOwner?): Flow<WatchedMintQuote>

    suspend fun refreshPendingMintQuote(
        quoteId: String,
        confirmationOwner: ReceiveConfirmationOwner?,
        force: Boolean = false,
    ): MintQuoteSyncResult

    fun mintQuoteRetryStatus(quoteId: String): MintQuoteRetryStatus

    fun refreshOnchainConfirmations(mintUrl: String)

    suspend fun loadTransactions(includeRemoteObservations: Boolean)
}
