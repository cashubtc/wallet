package com.cashu.me.Core.CDK

import com.cashu.me.Core.NfcReceive.settleForeignNfcTokenWithCdk
import com.cashu.me.Core.PaymentRequestDecoder
import com.cashu.me.Core.PendingSendRecovery
import com.cashu.me.Core.Services.ContactlessSendCallbacks
import com.cashu.me.Core.Services.completeContactlessSend
import com.cashu.me.Core.performRecoverablePaymentRequest
import com.cashu.me.Core.performRecoverableSend
import com.cashu.me.Core.toDomainUnit
import com.cashu.me.Models.MintUrlIdentity
import com.cashu.me.Models.ReceiveTokenPreview
import com.cashu.me.Models.SagaTransactionId
import com.cashu.me.Models.SendTokenResult
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.cashudevkit.CurrencyUnit as CdkCurrencyUnit
import org.cashudevkit.MintUrl as CdkMintUrl
import org.cashudevkit.P2pkLockedProofSendMode as CdkP2pkLockedProofSendMode
import org.cashudevkit.ReceiveOptions as CdkReceiveOptions
import org.cashudevkit.SecretKey as CdkSecretKey
import org.cashudevkit.SendKind as CdkSendKind
import org.cashudevkit.SendMemo as CdkSendMemo
import org.cashudevkit.SendOptions as CdkSendOptions
import org.cashudevkit.SpendingConditions as CdkSpendingConditions
import org.cashudevkit.SplitTarget as CdkSplitTarget
import org.cashudevkit.Token as CdkToken
import org.cashudevkit.TransactionDirection as CdkTransactionDirection
import org.cashudevkit.Wallet as CdkWallet
import org.cashudevkit.decodePaymentRequest

private val sagaJsonFormat = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }

/** Sending and receiving tokens, including contactless payments and Cashu requests. */
internal class CdkEcashDelegate(private val session: CdkWalletSession) : EcashGateway {
    override suspend fun sendEcashToken(amount: Long, memo: String?, p2pkPubkey: String?, mintUrl: String, unit: String, p2pkSigningKeys: List<String>): SendTokenResult =
        sendPreparedEcash(amount, memo, p2pkPubkey, mintUrl, unit, p2pkSigningKeys, null)

    override suspend fun sendContactlessToken(amount: Long, mintUrl: String, p2pkSigningKeys: List<String>, callbacks: ContactlessSendCallbacks): SendTokenResult =
        sendPreparedEcash(amount, null, null, mintUrl, "sat", p2pkSigningKeys, callbacks)

    private suspend fun sendPreparedEcash(amount: Long, memo: String?, p2pkPubkey: String?, mintUrl: String, unit: String, p2pkSigningKeys: List<String>, contactless: ContactlessSendCallbacks?): SendTokenResult = session.cdkCall {
        val cdkUnit = cdkUnit(unit)
        if (!unit.equals("sat", ignoreCase = true)) ensureWalletUnlocked(mintUrl, cdkUnit)
        val conditions = p2pkPubkey?.let { CdkSpendingConditions.P2pk(it, null) }
        // includeFee = false — the token carries exactly the requested amount;
        // the redeem fee is the recipient's cost and their wallet shows it
        // (see the receive preview). Crucially this lets Send Max move the
        // whole balance: all proofs go out as-is, no swap, no fee — also on
        // fee-charging mints. The fee returned below is only the sender-side
        // change-swap fee (zero for a max send). Payment requests stay
        // includeFee = true — there the requester must net the asked amount.
        // Mirrors iOS TokenService.sendTokens.
        val sendOptions = CdkSendOptions(
            memo = memo?.let { CdkSendMemo(it, true) },
            conditions = conditions,
            amountSplitTarget = CdkSplitTarget.None,
            sendKind = CdkSendKind.OnlineExact,
            includeFee = false,
            useP2bk = false,
            maxProofs = null,
            metadata = emptyMap(),
            // Wallet signing keys let prepareSend swap proofs that are already
            // P2PK-locked to us (NPC locked quotes, locked receives) — without
            // them that balance is unspendable. Mirrors iOS TokenService.
            p2pkSigningKeys = p2pkSigningKeys.map(::CdkSecretKey),
            p2pkLockedProofSendMode = CdkP2pkLockedProofSendMode.SWAP,
        )
        val wallet = walletFor(mintUrl, cdkUnit)
        val context = PendingSendRecovery(mintUrl, cdkUnit.toDomainUnit())
        performRecoverableSend(
            context = context,
            inspect = { sendRecoverySnapshot(wallet, context, it) },
            recover = { wallet.recoverIncompleteSagas(); Unit },
        ) { remember ->
            val prepared = wallet.prepareSend(amount.toCdkAmount(), sendOptions)
            remember(prepared.operationId())
            val fee = prepared.fee().value.toLong()
            val token = if (contactless == null) prepared.confirm(memo) else completeContactlessSend(
                approve = { contactless.approve(Math.addExact(amount, fee)) },
                confirm = { prepared.confirm(memo) },
                cancel = { prepared.cancel() },
                reclaim = {
                    val reclaimed = wallet.revokeSend(prepared.operationId()).value.toLong()
                    check(reclaimed > 0L) { "No proofs were reclaimed." }
                },
                deliver = { contactless.deliver(it.encode()) },
                checkClaimed = { wallet.checkSendStatus(prepared.operationId()) },
                onReclaimOutcome = contactless.onReclaimOutcome,
            )
            SendTokenResult(
                token = token.encode(), fee = fee,
                transactionId = SagaTransactionId.transactionIdHex(prepared.operationId()),
            )
        }
    }

    override suspend fun receiveEcashToken(tokenString: String, p2pkSigningKeys: List<String>): Long = session.cdkCall {
        val token = CdkToken.decode(tokenString)
        val mintUrl = token.mintUrl().url
        // Redeem into the token's own unit — a usd/eur token must never target
        // the sat wallet.
        val tokenUnit = token.unit() ?: CdkCurrencyUnit.Sat
        ensureWalletUnlocked(mintUrl, tokenUnit)
        val amount = walletFor(mintUrl, tokenUnit).receive(
            token = token,
            options = CdkReceiveOptions(
                amountSplitTarget = CdkSplitTarget.None,
                p2pkSigningKeys = p2pkSigningKeys.map(::CdkSecretKey),
                preimages = emptyList(),
                metadata = emptyMap(),
            ),
        )
        amount.value.toLong()
    }

    override suspend fun receiveNfcEcashToken(
        tokenString: String,
        p2pkSigningKeys: List<String>,
    ): NfcReceiveReceipt = session.cdkCall {
        val token = CdkToken.decode(tokenString)
        val mintUrl = token.mintUrl().url
        val tokenUnit = token.unit() ?: CdkCurrencyUnit.Sat
        ensureWalletUnlocked(mintUrl, tokenUnit)
        val wallet = walletFor(mintUrl, tokenUnit)
        val existingIds = wallet.listTransactions(CdkTransactionDirection.INCOMING)
            .map { it.id.hex }
            .toSet()
        val amount = wallet.receive(
            token = token,
            options = CdkReceiveOptions(
                amountSplitTarget = CdkSplitTarget.None,
                p2pkSigningKeys = p2pkSigningKeys.map(::CdkSecretKey),
                preimages = emptyList(),
                metadata = emptyMap(),
            ),
        ).value.toLong()
        val transactionId = wallet.listTransactions(CdkTransactionDirection.INCOMING)
            .firstOrNull { it.id.hex !in existingIds }
            ?.id?.hex
            ?: throw CdkGatewayUnavailable("CDK did not record the received NFC transaction.")
        NfcReceiveReceipt(amountReceived = amount, transactionId = transactionId)
    }

    override suspend fun settleForeignNfcToken(
        tokenString: String,
        settlementMintUrl: String,
    ): ForeignNfcSettlement = session.cdkCall {
        settleForeignNfcTokenWithCdk(requireRepository(), checkNotNull(database), tokenString, settlementMintUrl)
    }

    override suspend fun previewReceiveToken(tokenString: String): ReceiveTokenPreview = session.cdkCall {
        val token = CdkToken.decode(tokenString)
        // CDK needs the token's per-unit wallet; app-level mint approval and
        // visible mint tracking remain the caller's responsibility.
        ensureWalletUnlocked(token.mintUrl().url, token.unit() ?: CdkCurrencyUnit.Sat)
        requireRepository().getTokenData(token).toReceiveTokenPreview()
    }

    override suspend fun receiveRecoveryCandidates(): List<ReceiveRecoveryCandidate> = session.cdkCall {
        val db = checkNotNull(database)
        val states = listOf(org.cashudevkit.ProofState.UNSPENT, org.cashudevkit.ProofState.RESERVED, org.cashudevkit.ProofState.PENDING)
        val proofs = db.getProofs(null, null, states, null).map {
            ReceiveRecoveryCandidate(it.mintUrl.url, it.unit.toDomainUnit())
        }
        (proofs + db.getIncompleteSagas().mapNotNull(::receiveRecoveryCandidate)).distinct()
    }

    override suspend fun recoverReceiveAccount(candidate: ReceiveRecoveryCandidate): SagaRecoveryReport = session.cdkCall {
        val unit = cdkUnit(candidate.unit)
        // Reconstruct a missing account locally. Do not fetch mint metadata or
        // replace an existing wallet/keyset counter before resuming its saga.
        val repo = requireRepository()
        if (!repo.getWallets().any { mintRemovalUrlsMatch(it.mintUrl().url, candidate.mintUrl) && it.unit() == unit }) {
            repo.createWallet(CdkMintUrl(candidate.mintUrl), unit, null)
        }
        val report = walletFor(candidate.mintUrl, unit).recoverIncompleteSagas()
        SagaRecoveryReport(report.recovered.toLong(), report.compensated.toLong(), report.skipped.toLong(), report.failed.toLong())
    }

    override suspend fun estimateCashuPaymentRequestFee(amountSats: Long, mintUrl: String): Long = session.cdkCall {
        require(amountSats > 0) { "Cashu Request fee preview requires an amount." }
        val options = CdkSendOptions(
            memo = null,
            conditions = null,
            amountSplitTarget = CdkSplitTarget.None,
            sendKind = CdkSendKind.OnlineExact,
            // CDK's pay_request includes the recipient's input fee so they net
            // the requested amount. The preview must use the identical mode.
            includeFee = true,
            useP2bk = false,
            maxProofs = null,
            metadata = emptyMap(),
            p2pkSigningKeys = emptyList(),
            p2pkLockedProofSendMode = CdkP2pkLockedProofSendMode.SWAP,
        )
        val prepared = walletFor(mintUrl, CdkCurrencyUnit.Sat)
            .prepareSend(amountSats.toCdkAmount(), options)
        try {
            prepared.fee().value.toLong()
        } finally {
            // A preview must never leave proofs reserved for a payment the user
            // has not confirmed.
            prepared.cancel()
        }
    }

    override suspend fun payCashuPaymentRequest(encoded: String, customAmountSats: Long?, preferredMintURL: String?) = session.cdkCall {
        val cdkEncoded = PaymentRequestDecoder.cdkCompatibleCashuPaymentRequest(encoded) ?: encoded
        val request = decodePaymentRequest(cdkEncoded)
        when (request.unit()) {
            null, CdkCurrencyUnit.Sat -> Unit
            else -> throw CdkGatewayUnavailable("Only sat Cashu payment requests are supported.")
        }
        val amount = request.amount() ?: customAmountSats?.takeIf { it > 0 }?.toCdkAmount()
            ?: throw CdkGatewayUnavailable("Cashu payment request requires an amount.")
        val candidateMints = request.mints().map(MintUrlIdentity::normalized)
        val preferredMint = preferredMintURL
            ?.let(MintUrlIdentity::normalized)
            ?.takeIf { candidateMints.isEmpty() || it in candidateMints }
        val mintUrl = preferredMint
            ?: candidateMints.firstOrNull()
            ?: firstWallet().mintUrl().url
        val wallet = walletFor(mintUrl)
        val context = PendingSendRecovery(mintUrl, "sat")
        performRecoverablePaymentRequest(
            context = context,
            inspect = { sendRecoverySnapshot(wallet, context, it) },
            recover = { wallet.recoverIncompleteSagas(); Unit },
            prepare = { wallet.preparePayRequest(request, if (request.amount() == null) amount else null) },
            reclaim = { wallet.revokeSend(it); Unit },
        )
    }

    override suspend fun checkTokenSpendable(token: String, mintUrl: String): Boolean = session.cdkCall {
        val tokenObj = CdkToken.decode(token)
        val tokenUnit = tokenObj.unit() ?: CdkCurrencyUnit.Sat
        ensureWalletUnlocked(mintUrl, tokenUnit)
        val wallet = walletFor(mintUrl, tokenUnit)
        // Resolve proofs with their FULL keyset ids: proofsSimple() can carry a
        // short/legacy IDv2 keyset id that checkProofsSpent rejects ("Short
        // keyset id does not match any of the provided IDv2s"), which would
        // fail every spend check for tokens minted under an IDv2 keyset.
        // Errors must propagate, not coerce to false — false means "unspent",
        // and callers treat it as a definitive claim-state answer.
        val proofs = runCatching {
            tokenObj.proofs(wallet.keysets(null).map { it.toKeySetInfo() })
        }.getOrElse { tokenObj.proofsSimple() }
        val states = wallet.checkProofsSpent(proofs)
        states.any { it }
    }

    private suspend fun CdkWalletLane.sendRecoverySnapshot(
        wallet: CdkWallet,
        context: PendingSendRecovery,
        operationIds: List<String> = context.operationIds,
    ): PendingSendRecovery {
        val pending = wallet.getPendingSends()
        val sagas = checkNotNull(database).getIncompleteSagas()
        val transactions = wallet.listTransactions(CdkTransactionDirection.OUTGOING)
        return com.cashu.me.Core.resolvePendingSendRecovery(
            context, wallet.mintUrl().url, sagas, pending, operationIds,
            transactions.associate { it.id.hex to it.status.toDomain() },
        )
    }

    override suspend fun checkSendRecovery(context: PendingSendRecovery): PendingSendRecovery = session.cdkCall {
        val wallet = walletFor(context.mintUrl, cdkUnit(context.unit))
        wallet.recoverIncompleteSagas()
        sendRecoverySnapshot(wallet, context)
    }

    override suspend fun listPendingSendOperationIds(mintUrl: String, unit: String): List<String> = session.cdkCall {
        runCatching { walletFor(mintUrl, cdkUnit(unit)).getPendingSends() }.getOrDefault(emptyList())
    }

    override suspend fun checkPendingSendClaimed(mintUrl: String, operationId: String, unit: String): Boolean = session.cdkCall {
        walletFor(mintUrl, cdkUnit(unit)).checkSendStatus(operationId)
    }

    override suspend fun revokePendingSend(mintUrl: String, operationId: String, unit: String): Long = session.cdkCall {
        walletFor(mintUrl, cdkUnit(unit)).revokeSend(operationId).value.toLong()
    }

    override suspend fun pendingSendTokenFromSaga(operationId: String): String? = session.cdkCall {
        val sagaJson = runCatching { database?.getSaga(operationId) }.getOrNull() ?: return@cdkCall null
        runCatching {
            val data = sagaJsonFormat.parseToJsonElement(sagaJson).jsonObject["data"]?.jsonObject
            if (data?.get("kind")?.jsonPrimitive?.content != "send") return@cdkCall null
            data["data"]?.jsonObject?.get("token")?.jsonPrimitive?.content
        }.getOrNull()
    }
}
