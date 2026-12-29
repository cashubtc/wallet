package com.cashu.me.ui.send

import com.cashu.me.format.AmountFormatter
import com.cashu.me.mints.shortenMintUrl

internal data class SendEcashReceiptDetails(
    val amount: String,
    val fee: String?,
    val mint: String,
)

internal fun buildSendEcashReceiptDetails(
    amountLabel: String,
    fee: Long,
    unit: String,
    mintUrl: String,
): SendEcashReceiptDetails = SendEcashReceiptDetails(
    amount = amountLabel,
    fee = formatSendEcashFee(fee, unit),
    mint = shortenMintUrl(mintUrl),
)

internal fun formatSendEcashFee(fee: Long, unit: String): String? =
    fee.takeIf { it > 0L }?.let { AmountFormatter().mintUnitText(it, unit, useBitcoinSymbol = false) }
