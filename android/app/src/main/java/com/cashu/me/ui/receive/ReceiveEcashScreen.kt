package com.cashu.me.ui.receive

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Cancel
import androidx.compose.material.icons.outlined.CurrencyBitcoin
import androidx.compose.material.icons.outlined.Payments
import androidx.compose.material.icons.outlined.QrCodeScanner
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import com.cashu.me.ui.theme.quietFade
import com.cashu.me.ui.theme.quietSpec
import kotlinx.coroutines.delay
import com.cashu.me.Core.CashuRequestStore
import com.cashu.me.Core.CashuRequestNostrReadiness
import com.cashu.me.Core.NostrService
import com.cashu.me.Core.SettingsManager
import com.cashu.me.Core.TokenParser
import com.cashu.me.Core.WalletManager
import com.cashu.me.Core.Wallet.userFacingWalletMessage
import com.cashu.me.Core.createNostrCashuRequest
import com.cashu.me.ui.components.settlesBeforePresses
import com.cashu.me.ui.components.CashuTextField
import com.cashu.me.ui.components.FlowSheetTitle
import com.cashu.me.ui.components.GhostButton
import com.cashu.me.ui.components.InlineNotice
import com.cashu.me.ui.components.MethodActionRow
import com.cashu.me.ui.components.NoticeSeverity
import com.cashu.me.ui.components.PaymentStatusPhase
import com.cashu.me.ui.components.PaymentStatusScreen
import com.cashu.me.ui.components.TextButtonContext
import com.cashu.me.ui.send.SendDestinationResolution
import com.cashu.me.ui.send.resolveSendDestination
import com.cashu.me.ui.theme.CashuMotion
import com.cashu.me.ui.theme.CashuTheme
import com.cashu.me.ui.theme.rememberReducedMotion
import com.cashu.me.ui.testing.UiTestTags
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.ImeAction
import com.cashu.me.Core.WalletHaptic
import com.cashu.me.Core.rememberWalletHaptics
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

private const val TYPE_DEBOUNCE_MS = 400L

/** Same words as iOS's Receive for a token that won't decode. */
internal const val UNREADABLE_TOKEN_HINT = "This token can't be read. Check that you copied all of it."

/**
 * The Receive surface — the mirror of [com.cashu.me.ui.send.UnifiedSendScreen]'s
 * input face so Send and Receive read as one system: a paste field ("Paste a
 * Cashu token") over full-width Scan, Ecash, and Bitcoin destination rows.
 *
 * A pasted / scanned bearer *token* opens the full-screen claim page (Send
 * parity); anything else payable (invoice, address, Cashu Request) is really a
 * Send and is handed back to the Send flow. Ecash mints a fresh Cashu Request
 * and opens its QR (no intermediate form — past requests live in History);
 * Bitcoin opens the mint's Lightning / on-chain receive dialog.
 *
 * Home's Receive button lands here directly — there is no receive chooser.
 */
@Composable
fun ReceiveEcashScreen(
    walletManager: WalletManager,
    settingsManager: SettingsManager,
    nostrService: NostrService,
    cashuRequestStore: CashuRequestStore,
    onOpenRequest: (String) -> Unit,
    onClose: () -> Unit,
    onScan: () -> Unit,
    onOpenReceiveToken: (String) -> Unit,
    onSendPayable: (String) -> Unit,
    onReceiveBitcoin: () -> Unit,
    prefilledPayload: String? = null,
    onPrefilledConsumed: () -> Unit = {},
    onCompactSheetChanged: (Boolean) -> Unit = {},
    /** The sheet is on its way down. Typed input does not route meanwhile. */
    sheetClosing: Boolean = false,
    /** Counts closes caught and pulled back up; each one lets typed input route again. */
    sheetReturns: Int = 0,
) {
    val walletState by walletManager.state.collectAsState()
    val hasCustomMethods = walletState.mints.any { mint -> mint.effectiveMintMethods.any { it.isCustom } }
    val clipboard = LocalClipboardManager.current
    val pasteHaptics = rememberWalletHaptics()
    val keyboardController = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current

    var input by remember { mutableStateOf("") }
    var inputHint by remember { mutableStateOf<String?>(null) }
    var requestFailure by remember { mutableStateOf<String?>(null) }
    // Once we've routed away (token → claim, payable → Send) the debounce must
    // not re-fire; reset whenever the field is edited or cleared.
    var routed by remember { mutableStateOf(false) }

    // iOS "New Request": publish a fresh any-amount NUT-18 request over the
    // wallet's Nostr identity and open its inspector — no intermediate form.
    // Keep it mint-agnostic even when an active mint exists; the request detail
    // screen lets the user opt into a specific mint later.
    fun createNewRequest() {
        val readiness = CashuRequestNostrReadiness.current(nostrService, settingsManager)
        val configuration = readiness.requestConfigurationOrNull()
        if (configuration == null) {
            inputHint = (readiness as? CashuRequestNostrReadiness.Blocked)?.recoveryMessage
            return
        }
        inputHint = null
        runCatching {
            val id = com.cashu.me.Models.CashuRequest.newId()
            cashuRequestStore.createNostrCashuRequest(
                id = id,
                amount = null,
                unit = "sat",
                nostrPubkeyHex = configuration.publicKeyHex,
                relays = configuration.relays,
            )
        }.onSuccess { request ->
            requestFailure = null
            onOpenRequest(request.id)
        }.onFailure {
            requestFailure = it.userFacingWalletMessage
        }
    }

    // A token redeems on the full-screen claim page (Send parity); anything else
    // payable is a Send, handed back to the Send flow. Inverts Send's advance().
    fun routeInput(raw: String) {
        val trimmed = raw.trim()
        if (trimmed.isEmpty() || routed) return
        inputHint = null
        // Leaving this sheet takes its keyboard along: the IME belongs to the
        // sheet's window and otherwise hangs over the home screen until the
        // claim page lands, then vanishes in one frame with the window.
        fun leaveWithKeyboardDown() {
            focusManager.clearFocus()
            keyboardController?.hide()
        }
        when (val res = resolveSendDestination(trimmed, walletState.mints)) {
            // A token cut short or mangled stays here with a plain hint,
            // instead of opening the claim page on a decoder error (as iOS).
            is SendDestinationResolution.EcashToken -> if (!TokenParser.decodes(res.token)) {
                inputHint = UNREADABLE_TOKEN_HINT
            } else {
                routed = true
                leaveWithKeyboardDown()
                onOpenReceiveToken(res.token)
            }
            is SendDestinationResolution.Melt,
            is SendDestinationResolution.CashuRequest -> {
                routed = true
                leaveWithKeyboardDown()
                onSendPayable(trimmed)
            }
            SendDestinationResolution.Unrecognized ->
                inputHint = "That doesn't look like a Cashu token. Paste an ecash token to receive."
        }
    }

    // Typing settles for a beat before routing; paste/scan advance immediately.
    // A hand-off asked for while the sheet slides away is dropped, so the pause
    // waits on the close instead: a close that finishes takes this screen with
    // it, and a sheet caught and pulled back up starts the pause again (iOS
    // routes a typed token the same way when a swipe is let go of).
    // A close caught and pulled back up drops the page it was opening
    // (WalletFlowHandoffCoordinator.sheetShown), so the token routes again.
    LaunchedEffect(sheetReturns) { if (sheetReturns > 0) routed = false }

    LaunchedEffect(input, sheetClosing, sheetReturns) {
        val trimmed = input.trim()
        if (trimmed.isEmpty()) {
            inputHint = null
            return@LaunchedEffect
        }
        if (sheetClosing) return@LaunchedEffect
        delay(TYPE_DEBOUNCE_MS)
        routeInput(input)
    }

    LaunchedEffect(prefilledPayload) {
        val pre = prefilledPayload?.takeIf { it.isNotBlank() } ?: return@LaunchedEffect
        input = pre
        routeInput(pre)
        onPrefilledConsumed()
    }

    LaunchedEffect(requestFailure == null) { onCompactSheetChanged(requestFailure == null) }
    val failure = requestFailure
    if (failure != null) {
        Column(
            modifier = Modifier
                .fillMaxHeight()
                .fillMaxWidth()
                .testTag(UiTestTags.ReceiveSheet),
        ) {
            FlowSheetTitle(title = "Receive Ecash")
            PaymentStatusScreen(
                phase = PaymentStatusPhase.Failure,
                title = "Couldn't Create Request",
                detail = failure,
                modifier = Modifier.weight(1f),
                doneLabel = "Try Again",
                onDone = { requestFailure = null },
            )
        }
        return
    }

    Column(
        // Outermost on purpose: the sheet re-anchors to whatever height this
        // reports, so a wrapping token line or the keyboard padding below grows
        // it over the shared-axis duration instead of hopping a line at a time.
        modifier = Modifier
            .animateContentSize(
                animationSpec = tween(CashuMotion.SharedAxisDurationMs, easing = FastOutSlowInEasing),
            )
            .fillMaxWidth()
            .testTag(UiTestTags.ReceiveSheet),
    ) {
        FlowSheetTitle(title = "Receive")
        // Wrap-content — the sheet settles just below Scan · Ecash · Bitcoin
        // (thumb-reachable), matching iOS's content-fit detent and the Send face.
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = CashuTheme.spacing.comfortable)
                .padding(bottom = 52.dp)
                .navigationBarsPadding()
                .imePadding()
                .verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            CashuTextField(
                value = input,
                onValueChange = {
                    input = it
                    inputHint = null
                    routed = false
                },
                // The field's own size animates (outermost), so the rows below
                // slide as a pasted token wraps; the sheet column's animation
                // alone only eased the sheet's bottom edge while they hopped.
                modifier = Modifier
                    .animateContentSize(
                        animationSpec = tween(CashuMotion.SharedAxisDurationMs, easing = FastOutSlowInEasing),
                    )
                    // No padding of its own: the header above and the 24dp below
                    // already give iOS's gaps (12pt under the title, 24pt to the rows).
                    .fillMaxWidth(),
                placeholder = "Paste a Cashu token",
                singleLine = false,
                maxLines = 4,
                // Everything this field takes is plain ASCII on one logical line:
                // the keyboard opens on Latin letters and corrects nothing, and its
                // enter key closes it instead of adding a stray line break.
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.None,
                    autoCorrectEnabled = false,
                    keyboardType = KeyboardType.Ascii,
                    imeAction = ImeAction.Done,
                ),
                // Paste ↔ Clear cross-fade, identical to the Send input face.
                trailingIcon = {
                    AnimatedContent(
                        targetState = input.isNotBlank(),
                        transitionSpec = {
                            quietFade()
                        },
                        label = "input-trailing",
                    ) { hasInput ->
                        // Paste and Clear take each other's spot, so each one
                        // settles first: a double tap on Paste must not clear.
                        if (hasInput) {
                            IconButton(
                                onClick = {
                                    input = ""
                                    inputHint = null
                                    routed = false
                                },
                                modifier = Modifier.settlesBeforePresses(),
                            ) {
                                Icon(Icons.Outlined.Cancel, contentDescription = "Clear")
                            }
                        } else {
                            GhostButton(
                                context = TextButtonContext.Compact,
                                text = "Paste",
                                onClick = {
                                    val clip = clipboard.getText()?.text?.trim().orEmpty()
                                    if (clip.isNotEmpty()) {
                                        input = clip
                                        routeInput(clip)
                                    } else {
                                        // Nothing to paste: a light tick says the
                                        // tap landed (iOS parity), and no notice.
                                        pasteHaptics.perform(WalletHaptic.Selection)
                                    }
                                },
                                modifier = Modifier.settlesBeforePresses(),
                            )
                        }
                    }
                },
            )
            val reduceMotion = rememberReducedMotion()
            AnimatedContent(
                targetState = inputHint,
                transitionSpec = {
                    if (reduceMotion) {
                        quietFade()
                    } else {
                        (fadeIn(quietSpec()) +
                            expandVertically(
                                animationSpec = quietSpec(),
                                expandFrom = Alignment.Top,
                            )) togetherWith
                            (fadeOut(quietSpec()) +
                                shrinkVertically(
                                    animationSpec = quietSpec(),
                                    shrinkTowards = Alignment.Top,
                                ))
                    }
                },
                label = "receive-input-hint",
            ) { hint ->
                if (hint != null) {
                    Column {
                        Spacer(Modifier.height(CashuTheme.spacing.default))
                        InlineNotice(text = hint, severity = NoticeSeverity.Caution)
                    }
                }
            }
            Spacer(Modifier.height(CashuTheme.spacing.section))
            Column(verticalArrangement = Arrangement.spacedBy(CashuTheme.spacing.default)) {
                MethodActionRow(
                    icon = Icons.Outlined.QrCodeScanner,
                    title = "Scan",
                    subtitle = "Scan an ecash token",
                    accessibilityLabel = "Scan. Scan QR code",
                    onClick = onScan,
                )
                MethodActionRow(
                    icon = Icons.Outlined.Payments,
                    title = "Ecash",
                    subtitle = "Create an ecash request",
                    accessibilityLabel = "Ecash. Create a Cashu request",
                    onClick = ::createNewRequest,
                )
                MethodActionRow(
                    icon = if (hasCustomMethods) Icons.Outlined.Payments else Icons.Outlined.CurrencyBitcoin,
                    title = if (hasCustomMethods) "Payment" else "Bitcoin",
                    subtitle = if (hasCustomMethods) "Choose a payment method" else "Lightning or on-chain",
                    accessibilityLabel = if (hasCustomMethods) "Payment. Choose a payment method" else "Bitcoin. Receive over Lightning or on-chain",
                    onClick = onReceiveBitcoin,
                    enabled = walletState.activeMint != null,
                    status = if (walletState.activeMint == null) "Mint needed" else null,
                )
            }
        }
    }
}
