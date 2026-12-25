package com.cashu.me.wallet

import com.cashu.me.diagnostics.AppLogger
import com.cashu.me.requests.CashuRequestStore
import com.cashu.me.Core.NfcReceive.isLocalTestMintUrl
import com.cashu.me.Core.NfcReceive.normalizeNfcMint
import com.cashu.me.Core.NfcReceive.validateForeignMintUrl
import com.cashu.me.settings.P2PKKeyStore
import com.cashu.me.cdk.EcashGateway
import com.cashu.me.cdk.ForeignNfcSettlement
import com.cashu.me.cdk.NfcReceiveReceipt
import com.cashu.me.Core.Services.ContactlessSendCallbacks
import com.cashu.me.settings.normalizeP2PKPublicKeyForSend
import com.cashu.me.storage.WalletStore
import com.cashu.me.model.PendingReceiveToken
import com.cashu.me.model.ReceiveTokenPreview
import com.cashu.me.model.SagaTransactionId
import com.cashu.me.model.SendTokenResult
import com.cashu.me.model.TokenInfo
import com.cashu.me.model.WalletTransaction
import com.cashu.me.requests.TokenParser
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/** Sending and receiving ecash tokens, and following up the ones whose outcome is still open. */
internal class EcashTokenCoordinator(
    private val lane: WalletStateLane,
    private val ledger: LedgerProjection,
    private val operations: WalletOperations,
    private val walletStore: WalletStore,
    private val cashuRequestStore: CashuRequestStore,
    private val p2pkKeyStore: P2PKKeyStore,
    private val receivedPayments: ReceivedPayments,
    private val gateway: EcashGateway,
    private val mints: MintRegistry,
) {
    // Tokens being redeemed right now. A redemption outlives the screen that
    // asked for it, so the same token can be asked for again meanwhile.
    private val redemptionsInFlight = ConcurrentHashMap<String, CompletableDeferred<TokenRedemption>>()

    // MARK: - Sending

    suspend fun sendTokens(amount: Long, memo: String?, p2pkPubkey: String?, mintUrl: String?, unit: String = "sat"): SendTokenResult {
        val selectedMint = mintUrl ?: lane.current.activeMint?.url ?: throw IllegalStateException("No active mint.")
        val normalizedP2PKPubkey = normalizeP2PKPublicKeyForSend(p2pkPubkey)
        return operations.outgoingPayment {
            try {
                val result = gateway.sendEcashToken(
                    amount,
                    memo,
                    normalizedP2PKPubkey,
                    selectedMint,
                    unit,
                    // Full signing set so proofs already locked to our keys can be
                    // swapped into the outgoing token (iOS TokenService parity).
                    p2pkKeyStore.allP2PKSigningKeyHexes(),
                )
                // Keep the token string under its (stable, saga-derived) CDK
                // transaction id so History can re-display it and claim checks can
                // resolve the send operation. Lifecycle state lives in CDK itself.
                try {
                    result.transactionId?.let { transactionId -> saveSentToken(transactionId, result.token) }
                    walletStore.awaitSaved()
                    normalizedP2PKPubkey?.let { p2pkKeyStore.markP2PKKeysUsed(listOf(it)) }
                } catch (error: Exception) {
                    if (error is CancellationException) throw error
                    AppLogger.wallet.error("Unable to cache confirmed send", error)
                }
                result
            } finally {
                // A failed send can leave ecash reserved, and the screen that
                // would have checked on it may be gone.
                refreshAfterConfirmedSend({ ledger.refreshBalance() }, { ledger.loadTransactions(includeRemoteObservations = false) })
            }
        }
    }

    /**
     * The one payment that stays with its caller. Leaving the screen or locking
     * the phone is how the user stops a tap, and the gateway then takes the
     * token back; the callbacks also need the caller's reader or connection.
     * So the refresh is shielded here instead, and the gate keeps the wallet
     * from being replaced underneath it as it does for an owned operation.
     */
    suspend fun sendContactlessToken(amount: Long, mintUrl: String,
        callbacks: ContactlessSendCallbacks): SendTokenResult = operations.loggingFailures {
        operations.gate.enter()
        try {
            gateway.sendContactlessToken(amount, mintUrl, p2pkKeyStore.allP2PKSigningKeyHexes(), callbacks)
                .also { result ->
                    try {
                        result.transactionId?.let { id -> saveSentToken(id, result.token) }
                        walletStore.awaitSaved()
                    } catch (error: Exception) {
                        if (error is CancellationException) throw error
                        AppLogger.wallet.error("Unable to cache confirmed send", error)
                    }
                }
        } finally {
            try {
                withContext(NonCancellable) {
                    refreshAfterConfirmedSend({ ledger.refreshBalance() }, { ledger.loadTransactions(includeRemoteObservations = false) })
                    operations.settleStorage()
                }
            } finally {
                operations.gate.leave()
            }
        }
    }

    private fun saveSentToken(transactionId: String, token: String) = lane.change {
        walletStore.saveSavedTokens(walletStore.loadSavedTokens() + (transactionId to token))
    }

    suspend fun checkPendingTokenStatus(transaction: WalletTransaction): Boolean =
        operations.walletOperation {
            val claimed = checkPendingSendClaimInternal(transaction)
            if (claimed) {
                ledger.ledgerChanged()
            }
            claimed
        }

    private suspend fun checkPendingSendClaimInternal(transaction: WalletTransaction): Boolean {
        val mintUrl = transaction.mintUrl ?: return false
        val sagaId = transaction.sagaId
        if (sagaId != null) {
            return gateway.checkPendingSendClaimed(mintUrl, sagaId, transaction.unit)
        }
        // App-synthesized rows carry no operation; fall back to a direct
        // proof-state probe against the mint.
        val token = transaction.token ?: return false
        return gateway.checkTokenSpendable(token, mintUrl)
    }

    /** Manual claim check for a just-created send, where the caller only holds
     * the token string (Send flow success screen). iOS parity. */
    suspend fun checkSentTokenClaim(token: String, mintUrl: String, unit: String = "sat"): Boolean =
        operations.walletOperation {
            val txId = walletStore.loadSavedTokens().entries.firstOrNull { it.value == token }?.key
            val operationId = txId?.let(SagaTransactionId::operationId)
            if (operationId != null) {
                return@walletOperation runCatching {
                    gateway.checkPendingSendClaimed(mintUrl, operationId, unit)
                }.getOrDefault(false)
            }
            // The token predates transaction-id-keyed storage (or came from
            // elsewhere): probe the proofs directly.
            gateway.checkTokenSpendable(token, mintUrl)
        }

    /**
     * Checks pending sent tokens across tracked mints.
     */
    suspend fun checkAllPendingTokens(): Int = operations.walletOperation {
        if (!lane.current.isRuntimeReady) return@walletOperation 0

        var claimedCount = 0
        var foundPending = false
        transactionUnitsByMint(lane.current.mints).forEach { (mintUrl, units) ->
            units.forEach { unit ->
                if (operations.gate.isClosed) return@forEach
                val operationIds = try {
                    gateway.listPendingSendOperationIds(mintUrl, unit)
                } catch (cancellation: CancellationException) {
                    throw cancellation
                } catch (error: Throwable) {
                    AppLogger.wallet.error("Pending send maintenance failed for $mintUrl ($unit)", error)
                    emptyList()
                }
                for (operationId in operationIds) {
                    if (operations.gate.isClosed) break
                    foundPending = true
                    val claimed = try {
                        gateway.checkPendingSendClaimed(mintUrl, operationId, unit)
                    } catch (cancellation: CancellationException) {
                        throw cancellation
                    } catch (error: Throwable) {
                        AppLogger.wallet.error("Pending send status check failed for $mintUrl ($unit)", error)
                        false
                    }
                    if (claimed) claimedCount += 1
                }
            }
        }
        // No local rows to merge anymore: only a claim changes history.
        if (claimedCount > 0) {
            ledger.ledgerChanged()
        } else if (foundPending) {
            ledger.loadTransactions(includeRemoteObservations = false)
        }
        claimedCount
    }

    suspend fun checkSendRecovery(context: PendingSendRecovery): PendingSendRecovery = operations.walletOperation {
        val result = gateway.checkSendRecovery(context)
        ledger.ledgerChanged()
        result
    }

    /**
     * Reclaim an unclaimed sent token: CDK swaps the proofs back and marks the
     * transaction failed/revoked, so no local bookkeeping remains.
     */
    suspend fun reclaimPendingSend(operationId: String, mintUrl: String, unit: String): Long = operations.walletOperation {
        val amount = gateway.revokePendingSend(mintUrl, operationId, unit)
        ledger.ledgerChanged()
        amount
    }

    // MARK: - Receiving

    suspend fun previewReceiveToken(tokenString: String): ReceiveTokenPreview =
        gateway.previewReceiveToken(tokenString)

    suspend fun receiveTokens(tokenString: String): Long =
        operations.walletOperation { redeem(tokenString, ReceiveConfirmationOwner.InFlow).amount }

    private suspend fun redeem(
        tokenString: String,
        confirmationOwner: ReceiveConfirmationOwner?,
    ): TokenRedemption =
        redeemOnce(tokenString) {
            val tokenInfo = TokenInfo.parse(tokenString)
            val unit = tokenInfo?.unit ?: "sat"
            val p2pkPubkeys = TokenParser.p2pkPubkeys(tokenString)
            val signingKeys = p2pkKeyStore.p2pkSigningKeysFor(p2pkPubkeys)
            // This receive has passed approval. Its receipt may reconnect a
            // removed mint, including when the swap response is lost.
            tokenInfo?.mint?.let { walletStore.setMintRemoved(it, removed = false) }
            walletStore.awaitSaved()
            val received = try {
                gateway.receiveEcashToken(tokenString, signingKeys)
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                // The mint may have accepted the swap before the response was
                // lost. Resume CDK's saga; never submit the original token again.
                reconcileReceivedAccounts()
                throw error
            }
            received.also {
                p2pkKeyStore.markP2PKKeysUsed(p2pkPubkeys)
                // iOS parity (WalletManager+Tokens.receiveTokens): track the
                // token's mint only after a successful receive, so an
                // unredeemed token never adds the mint. Without this,
                // refreshBalance/loadTransactions skip the unknown mint and
                // the claimed funds stay invisible.
                trackMintForReceivedToken(
                    tokenString = tokenString,
                    onTrackingFailed = {
                        AppLogger.wallet.error("Failed to track mint for received token", it)
                    },
                    ensureMintTracked = {
                        mints.trackReceivedMintLocally(it, unit)
                        walletStore.awaitSaved()
                        mints.ensureMintTracked(it)
                    },
                )
                ledger.ledgerChanged()
                confirmationOwner?.let { receivedPayments.publishReceivedPayment(received, unit, it) }
            }
        }

    /** What one token credited, shared by everyone who asked for it while it was being redeemed. */
    private class TokenRedemption(val amount: Long) {
        private val recordedRequests = ConcurrentHashMap.newKeySet<String>()

        /** True for the first of them that pays [requestId], so one token is one payment on it. */
        fun recordOn(requestId: String): Boolean = recordedRequests.add(requestId)
    }

    /**
     * A token can be redeemed once. A caller that asks for one already being
     * redeemed, such as a reopened screen or a replayed request payment, gets
     * the result of that redemption instead of an "already redeemed" error.
     */
    private suspend fun redeemOnce(tokenString: String, redeem: suspend () -> Long): TokenRedemption {
        val result = CompletableDeferred<TokenRedemption>()
        redemptionsInFlight.putIfAbsent(tokenString, result)?.let { return it.await() }
        try {
            return TokenRedemption(redeem()).also(result::complete)
        } catch (error: Throwable) {
            result.completeExceptionally(error)
            throw error
        } finally {
            redemptionsInFlight.remove(tokenString)
        }
    }

    /** Receives a payment for [requestId] and records it on that request. */
    suspend fun receiveCashuRequestPayment(
        tokenString: String,
        requestId: String?,
        processedId: String? = requestId,
        confirmationOwner: ReceiveConfirmationOwner = ReceiveConfirmationOwner.InFlow,
    ): Long = operations.walletOperation {
        val normalizedProcessedId = processedId?.trim()?.takeIf { it.isNotEmpty() }
        if (normalizedProcessedId != null && normalizedProcessedId in walletStore.loadProcessedCashuRequests()) {
            return@walletOperation 0
        }
        val redemption = redeem(tokenString, confirmationOwner)
        normalizedProcessedId?.let(::markCashuRequestProcessed)
        // Part of the receive: once the payment counts as processed, nothing
        // would come back to attach it.
        if (redemption.amount > 0 && !requestId.isNullOrBlank() && redemption.recordOn(requestId)) {
            cashuRequestStore.attachPayment(
                requestId = requestId,
                transactionId = processedId ?: requestId,
                amount = redemption.amount,
                mintUrl = TokenInfo.parse(tokenString)?.mint,
            )
        }
        redemption.amount
    }

    suspend fun receiveNfcCashuRequestPayment(
        tokenString: String,
        processedId: String,
    ): NfcReceiveReceipt = operations.walletOperation {
        val tokenInfo = TokenInfo.parse(tokenString)
        val unit = tokenInfo?.unit ?: "sat"
        require(processedId !in walletStore.loadProcessedCashuRequests()) { "This payment was already received." }
        val p2pkPubkeys = TokenParser.p2pkPubkeys(tokenString)
        val signingKeys = p2pkKeyStore.p2pkSigningKeysFor(p2pkPubkeys)
        tokenInfo?.mint?.let { walletStore.setMintRemoved(it, removed = false) }
        walletStore.awaitSaved()
        val receipt = gateway.receiveNfcEcashToken(tokenString, signingKeys)
        p2pkKeyStore.markP2PKKeysUsed(p2pkPubkeys)
        trackMintForReceivedToken(
            tokenString = tokenString,
            onTrackingFailed = { AppLogger.wallet.error("Failed to track mint for received NFC token", it) },
            ensureMintTracked = { mints.ensureMintTracked(it) },
        )
        markCashuRequestProcessed(processedId)
        ledger.ledgerChanged()
        receivedPayments.publishReceivedPayment(
            receipt.amountReceived,
            unit,
            ReceiveConfirmationOwner.InFlow,
        )
        receipt
    }

    suspend fun settleForeignNfcToken(
        tokenString: String,
        settlementMintUrl: String,
        processedId: String,
    ): ForeignNfcSettlement = operations.walletOperation {
        require(processedId !in walletStore.loadProcessedCashuRequests()) { "This payment was already received." }
        val source = requireNotNull(TokenInfo.parse(tokenString)) { "Invalid token." }
        validateForeignMintUrl(
            url = normalizeNfcMint(source.mint),
            allowLocalTestHost = isLocalTestMintUrl(
                normalizeNfcMint(settlementMintUrl),
            ),
        )
        // Persist discovery before CDK may consume proofs. Source change and
        // compensated funds must remain visible and participate in startup recovery.
        mints.ensureMintTracked(source.mint)
        mints.ensureMintTracked(settlementMintUrl)
        val settlement = try {
            gateway.settleForeignNfcToken(tokenString, settlementMintUrl).also { markCashuRequestProcessed(processedId) }
        } finally {
            ledger.ledgerChanged()
        }
        receivedPayments.publishReceivedPayment(
            settlement.amountReceived,
            source.unit,
            ReceiveConfirmationOwner.InFlow,
        )
        settlement
    }

    private fun markCashuRequestProcessed(id: String) = lane.change {
        walletStore.saveProcessedCashuRequests((walletStore.loadProcessedCashuRequests() + id).distinct().sorted())
    }

    /** Returns once the token is on disk. If that fails, the list is as it was before. */
    suspend fun savePendingReceiveToken(token: PendingReceiveToken) {
        var replaced = emptyList<PendingReceiveToken>()
        changePendingReceiveTokens { current ->
            replaced = current.filter { it.token == token.token }
            PendingReceiveToken.upsert(current, token)
        }
        try {
            walletStore.awaitSaved()
        } catch (error: Exception) {
            changePendingReceiveTokens { current -> current.filterNot { it.token == token.token } + replaced }
            throw error
        }
    }

    fun removePendingReceiveToken(tokenId: String) =
        changePendingReceiveTokens { current -> current.filterNot { it.tokenId == tokenId } }

    private fun changePendingReceiveTokens(change: (List<PendingReceiveToken>) -> List<PendingReceiveToken>) = lane.change {
        val updated = change(walletStore.loadPendingReceiveTokens())
        walletStore.savePendingReceiveTokens(updated)
        lane.update { copy(pendingReceiveTokens = updated) }
    }

    suspend fun claimPendingReceiveToken(token: PendingReceiveToken): Long = operations.walletOperation {
        val amount = if (token.cashuRequestId != null || token.processedId != null) {
            receiveCashuRequestPayment(
                tokenString = token.token,
                requestId = token.cashuRequestId,
                processedId = token.processedId,
            )
        } else {
            receiveTokens(token.token)
        }
        removePendingReceiveToken(token.tokenId)
        amount
    }

    suspend fun reconcileReceivedAccounts() {
        val candidates = try {
            gateway.receiveRecoveryCandidates().filterNot { walletStore.isMintRemoved(it.mintUrl) }
        } catch (error: Exception) {
            if (error is CancellationException) throw error
            AppLogger.wallet.error("Unable to discover interrupted receipts", error)
            return
        }
        // Track every candidate before network recovery of any one account.
        candidates.forEach { mints.trackReceivedMintLocally(it.mintUrl, it.unit) }
        walletStore.awaitSaved()
        for (candidate in candidates) {
            if (operations.gate.isClosed) break
            if (walletStore.isMintRemoved(candidate.mintUrl)) continue
            try { gateway.recoverReceiveAccount(candidate) } catch (error: Exception) {
                if (error is CancellationException) throw error
                AppLogger.wallet.error("Receipt recovery remains pending", error)
            }
        }
        if (candidates.isNotEmpty()) {
            ledger.ledgerChanged()
        }
        // Deliberately no receive confirmation or token redemption here.
    }
}
