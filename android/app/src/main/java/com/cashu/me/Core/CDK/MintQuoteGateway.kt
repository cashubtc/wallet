package com.cashu.me.Core.CDK

import com.cashu.me.Core.NPCQuote
import com.cashu.me.Models.MintQuoteInfo
import com.cashu.me.Models.PaymentMethodKind
import kotlinx.coroutines.flow.Flow

/** Receiving over Lightning or on-chain: mint quotes and issuing the ecash they pay for. */
interface MintQuoteGateway {
    suspend fun createMintQuote(amount: Long?, method: PaymentMethodKind, mintUrl: String, unit: String = "sat", description: String? = null): MintQuoteInfo
    suspend fun checkMintQuote(quoteId: String): MintQuoteInfo

    /** Explicitly approved recovery; never invoked by ordinary seed restore. */
    suspend fun recoverDepositKey(request: com.cashu.me.Core.DepositRecoveryRequest): com.cashu.me.Core.DepositRecoveryLookup =
        throw UnsupportedOperationException("Deposit recovery is not available.")

    /** Last durable local quote snapshot, without contacting the mint. */
    suspend fun storedMintQuote(quoteId: String): MintQuoteInfo? = null

    /** Push updates may trigger CDK saga recovery, so callers can defer the
     * network refresh while their persisted retry deadline is in the future. */
    fun subscribeToMintQuote(quoteId: String, mayRefresh: () -> Boolean = { true }): Flow<MintQuoteInfo>

    suspend fun listUnissuedMintQuotes(): List<MintQuoteInfo>
    suspend fun mintTokens(quoteId: String): Long
    suspend fun mintNPCQuote(quote: NPCQuote, p2pkPubkey: String?): Long

    /**
     * CDK 0.18: refresh every unissued mint quote of one wallet against its
     * mint and mint the outstanding (paid, not yet issued) amounts — including
     * reusable BOLT12 offers. Returns the total newly minted in [unit] base units.
     */
    suspend fun mintUnissuedQuotes(mintUrl: String, unit: String = "sat"): Long
}
