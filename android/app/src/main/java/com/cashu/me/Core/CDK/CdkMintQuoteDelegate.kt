package com.cashu.me.Core.CDK

import com.cashu.me.Core.NPCQuote
import com.cashu.me.Models.MintQuoteInfo
import com.cashu.me.Models.MintQuoteState
import com.cashu.me.Models.MintUrlIdentity
import com.cashu.me.Models.PaymentMethodKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import org.cashudevkit.MintQuote as CdkMintQuote
import org.cashudevkit.SpendingConditions as CdkSpendingConditions
import org.cashudevkit.SplitTarget as CdkSplitTarget
import org.cashudevkit.proofsTotalAmount

/** Receiving over Lightning or on-chain: mint quotes and issuing the ecash they pay for. */
internal class CdkMintQuoteDelegate(private val session: CdkWalletSession) : MintQuoteGateway {
    override suspend fun createMintQuote(amount: Long?, method: PaymentMethodKind, mintUrl: String, unit: String, description: String?): MintQuoteInfo = session.cdkCall {
        val cdkUnit = cdkUnit(unit)
        if (!unit.equals("sat", ignoreCase = true)) ensureWalletUnlocked(mintUrl, cdkUnit)
        val wallet = walletFor(mintUrl, cdkUnit)
        val quote = wallet.mintQuote(
            paymentMethod = cdkPaymentMethod(method),
            amount = amount?.toCdkAmount(),
            // Description is only threaded for BOLT12 offers (NUT-04 optional);
            // mint support on other rails is uneven, so they keep nil.
            description = description?.takeIf { method == PaymentMethodKind.Bolt12 },
            extra = if (method == PaymentMethodKind.Onchain) "{}" else null,
        )
        persistMintQuoteLocalMetadataIfNeeded(
            quote = quote,
            method = method,
            fallbackAmount = amount,
        ).toDomain(fallbackAmount = amount, fallbackMethod = method)
    }

    override suspend fun checkMintQuote(quoteId: String): MintQuoteInfo = session.cdkCall {
        val quote = database?.getMintQuote(quoteId)
            ?: throw CdkGatewayUnavailable("No stored mint quote for $quoteId.")
        // Resolve the same-unit wallet the quote was created against, so
        // resuming a non-sat quote never polls (or mints into) the sat wallet.
        val wallet = walletFor(quote.mintUrl.url, quote.unit)
        val method = quote.paymentMethod.toDomain()
        val fallbackAmount = quote.amount?.value?.toLong()
        val checkedQuote = if (method == PaymentMethodKind.Onchain) wallet.checkMintQuoteStatus(quoteId)
        else wallet.checkMintQuote(quoteId)
        val refreshed = persistMintQuoteLocalMetadataIfNeeded(checkedQuote, method, fallbackAmount)
        refreshed.toDomain(
            fallbackAmount = fallbackAmount,
            fallbackMethod = method,
        )
    }

    override suspend fun recoverDepositKey(request: com.cashu.me.Core.DepositRecoveryRequest): com.cashu.me.Core.DepositRecoveryLookup = session.cdkCall {
        val input = request.validated()
        val unit = cdkUnit(input.unit)
        val method = cdkPaymentMethod(input.method)
        val existing = database?.getMintQuote(input.quoteId)
        existing?.let { stored ->
            require(mintRemovalUrlsMatch(stored.mintUrl.url, input.mintUrl) && stored.unit == unit && stored.paymentMethod == method) {
                "This quote belongs to a different mint, currency, or payment method. Check the deposit details."
            }
        }
        ensureWalletUnlocked(input.mintUrl, unit)
        val wallet = walletFor(input.mintUrl, unit)
        // Resynchronize counters without overwriting another operation's inputs.
        requireSafeMintRestore(checkNotNull(database), input.mintUrl)
        wallet.restore()
        val quote = wallet.fetchMintQuoteWithKeySearch(input.quoteId, method, input.searchLimit)
        if (!mintRemovalUrlsMatch(quote.mintUrl.url, input.mintUrl) || quote.unit != unit || quote.paymentMethod != method) {
            if (existing == null) database?.removeMintQuote(input.quoteId)
            throw IllegalArgumentException("This quote belongs to a different mint, currency, or payment method. Check the deposit details.")
        }
        // Unmatched imports must not reach automatic issuance. Preserve every
        // pre-existing row, key, counter, and saga on an unsuccessful search.
        if (existing == null && quote.secretKey == null) database?.removeMintQuote(input.quoteId)
        com.cashu.me.Core.DepositRecoveryLookup(
            quote.toDomain(fallbackAmount = quote.amount?.value?.toLong(), fallbackMethod = input.method),
            hasSigningKey = quote.secretKey != null,
        )
    }

    override suspend fun storedMintQuote(quoteId: String): MintQuoteInfo? = session.cdkCall {
        database?.getMintQuote(quoteId)?.let { quote ->
            val method = quote.paymentMethod.toDomain()
            quote.withLocalMintQuoteMetadata(method).toDomain(
                fallbackAmount = quote.amount?.value?.toLong(),
                fallbackMethod = method,
            )
        }
    }

    override fun subscribeToMintQuote(quoteId: String, mayRefresh: () -> Boolean): Flow<MintQuoteInfo> = flow {
        val subscription = session.cdkCall {
            val quote = database?.getMintQuote(quoteId)
                ?: throw CdkGatewayUnavailable("No stored mint quote for $quoteId.")
            val method = quote.paymentMethod.toDomain()
            walletFor(quote.mintUrl.url, quote.unit)
                .subscribeMintQuoteState(listOf(quoteId), cdkPaymentMethod(method))
        }
        try {
            while (true) {
                val payload = withContext(Dispatchers.IO) { subscription.recv() }
                if (!payload.referencesMintQuote(quoteId)) continue
                if (!mayRefresh()) continue
                val refreshed = checkMintQuote(quoteId)
                emit(refreshed)
                // An amountless BOLT12 offer remains open after each mint. Keep
                // the subscription alive so its display can show later payments.
                if (refreshed.paymentMethod != PaymentMethodKind.Bolt12 &&
                    (refreshed.state == MintQuoteState.Paid || refreshed.state == MintQuoteState.Issued)
                ) {
                    return@flow
                }
            }
        } finally {
            withContext(Dispatchers.IO) { subscription.close() }
        }
    }.flowOn(Dispatchers.IO)

    override suspend fun listUnissuedMintQuotes(): List<MintQuoteInfo> = session.cdkCall {
        database?.getUnissuedMintQuotes().orEmpty().map { quote ->
            val method = quote.paymentMethod.toDomain()
            quote.withLocalMintQuoteMetadata(method).toDomain(
                fallbackAmount = null,
                fallbackMethod = method,
            )
        }
    }

    override suspend fun mintTokens(quoteId: String): Long = session.cdkCall {
        val quote = database?.getMintQuote(quoteId)
            ?: throw CdkGatewayUnavailable("No stored mint quote for $quoteId.")
        val method = quote.paymentMethod.toDomain()
        val fallbackAmount = quote.amount?.value?.toLong()
        val currentQuote = if (method == PaymentMethodKind.Onchain) {
            walletFor(quote.mintUrl.url, quote.unit).checkMintQuoteStatus(quoteId)
        } else {
            quote
        }
        val normalizedQuote = persistMintQuoteLocalMetadataIfNeeded(
            quote = currentQuote,
            method = method,
            fallbackAmount = fallbackAmount,
        )
        if (method == PaymentMethodKind.Onchain && !normalizedQuote.hasUnissuedOnchainCredit()) {
            throw CdkGatewayUnavailable(
                "Mint has not credited this on-chain quote yet " +
                    "(amount_paid=${normalizedQuote.amountPaid.value}, amount_issued=${normalizedQuote.amountIssued.value}).",
            )
        }
        if (normalizedQuote.usedByOperation != null) {
            // The live CDK saga owns the deterministic secrets required to
            // replay or restore an ambiguous mint response. Deleting it and
            // issuing fresh outputs can strand a payment the mint already
            // marked issued. Quote checks resume sagas; leave this one intact
            // for the next reconciliation pass when recovery is unavailable.
            throw CdkGatewayUnavailable(
                "A previous mint attempt is still being recovered. " +
                    "The wallet will retry automatically.",
            )
        }
        val wallet = walletFor(normalizedQuote.mintUrl.url, normalizedQuote.unit)
        prepareEmptyMintAccount(checkNotNull(database), wallet, normalizedQuote.mintUrl.url)
        val proofs = wallet.mintUnified(
            quoteId = quoteId,
            amountSplitTarget = CdkSplitTarget.None,
            spendingConditions = null,
        )
        proofsTotalAmount(proofs).value.toLong()
    }

    override suspend fun mintNPCQuote(quote: NPCQuote, p2pkPubkey: String?): Long = session.cdkCall {
        val mintUrl = quote.mintUrl?.let(MintUrlIdentity::normalized)
            ?: throw CdkGatewayUnavailable("npub.cash quote ${quote.id} has no mint URL.")
        ensureWalletUnlocked(mintUrl)
        // Import only once. A retry must retain CDK's newer counters and saga
        // reservation instead of replacing them with an external quote snapshot.
        if (database?.getMintQuote(quote.id) == null) {
            replaceStoredMintQuote(npcMintQuote(quote, mintUrl))
        }
        val proofs = walletFor(mintUrl).mintUnified(
            quoteId = quote.id,
            amountSplitTarget = CdkSplitTarget.None,
            spendingConditions = p2pkPubkey?.let { CdkSpendingConditions.P2pk(it, null) },
        )
        proofsTotalAmount(proofs).value.toLong()
    }

    override suspend fun mintUnissuedQuotes(mintUrl: String, unit: String): Long = session.cdkCall {
        walletFor(mintUrl, cdkUnit(unit)).mintUnissuedQuotes().value.toLong()
    }

    private suspend fun CdkWalletLane.replaceStoredMintQuote(quote: CdkMintQuote) {
        val db = database ?: throw CdkGatewayUnavailable("Wallet database is unavailable.")
        val current = db.getMintQuote(quote.id)
        if (current != null && (quote.version < current.version || quote.usedByOperation != current.usedByOperation)) {
            throw CdkGatewayUnavailable("This receive request changed. Refresh it and try again.")
        }
        db.addMintQuote(quote)
    }

    private suspend fun CdkWalletLane.persistMintQuoteLocalMetadataIfNeeded(
        quote: CdkMintQuote,
        method: PaymentMethodKind,
        fallbackAmount: Long? = null,
    ): CdkMintQuote {
        return persistMintQuoteMetadata(
            quote, method, fallbackAmount,
            save = { replaceStoredMintQuote(it) },
            reload = { database?.getMintQuote(quote.id) },
        )
    }
}
