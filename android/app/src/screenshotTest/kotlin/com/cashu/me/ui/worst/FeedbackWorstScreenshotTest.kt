package com.cashu.me.ui.worst

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AccountBalance
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.android.tools.screenshot.PreviewTest
import com.cashu.me.Core.CDK.MeltPaymentRecoveryException
import com.cashu.me.Core.Wallet.walletMessage
import com.cashu.me.Models.CashuRequest
import com.cashu.me.Models.CashuRequestPayment
import com.cashu.me.ui.components.CashuRequestRow
import com.cashu.me.ui.components.ConfirmationToastPill
import com.cashu.me.ui.components.EmptyState
import com.cashu.me.ui.components.InlineNotice
import com.cashu.me.ui.components.NoticeSeverity
import com.cashu.me.ui.components.PaymentStatusPhase
import com.cashu.me.ui.components.PaymentStatusScreen
import com.cashu.me.ui.theme.CashuTheme

// Feedback a mint or the wallet hands back, with demo data beside the worst
// realistic case: a mint's own error sentence (the wallet passes any sentence
// the mint sends through, with no length limit), confirmation toasts at the
// largest text, an empty Home on a small phone, and Cashu Request rows with a
// nine-digit amount. Distinct viewport sizes keep Layoutlib from reusing a
// cached layer.

private const val DemoError = "The mint is temporarily unavailable. Try again."
private const val WorstError =
    "Lightning payment failed: the mint's node could not find a route to the destination " +
        "after 12 attempts (FAILURE_REASON_NO_ROUTE). Your ecash was returned to your wallet."

@Composable
private fun Frame(content: @Composable () -> Unit) {
    CashuTheme(darkTheme = false) {
        Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            content()
        }
    }
}

@PreviewTest
@Preview(name = "payment-failure-worst", widthDp = 390, heightDp = 700)
@Preview(name = "payment-failure-worst-compact-large-text", widthDp = 320, heightDp = 701, fontScale = 2f)
@Composable
fun paymentFailureWorstScreenshot() = Frame {
    PaymentStatusScreen(
        phase = PaymentStatusPhase.Failure,
        title = "Payment failed",
        detail = WorstError,
        doneLabel = "Try Again",
        onDone = {},
    )
}

@PreviewTest
@Preview(name = "payment-failure-demo-compact-large-text", widthDp = 320, heightDp = 702, fontScale = 2f)
@Composable
fun paymentFailureDemoLargeTextScreenshot() = Frame {
    PaymentStatusScreen(
        phase = PaymentStatusPhase.Failure,
        title = "Payment failed",
        detail = DemoError,
        doneLabel = "Try Again",
        onDone = {},
    )
}

// The refunded-payment face keeps both of its actions on screen at the
// largest text on a small phone.
@PreviewTest
@Preview(name = "payment-refunded-compact-large-text", widthDp = 320, heightDp = 703, fontScale = 2f)
@Composable
fun paymentRefundedLargeTextScreenshot() = Frame {
    val message = MeltPaymentRecoveryException("quote", null, unresolved = false).walletMessage
    PaymentStatusScreen(
        phase = PaymentStatusPhase.Failure,
        title = checkNotNull(message.title),
        detail = message.text,
        doneLabel = "Try Again",
        onDone = {},
        failureAlternativeLabel = "Done",
        onFailureAlternative = {},
    )
}

@PreviewTest
@Preview(name = "inline-notice-worst", widthDp = 320, heightDp = 400)
@Preview(name = "inline-notice-worst-large-text", widthDp = 320, heightDp = 900, fontScale = 2f)
@Composable
fun inlineNoticeWorstScreenshot() = Frame {
    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        InlineNotice(text = WorstError, severity = NoticeSeverity.Error)
        InlineNotice(text = WorstError, severity = NoticeSeverity.Error, showsContainer = true)
    }
}

@PreviewTest
@Preview(name = "toast-demo", widthDp = 390, heightDp = 160)
@Preview(name = "toast-worst-compact-large-text", widthDp = 320, heightDp = 420, fontScale = 2f)
@Composable
fun toastScreenshot() = Frame {
    Column(
        modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        ConfirmationToastPill("Copied mint URL")
        ConfirmationToastPill("Copied Lightning address")
    }
}

@PreviewTest
@Preview(name = "home-empty-compact-large-text", widthDp = 320, heightDp = 640, fontScale = 2f)
@Composable
fun homeEmptyWorstScreenshot() = Frame {
    EmptyState(
        icon = Icons.Outlined.AccountBalance,
        title = "Add a mint to get started",
        supporting = "Mints custody your ecash. Add one to begin.",
        actionLabel = "Add mint",
        onAction = {},
        modifier = Modifier.padding(horizontal = 16.dp),
    )
}

private val WaitingRequest = CashuRequest(encoded = "creqA", amount = 2_100, createdAtEpochMillis = 0L)
private val ReceivedRequest = CashuRequest(
    encoded = "creqA",
    createdAtEpochMillis = 0L,
    receivedPayments = listOf(CashuRequestPayment(transactionId = "p", amount = 123_456_789, receivedAtEpochMillis = 0L)),
)

@Composable
private fun RequestRows(primary: String, secondary: String?) = Frame {
    Column {
        CashuRequestRow(
            request = WaitingRequest,
            timestamp = "Yesterday 10:15 PM",
            primaryAmountText = "₿2,100",
            secondaryAmountText = "$1.45",
            onClick = {},
        )
        CashuRequestRow(
            request = ReceivedRequest,
            timestamp = "Dec 30, 2025",
            primaryAmountText = primary,
            secondaryAmountText = secondary,
            onClick = {},
        )
    }
}

@PreviewTest
@Preview(name = "request-rows-demo", widthDp = 390, heightDp = 180)
@Composable
fun requestRowsDemoScreenshot() = RequestRows("₿2,500", "$1.72")

@PreviewTest
@Preview(name = "request-rows-worst", widthDp = 390, heightDp = 181)
@Preview(name = "request-rows-worst-compact", widthDp = 320, heightDp = 260)
@Preview(name = "request-rows-worst-compact-large-text", widthDp = 320, heightDp = 520, fontScale = 2f)
@Composable
fun requestRowsWorstScreenshot() = RequestRows("₿123,456,789", "$85,011.39")
