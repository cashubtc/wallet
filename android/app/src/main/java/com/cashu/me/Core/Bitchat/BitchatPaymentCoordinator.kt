package com.cashu.me.Core.Bitchat

import android.content.Context
import com.cashu.me.Core.CashuRequestStore
import com.cashu.me.Core.NfcReceive.NfcSettlementRoute
import com.cashu.me.Core.NfcReceive.normalizeNfcMint
import com.cashu.me.Core.NfcReceive.shouldOfferNfcReceive
import com.cashu.me.Core.NfcReceive.validateNfcReceiveTerms
import com.cashu.me.Core.PaymentRequestBuilder
import com.cashu.me.Core.Protocols.SecureStorage
import com.cashu.me.Core.Protocols.StorageKeys
import com.cashu.me.Core.Services.ContactlessReclaimOutcome
import com.cashu.me.Core.Services.ContactlessSendCallbacks
import com.cashu.me.Core.TokenParser
import com.cashu.me.Core.Wallet.userFacingWalletMessage
import com.cashu.me.Core.WalletManager
import com.cashu.me.Core.toDomainUnit
import com.cashu.me.Models.CashuRequest
import com.cashu.me.bitchat.ble.AndroidBleMeshTransport
import com.cashu.me.bitchat.crypto.BitchatIdentity
import com.cashu.me.bitchat.session.BitchatReceivePhase
import com.cashu.me.bitchat.session.BitchatReceiveSession
import com.cashu.me.bitchat.session.BitchatReceiveState
import com.cashu.me.bitchat.session.BitchatSendPhase
import com.cashu.me.bitchat.session.BitchatSendSession
import com.cashu.me.bitchat.session.BitchatSendState
import com.cashu.me.bitchat.session.BitchatTokenSettlementHandler
import com.cashu.me.bitchat.session.DeliveryReclaimOutcome
import com.cashu.me.bitchat.protocol.PaymentReceiptReason
import com.cashu.me.bitchat.session.TokenSettlementResult
import com.cashu.me.bitchat.store.FileRememberedPeerPersistence
import com.cashu.me.bitchat.store.RememberedBitchatPeer
import com.cashu.me.bitchat.store.RememberedPeerStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.cashudevkit.Token as CdkToken
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean
import com.cashu.me.ui.bitchat.BitchatCopy

internal fun CashuRequest.shouldOfferBitchatReceive(): Boolean = shouldOfferNfcReceive()

/**
 * Application-scoped bridge between `:bitchat-pay` BLE sessions and Cashu Wallet logic.
 *
 * Strictly screen-scoped: BLE advertising/scanning starts only while the Cashu Request screen
 * (receiver) or the Bitchat Nearby sheet (sender) is open, and tears down cleanly on dismiss.
 */
class BitchatPaymentCoordinator(
    context: Context,
    private val walletManager: WalletManager,
    private val requestStore: CashuRequestStore,
    private val secureStorage: SecureStorage,
) {
    private data class ReceiveRequestContext(
        val request: CashuRequest,
        val settlementMint: String,
    )

    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val rememberedPeerStore = RememberedPeerStore(
        persistence = FileRememberedPeerPersistence(File(appContext.filesDir, REMEMBERED_PEERS_FILE)),
        asyncLoadScope = scope,
    )
    val rememberedPeers: StateFlow<List<RememberedBitchatPeer>> = rememberedPeerStore.peers

    private val mutableReceiveState = MutableStateFlow(BitchatReceiveState())
    val receiveState: StateFlow<BitchatReceiveState> = mutableReceiveState.asStateFlow()

    private val mutableSendState = MutableStateFlow(BitchatSendState())
    val sendState: StateFlow<BitchatSendState> = mutableSendState.asStateFlow()

    private val sendInFlight = AtomicBoolean(false)
    private val mutableIsSending = MutableStateFlow(false)
    val isSending: StateFlow<Boolean> = mutableIsSending.asStateFlow()

    private val mutableLocalNickname = MutableStateFlow("")
    val localNickname: StateFlow<String> = mutableLocalNickname.asStateFlow()

    private val mutableLocalShortFingerprint = MutableStateFlow("")
    val localShortFingerprint: StateFlow<String> = mutableLocalShortFingerprint.asStateFlow()

    private val identityLock = Any()
    @Volatile private var cachedMnemonicDigest: ByteArray? = null
    @Volatile private var cachedIdentity: BitchatIdentity? = null

    @Volatile private var activeReceiveContext: ReceiveRequestContext? = null
    private var receiveSession: BitchatReceiveSession? = null
    private var receiveStateCollector: Job? = null

    private var sendSession: BitchatSendSession? = null
    private var sendStateCollector: Job? = null

    fun hasBleHardware(): Boolean = BitchatPermissions.hasBleHardware(appContext)

    fun bleAvailability(): BitchatBleAvailability = BitchatPermissions.evaluate(appContext)

    fun refreshIdentityMetadata() {
        resolveIdentity()?.let { id ->
            val nick = resolveNickname(id)
            mutableLocalNickname.value = nick
            mutableLocalShortFingerprint.value = id.shortFingerprint
        }
    }

    fun updateLocalNickname(nickname: String) {
        val id = resolveIdentity()
        val trimmed = nickname.trim().take(32)
        if (trimmed.isEmpty()) {
            prefs.edit().remove(KEY_NICKNAME).apply()
            val fallback = id?.defaultNickname ?: ""
            mutableLocalNickname.value = fallback
            receiveSession?.updateNickname(fallback)
            sendSession?.updateNickname(fallback)
        } else {
            prefs.edit().putString(KEY_NICKNAME, trimmed).apply()
            mutableLocalNickname.value = trimmed
            receiveSession?.updateNickname(trimmed)
            sendSession?.updateNickname(trimmed)
        }
    }

    fun renameRememberedPeer(noisePublicKeyHex: String, newLabel: String) {
        scope.launch {
            rememberedPeerStore.rename(noisePublicKeyHex, newLabel)
        }
    }

    fun forgetRememberedPeer(noisePublicKeyHex: String) {
        scope.launch {
            rememberedPeerStore.forget(noisePublicKeyHex)
        }
    }

    // -------------------------------------------------------------------------
    // Receiver lifecycle (CashuRequestDetailScreen)
    // -------------------------------------------------------------------------

    fun activateReceive(request: CashuRequest, settlementMint: String?) {
        val id = resolveIdentity()
        if (id == null) {
            mutableReceiveState.value = BitchatReceiveState(
                phase = BitchatReceivePhase.Unavailable,
                message = BitchatCopy.WalletStarting,
            )
            return
        }
        val nick = resolveNickname(id)
        mutableLocalNickname.value = nick
        mutableLocalShortFingerprint.value = id.shortFingerprint

        if (!request.shouldOfferBitchatReceive()) {
            deactivateReceive()
            return
        }

        when (BitchatPermissions.evaluate(appContext)) {
            BitchatBleAvailability.HardwareUnavailable -> {
                stopReceiveSessionOnly()
                mutableReceiveState.value = BitchatReceiveState(
                    phase = BitchatReceivePhase.Unavailable,
                    message = "Bluetooth LE isn't available on this device.",
                    localNickname = nick,
                    shortFingerprint = id.shortFingerprint,
                )
                return
            }
            BitchatBleAvailability.PermissionRequired -> {
                stopReceiveSessionOnly()
                mutableReceiveState.value = BitchatReceiveState(
                    phase = BitchatReceivePhase.PermissionRequired,
                    message = "Allow Bluetooth for Nearby.",
                    localNickname = nick,
                    shortFingerprint = id.shortFingerprint,
                )
                return
            }
            BitchatBleAvailability.BluetoothOff -> {
                stopReceiveSessionOnly()
                mutableReceiveState.value = BitchatReceiveState(
                    phase = BitchatReceivePhase.BluetoothOff,
                    message = "Turn on Bluetooth for Nearby.",
                    localNickname = nick,
                    shortFingerprint = id.shortFingerprint,
                )
                return
            }
            BitchatBleAvailability.LocationOff -> {
                stopReceiveSessionOnly()
                mutableReceiveState.value = BitchatReceiveState(
                    phase = BitchatReceivePhase.BluetoothOff,
                    message = "Turn on Location Services so Bluetooth can scan nearby devices.",
                    localNickname = nick,
                    shortFingerprint = id.shortFingerprint,
                )
                return
            }
            BitchatBleAvailability.Ready -> Unit
        }

        val targetMint = settlementMint?.trim()?.trimEnd('/')?.takeIf { it.isNotEmpty() }
            ?: request.mints.firstOrNull()?.trim()?.trimEnd('/')?.takeIf { it.isNotEmpty() }
        if (targetMint == null) {
            stopReceiveSessionOnly()
            mutableReceiveState.value = BitchatReceiveState(
                phase = BitchatReceivePhase.Unavailable,
                message = "Add a mint to receive from people nearby.",
                localNickname = nick,
                shortFingerprint = id.shortFingerprint,
            )
            return
        }

        activeReceiveContext = ReceiveRequestContext(request, targetMint)

        val bitchatCreq = PaymentRequestBuilder.buildBitchat(
            id = request.id,
            amount = request.amount,
            unit = request.unit,
            mints = request.mints,
            description = request.memo,
            noisePublicKeyHex = id.noisePublicKeyHex,
            signingPublicKeyHex = id.signingPublicKeyHex,
        )

        val session = ensureReceiveSession(id)
        session.start(
            requestId = request.id,
            encodedRequest = bitchatCreq,
            unit = request.unit,
            nickname = nick,
        )
    }

    fun deactivateReceive() {
        activeReceiveContext = null
        stopReceiveSessionOnly()
        val id = cachedIdentity
        mutableReceiveState.value = BitchatReceiveState(
            phase = BitchatReceivePhase.Inactive,
            localNickname = id?.let(::resolveNickname).orEmpty(),
            shortFingerprint = id?.shortFingerprint.orEmpty(),
        )
    }

    fun clearReceiveResult() {
        receiveSession?.resetToBroadcasting()
    }

    /** "They don't match" on the receiving phone: the payer is told and the request stays open. */
    fun stopReceiveEmojiCheck() {
        receiveSession?.stopVerification()
    }

    private fun ensureReceiveSession(identity: BitchatIdentity): BitchatReceiveSession {
        val existing = receiveSession
        if (existing != null && existing.identity.peerId == identity.peerId) {
            return existing
        }
        stopReceiveSessionOnly()
        val session = BitchatReceiveSession(
            identity = identity,
            transport = AndroidBleMeshTransport(appContext),
            settlementHandler = object : BitchatTokenSettlementHandler {
                override fun isPlausibleToken(token: String): Boolean {
                    val extracted = TokenParser.extractToken(token) ?: token.trim()
                    return runCatching { CdkToken.decode(extracted) }.isSuccess
                }

                override fun prevalidateToken(requestId: String, token: String): PaymentReceiptReason? =
                    prevalidateInboundToken(requestId, token)

                override suspend fun settleToken(
                    requestId: String,
                    token: String,
                    onStage: (BitchatReceivePhase, String) -> Unit,
                ): TokenSettlementResult = settleInboundToken(requestId, token, onStage)
            },
        )
        receiveSession = session
        receiveStateCollector = scope.launch {
            session.state.collect { state ->
                mutableReceiveState.value = state
            }
        }
        return session
    }

    private fun stopReceiveSessionOnly() {
        receiveStateCollector?.cancel()
        receiveStateCollector = null
        receiveSession?.stop()
        receiveSession = null
    }

    private fun prevalidateInboundToken(requestId: String, rawToken: String): PaymentReceiptReason? {
        val ctx = activeReceiveContext ?: return PaymentReceiptReason.REQUEST_INACTIVE
        if (ctx.request.id != requestId) return PaymentReceiptReason.REQUEST_INACTIVE
        val tokenString = TokenParser.extractToken(rawToken) ?: rawToken.trim()
        val token = runCatching { CdkToken.decode(tokenString) }.getOrNull()
            ?: return PaymentReceiptReason.INVALID_TOKEN
        val sourceMint = runCatching { normalizeNfcMint(token.mintUrl().url) }.getOrNull()
            ?: return PaymentReceiptReason.INVALID_TOKEN
        val unit = token.unit()?.toDomainUnit() ?: "sat"
        val grossAmount = runCatching { token.value().value.toLong() }.getOrNull()
            ?: return PaymentReceiptReason.INVALID_TOKEN
        return try {
            validateNfcReceiveTerms(
                request = ctx.request,
                sourceMint = sourceMint,
                tokenUnit = unit,
                grossAmount = grossAmount,
                settlementMint = ctx.settlementMint,
                requireKnownForeignMint = true,
                isMintKnown = walletManager::isMintKnown,
            )
            null
        } catch (_: IllegalArgumentException) {
            PaymentReceiptReason.TERMS_NOT_MET
        }
    }

    private suspend fun settleInboundToken(
        requestId: String,
        rawToken: String,
        onStage: (BitchatReceivePhase, String) -> Unit,
    ): TokenSettlementResult {
        val ctx = activeReceiveContext
            ?: return TokenSettlementResult.Rejected("No active payment request.", PaymentReceiptReason.REQUEST_INACTIVE)
        if (ctx.request.id != requestId) {
            return TokenSettlementResult.Rejected("Payment request no longer matches.", PaymentReceiptReason.REQUEST_INACTIVE)
        }
        onStage(BitchatReceivePhase.Validating, "Checking payment")
        val tokenString = TokenParser.extractToken(rawToken) ?: rawToken.trim()
        val token = try {
            CdkToken.decode(tokenString)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            return TokenSettlementResult.Rejected(
                e.userFacingWalletMessage.ifBlank { "The payment could not be received." },
                PaymentReceiptReason.INVALID_TOKEN,
            )
        }
        return try {
            val sourceMint = normalizeNfcMint(token.mintUrl().url)
            val unit = token.unit()?.toDomainUnit() ?: "sat"
            val grossAmount = token.value().value.toLong()
            val route = try {
                validateNfcReceiveTerms(
                    request = ctx.request,
                    sourceMint = sourceMint,
                    tokenUnit = unit,
                    grossAmount = grossAmount,
                    settlementMint = ctx.settlementMint,
                    requireKnownForeignMint = true,
                    isMintKnown = walletManager::isMintKnown,
                )
            } catch (e: IllegalArgumentException) {
                return TokenSettlementResult.Rejected(
                    e.message ?: "The payment could not be received.",
                    PaymentReceiptReason.TERMS_NOT_MET,
                )
            }
            val fingerprint = "bitchat:" + sha256Prefix16(tokenString)
            // Complete mint redemption + request attachment non-cancellably so a transient
            // lifecycle pause/dialog never strands redeemed proofs without a receipt.
            withContext(NonCancellable) {
                val (amountReceived, transactionId, settledMint) = if (route == NfcSettlementRoute.Direct) {
                    onStage(BitchatReceivePhase.Redeeming, "Securing ecash")
                    walletManager.receiveNfcCashuRequestPayment(
                        tokenString = tokenString,
                        processedId = fingerprint,
                    ).let { Triple(it.amountReceived, it.transactionId, sourceMint) }
                } else {
                    onStage(BitchatReceivePhase.Converting, "Moving payment to your default mint")
                    walletManager.settleForeignNfcToken(
                        tokenString = tokenString,
                        settlementMintUrl = ctx.settlementMint,
                        processedId = fingerprint,
                    ).let { Triple(it.amountReceived, it.transactionId, it.settlementMintUrl) }
                }
                require(amountReceived > 0L) { "The payment was not credited." }
                requestStore.attachPayment(ctx.request.id, transactionId, amountReceived, settledMint)
                TokenSettlementResult.Accepted(
                    amountReceived = amountReceived,
                    unit = unit,
                    sourceMint = sourceMint,
                    settlementMint = settledMint,
                    transactionId = transactionId,
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            TokenSettlementResult.Rejected(
                e.userFacingWalletMessage.ifBlank { "The payment could not be received." },
                PaymentReceiptReason.NOT_CLAIMED,
            )
        }
    }

    // -------------------------------------------------------------------------
    // Sender lifecycle (Bitchat Nearby Sheet)
    // -------------------------------------------------------------------------

    fun startScanning() {
        val id = resolveIdentity()
        if (id == null) {
            mutableSendState.value = BitchatSendState(
                phase = BitchatSendPhase.Unavailable,
                error = BitchatCopy.WalletStarting,
            )
            return
        }
        val nick = resolveNickname(id)
        mutableLocalNickname.value = nick
        mutableLocalShortFingerprint.value = id.shortFingerprint

        when (BitchatPermissions.evaluate(appContext)) {
            BitchatBleAvailability.HardwareUnavailable -> {
                stopSendSessionOnly()
                mutableSendState.value = BitchatSendState(
                    phase = BitchatSendPhase.Unavailable,
                    localNickname = nick,
                    error = "Bluetooth LE isn't available on this device.",
                )
                return
            }
            BitchatBleAvailability.PermissionRequired -> {
                stopSendSessionOnly()
                mutableSendState.value = BitchatSendState(
                    phase = BitchatSendPhase.PermissionRequired,
                    localNickname = nick,
                    error = "Allow Bluetooth to find people nearby.",
                )
                return
            }
            BitchatBleAvailability.BluetoothOff -> {
                stopSendSessionOnly()
                mutableSendState.value = BitchatSendState(
                    phase = BitchatSendPhase.BluetoothOff,
                    localNickname = nick,
                    error = "Turn it on to find people nearby.",
                )
                return
            }
            BitchatBleAvailability.LocationOff -> {
                stopSendSessionOnly()
                mutableSendState.value = BitchatSendState(
                    phase = BitchatSendPhase.BluetoothOff,
                    localNickname = nick,
                    error = "Turn on Location Services so Bluetooth can scan nearby devices.",
                )
                return
            }
            BitchatBleAvailability.Ready -> Unit
        }

        val session = ensureSendSession(id)
        session.startScanning(nickname = nick)
    }

    fun selectReceiver(requestId: String) {
        sendSession?.selectReceiver(requestId)
    }

    fun returnToNearbyList() {
        sendSession?.returnToNearbyList()
    }

    /** "They match": remembers the receiver now and moves on to the amount and review. */
    fun confirmEmojiMatch() {
        sendSession?.confirmMatch()
    }

    /** "They don't match" on the paying phone: nothing is sent or saved. */
    fun stopEmojiCheck() {
        sendSession?.stopVerification()
    }

    fun stopScanning() {
        stopSendSessionOnly()
        val id = cachedIdentity
        mutableSendState.value = BitchatSendState(
            phase = BitchatSendPhase.Idle,
            localNickname = id?.let(::resolveNickname).orEmpty(),
        )
    }

    /**
     * Starts [confirmAndSend] on the application-scoped coordinator coroutine so an
     * Activity recreation (e.g. theme or locale change) cannot cancel an in-flight payment.
     */
    fun submitSend(
        amountSats: Long,
        mintUrl: String,
    ) {
        if (!sendInFlight.compareAndSet(false, true)) return
        mutableIsSending.value = true
        scope.launch {
            try {
                confirmAndSend(
                    amountSats = amountSats,
                    mintUrl = mintUrl,
                )
            } finally {
                mutableIsSending.value = false
                sendInFlight.set(false)
            }
        }
    }

    /**
     * Prepares an ecash token from [mintUrl] for [amountSats] and delivers it over the
     * active Noise session. If the receiver explicitly rejects before redeeming, CDK
     * revokes the prepared send automatically.
     */
    suspend fun confirmAndSend(
        amountSats: Long,
        mintUrl: String,
    ): Result<Unit> {
        val session = sendSession
            ?: return Result.failure(IllegalStateException("The connection to the other phone closed."))
        val offer = session.state.value.confirmedOffer
            ?: return Result.failure(IllegalStateException("No authenticated receiver selected."))
        if (amountSats <= 0L) {
            return Result.failure(IllegalArgumentException("Enter an amount greater than 0."))
        }
        if (!offer.unit.equals("sat", ignoreCase = true)) {
            return Result.failure(IllegalArgumentException("Cashu Wallet can only pay sat-denominated Cashu Requests."))
        }

        val reclaimFinalized = AtomicBoolean(false)
        return try {
            runCatching {
                walletManager.sendContactlessToken(
                    amount = amountSats,
                    mintUrl = mintUrl,
                    callbacks = ContactlessSendCallbacks(
                        // The payer already checked the receiver (emojis, or remembered), amount and mint on screen.
                        approve = { true },
                        deliver = { token ->
                            val acceptedOrInFlight = session.deliverToken(
                                token = token,
                                amount = amountSats,
                                unit = offer.unit,
                                mintUrl = mintUrl,
                                deferRejection = true,
                            )
                            if (!acceptedOrInFlight) {
                                throw IllegalStateException(
                                    session.state.value.error ?: "Receiver rejected the payment.",
                                )
                            }
                        },
                        onReclaimOutcome = { outcome ->
                            reclaimFinalized.set(true)
                            val mapped = when (outcome) {
                                ContactlessReclaimOutcome.Reclaimed -> DeliveryReclaimOutcome.Reclaimed
                                ContactlessReclaimOutcome.AlreadyClaimed -> DeliveryReclaimOutcome.AlreadyClaimed
                                ContactlessReclaimOutcome.Unconfirmed -> DeliveryReclaimOutcome.Unconfirmed
                            }
                            session.finalizeRejectedDelivery(mapped)
                        },
                    ),
                )
                Unit
            }.onFailure { err ->
                if (err is CancellationException) throw err
                if (!reclaimFinalized.get()) {
                    val msg = err.userFacingWalletMessage.ifBlank {
                        err.message ?: "The payment could not be sent."
                    }
                    session.markSendFailed(msg)
                    mutableSendState.update { current ->
                        if (current.phase == BitchatSendPhase.Success || current.phase == BitchatSendPhase.Failure) {
                            current
                        } else {
                            current.copy(
                                phase = BitchatSendPhase.Failure,
                                error = msg,
                            )
                        }
                    }
                }
            }
        } finally {
            // Invariant: confirmAndSend must never return with the UI locked in Sending/WaitingReceipt.
            val finalSessionState = session.state.value
            if (finalSessionState.phase == BitchatSendPhase.Sending ||
                finalSessionState.phase == BitchatSendPhase.WaitingReceipt
            ) {
                session.markSendFailed("The payment could not be sent.")
            }
            if (sendSession === session) {
                mutableSendState.value = session.state.value
            }
        }
    }

    private fun ensureSendSession(identity: BitchatIdentity): BitchatSendSession {
        val existing = sendSession
        if (existing != null && existing.identity.peerId == identity.peerId) {
            return existing
        }
        stopSendSessionOnly()
        val session = BitchatSendSession(
            identity = identity,
            transport = AndroidBleMeshTransport(appContext),
            rememberedPeers = rememberedPeerStore,
        )
        sendSession = session
        sendStateCollector = scope.launch {
            session.state.collect { state ->
                mutableSendState.value = state
            }
        }
        return session
    }

    private fun stopSendSessionOnly() {
        sendStateCollector?.cancel()
        sendStateCollector = null
        sendSession?.stop()
        sendSession = null
    }

    private fun resolveIdentity(): BitchatIdentity? = synchronized(identityLock) {
        val mnemonic = secureStorage.loadString(StorageKeys.secureWalletMnemonic)?.trim()
            ?.takeIf { it.isNotEmpty() }
        if (mnemonic == null) {
            cachedMnemonicDigest?.fill(0)
            cachedMnemonicDigest = null
            cachedIdentity?.destroy()
            cachedIdentity = null
            return null
        }
        val mnemonicBytes = mnemonic.toByteArray(Charsets.UTF_8)
        val digest = try {
            MessageDigest.getInstance("SHA-256").digest(mnemonicBytes)
        } finally {
            mnemonicBytes.fill(0)
        }
        if (cachedMnemonicDigest != null && cachedMnemonicDigest.contentEquals(digest) && cachedIdentity != null) {
            digest.fill(0)
            return cachedIdentity
        }
        val derived = BitchatIdentity.fromMnemonic(mnemonic)
        cachedMnemonicDigest?.fill(0)
        cachedMnemonicDigest = digest
        cachedIdentity?.destroy()
        cachedIdentity = derived
        derived
    }

    private fun resolveNickname(identity: BitchatIdentity): String =
        prefs.getString(KEY_NICKNAME, null)?.trim()?.takeIf { it.isNotEmpty() } ?: identity.defaultNickname

    private fun sha256Prefix16(value: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(value.toByteArray(Charsets.UTF_8))
            .take(16)
            .joinToString("") { "%02x".format(it) }

    companion object {
        private const val PREFS_NAME = "cashu_bitchat_prefs"
        private const val KEY_NICKNAME = "local_nickname"
        private const val REMEMBERED_PEERS_FILE = "bitchat_remembered_peers.json"
    }
}
