package com.cashu.me.history

import com.cashu.me.model.PendingReceiveToken
import com.cashu.me.model.TransactionKind
import com.cashu.me.model.TransactionStatus
import com.cashu.me.model.TransactionType
import com.cashu.me.model.WalletTransaction

/**
 * Unclaimed incoming ecash ("Receive Later" tokens and NUT-18 payments held
 * for approval) has no CDK counterpart until it's claimed, so each entry is
 * its own pending incoming row (iOS TransactionService parity).
 */
internal fun pendingReceiveTokenTransactions(tokens: List<PendingReceiveToken>): List<WalletTransaction> =
    tokens.map { token ->
        WalletTransaction(
            id = token.tokenId,
            amount = token.amount,
            type = TransactionType.Incoming,
            kind = TransactionKind.Ecash,
            dateEpochMillis = token.dateEpochMillis,
            memo = token.memo,
            status = TransactionStatus.Pending,
            statusNote = "Not claimed yet",
            mintUrl = token.mintUrl,
            token = token.token,
            unit = token.unit,
            cashuRequestId = token.cashuRequestId,
            isPendingReceiveToken = true,
        )
    }
