package com.cashu.me.Views.Send

import com.cashu.me.ui.components.PaymentStatusFacts
import com.cashu.me.ui.components.findActivity
import android.content.Context
import android.content.Intent
import android.nfc.NdefMessage
import android.nfc.NfcAdapter
import android.nfc.Tag
import android.nfc.tech.Ndef
import android.provider.Settings
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Nfc
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Job
import kotlinx.coroutines.CancellationException
import java.util.concurrent.atomic.AtomicBoolean
import com.cashu.me.Core.AppLockManager
import com.cashu.me.Core.Services.ContactlessSpendPolicy
import com.cashu.me.ui.security.findFragmentActivity
import com.cashu.me.Core.Services.NFCPaymentInput
import com.cashu.me.Core.Services.NFCPaymentService
import com.cashu.me.Core.Services.NFCReaderDelegate
import com.cashu.me.Core.WalletManager
import com.cashu.me.Core.Protocols.CurrencyAmount
import com.cashu.me.Core.Protocols.CurrencyRegistry
import com.cashu.me.ui.components.InlineNotice
import com.cashu.me.ui.components.InlineNoticeHost
import com.cashu.me.ui.components.NoticeSeverity
import com.cashu.me.ui.components.PrimaryButton
import com.cashu.me.ui.components.PaymentStatusPhase
import com.cashu.me.ui.components.PaymentStatusScreen
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

/**
 * Android has no system-owned NFC reader sheet, so reader mode renders as a
 * face of the shell's single flow sheet ([com.cashu.me.ui.shell.WalletFlow]).
 * The host blocks swipe/back dismissal while a tag is being read or written
 * via [onDismissLockChanged]; a read Lightning request swaps the sheet content
 * to the Send flow.
 */
@Composable
fun ContactlessPayView(
    walletManager: WalletManager,
    appLockManager: AppLockManager,
    modifier: Modifier = Modifier,
    onLightningRequest: (String) -> Unit,
    onDone: () -> Unit,
    onDismissLockChanged: (Boolean) -> Unit = {},
    onCompactSheetChanged: (Boolean) -> Unit = {},
    /**
     * False while the host sheet is on its way down. The reader stays on so
     * the system doesn't hand the tag to another app, but a read then starts
     * nothing: a payment begun during the close was cancelled when the sheet
     * finished going, with the payer's terminal mid-exchange.
     */
    acceptsReads: () -> Boolean = { true },
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val activity = remember(context) { context.findActivity() }
    val adapter = remember(context) { NfcAdapter.getDefaultAdapter(context) }
    val scope = rememberCoroutineScope()
    val lockState by appLockManager.state.collectAsState()
    var resumed by remember { mutableStateOf(lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) }
    val inFlight = remember { AtomicBoolean(false) }
    var paymentJob by remember { mutableStateOf<Job?>(null) }
    val currentDismissLockChanged by rememberUpdatedState(onDismissLockChanged)
    val currentAcceptsReads by rememberUpdatedState(acceptsReads)
    var nfcEnabled by remember(adapter) { mutableStateOf(adapter?.isEnabled == true) }
    var status by remember { mutableStateOf("Hold the phone near an NFC payment tag.") }
    var error by remember { mutableStateOf<String?>(null) }
    var isProcessing by remember { mutableStateOf(false) }
    var paymentComplete by remember { mutableStateOf(false) }
    var lastPaymentAmount by remember { mutableStateOf<Long?>(null) }
    val service = remember(walletManager, appLockManager, lifecycleOwner) {
        NFCPaymentService(walletManager, ContactlessSpendPolicy.get(context),
            isActive = { lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
                && !appLockManager.state.value.isLocked },
            authenticate = {
                appLockManager.authenticateContactless(context.findFragmentActivity(), "Approve contactless payment")
            },
            showPayment = { status = it; withFrameNanos { } },
        )
    }
    val currentPaymentComplete by rememberUpdatedState(paymentComplete)
    LaunchedEffect(paymentComplete) { onCompactSheetChanged(!paymentComplete) }

    DisposableEffect(lifecycleOwner, adapter) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                resumed = true
                nfcEnabled = adapter?.isEnabled == true
            }
            if (event == Lifecycle.Event.ON_PAUSE) {
                resumed = false
                if (!appLockManager.state.value.isAuthenticating) paymentJob?.cancel()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(lockState.isLocked) {
        if (lockState.isLocked) paymentJob?.cancel()
    }
    DisposableEffect(Unit) {
        onDispose { paymentJob?.cancel() }
    }

    DisposableEffect(activity, adapter, service, nfcEnabled, paymentComplete, resumed, lockState.isLocked) {
        if (activity != null && adapter != null && nfcEnabled && !paymentComplete && resumed && !lockState.isLocked) {
            val flags = (
                NfcAdapter.FLAG_READER_NFC_A or
                    NfcAdapter.FLAG_READER_NFC_B or
                    NfcAdapter.FLAG_READER_NFC_F or
                    NfcAdapter.FLAG_READER_NFC_V or
                    NfcAdapter.FLAG_READER_NFC_BARCODE
                )
            adapter.enableReaderMode(
                activity,
                { tag ->
                    if (!inFlight.compareAndSet(false, true)) return@enableReaderMode
                    scope.launch {
                      paymentJob = coroutineContext[Job]
                      try {
                        if (!currentAcceptsReads()) {
                            // Free the reader for a sheet caught and pulled back up.
                            inFlight.set(false)
                            return@launch
                        }
                        if (!lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
                            || appLockManager.state.value.isLocked || currentPaymentComplete) return@launch
                        isProcessing = true
                        currentDismissLockChanged(true)
                        paymentComplete = false
                        lastPaymentAmount = null
                        error = null
                        runCatching {
                            status = "Reading payment request…"
                            val payload = withContext(Dispatchers.IO) { readFirstNdefPayload(tag) }
                            when (val input = service.decodePaymentInput(payload)) {
                                is NFCPaymentInput.CashuRequest -> {
                                    val amount = input.summary.amount
                                    withContext(Dispatchers.IO) { requireWritableTag(tag) }
                                    service.pay(payload) { token ->
                                        withContext(Dispatchers.IO) {
                                            writeTextRecord(tag, service.tokenRecord(token))
                                        }
                                    }
                                    lastPaymentAmount = amount
                                    paymentComplete = true
                                    status = "Payment sent."
                                }
                                is NFCPaymentInput.LightningRequest -> {
                                    status = "Lightning request found."
                                    onLightningRequest(input.request)
                                }
                            }
                        }.onFailure { failure ->
                            if (failure is CancellationException) throw failure
                            error = failure.message ?: "NFC payment failed."
                            status = "Check History before trying again."
                        }
                      } finally {
                        isProcessing = false
                        currentDismissLockChanged(false)
                      }
                    }
                },
                flags,
                null,
            )
        }
        onDispose {
            if (activity != null && adapter != null) {
                runCatching { adapter.disableReaderMode(activity) }
            }
            currentDismissLockChanged(false)
        }
    }

    ContactlessPayContent(
        availability = when {
            adapter == null -> ContactlessAvailability.Unavailable
            !nfcEnabled -> ContactlessAvailability.Disabled
            else -> ContactlessAvailability.Ready
        },
        status = status,
        error = error,
        isProcessing = isProcessing,
        paymentComplete = paymentComplete,
        lastPaymentAmount = lastPaymentAmount,
        modifier = modifier,
        onOpenNfcSettings = { context.openNfcSettings() },
        onDone = onDone,
    )
}

internal enum class ContactlessAvailability { Unavailable, Disabled, Ready }

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun ContactlessPayContent(
    availability: ContactlessAvailability,
    status: String,
    error: String?,
    isProcessing: Boolean,
    paymentComplete: Boolean,
    lastPaymentAmount: Long?,
    onOpenNfcSettings: () -> Unit,
    onDone: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (paymentComplete) {
        PaymentStatusScreen(
            phase = PaymentStatusPhase.Success,
            title = "Payment sent",
            facts = PaymentStatusFacts(
                amount = lastPaymentAmount?.let {
                    CurrencyAmount(
                        value = it,
                        currency = CurrencyRegistry.currencyForMintUnit("sat"),
                    ).formatted()
                },
            ),
            onDone = onDone,
            modifier = modifier.testTag("contactlessSheetContent"),
        )
        return
    }
    val statusEnterSpec = MaterialTheme.motionScheme.defaultEffectsSpec<Float>()
    val statusExitSpec = MaterialTheme.motionScheme.fastEffectsSpec<Float>()

    Column(
        modifier = modifier
            .fillMaxWidth()
            .testTag("contactlessSheetContent")
            .padding(horizontal = 24.dp)
            .padding(bottom = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(
            text = "Contactless",
            style = MaterialTheme.typography.headlineSmall,
            textAlign = TextAlign.Center,
        )
        Surface(
            modifier = Modifier.size(80.dp),
            shape = CircleShape,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = Icons.Outlined.Nfc,
                    contentDescription = null,
                    modifier = Modifier.size(40.dp),
                    tint = MaterialTheme.colorScheme.onSurface,
                )
            }
        }

        when (availability) {
            ContactlessAvailability.Unavailable ->
                InlineNotice(text = "NFC is not available on this device.", severity = NoticeSeverity.Info)
            ContactlessAvailability.Disabled ->
                InlineNotice(text = "NFC is disabled in system settings.", severity = NoticeSeverity.Caution)
            ContactlessAvailability.Ready ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    // The working indicator and the status line fade/swap
                    // instead of popping per read-stage.
                    AnimatedVisibility(
                        visible = isProcessing,
                        enter = fadeIn(statusEnterSpec),
                        exit = fadeOut(statusExitSpec),
                    ) {
                        LoadingIndicator(modifier = Modifier.size(24.dp))
                    }
                    AnimatedContent(
                        targetState = status,
                        transitionSpec = {
                            fadeIn(statusEnterSpec) togetherWith fadeOut(statusExitSpec)
                        },
                        label = "contactless-status",
                    ) { currentStatus ->
                        Text(
                            text = currentStatus,
                            modifier = Modifier.padding(start = if (isProcessing) 8.dp else 0.dp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
        }

        InlineNoticeHost(text = error, severity = NoticeSeverity.Error)

        when (availability) {
            ContactlessAvailability.Disabled ->
                PrimaryButton("Open NFC settings", onClick = onOpenNfcSettings)
            ContactlessAvailability.Unavailable,
            ContactlessAvailability.Ready -> Unit
        }
    }
}

private fun readFirstNdefPayload(tag: Tag): String {
    val ndef = Ndef.get(tag) ?: error("Tag does not support NDEF.")
    try {
        ndef.connect()
        val message = ndef.ndefMessage ?: ndef.cachedNdefMessage ?: error("No readable data on tag.")
        return NFCReaderDelegate.decodeMessage(message).firstOrNull()
            ?: error("No readable data on tag.")
    } finally {
        runCatching { ndef.close() }
    }
}

private fun writeTextRecord(tag: Tag, record: android.nfc.NdefRecord) {
    val ndef = Ndef.get(tag) ?: error("Tag does not support NDEF.")
    val message = NdefMessage(arrayOf(record))
    try {
        ndef.connect()
        require(ndef.isWritable) { "NFC tag is not writable." }
        require(ndef.maxSize >= message.toByteArray().size) { "NFC tag is too small for payment token." }
        ndef.writeNdefMessage(message)
    } finally {
        runCatching { ndef.close() }
    }
}

private fun requireWritableTag(tag: Tag) {
    val ndef = Ndef.get(tag) ?: error("Tag does not support NDEF.")
    try {
        ndef.connect()
        require(ndef.isWritable) { "NFC tag is not writable." }
    } finally { runCatching { ndef.close() } }
}



private fun Context.openNfcSettings() {
    runCatching { startActivity(Intent(Settings.ACTION_NFC_SETTINGS)) }
        .recoverCatching { startActivity(Intent(Settings.ACTION_WIRELESS_SETTINGS)) }
}
