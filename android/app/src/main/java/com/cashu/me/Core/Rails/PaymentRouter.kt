package com.cashu.me.Core.Rails

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

/**
 * Decides how a payment is made and runs it (docs/product/onchain-wallet.md
 * §7). Send asks for a [plan], shows its selected quote, and pays it with
 * [pay]; it never branches on a rail and never calls one. The decision itself
 * is [RouteDecision.decide], pure and driven by the shared routing vectors.
 */
class PaymentRouter(private val rails: () -> List<PaymentRail>) {

    /** §7 step 1: the available rails that can pay [destination], in registration order. */
    fun candidates(destination: PaymentDestination): List<PaymentRail> =
        rails().filter { it.isAvailable.value && it.canPay(destination) }

    /**
     * §7: quotes every candidate concurrently and decides. A plan without
     * candidates selects nothing: the destination can't be paid.
     */
    suspend fun plan(
        destination: PaymentDestination,
        amountSat: Long?,
        preference: PaymentPrivacy,
        options: Map<PaymentRailID, RailQuoteOptions> = emptyMap(),
        sendMaxRail: PaymentRailID? = null,
    ): RoutePlan {
        val request = RouteRequest(destination, amountSat, sendMaxRail, options)
        val candidates = candidates(destination)
        // A rail that would reveal the destination answers locally first.
        val evaluated = coroutineScope {
            candidates.map { rail -> async { rail.estimateOrQuote(request) } }.awaitAll()
        }
        return resolve(RoutePlan(request, preference, evaluated, RouteDecision.decide(preference, evaluated)))
    }

    /**
     * Fetches the real quote of a selected rail that was only evaluated
     * locally (§7 step 2: only the selected rail reveals the destination), and
     * decides again; repeated while the selection lands on another such rail.
     */
    suspend fun resolve(plan: RoutePlan): RoutePlan {
        var current = plan
        repeat(current.candidates.size) {
            val selected = current.selected?.takeIf { it.estimated } ?: return current
            val rail = rails().firstOrNull { it.id == selected.railId } ?: return current
            val quoted = rail.option(current.request)
            val candidates = current.candidates.map { if (it.railId == selected.railId) quoted else it }
            current = current.copy(candidates = candidates, decision = RouteDecision.decide(current.preference, candidates))
        }
        return current
    }

    /**
     * The same quotes decided for another [preference]: flipping the Private
     * switch changes this payment only, and asks no rail again.
     */
    fun replan(plan: RoutePlan, preference: PaymentPrivacy): RoutePlan =
        plan.copy(preference = preference, decision = RouteDecision.decide(preference, plan.candidates))

    /**
     * Prices [railId] again with new [options] (a fee tier, coins, a mint)
     * and decides again; the other candidates keep their quotes.
     */
    suspend fun requote(plan: RoutePlan, railId: PaymentRailID, options: RailQuoteOptions): RoutePlan {
        val request = plan.request.copy(options = plan.request.options + (railId to options))
        val rail = rails().firstOrNull { it.id == railId } ?: return plan.copy(request = request)
        // Only the selected rail may reveal the destination.
        val requoted = if (plan.selected?.railId == railId) rail.option(request) else rail.estimateOrQuote(request)
        val candidates = plan.candidates.map { if (it.railId == railId) requoted else it }
        return plan.copy(
            request = request,
            candidates = candidates,
            decision = RouteDecision.decide(plan.preference, candidates, pinnedRailId = railId),
        )
    }

    /** Runs a plan's [RoutePlan.selectedQuote] on the rail that priced it. */
    suspend fun pay(quote: RailQuote): RailPaymentResult {
        val rail = rails().firstOrNull { it.id == quote.railId }
            ?: return RailPaymentResult.Failed(quote.railId, IllegalStateException("This payment method is no longer available."))
        return try {
            rail.pay(quote)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (error: Throwable) {
            RailPaymentResult.Failed(quote.railId, error)
        }
    }

    /** Asks the rail about a pending payment again (an unclear broadcast). */
    suspend fun recheck(pending: RailPaymentResult.Pending): RailPaymentResult {
        val rail = rails().firstOrNull { it.id == pending.railId } ?: return pending
        return try {
            rail.recheck(pending)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (error: Throwable) {
            pending
        }
    }

    /** The privacies some available rail can receive [kind] with. */
    fun receivePrivacyChoice(kind: ReceiveKind): Set<PaymentPrivacy> =
        receivePrivacyChoice(rails(), kind)

    private suspend fun PaymentRail.estimateOrQuote(request: RouteRequest): RouteOption =
        estimate(request.forRail(id))?.let { RouteOption(id, privacy, it, estimated = true) } ?: option(request)

    private suspend fun PaymentRail.option(request: RouteRequest): RouteOption {
        val result = try {
            quote(request.forRail(id))
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (error: Throwable) {
            RailQuoteResult.Failed(error.message ?: "Couldn't price this payment.")
        }
        return RouteOption(id, privacy, result)
    }

    companion object {
        /**
         * The amount step's rail (§7 "Amount step"): the first of
         * [candidates] with the preferred privacy, else the first. Its balance
         * is the line under the amount.
         */
        fun amountStepRail(candidates: List<PaymentRail>, preference: PaymentPrivacy): PaymentRail? =
            candidates.firstOrNull { it.privacy == preference } ?: candidates.firstOrNull()

        /**
         * Whether the amount step may go on (§7 "Amount step"): only when no
         * candidate can afford [amountSat] is Continue blocked. [spendable] is
         * what each candidate can spend (the ecash rail: the paying mint).
         */
        fun anyCandidateAffords(
            candidates: List<PaymentRail>,
            amountSat: Long,
            spendable: (PaymentRail) -> Long,
        ): Boolean = amountSat > 0 && candidates.any { amountSat <= spendable(it) }

        fun receivePrivacyChoice(rails: List<PaymentRail>, kind: ReceiveKind): Set<PaymentPrivacy> =
            rails.filter { it.isAvailable.value && it.canReceive(kind) }.mapTo(LinkedHashSet()) { it.privacy }

        /**
         * The privacy a receive runs with: the user's [preferred] one when it
         * is possible, otherwise the only one there is. Null when nothing can.
         */
        fun effectivePrivacy(choice: Set<PaymentPrivacy>, preferred: PaymentPrivacy): PaymentPrivacy? = when {
            preferred in choice -> preferred
            else -> choice.firstOrNull()
        }
    }
}
