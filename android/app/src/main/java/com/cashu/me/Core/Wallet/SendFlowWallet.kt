package com.cashu.me.Core

import com.cashu.me.Models.MeltPaymentResult
import com.cashu.me.Models.MeltQuoteInfo
import com.cashu.me.Models.MintInfo
import kotlinx.coroutines.flow.Flow

/** The wallet calls a payment makes. [WalletManager] in the app, a fake in tests. */
interface SendFlowWallet {
    suspend fun createMeltQuote(request: String, amountSats: Long? = null, preferredMintURL: String? = null): MeltQuoteInfo

    suspend fun meltTokens(quoteId: String, mintUrl: String? = null): MeltPaymentResult

    suspend fun syncPendingMeltQuotes()

    suspend fun loadTransactions(includeRemoteObservations: Boolean = true)

    suspend fun estimateCashuPaymentRequestFee(amountSats: Long, mintUrl: String): Long

    suspend fun payCashuPaymentRequest(encoded: String, customAmountSats: Long?, preferredMintURL: String?)

    suspend fun fetchLiveMintInfo(mintUrl: String): MintInfo?

    suspend fun acquireAndPayCashuPaymentRequest(
        encoded: String,
        amountSats: Long,
        targetMintUrl: String,
    ): CashuRequestAcquireResult

    suspend fun finishCashuRequestTopUpAndPay(
        encoded: String,
        amountSats: Long,
        targetMintUrl: String,
        quoteId: String,
    )

    fun watchMintQuote(quoteId: String, confirmationOwner: ReceiveConfirmationOwner?): Flow<WatchedMintQuote>
}
