package com.cashu.me.Core.Rails.Onchain

import java.io.File

/**
 * How far a full scan looks past the last used address on each keychain
 * before it stops: the standard gap, or a deep rescan's wider one for
 * wallets that skipped many addresses.
 */
object OnchainStopGap {
    const val Standard = 20
    const val Deep = 100
}

/**
 * The BDK-agnostic on-chain wallet (docs/product/onchain-wallet.md §4). The
 * on-chain rail and the Bitcoin settings screens see only this; the only
 * implementation that talks to BDK is [BdkOnchainWalletService].
 *
 * Every call may block on disk or network, so implementations run off the main
 * thread and serialize access to the wallet themselves.
 */
interface OnchainWalletService {
    val network: OnchainNetwork
    val server: OnchainChainServer

    /**
     * Creates or loads the wallet for [network] from the seed. Returns true
     * when the wallet has never been synced (new, restored, or rescanned), so
     * the caller runs a full scan next.
     */
    suspend fun open(): Boolean

    /**
     * Full scan up to [stopGap] unused addresses when [fullScan], otherwise a
     * sync of revealed scripts.
     */
    suspend fun sync(fullScan: Boolean, stopGap: Int = OnchainStopGap.Standard): OnchainSyncReport

    suspend fun balance(): OnchainBalance

    /** Newest first. */
    suspend fun transactions(): List<OnchainTransaction>

    /** Height of the chain tip the wallet last synced to; 0 before the first sync. */
    suspend fun tipHeight(): Int

    /** The next unused external address (revealed and persisted). */
    suspend fun nextReceiveAddress(): String

    /** Whether [address] parses and belongs to [network]. */
    suspend fun isValidAddress(address: String): Boolean

    suspend fun feeEstimates(): OnchainFeeEstimates

    /**
     * Builds an unsigned transaction for [draft] and reports its fee and the
     * coins it spends. Nothing is signed or sent. Automatic selection never
     * spends frozen coins or unconfirmed coins received from others.
     */
    suspend fun preview(draft: OnchainSendDraft): OnchainSendPreview

    /**
     * Builds, signs and broadcasts [draft]. The signed transaction is recorded
     * as unconfirmed before it is broadcast, so its coins can't fund another
     * payment while the outcome is unknown.
     *
     * Throws [OnchainWalletException.PossiblySent] when the broadcast failed
     * in a way that doesn't prove the network refused it: the coins stay
     * reserved and [confirmBroadcast] checks for, or resends, the same
     * transaction. Throws [OnchainWalletException.BroadcastRejected] only
     * when the server refused it and doesn't have it; its coins are released.
     * Throws [OnchainWalletException.QuoteChanged] when the reviewed coins,
     * amount or fee can no longer be honoured; nothing is signed.
     */
    suspend fun send(draft: OnchainSendDraft): OnchainBroadcast

    /**
     * After [OnchainWalletException.PossiblySent]: asks the server for [txid]
     * and, when it doesn't have it and the transaction still holds its coins,
     * broadcasts the same signed transaction again. Never builds a new one.
     */
    suspend fun confirmBroadcast(txid: String): OnchainBroadcast

    /** The replacement for an unconfirmed outgoing transaction at [feeRateSatPerVb], unsigned. */
    suspend fun previewSpeedUp(txid: String, feeRateSatPerVb: Double): OnchainSendPreview

    /** Replaces an unconfirmed outgoing transaction with one paying [feeRateSatPerVb] (RBF). */
    suspend fun speedUp(txid: String, feeRateSatPerVb: Double, maxFeeSat: Long? = null): OnchainBroadcast

    suspend fun utxos(): List<OnchainUtxo>

    /** Frozen coins are never spent by automatic coin selection; persisted. */
    suspend fun setFrozen(outpoint: OnchainOutpoint, frozen: Boolean)

    /** Watch-only descriptors: no private key material. */
    suspend fun publicDescriptors(): OnchainPublicDescriptors

    /** Drops this network's database and scans the chain from scratch, up to [stopGap]. */
    suspend fun rescan(stopGap: Int = OnchainStopGap.Standard): OnchainSyncReport

    /** Releases the wallet, its database connection and any server connection. */
    suspend fun close()

    /**
     * Optional hook invoked right after a signed transaction is reserved in the
     * wallet and persisted, *before* broadcast begins, so the rail can record
     * the pending txid even if the process dies mid-broadcast.
     */
    fun setOnBroadcastReserved(listener: ((String) -> Unit)?) = Unit
}

/** Creates services and probes servers; production uses BDK, tests a fake. */
interface OnchainWalletServiceFactory {
    /**
     * [databaseFile] null keeps the wallet in memory. [mnemonic] is read only
     * when the wallet opens and is never written anywhere.
     */
    fun create(
        network: OnchainNetwork,
        server: OnchainChainServer,
        databaseFile: File?,
        mnemonic: () -> String?,
    ): OnchainWalletService

    /**
     * Connects to [server], verifies its genesis hash against [expectedNetwork]
     * when given, and returns its chain height, or throws [OnchainWalletException].
     */
    suspend fun testConnection(server: OnchainChainServer, expectedNetwork: OnchainNetwork? = null): Int
}

data class OnchainBalance(
    val confirmedSat: Long = 0,
    /** Our own unconfirmed change: spendable. */
    val trustedPendingSat: Long = 0,
    /** Incoming unconfirmed from others: shown as pending, not in the balance. */
    val untrustedPendingSat: Long = 0,
    val immatureSat: Long = 0,
) {
    val spendableSat: Long get() = confirmedSat + trustedPendingSat
    val totalSat: Long get() = confirmedSat + trustedPendingSat + untrustedPendingSat + immatureSat

    companion object {
        val Zero = OnchainBalance()
    }
}

data class OnchainOutpoint(val txid: String, val vout: Int) {
    val id: String get() = "$txid:$vout"
}

data class OnchainUtxo(
    val outpoint: OnchainOutpoint,
    val amountSat: Long,
    val address: String?,
    /** 0 while unconfirmed. */
    val confirmations: Int,
    val isFrozen: Boolean,
    val isChange: Boolean,
) {
    /** Received from someone else and not yet confirmed: it may never confirm. */
    val isUntrustedPending: Boolean get() = OnchainCoinPolicy.isUntrustedPending(confirmations, isChange)

    /** Whether a payment may spend it: not frozen, and confirmed or our own change. */
    val isSpendable: Boolean get() = !isFrozen && !isUntrustedPending
}

/** Which coins a payment may spend (docs/product/onchain-wallet.md §2). */
object OnchainCoinPolicy {
    /**
     * An unconfirmed output on the receive keychain came from someone else
     * and can still be replaced or dropped, so it isn't spendable (BDK's
     * `untrustedPending`). Our own unconfirmed change (the change keychain)
     * is spendable, as BDK's `trustedPending` is.
     */
    fun isUntrustedPending(confirmations: Int, isChange: Boolean): Boolean = confirmations <= 0 && !isChange
}

enum class OnchainDirection { Incoming, Outgoing }

data class OnchainTransaction(
    val txid: String,
    val direction: OnchainDirection,
    /** What left or arrived, excluding the fee: the amount the row shows. */
    val amountSat: Long,
    val feeSat: Long?,
    val feeRateSatPerVb: Double?,
    val confirmationHeight: Int?,
    val confirmationTimeEpochSeconds: Long?,
    val lastSeenEpochSeconds: Long?,
    /** Outgoing: the first output paid to someone else. Incoming: our address that received it. */
    val counterpartyAddress: String?,
    /** Signals RBF, so Speed up can replace it while it is unconfirmed. */
    val signalsReplaceable: Boolean,
) {
    val isConfirmed: Boolean get() = confirmationHeight != null

    fun confirmations(tipHeight: Int): Int {
        val height = confirmationHeight ?: return 0
        if (tipHeight < height) return 1
        return tipHeight - height + 1
    }

    /** Speed up is offered on our own unconfirmed sends that signal RBF. */
    val canSpeedUp: Boolean
        get() = direction == OnchainDirection.Outgoing && !isConfirmed && signalsReplaceable

    fun timestampEpochMillis(nowEpochMillis: Long): Long =
        ((confirmationTimeEpochSeconds ?: lastSeenEpochSeconds)?.times(1000)) ?: nowEpochMillis
}

/** Something a sync changed, for arrival feedback (§2, "Arrival feedback"). */
data class OnchainWalletEvent(
    val txid: String,
    val kind: Kind,
    /** Net value to this wallet: positive for a receipt. */
    val netSat: Long,
    /** The wallet did not know this transaction before the sync. */
    val isNew: Boolean,
) {
    enum class Kind { Seen, Confirmed, Replaced, Dropped }

    val isIncoming: Boolean get() = netSat > 0
}

data class OnchainSyncReport(
    val events: List<OnchainWalletEvent>,
    val tipHeight: Int,
    val wasFullScan: Boolean,
)

data class OnchainFeeEstimates(
    /** Confirmation target in blocks → sat/vB. */
    val byTarget: Map<Int, Double>,
)

data class OnchainSendDraft(
    val address: String,
    /** Ignored when [sendMax]: the whole selection is drained to [address]. */
    val amountSat: Long,
    val sendMax: Boolean,
    val feeRateSatPerVb: Double,
    /** Null spends automatically; otherwise exactly these coins. */
    val coins: List<OnchainOutpoint>? = null,
    /** Sending a reviewed quote: the fee it showed, which the signed payment never exceeds. */
    val maxFeeSat: Long? = null,
    /** Sending a reviewed quote: what the recipient was shown to receive. */
    val expectedAmountSat: Long? = null,
)

data class OnchainSendPreview(
    /** What [OnchainSendDraft.address] receives (for send max, the drained amount). */
    val amountSat: Long,
    val feeSat: Long,
    val feeRateSatPerVb: Double,
    /** The coins this transaction spends, so sending it spends exactly these. */
    val inputs: List<OnchainOutpoint> = emptyList(),
) {
    val totalSat: Long get() = amountSat + feeSat
}

/**
 * Checks a built payment against the quote the user reviewed, before
 * anything is signed: the fee may not grow and the amount may not change.
 */
object OnchainSendGuard {
    fun verify(draft: OnchainSendDraft, builtAmountSat: Long, builtFeeSat: Long) {
        val maxFee = draft.maxFeeSat
        if (maxFee != null && builtFeeSat > maxFee) throw OnchainWalletException.QuoteChanged()
        val expected = draft.expectedAmountSat
        if (expected != null && builtAmountSat != expected) throw OnchainWalletException.QuoteChanged()
    }
}

/**
 * What a failed broadcast means for the payment (docs/product/onchain-wallet.md
 * §4). Only a server that refused the transaction *and* doesn't have it proves
 * nothing was sent; everything else may have reached the network.
 */
object OnchainBroadcastPolicy {
    enum class Failure {
        /** The server answered and refused it (HTTP 4xx, an Electrum error reply). */
        Rejected,

        /** Timeout, connection loss, a 5xx: the server may have taken it. */
        Unknown,
    }

    enum class Resolution { Sent, Release, PossiblySent }

    /** [serverHasTransaction] is null when the server couldn't be asked. */
    fun resolve(failure: Failure, serverHasTransaction: Boolean?): Resolution = when {
        serverHasTransaction == true -> Resolution.Sent
        failure == Failure.Rejected && serverHasTransaction == false -> Resolution.Release
        else -> Resolution.PossiblySent
    }

    /**
     * HTTP 4xx statuses that definitely refused a broadcast. 408 (timeout),
     * 429 (rate limited) and 499 (client closed) are transient and leave it
     * unknown whether the transaction propagated.
     */
    fun isDefiniteHttpRejection(status: Int): Boolean =
        status in 400..499 && status !in TransientHttp4xx

    /**
     * Whether an Electrum protocol error on `transaction.get` specifically
     * means the server doesn't have the transaction (as opposed to rate-limit,
     * busy, or temporary server errors).
     */
    fun isElectrumTransactionNotFound(message: String?): Boolean {
        val lower = message?.lowercase().orEmpty()
        return ElectrumNotFoundMarkers.any(lower::contains)
    }

    private val TransientHttp4xx = setOf(408, 429, 499)
    private val ElectrumNotFoundMarkers = listOf(
        "no such mempool",
        "no such blockchain",
        "not found",
        "missing transaction",
    )
}

data class OnchainBroadcast(
    val txid: String,
    val amountSat: Long,
    val feeSat: Long,
)

data class OnchainPublicDescriptors(
    val external: String,
    val change: String,
)

/**
 * Failures with plain-language [message]s that can be shown as they are. They
 * never carry addresses, transaction ids, keys or server responses.
 */
sealed class OnchainWalletException(message: String) : Exception(message) {
    class InsufficientFunds(val neededSat: Long, val availableSat: Long) :
        OnchainWalletException("Not enough in Savings. ${com.cashu.me.Core.AmountFormatter().grouped(availableSat)} sat available")

    class InvalidAddress : OnchainWalletException("This address isn't for this Bitcoin network.")

    class AmountTooSmall : OnchainWalletException("This amount is too small to send on-chain.")

    /** [minimumSatPerVb]: the lowest rate that works, when known (Speed up). */
    class FeeTooLow(val minimumSatPerVb: Double? = null) : OnchainWalletException(
        minimumSatPerVb?.let { "The fee rate is too low to speed this up. Choose at least ${feeRateText(it)}." }
            ?: "That fee is too low. Choose a higher fee rate.",
    )

    /** The coins, fee or amount behind the reviewed quote changed; nothing was signed. */
    class QuoteChanged : OnchainWalletException("The fee or your coins changed. Check the payment and send again.")

    /** Chosen coins that can't be spent now: frozen, or unconfirmed from someone else. */
    class CoinsUnavailable : OnchainWalletException(
        "Some of these coins can't be spent yet. Coins sent to you can be spent once they confirm.",
    )

    /**
     * The broadcast failed in a way that doesn't prove the network refused it.
     * The coins stay reserved; never build a new payment for it.
     */
    class PossiblySent(val txid: String) : OnchainWalletException(
        "Couldn't confirm the Bitcoin network received this payment. It may still go through, so don't send it again.",
    )

    class NotReplaceable : OnchainWalletException("This payment can't be sped up anymore.")

    class ServerUnreachable : OnchainWalletException("Couldn't reach the Bitcoin server. Check your connection and try again.")

    class WrongNetworkServer : OnchainWalletException("This server is for a different Bitcoin network.")

    class PendingBroadcastsExist : OnchainWalletException(
        "Finish checking your pending payments before rescanning the wallet.",
    )

    class BroadcastRejected : OnchainWalletException("The Bitcoin network refused this payment. Nothing was sent.")

    class SpeedUpRejected : OnchainWalletException(
        "The Bitcoin network refused the higher fee. Your payment is still on its way; try a higher fee.",
    )

    class NoServer : OnchainWalletException("Set a Bitcoin server in Settings → Savings → Server.")

    class SeedUnavailable : OnchainWalletException("The wallet seed couldn't be read.")

    class Closed : OnchainWalletException("Savings isn't open.")

    class Failed(message: String = "Something went wrong with Savings. Try again.") :
        OnchainWalletException(message)
}

/** "2 sat/vB", "1.5 sat/vB": one decimal at most. */
internal fun feeRateText(satPerVb: Double): String {
    val rounded = kotlin.math.round(satPerVb * 10.0) / 10.0
    val text = if (rounded % 1.0 == 0.0) rounded.toLong().toString() else rounded.toString()
    return "$text sat/vB"
}
