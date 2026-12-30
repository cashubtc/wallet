package com.cashu.me.cdk

import com.cashu.me.model.MeltFeeAccounting
import com.cashu.me.model.MeltPaymentResult
import com.cashu.me.model.MeltPreparationFees
import com.cashu.me.model.MeltQuoteInfo
import com.cashu.me.model.MeltSettlement
import com.cashu.me.model.OnchainMeltFeeOption
import com.cashu.me.model.PaymentMethodKind
import com.cashu.me.rails.FeeTier
import com.cashu.me.rails.cashu.MintOnchainFeeTiers
import com.cashu.me.requests.PaymentRequestDecodeResult
import com.cashu.me.requests.PaymentRequestDecoder
import com.cashu.me.requests.PaymentRequestParser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.cashudevkit.CurrencyUnit as CdkCurrencyUnit
import org.cashudevkit.FinalizedMelt as CdkFinalizedMelt
import org.cashudevkit.MeltConfirmOptions as CdkMeltConfirmOptions
import org.cashudevkit.MeltConfirmOutcome as CdkMeltConfirmOutcome
import org.cashudevkit.PaymentMethod as CdkPaymentMethod
import org.cashudevkit.QuoteState as CdkQuoteState
import org.cashudevkit.TransactionDirection as CdkTransactionDirection
import org.cashudevkit.TransactionStatus as CdkTransactionStatus
import org.cashudevkit.Wallet as CdkWallet

// Ceiling on how long a lightning melt may hold the gateway lane while CDK's
// `PendingMelt.wait()` drives settlement. A fallback exit, not a polling knob —
// `wait()` polls the mint internally; this only bounds how long the send
// screen (and the serialized gateway) stay committed before the pending face
// takes over (iOS `LightningService.MeltSettlementWait` parity).
internal const val LIGHTNING_SETTLEMENT_WAIT_MS = 30_000L

/**
 * In-lane settlement wait for an async-accepted melt. Returns the
 * [CdkFinalizedMelt] when the melt is a lightning method and CDK's `wait()`
 * reaches a terminal state within [waitMs]; null when the method doesn't wait
 * or the cap expires. Errors propagate to the status-aware recovery path.
 */
internal suspend fun awaitLightningSettlementOrNull(
    method: CdkPaymentMethod?,
    waitMs: Long = LIGHTNING_SETTLEMENT_WAIT_MS,
    wait: suspend () -> CdkFinalizedMelt,
): CdkFinalizedMelt? {
    if (method != CdkPaymentMethod.Bolt11 && method != CdkPaymentMethod.Bolt12) return null
    return withTimeoutOrNull(waitMs) { wait() }
}

/** Paying from ecash: melt quotes, payments, and settling the ones whose outcome is unclear. */
internal class CdkMeltDelegate(private val session: CdkWalletSession) : MeltGateway {
    override suspend fun createOnchainMeltQuote(
        request: String,
        amountSats: Long?,
        preferredMintURL: String?,
        feeTier: FeeTier?,
    ): MeltQuoteInfo = createMeltQuote(request, amountSats, preferredMintURL, feeTier)

    override suspend fun createMeltQuote(request: String, amountSats: Long?, preferredMintURL: String?): MeltQuoteInfo =
        createMeltQuote(request, amountSats, preferredMintURL, onchainFeeTier = null)

    private suspend fun createMeltQuote(
        request: String,
        amountSats: Long?,
        preferredMintURL: String?,
        onchainFeeTier: FeeTier?,
    ): MeltQuoteInfo = session.cdkCall {
        val wallet = preferredMintURL?.let { walletFor(it) } ?: firstWallet()
        val decoded = PaymentRequestDecoder.decode(request)
        when (decoded) {
            is PaymentRequestDecodeResult.LightningAddress -> {
                val amount = requirePositiveAmount(amountSats, "Lightning address payments require an amount.")
                val amountMsat = try {
                    Math.multiplyExact(amount, 1_000L)
                } catch (_: ArithmeticException) {
                    throw CdkGatewayUnavailable("Lightning address payment amount is too large.")
                }
                val quote = LightningAddressResolver.quote(
                    lnurl = {
                        wallet.meltLightningAddressQuote(
                            lightningAddress = decoded.address,
                            amountMsat = amountMsat.toCdkAmount(),
                        )
                    },
                    bip353 = {
                        val info = wallet.fetchMintInfo()
                        if (info == null || PaymentMethodKind.Bolt12 !in info.nuts.reportedMeltMethods()) {
                            throw CdkGatewayUnavailable("No mint supports BOLT12 payments required for this address.")
                        }
                        wallet.meltBip353Quote(
                            bip353Address = decoded.address,
                            amountMsat = amountMsat.toCdkAmount(),
                            network = wallet.mintUrl().url.let { bitcoinNetworkFor(it, session.detectedMintNetwork(it)) },
                        )
                    },
                )
                return@cdkCall quote.toDomain(fallbackMethod = quote.paymentMethod.toDomain())
            }
            is PaymentRequestDecodeResult.Onchain -> {
                val amount = requirePositiveAmount(amountSats, "On-chain payments require an amount.")
                val options = wallet.quoteOnchainMeltOptions(
                    address = decoded.address,
                    amount = amount.toCdkAmount(),
                    maxFeeAmount = null,
                )
                // Pay only what was asked for: every option, and the quote the
                // mint selects, must be for this address and amount.
                requireMatchingOnchainQuotes(options, decoded.address, amount, { it.request }, { it.amount.value.toLong() })
                // Every option the mint offered, for Review's Speed tiers (§8).
                val offered = options.map {
                    OnchainMeltFeeOption(
                        estimatedBlocks = it.estimatedBlocks?.toInt() ?: Int.MAX_VALUE,
                        feeReserve = it.feeReserve.value.toLong(),
                    )
                }
                val index = MintOnchainFeeTiers.selectIndex(offered, onchainFeeTier)
                    ?: throw CdkGatewayUnavailable("Mint returned no on-chain fee options.")
                val selected = wallet.selectOnchainMeltQuote(options[index])
                requireMatchingOnchainQuotes(listOf(selected), decoded.address, amount, { it.request }, { it.amount.value.toLong() })
                return@cdkCall selected
                    .toDomain(fallbackMethod = PaymentMethodKind.Onchain)
                    .copy(estimatedBlocks = offered[index].estimatedBlocks, onchainFeeOptions = offered)
            }
            else -> Unit
        }
        val method = PaymentRequestParser.paymentMethod(request) ?: PaymentMethodKind.Bolt11
        val normalized = PaymentRequestDecoder.encodedLightningRequest(request) ?: request.trim()
        val options = meltOptionsForLightningRequest(decoded, amountSats)
        val quote = wallet.meltQuote(
            method = cdkPaymentMethod(method),
            request = normalized,
            options = options,
            extra = null,
        )
        quote.toDomain(fallbackMethod = method)
    }

    override suspend fun listMeltQuotes(): List<MeltQuoteInfo> = session.cdkCall {
        database?.getMeltQuotes().orEmpty().map { quote ->
            quote.toDomain(fallbackMethod = quote.paymentMethod.toDomain())
        }
    }

    override suspend fun checkMeltQuoteStatus(quoteId: String, mintUrl: String?): MeltQuoteInfo = session.cdkCall {
        val stored = database?.getMeltQuote(quoteId)
        val wallet = walletFor(mintUrl ?: stored?.mintUrl?.url ?: firstWallet().mintUrl().url)
        val quote = wallet.checkMeltQuoteStatus(quoteId)
        quote.toDomain(fallbackMethod = stored?.paymentMethod?.toDomain() ?: quote.paymentMethod.toDomain())
    }

    override suspend fun reviewMeltPreparation(quoteId: String, mintUrl: String?): MeltPreparationFees = session.cdkCall {
        val wallet = walletFor(mintUrl ?: database?.getMeltQuote(quoteId)?.mintUrl?.url ?: firstWallet().mintUrl().url)
        previewMeltPreparation(
            quoteId = quoteId,
            prepare = { wallet.prepareMelt(quoteId) },
            fees = { it.preparationFees() },
            operationId = { it.operationId() },
            release = { withContext(NonCancellable) { it.cancel() } },
            reservationOwner = { checkNotNull(database).getMeltQuote(quoteId)?.usedByOperation },
            recoverReservation = { recoverFailedPreparation(wallet, it) },
        )
    }

    override suspend fun meltTokens(
        quoteId: String,
        mintUrl: String?,
        reviewedFees: MeltPreparationFees?,
    ): MeltConfirmation = session.cdkCall {
        val quote = database?.getMeltQuote(quoteId)
        val wallet = walletFor(mintUrl ?: quote?.mintUrl?.url ?: firstWallet().mintUrl().url)
        val prepared = try { wallet.prepareMelt(quoteId) } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            val operation = recoverInterruptedMeltPreparation(
                quoteId = quoteId,
                reservationOwner = { checkNotNull(database).getMeltQuote(quoteId)?.usedByOperation },
                recoverReservation = { recoverFailedPreparation(wallet, it) },
            ) ?: throw failure
            return@cdkCall resolveMeltFailure(wallet, quoteId, operation)
        }
        val swapFee = prepared.swapFee().value.toLong()
        val preparationFee = prepared.totalFee().value.toLong()
        // The proofs on hand can cost more than when the user reviewed the
        // payment (new keyset fees, different proofs): ask again, spend nothing.
        reviewedFees?.let { reviewedFeeChange(it, prepared.preparationFees()) }?.let { change ->
            try {
                withContext(NonCancellable) { prepared.cancel() }
            } catch (_: Exception) {
                // The reservation outlived a failed cancel, so the quote is not
                // reusable until recovery has released it.
                return@cdkCall resolveMeltFailure(wallet, quoteId, prepared.operationId(), swapFee, preparationFee)
            }
            throw change
        }
        try {
            // `respond-async` lets the mint accept the payment and pay out in the
            // background (NUT-05) instead of holding the request open — the usual
            // shape for on-chain melts (iOS LightningService.meltTokens parity).
            when (val outcome = prepared.confirmPreferAsync()) {
                is CdkMeltConfirmOutcome.Paid -> {
                    val finalized = outcome.finalized
                    MeltConfirmation(
                        result = MeltPaymentResult(
                            preimage = finalized.preimage,
                            amount = finalized.amount.value.toLong(),
                            feePaid = MeltFeeAccounting.adding(finalized.feePaid.value.toLong(), swapFee),
                            mintUrl = wallet.mintUrl().url,
                            paymentMethod = quote?.paymentMethod?.toDomain(),
                            request = quote?.request,
                            settlement = MeltSettlement.Settled,
                        ),
                        pendingMelt = null,
                    )
                }
                is CdkMeltConfirmOutcome.Pending -> {
                    // A lightning melt settles in seconds in the healthy case, so
                    // hold the lane and let CDK's `wait()` drive the saga to a
                    // terminal state — it polls the mint internally; the app adds
                    // no polling of its own. Kotlin's bindings cancel cleanly, so
                    // the cap is a plain timeout: on expiry the Rust future is
                    // dropped and the handle goes back to the manager, whose
                    // `watchPendingMelt` re-arms a fresh wait outside the lane
                    // (iOS `MeltSettlementWait` parity). On-chain melts genuinely
                    // take minutes and keep the immediate pending path.
                    val finalized = awaitLightningSettlementOrNull(method = quote?.paymentMethod) {
                        outcome.pending.wait()
                    }
                    when {
                        finalized != null &&
                            (finalized.state == CdkQuoteState.PAID || finalized.state == CdkQuoteState.ISSUED) ->
                            MeltConfirmation(
                                result = MeltPaymentResult(
                                    preimage = finalized.preimage,
                                    amount = finalized.amount.value.toLong(),
                                    feePaid = MeltFeeAccounting.adding(finalized.feePaid.value.toLong(), swapFee),
                                    mintUrl = wallet.mintUrl().url,
                                    paymentMethod = quote?.paymentMethod?.toDomain(),
                                    request = quote?.request,
                                    settlement = MeltSettlement.Settled,
                                ),
                                pendingMelt = null,
                            )
                        finalized != null ->
                            // A non-paid result still needs reservation checks before
                            // the UI may describe the funds as returned.
                            resolveMeltFailure(wallet, quoteId, prepared.operationId(), swapFee, preparationFee)
                        else -> MeltConfirmation(
                            // The bound includes both the reserve and preparation
                            // costs; the quote reserve alone excludes mint fees.
                            result = MeltPaymentResult(
                                preimage = null,
                                amount = quote?.amount?.value?.toLong() ?: 0,
                                feePaid = MeltFeeAccounting.adding(quote?.feeReserve?.value?.toLong(), preparationFee),
                                mintUrl = wallet.mintUrl().url,
                                paymentMethod = quote?.paymentMethod?.toDomain(),
                                request = quote?.request,
                                settlement = MeltSettlement.Pending,
                            ),
                            pendingMelt = outcome.pending,
                        )
                    }
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (recovery: MeltPaymentRecoveryException) {
            throw recovery
        } catch (_: Exception) {
            resolveMeltFailure(wallet, quoteId, prepared.operationId(), swapFee, preparationFee)
        }
    }

    private suspend fun CdkWalletLane.resolveMeltFailure(
        wallet: CdkWallet,
        quoteId: String,
        operationId: String,
        swapFee: Long? = null,
        preparationFee: Long? = null,
    ): MeltConfirmation {
        val checked = resolveAmbiguousMelt(
            quoteId = quoteId,
            operationId = operationId,
            checkStatus = { wallet.checkMeltQuoteStatus(quoteId) },
            recoverSagas = { wallet.recoverIncompleteSagas(); Unit },
            state = { it.state },
            compensationComplete = {
                val db = checkNotNull(database)
                db.getSaga(operationId) == null &&
                    db.getMeltQuote(quoteId)?.usedByOperation == null &&
                    db.getReservedProofs(operationId).isEmpty()
            },
        )
        val settled = checked.state == CdkQuoteState.PAID || checked.state == CdkQuoteState.ISSUED
        val transaction = if (settled) runCatching {
            wallet.listTransactions(CdkTransactionDirection.OUTGOING).lastOrNull {
                it.quoteId == quoteId && it.status == CdkTransactionStatus.COMPLETED
            }
        }.getOrNull() else null
        return MeltConfirmation(
            result = MeltPaymentResult(
                preimage = transaction?.paymentProof ?: checked.paymentProof,
                amount = transaction?.amount?.value?.toLong() ?: checked.amount.value.toLong(),
                feePaid = if (settled) MeltFeeAccounting.adding(transaction?.fee?.value?.toLong(), swapFee)
                    else MeltFeeAccounting.adding(checked.feeReserve.value.toLong(), preparationFee),
                mintUrl = wallet.mintUrl().url,
                paymentMethod = checked.paymentMethod.toDomain(),
                request = checked.request,
                settlement = if (settled) MeltSettlement.Settled else MeltSettlement.Pending,
            ),
            pendingMelt = null,
        )
    }

    override suspend fun createMaxCrossMintQuotes(sourceMintUrl: String, destinationMintUrl: String): CrossMintQuotes = session.cdkCall {
        val quotes = walletFor(sourceMintUrl).crossMintTransferQuoteMax(walletFor(destinationMintUrl))
        CrossMintQuotes(
            mintQuote = quotes.mintQuote.toDomain(fallbackAmount = null, fallbackMethod = PaymentMethodKind.Bolt11),
            meltQuote = quotes.meltQuote.toDomain(fallbackMethod = PaymentMethodKind.Bolt11),
            inputFee = quotes.inputFee.value.toLong(),
        )
    }

    override suspend fun meltAllUnspentSkippingSwap(quoteId: String, mintUrl: String, expectedInputFee: Long): MeltConfirmation = session.cdkCall {
        val quote = database?.getMeltQuote(quoteId)
        val wallet = walletFor(mintUrl)
        val prepared = try {
            wallet.prepareMeltProofs(quoteId, wallet.getProofsByStates(listOf(org.cashudevkit.ProofState.UNSPENT)))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            val operation = recoverInterruptedMeltPreparation(
                quoteId = quoteId,
                reservationOwner = { checkNotNull(database).getMeltQuote(quoteId)?.usedByOperation },
                recoverReservation = { recoverFailedPreparation(wallet, it) },
            ) ?: throw failure
            return@cdkCall resolveMeltFailure(wallet, quoteId, operation)
        }
        val inputFee = prepared.inputFeeWithoutSwap().value.toLong()
        if (inputFee != expectedInputFee) {
            try {
                withContext(NonCancellable) { prepared.cancel() }
            } catch (_: Exception) {
                // The reservation outlived a failed cancel, so the quote is not
                // reusable until recovery has released it.
                return@cdkCall resolveMeltFailure(wallet, quoteId, prepared.operationId(), 0, inputFee)
            }
            throw MeltInputFeeChangedException(expected = expectedInputFee, actual = inputFee)
        }
        // No respond-async confirmation takes options, so the confirmation
        // itself is the bounded wait. It runs outside this call's scope: if the
        // cap fires, or the caller goes away, the native call keeps running as
        // the settlement watcher and is never cancelled mid-payment.
        val confirmation = settlementScope.async {
            prepared.confirmWithOptions(CdkMeltConfirmOptions(skipSwap = true))
        }
        residualSettlements += confirmation
        confirmation.invokeOnCompletion { residualSettlements -= confirmation }
        try {
            val finalized = withTimeoutOrNull(LIGHTNING_SETTLEMENT_WAIT_MS) { confirmation.await() }
            when {
                finalized == null -> MeltConfirmation(
                    result = MeltPaymentResult(
                        preimage = null,
                        amount = quote?.amount?.value?.toLong() ?: 0,
                        feePaid = MeltFeeAccounting.adding(quote?.feeReserve?.value?.toLong(), expectedInputFee),
                        mintUrl = wallet.mintUrl().url,
                        paymentMethod = quote?.paymentMethod?.toDomain(),
                        request = quote?.request,
                        settlement = MeltSettlement.Pending,
                    ),
                    pendingMelt = null,
                    residualSettlement = confirmation,
                )
                finalized.state == CdkQuoteState.PAID || finalized.state == CdkQuoteState.ISSUED -> MeltConfirmation(
                    result = MeltPaymentResult(
                        preimage = finalized.preimage,
                        amount = finalized.amount.value.toLong(),
                        feePaid = finalized.feePaid.value.toLong(),
                        mintUrl = wallet.mintUrl().url,
                        paymentMethod = quote?.paymentMethod?.toDomain(),
                        request = quote?.request,
                        settlement = MeltSettlement.Settled,
                    ),
                    pendingMelt = null,
                )
                else -> resolveMeltFailure(wallet, quoteId, prepared.operationId(), 0, inputFee)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (recovery: MeltPaymentRecoveryException) {
            throw recovery
        } catch (_: Exception) {
            resolveMeltFailure(wallet, quoteId, prepared.operationId(), 0, inputFee)
        }
    }

    override suspend fun removeUnusedQuotes(mintQuoteId: String, meltQuoteId: String?): Boolean = session.cdkCall {
        val db = database ?: return@cdkCall false
        try {
            if (meltQuoteId != null) {
                val meltQuote = db.getMeltQuote(meltQuoteId)
                if (meltQuote != null &&
                    (meltQuote.state != CdkQuoteState.UNPAID || meltQuote.usedByOperation != null)
                ) {
                    return@cdkCall false
                }
                val attempts = db.listTransactions(null, CdkTransactionDirection.OUTGOING, null)
                if (attempts.any { it.quoteId == meltQuoteId }) return@cdkCall false
            }
            val mintQuote = db.getMintQuote(mintQuoteId)
            if (mintQuote != null) {
                if (mintQuote.amountPaid.value > 0uL ||
                    mintQuote.amountIssued.value > 0uL ||
                    mintQuote.usedByOperation != null
                ) {
                    return@cdkCall false
                }
                db.removeMintQuote(mintQuoteId)
            }
            if (meltQuoteId != null) db.removeMeltQuote(meltQuoteId)
            true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            false
        }
    }

    override suspend fun meltEndedUnpaid(meltQuoteId: String?): Boolean = session.cdkCall {
        val db = database
        if (meltQuoteId == null || db == null) return@cdkCall false
        try {
            val quote = db.getMeltQuote(meltQuoteId)
            if (quote == null || quote.state != CdkQuoteState.UNPAID || quote.usedByOperation != null) {
                return@cdkCall false
            }
            val mint = quote.mintUrl ?: return@cdkCall false
            if (db.getProofs(mint, quote.unit, listOf(org.cashudevkit.ProofState.RESERVED), null).isNotEmpty()) return@cdkCall false
            val attempts = db.listTransactions(null, CdkTransactionDirection.OUTGOING, null)
            attempts.none { it.quoteId == meltQuoteId && it.status == CdkTransactionStatus.PENDING }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            false
        }
    }

    private fun org.cashudevkit.PreparedMelt.preparationFees() = MeltPreparationFees(
        input = inputFee().value.toLong(),
        swap = swapFee().value.toLong(),
    )

    private suspend fun CdkWalletLane.recoverFailedPreparation(wallet: CdkWallet, operation: String) {
        abandonedOwners = abandonedOwners + operation
        if (residualSettlements.isNotEmpty()) return
        try {
            val returned = abandonedReservationRecovery(checkNotNull(database), abandonedOwners).recover(wallet.mintUrl().url, "sat")
            abandonedOwners = abandonedOwners - returned
        } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { }
    }

    override suspend fun recoverIncompleteSagas(mintUrl: String): SagaRecoveryReport = session.cdkCall {
        val report = walletFor(mintUrl, CdkCurrencyUnit.Sat).recoverIncompleteSagas()
        val returned = if (residualSettlements.isEmpty()) {
            abandonedReservationRecovery(checkNotNull(database), abandonedOwners).recover(mintUrl, "sat")
        } else emptySet()
        abandonedOwners = abandonedOwners - returned
        SagaRecoveryReport(
            recovered = report.recovered.toLong(),
            compensated = report.compensated.toLong() + returned.size,
            skipped = report.skipped.toLong(),
            failed = report.failed.toLong(),
        )
    }

    private fun requirePositiveAmount(amountSats: Long?, message: String): Long {
        require(amountSats != null && amountSats > 0) { message }
        return amountSats
    }
}
