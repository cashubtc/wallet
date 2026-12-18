package com.cashu.me.bitchat.session

import com.cashu.me.bitchat.protocol.PaymentReceiptReason
import com.cashu.me.bitchat.store.PeerTrustState

/**
 * Verified Cashu payment request currently visible in the nearby bitchat mesh.
 */
data class NearbyPaymentRequest(
    val requestId: String,
    val encodedRequest: String,
    val peerId: String,
    val noisePublicKeyHex: String,
    val signingPublicKeyHex: String,
    val advertisedNickname: String,
    val safetyCode: String,
    val shortFingerprint: String,
    val amount: Long?,
    val unit: String,
    val mints: List<String>,
    val description: String?,
    val trustState: PeerTrustState,
    val rssi: Int?,
    val hops: Int,
    val lastSeenMs: Long,
) {
    val displayName: String
        get() = when (val t = trustState) {
            is PeerTrustState.Remembered -> t.peer.savedLabel
            else -> advertisedNickname
        }

    val isAmountless: Boolean get() = amount == null || amount <= 0L
}

enum class BitchatReceivePhase {
    Inactive,
    Unavailable,
    PermissionRequired,
    BluetoothOff,
    Broadcasting,
    Connected,
    Receiving,
    Validating,
    Redeeming,
    Converting,
    Success,
    Failure,
}

data class BitchatReceiveState(
    val phase: BitchatReceivePhase = BitchatReceivePhase.Inactive,
    val message: String? = null,
    val localNickname: String = "",
    val safetyCode: String = "",
    val shortFingerprint: String = "",
    val connectedPeers: Int = 0,
    val amountReceived: Long? = null,
    val unit: String = "sat",
    val sourceMint: String? = null,
    val settlementMint: String? = null,
    val transactionId: String? = null,
    val senderPeerId: String? = null,
    val senderNoisePublicKeyHex: String? = null,
    /**
     * The name the connected sender's phone announced itself with, once its
     * signed announcement for the same key has arrived; null until then.
     */
    val senderNickname: String? = null,
)

enum class BitchatSendPhase {
    Idle,
    Unavailable,
    PermissionRequired,
    BluetoothOff,
    Scanning,
    Handshaking,
    ReadyToConfirm,
    Sending,
    WaitingReceipt,
    Success,
    Failure,
}

data class BitchatSendState(
    val phase: BitchatSendPhase = BitchatSendPhase.Idle,
    val localNickname: String = "",
    val nearbyRequests: List<NearbyPaymentRequest> = emptyList(),
    val selectedRequest: NearbyPaymentRequest? = null,
    val confirmedOffer: NearbyPaymentRequest? = null,
    val message: String? = null,
    val error: String? = null,
    /** Set when the receiver rejected the payment; the UI renders its own words for it. */
    val rejection: PaymentReceiptReason? = null,
    val paidAmount: Long? = null,
    val paidUnit: String = "sat",
    val paidMintUrl: String? = null,
    val receiptAcknowledged: Boolean = false,
)

/**
 * Settlement outcome returned by the wallet integration layer when a receiver
 * redeems or converts an inbound Cashu token.
 */
sealed interface TokenSettlementResult {
    data class Accepted(
        val amountReceived: Long,
        val unit: String,
        val sourceMint: String?,
        val settlementMint: String?,
        val transactionId: String?,
    ) : TokenSettlementResult

    /**
     * [message] is shown on this device only; [reason] is all the sender learns.
     */
    data class Rejected(
        val message: String,
        val reason: PaymentReceiptReason = PaymentReceiptReason.UNSPECIFIED,
    ) : TokenSettlementResult
}

/**
 * Callback interface bridging `:bitchat-pay` receive sessions to wallet redemption logic.
 */
interface BitchatTokenSettlementHandler {
    /**
     * Fast pre-check before disarming the receiver or raising the full-screen overlay.
     * Prevents unauthenticated peers from DoS'ing a broadcasting receiver with junk text.
     */
    fun isPlausibleToken(token: String): Boolean = token.trim().startsWith("cashu", ignoreCase = true)

    suspend fun settleToken(
        requestId: String,
        token: String,
        onStage: (phase: BitchatReceivePhase, message: String) -> Unit,
    ): TokenSettlementResult
}
