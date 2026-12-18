package com.cashu.me.ui.bitchat

import com.cashu.me.Core.AmountFormatter
import com.cashu.me.Core.CashuPaymentRequestSummary
import com.cashu.me.Core.Protocols.CurrencyAmount
import com.cashu.me.Core.Protocols.CurrencyRegistry
import com.cashu.me.bitchat.session.BitchatSendPhase
import com.cashu.me.bitchat.session.NearbyPaymentRequest
import com.cashu.me.bitchat.store.PeerTrustState

/**
 * Plain presentation rules for the Bitchat surfaces, kept free of Compose so
 * they can be unit-tested and shared by the sheet, the radar and the previews.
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
    ): String = if (unit.equals("sat", ignoreCase = true)) {
        formatter.formatWalletSats(amount, useBitcoinSymbol)
    } else {
        CurrencyAmount(amount, CurrencyRegistry.currencyForMintUnit(unit)).formatted()
    }

    /** "Nearby" for a direct link, then how many relays the mesh crossed. */
    fun proximityCaption(hops: Int): String = when {
        hops <= 0 -> "Nearby"
        hops == 1 -> "1 hop away"
        else -> "$hops hops away"
    }

    /** The first whole character of a name, as every monogram in the app is drawn. */
    fun monogram(name: String): String {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return "?"
        val end = trimmed.offsetByCodePoints(0, 1)
        return trimmed.substring(0, end).uppercase()
    }

    fun trustTag(trust: PeerTrustState): BitchatTrustTag = when (trust) {
        is PeerTrustState.Remembered -> BitchatTrustTag(BitchatTrustTone.Remembered, "Remembered")
        PeerTrustState.New -> BitchatTrustTag(BitchatTrustTone.New, "New")
        is PeerTrustState.PossibleImpersonation -> BitchatTrustTag(
            BitchatTrustTone.Caution,
            "Caution · Different key than ${trust.conflictingLabel}",
        )
    }

    /** Whether the review should ask the payer to compare safety codes and offer to remember. */
    fun needsVerification(trust: PeerTrustState): Boolean = trust !is PeerTrustState.Remembered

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

    /** Money is moving: the sheet must not be swiped or backed away. */
    fun locksDismissal(phase: BitchatSendPhase): Boolean =
        phase == BitchatSendPhase.Sending || phase == BitchatSendPhase.WaitingReceipt

    /** Only the short permission and Bluetooth faces hug their content. */
    fun usesCompactSheet(phase: BitchatSendPhase): Boolean = phase in setOf(
        BitchatSendPhase.PermissionRequired,
        BitchatSendPhase.BluetoothOff,
        BitchatSendPhase.Unavailable,
    )

    /** Phases whose BLE session may be released when the app leaves the foreground. */
    fun releasesInBackground(phase: BitchatSendPhase): Boolean = !locksDismissal(phase)

    /**
     * The radar ring a receiver sits on: 0 for a strong direct link, 1 for a
     * weaker direct link, 2 for anything relayed through the mesh.
     */
    fun ringFor(request: NearbyPaymentRequest): Int = when {
        request.hops > 0 -> 2
        (request.rssi ?: Int.MIN_VALUE) >= StrongRssiDbm -> 0
        else -> 1
    }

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
                        val deficit = minGap - wrapGap
                        val shift = deficit / 2f
                        angles[0] = angles[0] + shift
                        angles[angles.lastIndex] = angles[angles.lastIndex] - shift
                        for (i in 1 until angles.size - 1) {
                            if (angles[i] - angles[i - 1] < minGap) {
                                angles[i] = angles[i - 1] + minGap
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

    private const val StrongRssiDbm = -65
    private val MinAngularGapDegrees = floatArrayOf(70f, 42f, 30f)
}

internal enum class BitchatTrustTone { Remembered, New, Caution }

internal data class BitchatTrustTag(val tone: BitchatTrustTone, val label: String)

internal data class RadarPlacement(val requestId: String, val ring: Int, val angleDegrees: Float)
