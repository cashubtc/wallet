package com.cashu.me.ui.bitchat

import com.cashu.me.Core.AmountFormatter
import com.cashu.me.Core.CashuPaymentRequestSummary
import com.cashu.me.Core.Protocols.CurrencyAmount
import com.cashu.me.Core.Protocols.CurrencyRegistry
import com.cashu.me.bitchat.crypto.NearbyEmojiCode
import com.cashu.me.bitchat.session.BitchatSendPhase
import com.cashu.me.bitchat.session.BitchatSendState
import com.cashu.me.bitchat.session.NearbyCheckStop
import com.cashu.me.bitchat.session.NearbyPaymentRequest
import com.cashu.me.bitchat.store.PeerTrustState

/** The Nearby sheet's faces, in the order a payment moves through them. */
internal enum class BitchatFace { Setup, Nearby, Verify, Pay, Status }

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
        BitchatSendPhase.Verifying -> BitchatFace.Verify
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

    /** The single-phone card's trust word under the name; the caution has its own line. */
    fun trustLabel(trust: PeerTrustState): String? = when (trust) {
        is PeerTrustState.Remembered -> BitchatCopy.Remembered
        PeerTrustState.New -> BitchatCopy.New
        is PeerTrustState.PossibleImpersonation -> null
    }

    /** One phone found gets a card and its own Pay button; several get the list. */
    fun showsSingleCard(requests: List<NearbyPaymentRequest>): Boolean = requests.size == 1

    /** The emojis for a code, in display order (clockwise from the top). */
    fun emojis(code: List<Int>): List<NearbyEmojiCode.Emoji> =
        code.mapNotNull { NearbyEmojiCode.EMOJIS.getOrNull(it) }

    /** What TalkBack hears for the emojis: their labels, in order. */
    fun emojiDescription(code: List<Int>): String = BitchatCopy.emojiLabels(emojis(code).map { it.label })

    /**
     * The orbit's turn, in degrees clockwise, from the wall clock: one turn
     * every [OrbitPeriodMs], so two phones side by side show the same positions.
     */
    fun orbitAngleDegrees(epochMillis: Long): Float =
        (Math.floorMod(epochMillis, OrbitPeriodMs) / OrbitPeriodMs.toFloat()) * 360f

    /** Where emoji [index] of four sits, in degrees clockwise from the top, once turned by [turn]. */
    fun orbitSlotDegrees(index: Int, turn: Float): Float = ((index * 90f + turn) % 360f + 360f) % 360f

    /** A slow turn: once every four minutes. */
    const val OrbitPeriodMs = 240_000L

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
        BitchatSendPhase.Failure -> when {
            state.stoppedBy != null -> BitchatCopy.Stopped
            state.fundsAlreadyClaimed -> BitchatCopy.AlreadyClaimed
            // A receiver that said why it is not taking the payment was reached.
            failedBeforeOffer(state) && state.rejection == null -> BitchatCopy.CouldNotConnect
            else -> BitchatCopy.PaymentFailed
        }
        else -> BitchatCopy.Processing
    }

    /** One line under the title, only when it says something the glyph can't. */
    fun statusDetail(state: BitchatSendState): String? = when (state.phase) {
        BitchatSendPhase.Success -> if (state.receiptAcknowledged) null else BitchatCopy.NotConfirmed
        BitchatSendPhase.Failure -> when {
            state.stoppedBy == NearbyCheckStop.Local -> BitchatCopy.NothingSent
            state.stoppedBy == NearbyCheckStop.Peer -> BitchatCopy.StoppedByReceiver
            state.fundsAlreadyClaimed -> BitchatCopy.AlreadyClaimedDetail
            state.reclaimUnconfirmed -> BitchatCopy.ReclaimUnconfirmedDetail
            else -> state.rejection?.let(BitchatCopy::rejection) ?: state.error ?: BitchatCopy.PaymentFailedFallback
        }
        else -> null
    }

    /** True when the failure should show Done instead of Try Again to avoid duplicate payment. */
    fun isTerminalFailure(state: BitchatSendState): Boolean =
        state.phase == BitchatSendPhase.Failure && (state.fundsAlreadyClaimed || state.reclaimUnconfirmed)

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
     * same ring are spread apart deterministically (ordered by key), and an
     * outer node keeps [CrossRingGapDegrees] clear of every inner node so a
     * monogram never lands on the name under another. The whole layout is a
     * pure function of the set of receivers.
     */
    fun radarPlacements(requests: List<NearbyPaymentRequest>): List<RadarPlacement> {
        val byRing = requests.groupBy(::ringFor)
        val inner = placeRing(0, byRing[0].orEmpty(), blocked = FloatArray(0))
        val outer = placeRing(1, byRing[1].orEmpty(), blocked = FloatArray(inner.size) { inner[it].angleDegrees })
        return inner + outer
    }

    private fun placeRing(ring: Int, onRing: List<NearbyPaymentRequest>, blocked: FloatArray): List<RadarPlacement> {
        if (onRing.isEmpty()) return emptyList()
        val minGap = minOf(MinAngularGapDegrees[ring], 360f / onRing.size)
        val sorted = onRing
            .map { it to baseAngleDegrees(it.peerId, it.requestId) }
            .sortedWith(compareBy<Pair<NearbyPaymentRequest, Float>> { it.second }.thenBy { it.first.requestId })
        val bases = FloatArray(sorted.size) { sorted[it].second }
        val angles = clearOf(bases, minGap, blocked) ?: spreadOnRing(bases, minGap)
        return sorted.mapIndexed { idx, (request, _) ->
            RadarPlacement(request.requestId, ring, ((angles[idx] % 360f) + 360f) % 360f)
        }
    }

    /** Spaces sorted angles at least [minGap] apart, across 360°/0° too. */
    private fun spreadOnRing(bases: FloatArray, minGap: Float): FloatArray {
        val angles = bases.copyOf()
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
        return angles
    }

    /**
     * Like [spreadOnRing], and also keeps every angle [CrossRingGapDegrees]
     * from each of [blocked] (the inner ring). Walks round once from each node
     * in turn, stepping a node to the near side of a blocked angle when that
     * spot is clear and there is room behind it, else past it, and keeps the walk that fits with the
     * least movement (the earliest start on a tie). Returns null when the ring
     * is too crowded for both rules, and the caller falls back to same-ring
     * spacing alone.
     */
    private fun clearOf(bases: FloatArray, minGap: Float, blocked: FloatArray): FloatArray? {
        if (blocked.isEmpty()) return null
        val n = bases.size
        var best: FloatArray? = null
        var bestMovement = Float.MAX_VALUE
        for (start in 0 until n) {
            val walked = FloatArray(n)
            for (step in 0 until n) {
                val base = bases[(start + step) % n] + if (start + step >= n) 360f else 0f
                val earliest = if (step == 0) Float.NEGATIVE_INFINITY else walked[step - 1] + minGap
                var angle = maxOf(base, earliest)
                repeat(blocked.size + 1) {
                    val hit = blocked.firstOrNull { angularDistance(angle, it) < CrossRingGapDegrees - Epsilon } ?: return@repeat
                    val offset = signedDelta(angle, hit)
                    val before = angle - offset - CrossRingGapDegrees
                    val beforeIsClear = before >= earliest && blocked.all { angularDistance(before, it) >= CrossRingGapDegrees - Epsilon }
                    angle = if (offset < 0f && beforeIsClear) before else angle - offset + CrossRingGapDegrees
                }
                walked[step] = angle
            }
            val fits = walked.last() - walked.first() <= 360f - minGap + Epsilon &&
                walked.all { a -> blocked.all { angularDistance(a, it) >= CrossRingGapDegrees - Epsilon } }
            if (!fits) continue
            val angles = FloatArray(n) { walked[(it - start + n) % n] }
            val movement = (0 until n).sumOf { angularDistance(angles[it], bases[it]).toDouble() }.toFloat()
            if (movement < bestMovement - Epsilon) {
                best = angles
                bestMovement = movement
            }
        }
        return best
    }

    /** [a] minus [b], wrapped into -180°..180°. */
    private fun signedDelta(a: Float, b: Float): Float = (((a - b) % 360f) + 540f) % 360f - 180f

    private fun angularDistance(a: Float, b: Float): Float = kotlin.math.abs(signedDelta(a, b))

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

    /**
     * How far round an outer node stays from an inner one. With the rings at
     * half and nine tenths of the radius this keeps an outer node's name clear
     * of an inner monogram, down to the smallest radar on a compact phone.
     */
    const val CrossRingGapDegrees = 48f

    private const val Epsilon = 0.001f

    /**
     * A phone's ping as the radar's sweep passes it, from [behindDegrees], how
     * far the sweep's edge has gone past the phone clockwise (0 the moment it
     * passes). The ping rises over the first [RadarPingRiseDegrees] (about
     * 67 ms) instead of in one frame, then settles fast at first and slowly at
     * the end over [RadarPingWindowDegrees] (about 1 s). iOS draws the same
     * ping (`NearbyPresentation.radarPing`). [strength] scales the envelope as
     * the sweep fades; outside the window, or at no strength, it is
     * [RadarPing.None] and nothing is allocated.
     */
    fun radarPing(behindDegrees: Float, strength: Float = 1f): RadarPing {
        if (behindDegrees.isNaN() || behindDegrees < 0f || behindDegrees >= RadarPingWindowDegrees) return RadarPing.None
        if (strength <= 0f) return RadarPing.None
        val rise = if (behindDegrees < RadarPingRiseDegrees) {
            val left = 1f - behindDegrees / RadarPingRiseDegrees
            1f - left * left
        } else {
            1f
        }
        val remaining = 1f - behindDegrees / RadarPingWindowDegrees
        return RadarPing(envelope = rise * remaining * remaining * strength, ring = 1f - remaining * remaining)
    }

    /** How long a ping lasts, in degrees of the sweep's turn. */
    const val RadarPingWindowDegrees = 64f

    /** How long a ping takes to rise, in degrees of the sweep's turn. */
    const val RadarPingRiseDegrees = 4f
}

internal data class RadarPlacement(val requestId: String, val ring: Int, val angleDegrees: Float)

/**
 * One phone's ping on the radar.
 *
 * @param envelope 0 to 1: how strongly the phone swells and how visible its
 *   ripple ring is
 * @param ring 0 to 1: how far the ripple ring has spread out from the monogram
 */
internal data class RadarPing(val envelope: Float, val ring: Float) {
    companion object {
        val None = RadarPing(envelope = 0f, ring = 0f)
    }
}
