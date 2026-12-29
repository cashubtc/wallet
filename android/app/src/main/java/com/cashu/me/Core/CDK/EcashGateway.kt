package com.cashu.me.Core.CDK

import com.cashu.me.Models.ReceiveTokenPreview
import com.cashu.me.Models.SendTokenResult

/** Sending and receiving tokens, including contactless payments and Cashu requests. */
interface EcashGateway {
    suspend fun sendEcashToken(amount: Long, memo: String?, p2pkPubkey: String?, mintUrl: String, unit: String = "sat", p2pkSigningKeys: List<String> = emptyList()): SendTokenResult

    suspend fun sendContactlessToken(amount: Long, mintUrl: String, p2pkSigningKeys: List<String>,
        callbacks: com.cashu.me.Core.Services.ContactlessSendCallbacks): SendTokenResult =
        throw UnsupportedOperationException("Contactless payments are unavailable.")

    suspend fun receiveEcashToken(tokenString: String, p2pkSigningKeys: List<String> = emptyList()): Long
    suspend fun receiveNfcEcashToken(
        tokenString: String,
        p2pkSigningKeys: List<String> = emptyList(),
    ): NfcReceiveReceipt
    suspend fun settleForeignNfcToken(tokenString: String, settlementMintUrl: String): ForeignNfcSettlement
    suspend fun previewReceiveToken(tokenString: String): ReceiveTokenPreview

    /** Durable receive evidence only; never includes preview-only wallets. */
    suspend fun receiveRecoveryCandidates(): List<ReceiveRecoveryCandidate>

    suspend fun recoverReceiveAccount(candidate: ReceiveRecoveryCandidate): SagaRecoveryReport

    /**
     * Exact input fee for paying a Cashu Request from [mintUrl].
     *
     * The preview must use the same `includeFee = true` coin selection as
     * `payCashuPaymentRequest`, then release any prepared proofs.
     */
    suspend fun estimateCashuPaymentRequestFee(amountSats: Long, mintUrl: String): Long

    suspend fun payCashuPaymentRequest(encoded: String, customAmountSats: Long?, preferredMintURL: String?)
    suspend fun checkTokenSpendable(token: String, mintUrl: String): Boolean

    suspend fun checkSendRecovery(context: com.cashu.me.Core.PendingSendRecovery): com.cashu.me.Core.PendingSendRecovery =
        throw UnsupportedOperationException("Send recovery is unavailable.")

    /**
     * CDK 0.18 send lifecycle: operation ids of outgoing sends whose token is
     * still unclaimed (their transactions read as Pending).
     */
    suspend fun listPendingSendOperationIds(mintUrl: String, unit: String = "sat"): List<String>

    /**
     * Ask the mint whether a pending send's token was claimed; CDK flips its
     * transaction to Completed when it was. Returns the claim state.
     */
    suspend fun checkPendingSendClaimed(mintUrl: String, operationId: String, unit: String = "sat"): Boolean

    /**
     * Revoke an unclaimed send: CDK swaps the proofs back and marks the
     * transaction Failed. Returns the recovered amount in [unit] base units.
     */
    suspend fun revokePendingSend(mintUrl: String, operationId: String, unit: String = "sat"): Long

    /** Extract the encoded token a send saga persists until the token is
     * claimed; null for non-send or already-finalized operations. */
    suspend fun pendingSendTokenFromSaga(operationId: String): String?
}
