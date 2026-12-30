package com.cashu.me.cdk

import com.cashu.me.rails.onchain.OnchainNetwork
import com.cashu.me.model.MeltQuoteInfo
import com.cashu.me.model.MeltQuoteState
import com.cashu.me.model.MintContact
import com.cashu.me.model.MintInfo
import com.cashu.me.model.MintQuoteInfo
import com.cashu.me.model.MintQuoteState
import com.cashu.me.model.MintSoftware
import com.cashu.me.model.NutSupport
import com.cashu.me.model.PaymentMethodKind
import com.cashu.me.model.TransactionKind
import com.cashu.me.model.TransactionStatus
import com.cashu.me.model.TransactionType
import com.cashu.me.model.WalletTransaction
import com.cashu.me.quotes.mintQuoteAmountForDomain
import com.cashu.me.quotes.mintQuoteDisplayExpiry
import com.cashu.me.quotes.mintQuoteStateForDomain
import com.cashu.me.requests.PaymentRequestDecodeResult
import org.cashudevkit.Amount as CdkAmount
import org.cashudevkit.BitcoinNetwork as CdkBitcoinNetwork
import org.cashudevkit.CurrencyUnit as CdkCurrencyUnit
import org.cashudevkit.MeltOptions as CdkMeltOptions
import org.cashudevkit.MeltQuote as CdkMeltQuote
import org.cashudevkit.MintInfo as CdkMintInfo
import org.cashudevkit.MintQuote as CdkMintQuote
import org.cashudevkit.NotificationPayload as CdkNotificationPayload
import org.cashudevkit.PaymentMethod as CdkPaymentMethod
import org.cashudevkit.QuoteState as CdkQuoteState
import org.cashudevkit.Transaction as CdkTransaction
import org.cashudevkit.TransactionDirection as CdkTransactionDirection
import org.cashudevkit.TransactionStatus as CdkTransactionStatus

internal fun cdkUnit(unit: String): CdkCurrencyUnit = when (unit.lowercase()) {
    "sat" -> CdkCurrencyUnit.Sat
    "msat" -> CdkCurrencyUnit.Msat
    "usd" -> CdkCurrencyUnit.Usd
    "eur" -> CdkCurrencyUnit.Eur
    "auth" -> CdkCurrencyUnit.Auth
    else -> CdkCurrencyUnit.Custom(unit)
}

internal fun cdkPaymentMethod(method: PaymentMethodKind): CdkPaymentMethod = when (method) {
    PaymentMethodKind.Bolt11 -> CdkPaymentMethod.Bolt11
    PaymentMethodKind.Bolt12 -> CdkPaymentMethod.Bolt12
    PaymentMethodKind.Onchain -> CdkPaymentMethod.Onchain
}

internal fun CdkPaymentMethod.toDomain(): PaymentMethodKind = when (this) {
    CdkPaymentMethod.Bolt11 -> PaymentMethodKind.Bolt11
    CdkPaymentMethod.Bolt12 -> PaymentMethodKind.Bolt12
    CdkPaymentMethod.Onchain -> PaymentMethodKind.Onchain
    is CdkPaymentMethod.Custom -> PaymentMethodKind.fromRaw(method) ?: PaymentMethodKind.Bolt11
}

private fun CdkQuoteState.toMintState(): MintQuoteState = when (this) {
    CdkQuoteState.UNPAID -> MintQuoteState.Unpaid
    CdkQuoteState.PAID -> MintQuoteState.Paid
    CdkQuoteState.PENDING -> MintQuoteState.Pending
    CdkQuoteState.ISSUED -> MintQuoteState.Issued
}

private fun CdkQuoteState.toMeltState(): MeltQuoteState = when (this) {
    CdkQuoteState.UNPAID -> MeltQuoteState.Unpaid
    CdkQuoteState.PAID -> MeltQuoteState.Paid
    CdkQuoteState.PENDING -> MeltQuoteState.Pending
    CdkQuoteState.ISSUED -> MeltQuoteState.Paid
}

internal fun CdkNotificationPayload.referencesMintQuote(quoteId: String): Boolean = when (this) {
    is CdkNotificationPayload.MintQuoteUpdate -> quote.quote == quoteId
    is CdkNotificationPayload.MintQuoteOnchainUpdate -> quote.quote == quoteId
    else -> false
}

internal fun CdkMintInfo.toDomain(mintUrl: String): MintInfo {
    // NUT-04/05 rails keep their reported-empty state (an absent direction is
    // hidden, not replaced with BOLT11); see CdkMintMethodMapping.kt.
    val mintMethods = nuts.reportedMintMethods()
    val meltMethods = nuts.reportedMeltMethods()
    val units = (nuts.mintUnits + nuts.meltUnits)
        .map { it.toDomainUnit() }
        .distinct()
        .sorted()
        .ifEmpty { listOf("sat") }
    val mintUnits = nuts.mintUnits
        .map { it.toDomainUnit() }
        .distinct()
        .sorted()
        .ifEmpty { listOf("sat") }
    return MintInfo(
        url = mintUrl,
        name = name ?: "Unknown Mint",
        description = description,
        iconUrl = iconUrl,
        units = units,
        mintUnits = mintUnits,
        supportedMintMethods = mintMethods,
        supportedMeltMethods = meltMethods,
        supportsBolt12MintDescription = nuts.reportsBolt12MintDescription(),
        supportsAmountlessBolt11Melt = nuts.reportsAmountlessBolt11Melt(),
        bolt11Sat = nuts.reportedBolt11SatCapability(),
        onchainSat = nuts.reportedOnchainSatLimits(),
        contacts = contact.orEmpty().map { MintContact(method = it.method, info = it.info) },
        tosUrl = tosUrl,
        software = version?.let { MintSoftware(name = it.name, version = it.version) },
        descriptionLong = descriptionLong,
        motd = motd,
        nutSupport = NutSupport(
            tokenStateCheck = nuts.nut07Supported,
            lightningFeeReturn = nuts.nut08Supported,
            restoreFromSeed = nuts.nut09Supported,
            spendingConditions = nuts.nut10Supported,
            p2pk = nuts.nut11Supported,
            dleq = nuts.nut12Supported,
            htlc = nuts.nut14Supported,
            webSocket = nuts.nut20Supported,
        ),
        lastUpdatedEpochMillis = System.currentTimeMillis(),
    )
}

internal fun CdkMintQuote.toDomain(
    fallbackAmount: Long?,
    fallbackMethod: PaymentMethodKind,
): MintQuoteInfo {
    val method = paymentMethod.toDomain().takeIf { it == fallbackMethod } ?: fallbackMethod
    val paid = amountPaid.value.toLong()
    val issued = amountIssued.value.toLong()
    return MintQuoteInfo(
        id = id,
        request = request,
        amount = mintQuoteAmountForDomain(amount?.value?.toLong(), fallbackAmount, paid, issued),
        isAmountless = amount == null,
        paymentMethod = method,
        state = mintQuoteStateForDomain(method, state.toMintState(), paid, issued),
        expiryEpochSeconds = mintQuoteDisplayExpiry(expiry.toLong()),
        mintUrl = mintUrl.url,
        amountPaid = paid,
        amountIssued = issued,
        updatedAtEpochSeconds = updatedAt.toLong(),
        unit = unit.toDomainUnit(),
    )
}

internal fun CdkMeltQuote.toDomain(fallbackMethod: PaymentMethodKind): MeltQuoteInfo = MeltQuoteInfo(
    id = id,
    mintUrl = mintUrl?.url.orEmpty(),
    amount = amount.value.toLong(),
    feeReserve = feeReserve.value.toLong(),
    paymentMethod = paymentMethod.toDomain().takeIf { it == fallbackMethod } ?: fallbackMethod,
    state = state.toMeltState(),
    expiryEpochSeconds = expiry.toLong(),
    request = request,
    paymentProof = paymentProof,
)

internal fun CdkTransaction.toDomain(unit: String): WalletTransaction {
    val direction = if (direction == CdkTransactionDirection.INCOMING) TransactionType.Incoming else TransactionType.Outgoing
    val method = paymentMethod?.toDomain()
    return WalletTransaction(
        id = id.hex,
        amount = amount.value.toLong(),
        type = direction,
        kind = when (method) {
            PaymentMethodKind.Onchain -> TransactionKind.Onchain
            PaymentMethodKind.Bolt11, PaymentMethodKind.Bolt12 -> TransactionKind.Lightning
            null -> TransactionKind.Ecash
        },
        dateEpochMillis = timestamp.toLong() * 1000,
        memo = memo,
        // CDK 0.18 owns the lifecycle: pending while a send is unclaimed /
        // a mint or melt is in flight, failed when failed or revoked.
        status = status.toDomain(),
        mintUrl = mintUrl.url,
        preimage = paymentProof,
        invoice = paymentRequest,
        fee = fee.value.toLong(),
        unit = unit,
        sagaId = sagaId,
        quoteId = quoteId,
        paymentMethod = method,
    )
}

internal fun CdkTransactionStatus.toDomain(): TransactionStatus = when (this) {
    CdkTransactionStatus.PENDING -> TransactionStatus.Pending
    CdkTransactionStatus.COMPLETED -> TransactionStatus.Completed
    CdkTransactionStatus.FAILED -> TransactionStatus.Failed
}

internal fun org.cashudevkit.KeySet.toKeySetInfo(): org.cashudevkit.KeySetInfo =
    org.cashudevkit.KeySetInfo(
        id = id,
        unit = unit,
        active = active ?: false,
        inputFeePpk = inputFeePpk,
    )

/** The [detected] network of [mintUrl] (read from its deposit address); its hostname only until detection has run. */
internal fun bitcoinNetworkFor(mintUrl: String, detected: OnchainNetwork?): CdkBitcoinNetwork =
    when (OnchainNetwork.forMintCalls(detected, mintUrl)) {
        OnchainNetwork.Bitcoin -> CdkBitcoinNetwork.BITCOIN
        OnchainNetwork.Signet -> CdkBitcoinNetwork.SIGNET
        OnchainNetwork.Testnet -> CdkBitcoinNetwork.TESTNET
        OnchainNetwork.Regtest -> CdkBitcoinNetwork.REGTEST
    }

internal fun Long.toCdkAmount(): CdkAmount = CdkAmount(toULong())

/** Builds CDK's explicit amount override for amountless Lightning requests. */
internal fun meltOptionsForLightningRequest(
    decoded: PaymentRequestDecodeResult,
    amountSats: Long?,
): CdkMeltOptions? {
    val requestAmountSats = when (decoded) {
        is PaymentRequestDecodeResult.Bolt11 -> decoded.amountSats
        is PaymentRequestDecodeResult.Bolt12 -> decoded.amountSats
        else -> return null
    }
    if (requestAmountSats != null && requestAmountSats > 0L) return null

    val amount = amountSats?.takeIf { it > 0L }
        ?: throw CdkGatewayUnavailable(
            "This Lightning request doesn't include an amount. Enter an amount before requesting a quote.",
        )
    val amountMsat = try {
        Math.multiplyExact(amount, 1_000L)
    } catch (_: ArithmeticException) {
        throw CdkGatewayUnavailable("Amount is too large.")
    }
    return CdkMeltOptions.Amountless(CdkAmount(amountMsat.toULong()))
}
