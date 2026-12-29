package com.cashu.me.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import com.cashu.me.wallet.PendingTokenClaimCheckResult

/** Under the amount on Send's token screen, before its rows. */
@Composable
internal fun PendingTokenClaimNotice(outcome: PendingTokenClaimCheckResult?) {
    val announcement = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
    when (outcome) {
        PendingTokenClaimCheckResult.NotClaimed -> InlineNotice(
            text = "Status checked",
            detail = "This token has not been claimed yet.",
            severity = NoticeSeverity.Info,
            modifier = announcement,
        )
        is PendingTokenClaimCheckResult.Failed -> InlineNotice(
            text = "Couldn't check status",
            detail = outcome.message.text,
            modifier = announcement,
            severity = NoticeSeverity.Caution,
        )
        PendingTokenClaimCheckResult.Claimed, null -> Unit
    }
}

/** What TalkBack says for an outcome, as the notice reads it. */
internal fun PendingTokenClaimCheckResult?.spokenText(): String? = when (this) {
    PendingTokenClaimCheckResult.NotClaimed -> "Status checked. This token has not been claimed yet."
    is PendingTokenClaimCheckResult.Failed -> "Couldn't check status. ${message.text}"
    PendingTokenClaimCheckResult.Claimed, null -> null
}

/** The same outcome as a note after a receipt's rows (`DetailNotes`). */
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
