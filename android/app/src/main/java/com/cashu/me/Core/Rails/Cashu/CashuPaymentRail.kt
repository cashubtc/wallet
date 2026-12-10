package com.cashu.me.Core.Rails.Cashu

import com.cashu.me.Core.Protocols.CurrencyRegistry
import com.cashu.me.Core.Rails.PaymentDestination
import com.cashu.me.Core.Rails.PaymentPrivacy
import com.cashu.me.Core.Rails.PaymentRail
import com.cashu.me.Core.Rails.PaymentRailID
import com.cashu.me.Core.Rails.RailActivity
import com.cashu.me.Core.Rails.RailActivityDirection
import com.cashu.me.Core.Rails.RailActivityStatus
import com.cashu.me.Core.Rails.RailBalance
import com.cashu.me.Core.Rails.ReceiveKind
import com.cashu.me.Core.WalletState
import com.cashu.me.Models.PaymentMethodKind
import com.cashu.me.Models.TransactionStatus
import com.cashu.me.Models.TransactionType
import com.cashu.me.Models.WalletTransaction
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

/**
 * The ecash rail (§3): an adapter over the existing wallet state so the
 * registry can aggregate it and the router can ask what it can pay. The ecash
 * send and receive flows run exactly as before; this adds no new path.
 */
class CashuPaymentRail(
    private val walletState: StateFlow<WalletState>,
    scope: CoroutineScope,
    private val refreshAction: suspend () -> Unit,
) : PaymentRail {
    override val id: PaymentRailID = PaymentRailID.Cashu
    override val privacy: PaymentPrivacy = PaymentPrivacy.Private

    override val isAvailable: StateFlow<Boolean> = walletState
        .map { it.isRuntimeReady }
        .stateIn(scope, SharingStarted.Eagerly, walletState.value.isRuntimeReady)

    override val balance: StateFlow<RailBalance> = walletState
        .map(::cashuRailBalance)
        .stateIn(scope, SharingStarted.Eagerly, cashuRailBalance(walletState.value))

    override val activity: StateFlow<List<RailActivity>> = walletState
        .map { cashuRailActivity(it.transactions) }
        .stateIn(scope, SharingStarted.Eagerly, cashuRailActivity(walletState.value.transactions))

    override fun canPay(destination: PaymentDestination): Boolean =
        cashuCanPay(walletState.value, destination)

    override fun canReceive(kind: ReceiveKind): Boolean = cashuCanReceive(walletState.value, kind)

    override suspend fun refresh() = refreshAction()
}

/** What the ecash rail can pay, by the mints the wallet holds (pure, unit tested). */
fun cashuCanPay(state: WalletState, destination: PaymentDestination): Boolean {
    val mints = state.mints
    return when (destination) {
        // Ecash and Cashu Requests are this rail's own payments.
        is PaymentDestination.EcashToken,
        is PaymentDestination.CashuRequest -> true
        is PaymentDestination.LightningInvoice,
        is PaymentDestination.LightningAddress -> mints.any { it.canMelt(PaymentMethodKind.Bolt11) }
        is PaymentDestination.LightningOffer -> mints.any { it.canMelt(PaymentMethodKind.Bolt12) }
        // A mint pays an address with an on-chain melt (today's flow).
        is PaymentDestination.BitcoinAddress ->
            destination.unit.equals("sat", ignoreCase = true) &&
                mints.any { it.canMelt(PaymentMethodKind.Onchain) }
    }
}

fun cashuCanReceive(state: WalletState, kind: ReceiveKind): Boolean = when (kind) {
    ReceiveKind.Ecash -> true
    ReceiveKind.Lightning -> state.mints.any { PaymentMethodKind.Bolt11 in it.effectiveMintMethods }
    ReceiveKind.Onchain -> state.mints.any { PaymentMethodKind.Onchain in it.effectiveMintMethods }
}

fun cashuRailBalance(state: WalletState): RailBalance {
    val satRows = state.transactions.filter { CurrencyRegistry.isSatoshiUnit(it.unit) && it.isPrivate }
    return RailBalance(
        spendableSat = state.balance,
        pendingIncomingSat = satRows
            .filter { it.type == TransactionType.Incoming && it.status == TransactionStatus.Pending && !it.isUnfundedAddress }
            .sumOf { it.amount },
        pendingOutgoingSat = satRows
            .filter { it.type == TransactionType.Outgoing && it.status == TransactionStatus.Pending }
            .sumOf { it.amount },
    )
}

fun cashuRailActivity(transactions: List<WalletTransaction>): List<RailActivity> = transactions
    .filter { it.isPrivate && CurrencyRegistry.isSatoshiUnit(it.unit) && !it.isUnfundedAddress }
    .map { tx ->
        RailActivity(
            id = tx.id,
            railId = PaymentRailID.Cashu,
            direction = if (tx.type == TransactionType.Incoming) RailActivityDirection.Incoming else RailActivityDirection.Outgoing,
            amountSat = tx.amount,
            feeSat = tx.fee,
            timestampEpochMillis = tx.dateEpochMillis,
            status = when (tx.status) {
                TransactionStatus.Completed -> RailActivityStatus.Completed
                TransactionStatus.Pending -> RailActivityStatus.Pending
                TransactionStatus.Failed, TransactionStatus.Expired -> RailActivityStatus.Failed
            },
        )
    }
