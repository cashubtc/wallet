package com.cashu.me.wallet

import com.cashu.me.cdk.EcashGateway
import com.cashu.me.cdk.MeltGateway
import com.cashu.me.mints.normalizedMintUrlForSelection
import com.cashu.me.model.MeltPaymentResult
import com.cashu.me.model.MintQuoteInfo
import kotlinx.coroutines.CancellationException

/** Paying a Cashu Request, from the balance at hand or with a top-up first: [CashuRequestTopUpEngine]. */
internal class CashuRequestPaymentCoordinator(
    private val lane: WalletStateLane,
    private val ledger: LedgerProjection,
    private val operations: WalletOperations,
    private val ecash: EcashGateway,
    melts: MeltGateway,
    private val activeMintInputFeePpk: suspend (mintUrl: String) -> Long?,
    private val mints: MintRegistry,
    createTopUpQuote: suspend (amountSats: Long, targetMintUrl: String) -> MintQuoteInfo,
    issueMintQuote: suspend (quoteId: String, force: Boolean) -> MintQuoteInfo?,
    melt: suspend (quoteId: String, mintUrl: String) -> MeltPaymentResult,
) {
    private val cashuRequestTopUps = CashuRequestTopUpEngine(
        shortfall = ::cashuRequestShortfall,
        createTopUpQuote = createTopUpQuote,
        fundingSource = { amountSats, targetMintUrl ->
            selectCashuRequestFundingSource(
                mints = lane.current.mints,
                targetMintUrl = targetMintUrl,
                requiredAmountSats = amountSats,
            )
        },
        createFundingQuote = { request, sourceMintUrl ->
            melts.createMeltQuote(request = request, amountSats = null, preferredMintURL = sourceMintUrl)
        },
        fund = melt,
        fundingEndedUnpaid = melts::meltEndedUnpaid,
        issue = issueMintQuote,
        pay = { encoded, amountSats, targetMintUrl ->
            payCashuPaymentRequestAndRefresh(
                encoded, amountSats, targetMintUrl,
                payCashuPaymentRequest = { request, amount, mint -> ecash.payCashuPaymentRequest(request, amount, mint) },
                refreshBalance = { ledger.refreshBalance() },
                loadTransactions = { ledger.loadTransactions(includeRemoteObservations = false) },
            )
        },
    )

    suspend fun estimateCashuPaymentRequestFee(amountSats: Long, mintUrl: String): Long =
        ecash.estimateCashuPaymentRequestFee(amountSats, mintUrl)

    suspend fun payCashuPaymentRequest(encoded: String, customAmountSats: Long?, preferredMintURL: String?) {
        operations.outgoingPayment {
            payCashuPaymentRequestAndRefresh(
                encoded = encoded,
                customAmountSats = customAmountSats,
                preferredMintURL = preferredMintURL,
                payCashuPaymentRequest = { request, amount, mintUrl ->
                    ecash.payCashuPaymentRequest(request, amount, mintUrl)
                },
                refreshBalance = { ledger.refreshBalance() },
                loadTransactions = { ledger.loadTransactions(includeRemoteObservations = false) },
            )
        }
    }

    /** Fund the requested mint with what it is missing, then pay the request: [CashuRequestTopUpEngine]. */
    suspend fun acquireAndPayCashuPaymentRequest(
        encoded: String,
        amountSats: Long,
        targetMintUrl: String,
    ): CashuRequestAcquireResult = operations.outgoingPayment {
        cashuRequestTopUps.acquireAndPay(encoded, amountSats, mints.ensureMintTracked(targetMintUrl))
    }

    /** Finish an externally-paid target quote, then pay the pending request. */
    suspend fun finishCashuRequestTopUpAndPay(
        encoded: String,
        amountSats: Long,
        targetMintUrl: String,
        quoteId: String,
    ) = operations.outgoingPayment { cashuRequestTopUps.finishAndPay(encoded, amountSats, targetMintUrl, quoteId) }

    private suspend fun cashuRequestShortfall(amountSats: Long, targetMintUrl: String): Long {
        // Refresh live balances before computing the shortfall so we neither
        // under-fund from a stale-high cache nor mint an unnecessary 1 sat if
        // the target mint already holds enough balance.
        ledger.refreshBalance()
        val inputFeePpk = try {
            activeMintInputFeePpk(targetMintUrl)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (_: Throwable) {
            null
        }
        // Only the shortfall: a held target's balance counts toward the request.
        val normalizedTarget = normalizedMintUrlForSelection(targetMintUrl)
        val heldBalance = lane.current.mints
            .firstOrNull { normalizedMintUrlForSelection(it.url) == normalizedTarget }
            ?.balance ?: 0L
        return cashuRequestTopUpShortfall(amountSats, inputFeePpk, heldBalanceSats = heldBalance)
    }

    /** The top-ups belong to the wallet that is being closed. */
    fun forgetTopUps() = cashuRequestTopUps.reset()
}
