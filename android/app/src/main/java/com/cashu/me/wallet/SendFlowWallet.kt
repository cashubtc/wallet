package com.cashu.me.wallet

import com.cashu.me.model.MeltPaymentResult
import com.cashu.me.model.MeltPreparationFees
import com.cashu.me.model.MeltQuoteInfo
import com.cashu.me.model.MintInfo
import com.cashu.me.quotes.WatchedMintQuote
import kotlinx.coroutines.flow.Flow

/** The wallet calls a payment makes. [WalletManager] in the app, a fake in tests. */
interface SendFlowWallet {
    suspend fun createMeltQuote(request: String, amountSats: Long? = null, preferredMintURL: String? = null): MeltQuoteInfo

    suspend fun meltTokens(quoteId: String, mintUrl: String? = null): MeltPaymentResult

    /** The input and swap fees an on-chain melt's proofs add on top of its quote; nothing is sent. */
    suspend fun reviewMeltPreparation(quoteId: String, mintUrl: String?): MeltPreparationFees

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
