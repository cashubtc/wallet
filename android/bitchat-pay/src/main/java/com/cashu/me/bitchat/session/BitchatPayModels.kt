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
    /** A payer that has not remembered this phone is comparing the emojis. */
    Verifying,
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
    /**
     * The four [com.cashu.me.bitchat.crypto.NearbyEmojiCode] indexes, in display
     * order, while [BitchatReceivePhase.Verifying]; kept through the
     * [matched] Connected state so the emojis can gather into the check.
     */
    val emojiCode: List<Int>? = null,
    /** The payer confirmed the emojis match (or paid while they were shown). */
    val matched: Boolean = false,
)

enum class BitchatSendPhase {
    Idle,
    Unavailable,
    PermissionRequired,
    BluetoothOff,
    Scanning,
    Handshaking,
    /** Both phones show the emojis; the payer has to confirm they match. */
    Verifying,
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
    /** Set when the receiver rejected the payment and funds were reclaimed; the UI renders its own words. */
    val rejection: PaymentReceiptReason? = null,
    /** True once wallet revocation confirmed the sent proofs were returned to this wallet. */
    val fundsReclaimed: Boolean = false,
    /** True when revocation failed because the mint confirmed the proofs were already claimed. */
    val fundsAlreadyClaimed: Boolean = false,
    /** True when revocation could not be confirmed (e.g. mint unreachable); user should check History. */
    val reclaimUnconfirmed: Boolean = false,
    val paidAmount: Long? = null,
    val paidUnit: String = "sat",
    val paidMintUrl: String? = null,
    val receiptAcknowledged: Boolean = false,
    /**
     * The four [com.cashu.me.bitchat.crypto.NearbyEmojiCode] indexes, in display
     * order, while [BitchatSendPhase.Verifying]. The receiver being checked is
     * [selectedRequest]; [confirmedOffer] stays null until the payer confirms.
     */
    val emojiCode: List<Int>? = null,
    /** Set when the emoji check ended a [BitchatSendPhase.Failure]: who said they didn't match. */
    val stoppedBy: NearbyCheckStop? = null,
)

/** Outcome of attempting to revoke/reclaim a sent token after delivery rejection or failure. */
enum class DeliveryReclaimOutcome {
    Reclaimed,
    AlreadyClaimed,
    Unconfirmed,
}

/** Who stopped the emoji check: this phone ("They don't match") or the receiver. */
enum class NearbyCheckStop { Local, Peer }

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
     * Fast local syntax check for inbound tokens.
     */
    fun isPlausibleToken(token: String): Boolean = token.trim().startsWith("cashu", ignoreCase = true)

    /**
     * Fast local validation (syntax, request terms, mint policy) executed before disarming
     * the receiver or raising the full-screen overlay. Returns `null` when valid to proceed
     * with settlement, or a [PaymentReceiptReason] to reject immediately while staying armed.
     */
    fun prevalidateToken(requestId: String, token: String): PaymentReceiptReason? =
        if (isPlausibleToken(token)) null else PaymentReceiptReason.INVALID_TOKEN

    suspend fun settleToken(
        requestId: String,
        token: String,
        onStage: (phase: BitchatReceivePhase, message: String) -> Unit,
    ): TokenSettlementResult
}
