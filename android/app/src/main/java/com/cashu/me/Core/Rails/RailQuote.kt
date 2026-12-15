package com.cashu.me.Core.Rails

/**
 * Rail-specific knobs a quote is priced with (§7): the chosen mint on the
 * ecash rail, the fee and coins on the on-chain rail. The router passes each
 * rail only its own options and never reads them.
 */
interface RailQuoteOptions

/**
 * Rail-specific facts of a quote: what that rail's review rows show and what
 * its `pay` needs (the mint's melt quote; the on-chain wallet's pinned inputs
 * and fee rate). Opaque to the router; the review picks its rows by this type.
 */
interface RailQuoteDetail

/** What a rail is asked to price (§7: destination, amountSat | sendMax). */
data class RailQuoteRequest(
    val destination: PaymentDestination,
    /** Null when the destination fixes the amount (an invoice that carries one). */
    val amountSat: Long?,
    /** Spend everything this rail holds; [amountSat] is that balance as the keypad showed it. */
    val sendMax: Boolean = false,
    val options: RailQuoteOptions? = null,
)

/** A priced payment a rail can run as is. */
data class RailQuote(
    val railId: PaymentRailID,
    val privacy: PaymentPrivacy,
    val amountSat: Long,
    val feeSat: Long,
    /** The fee is a ceiling ("Up to"), as a mint's fee reserve is, not the exact fee. */
    val feeIsUpperBound: Boolean,
    val totalSat: Long,
    val detail: RailQuoteDetail,
)

sealed interface RailQuoteResult {
    /**
     * What the rail's review shows, priced or not: an on-chain shortfall
     * still shows its fee picker and coins, a mint's refusal its mint.
     */
    val detail: RailQuoteDetail?

    data class Quoted(val quote: RailQuote) : RailQuoteResult {
        override val detail: RailQuoteDetail get() = quote.detail
    }

    /** The rail could pay this destination, but not this amount from what it holds. */
    data class Unaffordable(
        val availableSat: Long,
        val neededSat: Long,
        override val detail: RailQuoteDetail? = null,
    ) : RailQuoteResult

    /** The rail couldn't price it (the mint refused, the server is down…). */
    data class Failed(
        val message: String,
        override val detail: RailQuoteDetail? = null,
    ) : RailQuoteResult
}

/** Rail-specific proof of a payment (the mint's melt result; the broadcast transaction). */
interface RailPaymentDetail

sealed interface RailPaymentResult {
    val railId: PaymentRailID

    data class Settled(
        override val railId: PaymentRailID,
        val amountSat: Long,
        val feeSat: Long,
        val detail: RailPaymentDetail,
    ) : RailPaymentResult

    /**
     * Not settled yet, and never a failure: [PendingKind.Processing] is a
     * mint settling an accepted melt in the background, [PendingKind.PossiblySent]
     * a broadcast with no definite answer. Never pay it again; ask the rail
     * to [PaymentRail.recheck] it.
     */
    data class Pending(
        override val railId: PaymentRailID,
        val kind: PendingKind,
        val amountSat: Long,
        val feeSat: Long,
        /** What the rail rechecks by (the transaction id). */
        val reference: String? = null,
        val explorerUrl: String? = null,
        val detail: RailPaymentDetail? = null,
    ) : RailPaymentResult

    data class Failed(
        override val railId: PaymentRailID,
        val error: Throwable,
        /** The quote is stale or its fee/coins changed: Retry must fetch a fresh quote. */
        val requiresFreshQuote: Boolean = false,
    ) : RailPaymentResult
}

enum class PendingKind { Processing, PossiblySent }

/** One candidate rail and how it priced the payment. */
data class RouteOption(
    val railId: PaymentRailID,
    val privacy: PaymentPrivacy,
    val result: RailQuoteResult,
    /**
     * Evaluated locally ([PaymentRail.estimate]): the rail wasn't asked, so
     * the destination stayed private. Never paid as is; the router fetches the
     * real quote once this option is selected.
     */
    val estimated: Boolean = false,
) {
    val quote: RailQuote? get() = (result as? RailQuoteResult.Quoted)?.quote
    val canPay: Boolean get() = quote != null
}

/** The route row's source list on Review (§7 steps 3–5; vectors: `expected.switch`). */
enum class PrivacySwitchState {
    /** Fewer than two privacies can pay: no dead control. */
    Hidden,
    Enabled,

    /** Shown, not hidden: the selected rail pays and the other privacy can't, said in the row. */
    Disabled,
}

/** The routing note under Review (§7, `payment-routing-vectors.json` → `expected.note`). */
enum class RouteNote {
    None,

    /** Private preferred and no private rail can pay; privacy is never lowered automatically. */
    KeepPrivateCannotPay,

    /** Standard preferred but can't pay; a private rail can, so it pays. */
    FellBackToPrivate,

    /** The switch is disabled because the other privacy can't pay. */
    OtherSideCannotPay,

    /** Candidates exist, none can pay. */
    NothingCanPay,
}

/** The pure part of a plan: which candidate is selected and what the review says. */
data class RouteDecision(
    val selected: RouteOption?,
    val payable: Boolean,
    val privacySwitch: PrivacySwitchState,
    val note: RouteNote,
    /**
     * The best option of the privacy the selected one isn't, when the switch
     * is shown: its failure is the disabled switch's reason and the note's
     * "N available".
     */
    val otherSide: RouteOption?,
) {
    companion object {
        /**
         * §7 "Plan" steps 3–5 over the candidates' quote results, in
         * registration order. Candidates are ordered by [preference] first,
         * then by total cost (an unpriced candidate after every priced one,
         * registration order breaking ties); the first affordable one of the
         * preferred privacy wins. Privacy is never lowered automatically;
         * moving to a more private rail is.
         */
        fun decide(
            preference: PaymentPrivacy,
            candidates: List<RouteOption>,
            pinnedRailId: PaymentRailID? = null,
        ): RouteDecision {
            if (candidates.isEmpty()) {
                return RouteDecision(null, payable = false, PrivacySwitchState.Hidden, RouteNote.None, null)
            }
            val ordered = candidates.withIndex()
                .sortedWith(
                    compareBy<IndexedValue<RouteOption>>(
                        { it.value.privacy != preference },
                        { it.value.quote?.totalSat ?: Long.MAX_VALUE },
                        { it.index },
                    ),
                )
                .map { it.value }
            val preferred = ordered.filter { it.privacy == preference }
            val anyCanPay = ordered.any { it.canPay }
            val morePrivate = ordered.firstOrNull { it.privacy == PaymentPrivacy.Private && it.canPay }
            val privacies = candidates.mapTo(HashSet()) { it.privacy }
            val pinned = pinnedRailId?.let { id -> candidates.firstOrNull { it.railId == id } }
            val (selected, note) = when {
                // One privacy only (one rail, or none of the preferred
                // privacy): there is no choice, so the payment goes the only
                // way there is, the cheapest that can pay.
                privacies.size < 2 -> (pinned ?: ordered.firstOrNull { it.canPay } ?: ordered.first()).let {
                    it to if (it.canPay) RouteNote.None else RouteNote.NothingCanPay
                }
                // Re-quoting a rail's own review options (speed, coins, mint)
                // keeps selection on that rail so the user can adjust or undo
                // their choice instead of silently jumping to an unquoted rail.
                pinned != null -> pinned to when {
                    pinned.canPay -> RouteNote.None
                    !anyCanPay -> RouteNote.NothingCanPay
                    pinned.privacy == PaymentPrivacy.Private -> RouteNote.KeepPrivateCannotPay
                    else -> RouteNote.None
                }
                preferred.any { it.canPay } -> preferred.first { it.canPay } to RouteNote.None
                preference == PaymentPrivacy.Standard && morePrivate != null -> morePrivate to RouteNote.FellBackToPrivate
                else -> preferred.first() to when {
                    anyCanPay -> RouteNote.KeepPrivateCannotPay
                    else -> RouteNote.NothingCanPay
                }
            }
            val otherSide = ordered.filter { it.privacy != selected.privacy }
                .let { others -> others.firstOrNull { it.canPay } ?: others.firstOrNull() }
            val switch = when {
                privacies.size < 2 -> PrivacySwitchState.Hidden
                selected.canPay && otherSide?.canPay != true -> PrivacySwitchState.Disabled
                else -> PrivacySwitchState.Enabled
            }
            return RouteDecision(
                selected = selected,
                payable = selected.canPay,
                privacySwitch = switch,
                note = if (note == RouteNote.None && switch == PrivacySwitchState.Disabled) {
                    RouteNote.OtherSideCannotPay
                } else {
                    note
                },
                otherSide = otherSide.takeIf { switch != PrivacySwitchState.Hidden },
            )
        }
    }
}

/**
 * The router's answer for one payment (§7): every candidate's quote, the one
 * Review shows, and the source list's state. Send runs [selectedQuote] with
 * [PaymentRouter.pay].
 */
data class RoutePlan(
    val request: RouteRequest,
    val preference: PaymentPrivacy,
    val candidates: List<RouteOption>,
    val decision: RouteDecision,
) {
    val selected: RouteOption? get() = decision.selected

    /** Send is enabled: the selected rail can pay, with a real quote. */
    val payable: Boolean get() = decision.payable && selected?.estimated != true

    /** The selected rail was only evaluated locally: its real quote is still to be fetched. */
    val needsQuote: Boolean get() = selected?.estimated == true
    val privacySwitch: PrivacySwitchState get() = decision.privacySwitch
    val note: RouteNote get() = decision.note

    /** What Send pays; null while Send is disabled. */
    val selectedQuote: RailQuote? get() = selected?.quote?.takeIf { payable }

    /** Whether Spending (ecash at a mint) is the selected source. */
    val isPrivate: Boolean get() = selected?.privacy == PaymentPrivacy.Private

    /** The preference the switch flips to. */
    val flippedPreference: PaymentPrivacy
        get() = if (isPrivate) PaymentPrivacy.Standard else PaymentPrivacy.Private
}

/** What a plan prices, shared by its candidates. */
data class RouteRequest(
    val destination: PaymentDestination,
    /** Null when the destination fixes the amount. */
    val amountSat: Long?,
    /** The rail whose whole balance "Max" asked for; the others quote [amountSat]. */
    val sendMaxRail: PaymentRailID? = null,
    val options: Map<PaymentRailID, RailQuoteOptions> = emptyMap(),
) {
    fun forRail(railId: PaymentRailID) = RailQuoteRequest(
        destination = destination,
        amountSat = amountSat,
        sendMax = sendMaxRail == railId,
        options = options[railId],
    )
}
