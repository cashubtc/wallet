package com.cashu.me.Core.Rails.Cashu

import com.cashu.me.Core.CachedMaxMeltQuote
import com.cashu.me.Core.Protocols.CurrencyRegistry
import com.cashu.me.Core.Rails.FeeTier
import com.cashu.me.Core.Rails.PaymentDestination
import com.cashu.me.Core.Rails.PaymentPrivacy
import com.cashu.me.Core.Rails.PaymentRail
import com.cashu.me.Core.Rails.PaymentRailID
import com.cashu.me.Core.Rails.PendingKind
import com.cashu.me.Core.Rails.RailPaymentDetail
import com.cashu.me.Core.Rails.RailPaymentResult
import com.cashu.me.Core.Rails.RailQuote
import com.cashu.me.Core.Rails.RailQuoteDetail
import com.cashu.me.Core.Rails.RailQuoteOptions
import com.cashu.me.Core.Rails.RailQuoteRequest
import com.cashu.me.Core.Rails.RailQuoteResult
import com.cashu.me.Core.Rails.RailActivity
import com.cashu.me.Core.Rails.RailActivityDirection
import com.cashu.me.Core.Rails.RailActivityStatus
import com.cashu.me.Core.Rails.RailBalance
import com.cashu.me.Core.Rails.ReceiveKind
import com.cashu.me.Core.Wallet.isInsufficientBalance
import com.cashu.me.Core.Wallet.userFacingWalletMessage
import com.cashu.me.Core.WalletManager
import com.cashu.me.Core.WalletState
import com.cashu.me.Core.selectMintForMeltPayment
import com.cashu.me.Core.CDK.MeltInputFeeChangedException
import com.cashu.me.Models.MeltPaymentResult
import com.cashu.me.Models.MeltPreparationFees
import com.cashu.me.Models.MeltQuoteInfo
import com.cashu.me.Models.MeltSettlement
import com.cashu.me.Models.MintInfo
import com.cashu.me.Models.PaymentMethodKind
import com.cashu.me.Models.TransactionStatus
import com.cashu.me.Models.TransactionType
import com.cashu.me.Models.WalletTransaction
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

/** The mint's melt, as the ecash rail uses it: today's WalletManager calls, unchanged. */
interface CashuMeltOperations {
    /** [onchainFeeTier] picks the mint's on-chain fee option (§8); null is the mint's first, as always. */
    suspend fun createMeltQuote(
        request: String,
        amountSats: Long?,
        preferredMintURL: String?,
        onchainFeeTier: FeeTier? = null,
    ): MeltQuoteInfo

    /**
     * Prepares [quote]'s melt and releases it again, to learn the input and
     * swap fees it adds on top of the fee reserve. Nothing is sent.
     */
    suspend fun reviewMeltPreparation(quote: MeltQuoteInfo): MeltPreparationFees

    /**
     * Throws as the wallet does (pending-melt recovery included); an async melt
     * returns `settlement = Pending`. With [reviewedFees], a preparation that
     * would charge other fees throws [MeltInputFeeChangedException] and spends nothing.
     */
    suspend fun meltTokens(quoteId: String, mintUrl: String?, reviewedFees: MeltPreparationFees? = null): MeltPaymentResult
}

/** The ecash rail's quote options: the mint the user picked, and a quote "Max" already fetched. */
data class CashuQuoteOptions(
    val selectedMintUrl: String? = null,
    /** Reused as is when it matches the request, amount and mint (iOS parity) and no Speed was picked. */
    val reusableQuote: CachedMaxMeltQuote? = null,
    /** Review's Speed for an on-chain melt: picks the mint's fee option (§8). */
    val feeTier: FeeTier? = null,
) : RailQuoteOptions

/**
 * What the mint review shows: the paying mint, its melt quote, or why there is
 * none. [errorInsufficient] is the mint refusing for balance: a recovery CTA,
 * never a futile retry.
 */
data class CashuMeltDetail(
    /** The melt request (invoice, offer, Lightning address, or the entered address/URI). */
    val request: String,
    val mint: MintInfo?,
    val meltQuote: MeltQuoteInfo? = null,
    val error: String? = null,
    val errorInsufficient: Boolean = false,
) : RailQuoteDetail {
    val mintUrl: String? get() = mint?.url
    val mintBalance: Long get() = mint?.balance ?: 0L

    /** The Speed tiers the mint offers for this on-chain melt (§8). */
    val offeredTiers: Set<FeeTier>
        get() = meltQuote?.onchainFeeOptions.orEmpty().let(MintOnchainFeeTiers::offered)

    /** The tier of the quoted fee option. */
    val selectedTier: FeeTier?
        get() = meltQuote?.estimatedBlocks?.takeIf { it != Int.MAX_VALUE }?.let(MintOnchainFeeTiers::tier)
}

/** A melt the mint accepted: settled, or settling in the background (`settlement = Pending`). */
data class CashuMeltPayment(
    val result: MeltPaymentResult,
    /** The melt quote paid, so Send can follow a settling melt to its end. */
    val quoteId: String? = null,
) : RailPaymentDetail

/**
 * The ecash rail (§3, §7): pays Lightning and on-chain destinations with the
 * mint's melt, exactly as before (mint selection, fee reserve, async
 * "processing" melts, pending-melt recovery), and exposes balance, activity
 * and availability so the registry can aggregate them. Ecash tokens and Cashu
 * Requests keep their own flows.
 */
class CashuPaymentRail(
    private val walletState: StateFlow<WalletState>,
    scope: CoroutineScope,
    private val melt: CashuMeltOperations? = null,
    /** Detected network of an on-chain mint (from its deposit address); null if unknown. */
    private val mintNetwork: (String) -> com.cashu.me.Core.Rails.Onchain.OnchainNetwork? = { null },
    private val refreshAction: suspend () -> Unit,
) : PaymentRail {
    override val id: PaymentRailID = PaymentRailID.Cashu
    override val privacy: PaymentPrivacy = PaymentPrivacy.Private
    override val sourceLabel: String = "Spending"

    override val isAvailable: StateFlow<Boolean> = walletState
        .map { it.isRuntimeReady }
        .stateIn(scope, SharingStarted.Eagerly, walletState.value.isRuntimeReady)

    override val balance: StateFlow<RailBalance> = walletState
        .map(::cashuRailBalance)
        .stateIn(scope, SharingStarted.Eagerly, cashuRailBalance(walletState.value))

    override val activity: StateFlow<List<RailActivity>> = walletState
        .map { cashuRailActivity(it.transactions) }
        .stateIn(scope, SharingStarted.Eagerly, cashuRailActivity(walletState.value.transactions))

    override fun canPay(destination: PaymentDestination): Boolean =
        cashuCanPay(walletState.value, destination, mintNetwork)

    override fun canReceive(kind: ReceiveKind): Boolean = cashuCanReceive(walletState.value, kind)

    override suspend fun refresh() = refreshAction()

    /**
     * §7 step 2: whether the mint could pay, from its balance alone, without
     * asking it, so the destination stays private while the mint isn't the
     * selected rail. The paying mint is the one [quote] would ask.
     */
    override fun estimate(request: RailQuoteRequest): RailQuoteResult? {
        val destination = request.destination
        val method = meltMethod(destination) ?: return null
        val options = request.options as? CashuQuoteOptions
        val state = walletState.value
        val mint = selectPayingMint(
            mints = compatibleMintsForDestination(state.mints, destination, mintNetwork),
            selectedMintUrl = options?.selectedMintUrl,
            activeMintUrl = state.activeMint?.url,
            destination = destination,
            method = method,
            minimumAmount = request.amountSat?.takeIf { it > 0L },
        )
        val detail = CashuMeltDetail(request = meltRequest(destination), mint = mint)
        val amount = request.amountSat ?: (destination as? PaymentDestination.LightningInvoice)?.amountSat ?: 0L
        return if (amount > 0L && amount <= detail.mintBalance) {
            RailQuoteResult.Quoted(
                RailQuote(id, privacy, amountSat = amount, feeSat = 0L, feeIsUpperBound = true, totalSat = amount, detail = detail),
            )
        } else {
            RailQuoteResult.Unaffordable(availableSat = detail.mintBalance, neededSat = amount, detail = detail)
        }
    }

    /**
     * Today's melt quote: the mint is the user's pick, else the active one,
     * else the best that can pay ([selectMintForMeltPayment]); a "Max" quote
     * that matches is reused. A quote the mint's balance can't cover, or a
     * refusal for balance, is [RailQuoteResult.Unaffordable].
     */
    override suspend fun quote(request: RailQuoteRequest): RailQuoteResult {
        val destination = request.destination
        val method = meltMethod(destination)
            ?: return RailQuoteResult.Failed("The mint doesn't pay this kind of request.")
        val raw = meltRequest(destination)
        val options = request.options as? CashuQuoteOptions
        val state = walletState.value
        val mint = selectPayingMint(
            mints = compatibleMintsForDestination(state.mints, destination, mintNetwork),
            selectedMintUrl = options?.selectedMintUrl,
            activeMintUrl = state.activeMint?.url,
            destination = destination,
            method = method,
            minimumAmount = request.amountSat?.takeIf { it > 0L },
        )
        val base = CashuMeltDetail(request = raw, mint = mint)
        val operations = melt ?: return RailQuoteResult.Failed("The mint can't be reached.", base)
        val reusable = request.amountSat?.takeIf { options?.feeTier == null }?.let { amount ->
            options?.reusableQuote?.takeIf { it.matches(request = raw, amount = amount, mintUrl = mint?.url) }?.quote
        }
        val meltQuote = reusable ?: try {
            operations.createMeltQuote(
                request = raw,
                // Invoices and offers carry their own amount; addresses pass the entry.
                amountSats = request.amountSat,
                preferredMintURL = mint?.url,
                onchainFeeTier = options?.feeTier?.takeIf { method == PaymentMethodKind.Onchain },
            )
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (failure: Throwable) {
            val message = failure.userFacingWalletMessage
            return if (failure.isInsufficientBalance) {
                RailQuoteResult.Unaffordable(
                    availableSat = base.mintBalance,
                    neededSat = request.amountSat ?: 0L,
                    detail = base.copy(error = message, errorInsufficient = true),
                )
            } else {
                RailQuoteResult.Failed(message, base.copy(error = message))
            }
        }
        val total = meltQuote.totalAmount
        if (total > base.mintBalance) {
            return RailQuoteResult.Unaffordable(
                availableSat = base.mintBalance,
                neededSat = total,
                detail = base.copy(meltQuote = meltQuote),
            )
        }
        // An on-chain melt is prepared once for review, so the fee shown
        // includes the input and swap fees of the proofs it will spend, and
        // paying can check that they haven't changed.
        val reviewed = if (method == PaymentMethodKind.Onchain) {
            try {
                meltQuote.copy(preparationFees = operations.reviewMeltPreparation(meltQuote))
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (failure: Throwable) {
                val message = failure.userFacingWalletMessage
                val detail = base.copy(meltQuote = meltQuote, error = message)
                return if (failure.isInsufficientBalance) {
                    RailQuoteResult.Unaffordable(
                        availableSat = base.mintBalance,
                        neededSat = total,
                        detail = detail.copy(errorInsufficient = true),
                    )
                } else {
                    RailQuoteResult.Failed(message, detail)
                }
            }
        } else {
            meltQuote
        }
        val detail = base.copy(meltQuote = reviewed)
        val maximumTotal = reviewed.amount + reviewed.maximumFee
        if (maximumTotal > detail.mintBalance) {
            return RailQuoteResult.Unaffordable(availableSat = detail.mintBalance, neededSat = maximumTotal, detail = detail)
        }
        return RailQuoteResult.Quoted(
            RailQuote(
                railId = id,
                privacy = privacy,
                amountSat = reviewed.amount,
                feeSat = reviewed.maximumFee,
                feeIsUpperBound = true,
                totalSat = maximumTotal,
                detail = detail,
            ),
        )
    }

    /** Melts the reviewed quote at its mint, as Send always has. */
    override suspend fun pay(quote: RailQuote): RailPaymentResult {
        val detail = quote.detail as? CashuMeltDetail
        val meltQuote = detail?.meltQuote
        val operations = melt
        if (meltQuote == null || operations == null) {
            return RailPaymentResult.Failed(id, IllegalStateException("No quote."))
        }
        // Mints keep melt quotes briefly (often a minute). A quote that ran out
        // while the user read the review is priced again at the same mint and
        // speed (and prepared again when the review was), and paid only if it
        // costs no more than what was reviewed.
        val payable = if (needsFreshMeltQuote(meltQuote)) {
            val fresh = try {
                val quote = operations.createMeltQuote(
                    request = detail.request,
                    amountSats = meltQuote.amount,
                    preferredMintURL = detail.mintUrl,
                    onchainFeeTier = detail.selectedTier.takeIf { meltQuote.paymentMethod == PaymentMethodKind.Onchain },
                )
                if (meltQuote.preparationFees == null) {
                    quote
                } else {
                    quote.copy(preparationFees = operations.reviewMeltPreparation(quote))
                }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (failure: Throwable) {
                null
            }
            if (fresh == null || fresh.amount != meltQuote.amount || fresh.maximumFee > meltQuote.maximumFee) {
                return RailPaymentResult.Failed(id, MeltPriceChanged(), requiresFreshQuote = true)
            }
            fresh
        } else {
            meltQuote
        }
        return try {
            val result = operations.meltTokens(payable.id, detail.mintUrl, payable.preparationFees)
            if (result.settlement == MeltSettlement.Pending) {
                RailPaymentResult.Pending(
                    railId = id,
                    kind = PendingKind.Processing,
                    amountSat = result.amount,
                    feeSat = result.feePaid ?: quote.feeSat,
                    detail = CashuMeltPayment(result, quoteId = payable.id),
                )
            } else {
                RailPaymentResult.Settled(
                    railId = id,
                    amountSat = result.amount,
                    feeSat = result.feePaid ?: quote.feeSat,
                    detail = CashuMeltPayment(result, quoteId = payable.id),
                )
            }
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (_: MeltInputFeeChangedException) {
            // Nothing was sent: the review asks for the payment again at the new fee.
            RailPaymentResult.Failed(id, MeltFeeChanged(), requiresFreshQuote = true)
        } catch (failure: Throwable) {
            RailPaymentResult.Failed(id, failure)
        }
    }
}

/** The NUT-05 method a melt destination uses; null for this rail's own payments. */
fun meltMethod(destination: PaymentDestination): PaymentMethodKind? = when (destination) {
    is PaymentDestination.LightningInvoice,
    is PaymentDestination.LightningAddress -> PaymentMethodKind.Bolt11
    is PaymentDestination.LightningOffer -> PaymentMethodKind.Bolt12
    is PaymentDestination.BitcoinAddress -> PaymentMethodKind.Onchain
    is PaymentDestination.CashuRequest,
    is PaymentDestination.EcashToken -> null
}

/** What the mint is quoted with: the request as entered. */
private fun meltRequest(destination: PaymentDestination): String = when (destination) {
    is PaymentDestination.LightningInvoice -> destination.request
    is PaymentDestination.LightningOffer -> destination.request
    is PaymentDestination.LightningAddress -> destination.address
    is PaymentDestination.BitcoinAddress -> destination.raw
    is PaymentDestination.CashuRequest -> destination.request
    is PaymentDestination.EcashToken -> destination.token
}

/** What the ecash rail can pay, by the mints the wallet holds (pure, unit tested). */
fun cashuCanPay(
    state: WalletState,
    destination: PaymentDestination,
    mintNetwork: (String) -> com.cashu.me.Core.Rails.Onchain.OnchainNetwork? = { null },
): Boolean {
    val mints = state.mints
    return when (destination) {
        // Ecash and Cashu Requests are this rail's own payments.
        is PaymentDestination.EcashToken,
        is PaymentDestination.CashuRequest -> true
        is PaymentDestination.LightningInvoice ->
            mints.any { it.canMelt(PaymentMethodKind.Bolt11, amountless = destination.isAmountless) }
        // Lightning addresses may resolve via LNURL (BOLT11) or BIP-353 (BOLT12).
        is PaymentDestination.LightningAddress ->
            mints.any { it.canMelt(PaymentMethodKind.Bolt11) || it.canMelt(PaymentMethodKind.Bolt12) }
        is PaymentDestination.LightningOffer -> mints.any { it.canMelt(PaymentMethodKind.Bolt12) }
        // A mint pays an address only when its detected network (if known)
        // matches the address, so wrong-network addresses never leak to a mint.
        is PaymentDestination.BitcoinAddress ->
            destination.unit.equals("sat", ignoreCase = true) &&
                compatibleMintsForDestination(mints, destination, mintNetwork).any { it.canMelt(PaymentMethodKind.Onchain) }
    }
}

private fun compatibleMintsForDestination(
    mints: List<MintInfo>,
    destination: PaymentDestination,
    mintNetwork: (String) -> com.cashu.me.Core.Rails.Onchain.OnchainNetwork?,
): List<MintInfo> {
    if (destination !is PaymentDestination.BitcoinAddress) return mints
    return mints.filter { mint ->
        val detected = mintNetwork(mint.url)
        detected == null || detected.accepts(destination.address)
    }
}

private fun selectPayingMint(
    mints: List<MintInfo>,
    selectedMintUrl: String?,
    activeMintUrl: String?,
    destination: PaymentDestination,
    method: PaymentMethodKind,
    minimumAmount: Long?,
): MintInfo? {
    val amountless = (destination as? PaymentDestination.LightningInvoice)?.isAmountless == true
    val primary = selectMintForMeltPayment(
        mints = mints,
        selectedMintUrl = selectedMintUrl,
        activeMintUrl = activeMintUrl,
        paymentMethod = method,
        minimumAmount = minimumAmount,
        amountless = amountless,
    )
    if (primary != null || destination !is PaymentDestination.LightningAddress) return primary
    // BIP-353 addresses can settle via BOLT12-only mints.
    return selectMintForMeltPayment(
        mints = mints,
        selectedMintUrl = selectedMintUrl,
        activeMintUrl = activeMintUrl,
        paymentMethod = PaymentMethodKind.Bolt12,
        minimumAmount = minimumAmount,
        amountless = false,
    )
}

fun cashuCanReceive(state: WalletState, kind: ReceiveKind): Boolean = when (kind) {
    ReceiveKind.Ecash -> true
    ReceiveKind.Lightning -> state.mints.any { PaymentMethodKind.Bolt11 in it.effectiveMintMethods }
    ReceiveKind.Onchain -> state.mints.any { PaymentMethodKind.Onchain in it.effectiveMintMethods }
}

fun cashuRailBalance(state: WalletState): RailBalance {
    val satRows = state.transactions.filter { CurrencyRegistry.isSatoshiUnit(it.unit) && it.isPrivate }
    return RailBalance(
        spendableSat = state.balance,
        pendingIncomingSat = satRows
            .filter { it.type == TransactionType.Incoming && it.status == TransactionStatus.Pending && !it.isUnfundedAddress }
            .sumOf { it.amount },
        pendingOutgoingSat = satRows
            .filter { it.type == TransactionType.Outgoing && it.status == TransactionStatus.Pending }
            .sumOf { it.amount },
    )
}

fun cashuRailActivity(transactions: List<WalletTransaction>): List<RailActivity> = transactions
    .filter { it.isPrivate && CurrencyRegistry.isSatoshiUnit(it.unit) && !it.isUnfundedAddress }
    .map { tx ->
        RailActivity(
            id = tx.id,
            railId = PaymentRailID.Cashu,
            direction = if (tx.type == TransactionType.Incoming) RailActivityDirection.Incoming else RailActivityDirection.Outgoing,
            amountSat = tx.amount,
            feeSat = tx.fee,
            timestampEpochMillis = tx.dateEpochMillis,
            status = when (tx.status) {
                TransactionStatus.Completed -> RailActivityStatus.Completed
                TransactionStatus.Pending -> RailActivityStatus.Pending
                TransactionStatus.Failed, TransactionStatus.Expired -> RailActivityStatus.Failed
            },
        )
    }

/** The wallet's own melt calls, for [CashuPaymentRail]. */
fun WalletManager.cashuMeltOperations(): CashuMeltOperations {
    val wallet = this
    return object : CashuMeltOperations {
        override suspend fun createMeltQuote(
            request: String,
            amountSats: Long?,
            preferredMintURL: String?,
            onchainFeeTier: FeeTier?,
        ): MeltQuoteInfo = if (onchainFeeTier == null) {
            wallet.createMeltQuote(request, amountSats, preferredMintURL)
        } else {
            wallet.createOnchainMeltQuote(request, amountSats, preferredMintURL, onchainFeeTier)
        }

        override suspend fun reviewMeltPreparation(quote: MeltQuoteInfo): MeltPreparationFees =
            wallet.reviewMeltPreparation(quote.id, quote.mintUrl)

        override suspend fun meltTokens(quoteId: String, mintUrl: String?, reviewedFees: MeltPreparationFees?): MeltPaymentResult =
            wallet.meltTokens(quoteId, mintUrl, reviewedFees)
    }
}

/** Shown when a reviewed melt quote ran out and the mint's new price is higher (or unavailable). */
const val MELT_PRICE_CHANGED_MESSAGE = "The mint's fee changed. Check it and send again."

/** A reviewed melt quote expired and couldn't be replaced at the same price; nothing was paid. */
class MeltPriceChanged : Exception(MELT_PRICE_CHANGED_MESSAGE)

/** Shown when the proofs a reviewed melt spends would now cost other input or swap fees. */
// Same words as MELT_PRICE_CHANGED_MESSAGE: to the user both are a changed fee.
const val MELT_FEE_CHANGED_MESSAGE = MELT_PRICE_CHANGED_MESSAGE

/** A reviewed melt's preparation would charge other fees than the review showed; nothing was paid. */
class MeltFeeChanged : Exception(MELT_FEE_CHANGED_MESSAGE)

/**
 * A melt quote that has expired, or will within a few seconds (the time a melt
 * request takes to reach the mint).
 */
fun needsFreshMeltQuote(quote: MeltQuoteInfo, nowEpochSeconds: Long = System.currentTimeMillis() / 1000): Boolean {
    val expiry = quote.expiryEpochSeconds ?: return false
    if (expiry <= 0L) return false
    return nowEpochSeconds + 5 >= expiry
}
