package com.cashu.me.ui.components

import com.cashu.me.Core.PendingTokenClaimCheckResult

/** What TalkBack says for an outcome, as its note reads. */
internal fun PendingTokenClaimCheckResult?.spokenText(): String? = when (this) {
    PendingTokenClaimCheckResult.NotClaimed -> "Status checked. This token has not been claimed yet."
    is PendingTokenClaimCheckResult.Failed -> "Couldn't check status. ${message.text}"
    PendingTokenClaimCheckResult.Claimed, null -> null
}

/** The same outcome as a note after the token's lines (`DetailNotes`). */
internal fun PendingTokenClaimCheckResult?.detailNote(): DetailNote? = when (this) {
    PendingTokenClaimCheckResult.NotClaimed -> DetailNote(
        title = "Status checked",
        text = "This token has not been claimed yet.",
        severity = NoticeSeverity.Info,
    )
    is PendingTokenClaimCheckResult.Failed -> DetailNote(
        title = "Couldn't check status",
        text = message.text,
        severity = NoticeSeverity.Caution,
    )
    PendingTokenClaimCheckResult.Claimed, null -> null
}
