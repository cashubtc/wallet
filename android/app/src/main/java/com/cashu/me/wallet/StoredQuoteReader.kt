package com.cashu.me.wallet

import com.cashu.me.cdk.MeltGateway
import com.cashu.me.cdk.MintQuoteGateway
import com.cashu.me.diagnostics.AppLogger
import com.cashu.me.history.TechnicalDetailSection
import com.cashu.me.history.TransactionTechnicalDetails
import com.cashu.me.model.CashuRequest
import com.cashu.me.model.MintQuoteInfo
import com.cashu.me.model.TransactionKind
import com.cashu.me.model.TransactionType
import com.cashu.me.model.WalletTransaction
import com.cashu.me.quotes.resolveStoredReceiveQuote
import kotlinx.coroutines.CancellationException

/** Reads the quotes behind history rows and requests from the wallet database, for display only. */
internal class StoredQuoteReader(
    private val mintQuotes: MintQuoteGateway,
    private val melts: MeltGateway,
) {
    suspend fun requestMintQuoteSnapshot(request: CashuRequest): MintQuoteInfo? =
        request.quoteId?.let { storedMintQuoteSnapshot(it) }

    /** Reopen the stored request without creating a replacement or selecting another mint. */
    suspend fun storedReceiveQuote(quoteID: String?): MintQuoteInfo? =
        resolveStoredReceiveQuote(quoteID, ::storedMintQuoteSnapshot)

    private suspend fun storedMintQuoteSnapshot(quoteID: String): MintQuoteInfo? {
        return try {
            mintQuotes.storedMintQuote(quoteID)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            AppLogger.wallet.error("Request details quote read failed", error)
            null
        }
    }

    /**
     * The receipt's Details sheet. Reads the stored quote behind the row from
     * the CDK database only — no mint or explorer traffic — so it opens offline
     * and never changes wallet state. Incoming rows carry a mint quote; outgoing
     * Lightning and on-chain rows a melt quote (iOS parity).
     */
    suspend fun transactionTechnicalDetails(
        transaction: WalletTransaction,
        useBitcoinSymbol: Boolean = false,
    ): List<TechnicalDetailSection> {
        val quoteId = transaction.quoteId
        if (quoteId == null || transaction.kind == TransactionKind.Ecash) {
            return TransactionTechnicalDetails.sections(transaction, useBitcoinSymbol = useBitcoinSymbol)
        }
        return try {
            if (transaction.type == TransactionType.Incoming) {
                TransactionTechnicalDetails.sections(
                    transaction,
                    mintQuote = mintQuotes.storedMintQuote(quoteId),
                    useBitcoinSymbol = useBitcoinSymbol,
                )
            } else {
                TransactionTechnicalDetails.sections(
                    transaction,
                    meltQuote = melts.listMeltQuotes().firstOrNull { it.id == quoteId },
                    useBitcoinSymbol = useBitcoinSymbol,
                )
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            AppLogger.wallet.error("Transaction details quote read failed", error)
            TransactionTechnicalDetails.sections(transaction, useBitcoinSymbol = useBitcoinSymbol)
        }
    }
}
