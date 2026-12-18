package com.cashu.me.ui.bitchat

import com.cashu.me.Core.AmountFormatter
import com.cashu.me.Core.CashuPaymentRequestSummary
import com.cashu.me.Core.Protocols.CurrencyAmount
import com.cashu.me.Core.Protocols.CurrencyRegistry
import com.cashu.me.bitchat.session.BitchatSendPhase
import com.cashu.me.bitchat.session.BitchatSendState
import com.cashu.me.bitchat.session.NearbyPaymentRequest
import com.cashu.me.bitchat.store.PeerTrustState

/** The Nearby sheet's faces, in the order a payment moves through them. */
internal enum class BitchatFace { Setup, Nearby, Pay, Status }

/** How a receiver's trust is drawn: a check, nothing, or the caution glyph. */
internal enum class BitchatTrustMark { Remembered, New, Caution }

/** Why a connected receiver can't be paid from this wallet, shown in place of the amount. */
internal enum class NearbyPayBlock { UnsupportedUnit, NoAcceptedMint }

/**
 * Plain presentation rules for Nearby, kept free of Compose so they can be
 * unit-tested and shared by the sheet, the radar, the receiver's pill and
 * the previews.
 */
internal object BitchatPresentation {

    /** The requested amount in the request's own unit, or null when the payer chooses. */
    fun amountLabel(
        request: NearbyPaymentRequest,
        formatter: AmountFormatter,
        useBitcoinSymbol: Boolean,
    ): String? {
        val amount = request.amount?.takeIf { it > 0L } ?: return null
        return formatAmount(amount, request.unit, formatter, useBitcoinSymbol)
    }

    fun formatAmount(
        amount: Long,
        unit: String,
        formatter: AmountFormatter,
        useBitcoinSymbol: Boolean,
    ): String = if (isSat(unit)) {
        formatter.formatWalletSats(amount, useBitcoinSymbol)
    } else {
        CurrencyAmount(amount, CurrencyRegistry.currencyForMintUnit(unit)).formatted()
    }

    fun isSat(unit: String): Boolean = unit.equals("sat", ignoreCase = true)

    /** Which face a send state shows. Submitting holds the status face until the session catches up. */
    fun face(phase: BitchatSendPhase, submitting: Boolean = false): BitchatFace = when (phase) {
        BitchatSendPhase.PermissionRequired,
        BitchatSendPhase.BluetoothOff,
        BitchatSendPhase.Unavailable -> BitchatFace.Setup
        BitchatSendPhase.Idle,
        BitchatSendPhase.Scanning,
        // Connecting is a spinner on the tapped row, not a face of its own.
        BitchatSendPhase.Handshaking -> BitchatFace.Nearby
        BitchatSendPhase.ReadyToConfirm -> if (submitting) BitchatFace.Status else BitchatFace.Pay
        BitchatSendPhase.Sending,
        BitchatSendPhase.WaitingReceipt,
        BitchatSendPhase.Success,
        BitchatSendPhase.Failure -> BitchatFace.Status
    }

    fun trustMark(trust: PeerTrustState): BitchatTrustMark = when (trust) {
        is PeerTrustState.Remembered -> BitchatTrustMark.Remembered
        PeerTrustState.New -> BitchatTrustMark.New
        is PeerTrustState.PossibleImpersonation -> BitchatTrustMark.Caution
    }

    /** The saved receiver this phone borrows a name from, when it does. */
    fun impersonatedName(trust: PeerTrustState): String? =
        (trust as? PeerTrustState.PossibleImpersonation)?.conflictingLabel

    /** What TalkBack adds after a receiver's name; a new receiver adds nothing. */
    fun trustWords(trust: PeerTrustState): String? = when (trust) {
        is PeerTrustState.Remembered -> BitchatCopy.Remembered
        PeerTrustState.New -> null
        is PeerTrustState.PossibleImpersonation ->
            "${BitchatCopy.Caution}. ${BitchatCopy.notTheSaved(trust.conflictingLabel)}"
    }

    /**
     * The safety code is shown only while the key is unverified: a new
     * receiver, or one that borrows a saved receiver's name. A remembered key
     * was already compared once.
     */
    fun showsSafetyCode(trust: PeerTrustState): Boolean = trust !is PeerTrustState.Remembered

    /** "Remember {name}" is offered for any key not saved yet. */
    fun offersRemember(trust: PeerTrustState): Boolean = trust !is PeerTrustState.Remembered

    /** Remembering defaults on for a new receiver and off for a suspected impersonator. */
    fun rememberByDefault(trust: PeerTrustState): Boolean = trust == PeerTrustState.New

    /** The offer as Send's mint selection understands a Cashu Request. */
    fun summaryOf(offer: NearbyPaymentRequest): CashuPaymentRequestSummary = CashuPaymentRequestSummary(
        encoded = offer.encodedRequest,
        amount = offer.amount?.takeIf { it > 0L },
        unit = offer.unit,
        description = offer.description,
        mints = offer.mints,
    )

    /** A receiver this wallet can't pay at all, before any amount is chosen. */
    fun payBlock(offer: NearbyPaymentRequest, compatibleMintCount: Int): NearbyPayBlock? = when {
        !isSat(offer.unit) -> NearbyPayBlock.UnsupportedUnit
        compatibleMintCount == 0 -> NearbyPayBlock.NoAcceptedMint
        else -> null
    }

    /** Money is moving: the sheet must not be swiped or backed away. */
    fun locksDismissal(phase: BitchatSendPhase): Boolean =
        phase == BitchatSendPhase.Sending || phase == BitchatSendPhase.WaitingReceipt

    /** Only the short permission and Bluetooth faces hug their content. */
    fun usesCompactSheet(phase: BitchatSendPhase): Boolean = face(phase) == BitchatFace.Setup

    /** Phases whose BLE session may be released when the app leaves the foreground. */
    fun releasesInBackground(phase: BitchatSendPhase): Boolean = !locksDismissal(phase)

    /** A failure before any offer was confirmed spent nothing: it is a caution, not a red X. */
    fun failedBeforeOffer(state: BitchatSendState): Boolean =
        state.phase == BitchatSendPhase.Failure && state.confirmedOffer == null

    /** The status title: Send's words for each stage. */
    fun statusTitle(state: BitchatSendState): String = when (state.phase) {
        BitchatSendPhase.Success -> BitchatCopy.PaymentSent
        BitchatSendPhase.Failure ->
            if (failedBeforeOffer(state)) BitchatCopy.CouldNotConnect else BitchatCopy.PaymentFailed
        else -> BitchatCopy.Processing
    }

    /** One line under the title, only when it says something the glyph can't. */
    fun statusDetail(state: BitchatSendState): String? = when (state.phase) {
        BitchatSendPhase.Success -> if (state.receiptAcknowledged) null else BitchatCopy.NotConfirmed
        BitchatSendPhase.Failure ->
            state.rejection?.let(BitchatCopy::rejection) ?: state.error ?: BitchatCopy.PaymentFailedFallback
        else -> null
    }

    /** Delivered without a receipt: the ecash left, but nobody confirmed the claim yet. */
    fun settlementPending(state: BitchatSendState): Boolean =
        state.phase == BitchatSendPhase.Success && !state.receiptAcknowledged

    /**
     * The radar ring a receiver sits on, from signal strength alone: 0 for a
     * strong link, 1 for anything weaker or unknown. Hop count is a mesh
     * detail and plays no part.
     */
    fun ringFor(request: NearbyPaymentRequest): Int =
        if ((request.rssi ?: Int.MIN_VALUE) >= StrongRssiDbm) 0 else 1

    /**
     * Places every receiver on its ring at an angle derived from its peer, so a
     * node never jumps when the list refreshes. Nodes that would overlap on the
     * same ring are spread apart deterministically (ordered by key), keeping the
     * whole layout a pure function of the set of receivers.
     */
    fun radarPlacements(requests: List<NearbyPaymentRequest>): List<RadarPlacement> =
        requests
            .groupBy(::ringFor)
            .flatMap { (ring, onRing) ->
                val minGap = minOf(MinAngularGapDegrees[ring], 360f / onRing.size)
                val sorted = onRing
                    .map { it to baseAngleDegrees(it.peerId, it.requestId) }
                    .sortedWith(compareBy<Pair<NearbyPaymentRequest, Float>> { it.second }.thenBy { it.first.requestId })
                val angles = FloatArray(sorted.size) { sorted[it].second }
                // Forward pass enforces spacing between consecutive angles.
                for (i in 1 until angles.size) {
                    if (angles[i] - angles[i - 1] < minGap) {
                        angles[i] = angles[i - 1] + minGap
                    }
                }
                // Wrap-around pass ensures the last node doesn't collide with the first across 360°/0°.
                if (angles.size > 1) {
                    val wrapGap = (angles[0] + 360f) - angles[angles.lastIndex]
                    if (wrapGap < minGap) {
                        val shift = (minGap - wrapGap) / 2f
                        angles[0] = angles[0] + shift
                        angles[angles.lastIndex] = angles[angles.lastIndex] - shift
                        for (i in 1 until angles.size - 1) {
                            if (angles[i] - angles[i - 1] < minGap) {
                                angles[i] = angles[i - 1] + minGap
                            }
                        }
                        for (i in angles.size - 2 downTo 1) {
                            if (angles[i + 1] - angles[i] < minGap) {
                                angles[i] = angles[i + 1] - minGap
                            }
                        }
                    }
                }
                sorted.mapIndexed { idx, (request, _) ->
                    val normalized = ((angles[idx] % 360f) + 360f) % 360f
                    RadarPlacement(request.requestId, ring, normalized)
                }
            }

    /** A stable angle from the peer (and request, for two requests from one peer). */
    internal fun baseAngleDegrees(peerId: String, requestId: String): Float {
        // FNV-1a over the peer id: identical on every run and every device.
        var hash = 0x811C9DC5.toInt()
        for (ch in peerId) {
            hash = hash xor ch.code
            hash *= 0x01000193
        }
        val peerAngle = (hash.toLong() and 0xFFFFFFFFL) % 360L
        // A second request from the same peer sits a little further round.
        val requestNudge = (requestId.hashCode().toLong() and 0xFFL) % 24L
        return ((peerAngle + requestNudge) % 360L).toFloat()
    }

    /** At or above this a receiver sits on the inner ring. */
    const val StrongRssiDbm = -65

    /** Number of rings the radar draws. */
    const val RingCount = 2

    private val MinAngularGapDegrees = floatArrayOf(70f, 42f)
}

internal data class RadarPlacement(val requestId: String, val ring: Int, val angleDegrees: Float)
