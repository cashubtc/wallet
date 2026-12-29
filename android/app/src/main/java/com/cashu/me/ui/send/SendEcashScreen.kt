package com.cashu.me.ui.send

import android.content.ClipboardManager
import com.cashu.me.format.AmountDisplayContext
import com.cashu.me.format.AmountEntry
import com.cashu.me.format.fiatText
import com.cashu.me.ui.components.inertWhileLeaving
import com.cashu.me.ui.components.PendingTokenClaimNotice
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.spring
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsBottomHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ContentPaste
import androidx.compose.material.icons.outlined.IosShare
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.semantics.AccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.cashu.me.format.AmountFormatter
import com.cashu.me.format.AmountDisplayPrimary
import com.cashu.me.settings.P2PKKeyStore
import com.cashu.me.settings.SettingsManager
import com.cashu.me.ui.components.WalletHaptic
import com.cashu.me.wallet.WalletManager
import com.cashu.me.settings.normalizeP2PKPublicKeyForComparison
import com.cashu.me.settings.normalizeP2PKPublicKeyForSend
import com.cashu.me.ui.components.rememberWalletHaptics
import com.cashu.me.ui.components.ScannerQuickAction
import com.cashu.me.ui.components.SectionHeader
import com.cashu.me.ui.components.AmountEntryHero
import com.cashu.me.ui.components.AmountNote
import com.cashu.me.ui.components.MintPickerSheet
import com.cashu.me.ui.components.AmountEntryMintSelector
import com.cashu.me.ui.components.MintSelectorDirection
import com.cashu.me.ui.components.NoticeSeverity
import com.cashu.me.ui.components.PaymentStatusPhase
import com.cashu.me.ui.components.PaymentStatusScreen
import com.cashu.me.ui.components.NumberPadFooter
import com.cashu.me.ui.components.GhostButton
import com.cashu.me.ui.components.PrimaryButton
import com.cashu.me.ui.components.TextButtonContext
import com.cashu.me.ui.components.QrCard
import com.cashu.me.ui.components.SheetHeader
import com.cashu.me.ui.components.ToolbarIcon
import com.cashu.me.ui.components.TwoFaceScreen
import com.cashu.me.ui.components.UnitPickerSheet
import com.cashu.me.ui.components.neutralActionButtonColors
import com.cashu.me.ui.components.shareText
import com.cashu.me.ui.components.amountHeroHeight
import com.cashu.me.ui.components.entryNoteRoom
import com.cashu.me.ui.components.fittingEntryScale
import com.cashu.me.ui.components.leavingRoomAbove
import com.cashu.me.ui.send.SendEcashFlow.Step
import com.cashu.me.ui.settings.P2PKKeyDisplay
import com.cashu.me.ui.testing.UiTestTags
import com.cashu.me.ui.theme.CashuTheme
import com.cashu.me.ui.theme.quietSpec
import com.cashu.me.ui.theme.statusSwap
import com.cashu.me.ui.theme.AmountScale
import com.cashu.me.ui.components.rememberCopyAction
import com.cashu.me.ui.components.rememberAccessibilityAnnouncer
import com.cashu.me.ui.components.NoteRevealSpec
import com.cashu.me.ui.components.NoteDismissSpec
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

// Inline status icons inside dense rows — smaller than the standard 20dp body icon.
private val CHECKING_PROGRESS_SIZE = 14.dp

// The locked-to block opens and closes without bounce, closing a touch faster
// than it opens (DetailNotes uses the same pair).
private val P2pkChipRevealSpec = spring(
    dampingRatio = Spring.DampingRatioNoBouncy,
    stiffness = Spring.StiffnessMediumLow,
    visibilityThreshold = IntSize.VisibilityThreshold,
)
private val P2pkChipDismissSpec = spring(
    dampingRatio = Spring.DampingRatioNoBouncy,
    stiffness = Spring.StiffnessMedium,
    visibilityThreshold = IntSize.VisibilityThreshold,
)

internal object LockEcashCopy {
    const val Label = "Lock ecash"
    const val Hint = "Lock this ecash to a public key"
    const val InvalidRecipientKey = "That's not a valid public key."
    const val ScanPrompt = "Scan a public key to lock to"
}

/**
 * Entry state parked in the shell while this sheet yields to the full-screen
 * P2PK key scanner, then restored when the flow reopens. Without it the typed
 * amount evaporates on every "Lock ecash" scan.
 */
data class SendEcashDraft(
    val amount: AmountEntry,
    val mintUrl: String?,
    val unit: String?,
    val p2pkOn: Boolean,
    val p2pkInput: String,
)

internal data class P2PKRecipientKeyValidation(
    val normalizedKey: String?,
    val errorMessage: String?,
)

/**
 * The single validation path for every P2PK recipient-key intake: typing,
 * clipboard paste, camera scan, and the wallet's own-key shortcut.
 */
internal fun validateP2PKRecipientKey(raw: String): P2PKRecipientKeyValidation {
    if (raw.isBlank()) return P2PKRecipientKeyValidation(normalizedKey = null, errorMessage = null)

    return runCatching {
        normalizeP2PKPublicKeyForSend(raw)
    }.fold(
        onSuccess = { P2PKRecipientKeyValidation(normalizedKey = it, errorMessage = null) },
        onFailure = {
            P2PKRecipientKeyValidation(
                normalizedKey = null,
                errorMessage = LockEcashCopy.InvalidRecipientKey,
            )
        },
    )
}

@Composable
fun SendEcashScreen(
    walletManager: WalletManager,
    settingsManager: SettingsManager,
    p2pkKeyStore: P2PKKeyStore,
    priceService: com.cashu.me.format.PriceService,
    onClose: () -> Unit,
    onScanP2pk: (SendEcashDraft) -> Unit = {},
    initialDraft: SendEcashDraft? = null,
    prefilledP2pkKey: String? = null,
    onPrefilledP2pkConsumed: () -> Unit = {},
    onDismissLockChanged: (Boolean) -> Unit = {},
) {
    val walletState by walletManager.state.collectAsState()
    val settings by settingsManager.state.collectAsState()
    val priceState by priceService.state.collectAsState()
    val formatter = remember { AmountFormatter() }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val haptics = rememberWalletHaptics()
    val announce = rememberAccessibilityAnnouncer()

    var pickerOpen by remember { mutableStateOf(false) }
    var unitPickerOpen by remember { mutableStateOf(false) }

    val amountDisplay = AmountDisplayContext.of(settings, priceState)
    val flow = remember {
        SendEcashFlow(
            wallet = walletManager,
            scope = scope,
            walletState = { walletState },
            display = amountDisplay,
            draft = initialDraft,
            haptics = haptics::perform,
            announce = announce,
        )
    }
    val activeMint = flow.mint
    val effectiveUnit = flow.unit
    LaunchedEffect(effectiveUnit, amountDisplay) { flow.entryContextChanged(amountDisplay) }
    LaunchedEffect(flow.mintUrl, effectiveUnit) { flow.loadUnitBalance() }

    val lockKey = flow.lockKey
    val primaryP2pkPublicKey = p2pkKeyStore.primaryP2PKKeyInfo()?.publicKey
    val p2pkRecipientIsPrimaryKey = lockKey?.let { recipient ->
        isPrimaryP2pkRecipient(
            recipient = recipient,
            primaryPublicKey = primaryP2pkPublicKey,
        )
    } == true

    // The key scanned (or shortcut-picked) on the shell's full-screen scanner
    // arrives here when the flow reopens — the single validation path judges
    // it, so an invalid code surfaces as the usual inline error.
    LaunchedEffect(prefilledP2pkKey) {
        val key = prefilledP2pkKey?.takeIf { it.isNotBlank() } ?: return@LaunchedEffect
        flow.lockTo(key)
        onPrefilledP2pkConsumed()
    }

    // Generation counts as money-in-motion: block sheet dismissal.
    val sending = flow.isSending
    LaunchedEffect(sending) { onDismissLockChanged(sending) }

    // Dismissal contract: system back = swipe = abandon to the wallet, so the
    // sheet handles it. A generated token completes the flow and closes to the
    // wallet too. Only failure returns to input for another attempt.
    // Swallow back while a token is being generated.
    BackHandler(enabled = sending) {}

    val step = flow.step
    Column(
        modifier = Modifier
            .fillMaxHeight()
            .testTag(UiTestTags.SendEcashScreen),
    ) {
        // A failure that never left the wallet goes back to the amount.
        val canGoBack = (step as? Step.Failed)?.let { it.failure.recovery == null } == true
        SheetHeader(
            title = when (step) {
                is Step.Generated, is Step.Claimed -> "Pending Ecash"
                Step.Input, is Step.Failed -> "Send Ecash"
            },
            navigationIcon = if (canGoBack) Icons.AutoMirrored.Outlined.ArrowBack else Icons.Outlined.Close,
            navigationContentDescription = if (canGoBack) "Back" else "Close",
            onNavigationClick = {
                if (!flow.isSending) {
                    if (canGoBack) flow.returnToInput() else onClose()
                }
            },
            actions = {
                val sent = step.sentEcash
                if (sent != null) {
                    IconButton(onClick = {
                        context.shareText(sent.token, subject = "Cashu token")
                    }) {
                        ToolbarIcon(Icons.Outlined.IosShare, contentDescription = "Share")
                    }
                } else if (step == Step.Input) {
                    // iOS toolbar order: lock, then unit (unit sits to the lock's right).
                    LockEcashToolbarAction(
                        onClick = { onScanP2pk(flow.draft()) },
                    )
                    if (activeMint?.supportsMultipleUnits == true) {
                        // A toolbar action: the shared compact text action.
                        GhostButton(
                            text = effectiveUnit.uppercase(),
                            onClick = { unitPickerOpen = true },
                            context = TextButtonContext.Compact,
                            contentColor = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
            },
        )
        TwoFaceScreen(
            // Claimed fades in over the token's own face, not beside it.
            targetState = step.sentEcash?.let(Step::Generated) ?: step,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            forward = { initial, target -> initial == Step.Input && target != Step.Input },
            label = "send-ecash-face",
        ) { current ->
            when (current) {
                Step.Input -> InputFace(
                    amount = flow.amount,
                    onAmountChange = flow::type,
                    activeMint = activeMint,
                    // One mint means nothing to choose between, so the row drops
                    // its chevron and stops opening a single-row picker.
                    onPickMint = { pickerOpen = true }.takeIf { walletState.mints.size > 1 },
                    onUseMax = flow::useMax,
                    canUseMax = flow.balance > 0L,
                    mintBalance = flow.balance,
                    balanceLoading = flow.isBalanceLoading,
                    // Per-mint spendable balance. No longer rendered in the
                    // selector row — it feeds the row's accessibility label and
                    // the insufficient-balance notice.
                    balanceText = if (flow.isBalanceLoading) {
                        "…"
                    } else {
                        formatter.mintUnitText(flow.balance, effectiveUnit, settings.useBitcoinSymbol)
                    },
                    onFlipEntryPrimary = {
                        settingsManager.setAmountDisplayPrimary(it.rawValue)
                    },
                    sending = sending,
                    errorText = flow.inputError,
                    confirmedP2pkPubkey = lockKey,
                    p2pkRecipientIsPrimaryKey = p2pkRecipientIsPrimaryKey,
                    onEditP2pkRecipient = { onScanP2pk(flow.draft()) },
                    onRemoveP2pkRecipient = flow::removeLock,
                    canSendWithP2pk = flow.isLockReady,
                    onSend = flow::send,
                )

                is Step.Generated, is Step.Claimed -> current.sentEcash?.let { sent ->
                    GeneratedFace(
                        flow = flow,
                        sent = sent,
                        mintName = com.cashu.me.mints.mintDisplayName(sent.mintUrl, walletState.mints),
                        pollingEnabled = settings.checkSentTokens,
                        amountPresentation = paymentConfirmationAmountPresentation(
                            amount = sent.amount,
                            unit = sent.unit,
                            display = amountDisplay,
                            formatter = formatter,
                        ),
                        fiatLabel = formatter.fiatText(sent.amount, sent.unit, amountDisplay),
                        onDone = onClose,
                    )
                }

                is Step.Failed -> if (current.failure.recovery != null) {
                    PendingSendRecoveryContent(
                        current.failure.recovery, walletManager, settingsManager, priceService,
                        // Stopped before sending: back to the entered amount.
                        // After a real attempt, closing keeps it from being sent twice.
                        onDone = { if (current.failure.recovery.preventedNewSend) flow.returnToInput() else onClose() },
                        onWorkingChanged = flow::recoveryIsWorking,
                    )
                } else PaymentStatusScreen(
                    phase = PaymentStatusPhase.Failure,
                    title = "Couldn't Create Ecash",
                    detail = current.failure.message,
                    doneLabel = "Try Again",
                    onDone = flow::returnToInput,
                )
            }
        }
    }

    if (pickerOpen) {
        MintPickerSheet(
            mints = walletState.mints,
            activeMintUrl = flow.mintUrl,
            onSelect = flow::selectMint,
            onDismiss = { pickerOpen = false },
        )
    }

    if (unitPickerOpen) {
        UnitPickerSheet(
            units = activeMint?.units ?: listOf("sat"),
            selectedUnit = effectiveUnit,
            onSelect = flow::selectUnit,
            onDismiss = { unitPickerOpen = false },
        )
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun InputFace(
    amount: AmountEntry,
    onAmountChange: (String) -> Unit,
    activeMint: com.cashu.me.model.MintInfo?,
    onPickMint: (() -> Unit)?,
    onUseMax: () -> Unit,
    canUseMax: Boolean,
    mintBalance: Long,
    balanceLoading: Boolean,
    balanceText: String,
    onFlipEntryPrimary: (AmountDisplayPrimary) -> Unit,
    sending: Boolean,
    errorText: String?,
    confirmedP2pkPubkey: String?,
    p2pkRecipientIsPrimaryKey: Boolean,
    onEditP2pkRecipient: () -> Unit,
    onRemoveP2pkRecipient: () -> Unit,
    canSendWithP2pk: Boolean,
    onSend: () -> Unit,
) {
    val insufficient = !balanceLoading && amount.exceeds(mintBalance)
    val canSend = !amount.isZero && !insufficient && !sending && !balanceLoading && canSendWithP2pk
    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val compactHeight = maxHeight < 600.dp
        val contentWidth = maxWidth - CashuTheme.spacing.comfortable * 2
        val rowGap = if (compactHeight) CashuTheme.spacing.micro else CashuTheme.spacing.default
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = CashuTheme.spacing.comfortable)
                .imePadding(),
            verticalArrangement = Arrangement.spacedBy(rowGap),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
        Spacer(Modifier.height(CashuTheme.spacing.micro))

        val amountColor by animateColorAsState(
            targetValue = if (insufficient) {
                MaterialTheme.colorScheme.onSurfaceVariant
            } else {
                MaterialTheme.colorScheme.onSurface
            },
            animationSpec = quietSpec(),
            label = "amount-color",
        )
        // The mint selector states the available balance, so repeating it in
        // the note would add visual noise.
        val note = when {
            insufficient -> AmountNote("Insufficient balance", NoticeSeverity.Caution)
            errorText != null -> AmountNote(errorText, NoticeSeverity.Error)
            else -> null
        }
        val noteRoom = entryNoteRoom(note, contentWidth)
        // One flexible cell between the mint row and the keypad, the amount
        // centered in it (iOS SendView parity). A note takes the conversion
        // line under the amount, so it never pushes the amount up. Where the
        // cell is short the amount steps down a rung instead of squeezing that
        // line out; a P2PK recipient under it is measured first.
        Column(
            modifier = Modifier.weight(1f, fill = true).fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            BoxWithConstraints(
                modifier = Modifier.weight(1f, fill = false),
                contentAlignment = Alignment.Center,
            ) {
                val entryScale = fittingEntryScale(maxHeight, noteRoom)
                AmountEntryHero(
                    entry = amount,
                    onFlip = onFlipEntryPrimary,
                    scale = entryScale,
                    accessibilityPrefix = "Send amount",
                    color = amountColor,
                    note = note,
                    holdsNoteLine = true,
                )
            }

            // The lock arrives and leaves as a block: its height opens and
            // closes on a spring with no bounce, so the amount above glides to
            // its new centre instead of jumping a row in one frame, and nothing
            // overshoots (Expressive's spatial springs would). Removed, it keeps
            // showing the key it had while it closes, and takes no second press
            // on its X or its row (iOS: the chip's opacity and move on reflow).
            var shownP2pkPubkey by remember { mutableStateOf(confirmedP2pkPubkey) }
            if (confirmedP2pkPubkey != null) shownP2pkPubkey = confirmedP2pkPubkey
            AnimatedVisibility(
                visible = confirmedP2pkPubkey != null,
                enter = fadeIn(MaterialTheme.motionScheme.defaultEffectsSpec()) +
                    expandVertically(P2pkChipRevealSpec, expandFrom = Alignment.Top),
                exit = fadeOut(MaterialTheme.motionScheme.fastEffectsSpec()) +
                    shrinkVertically(P2pkChipDismissSpec, shrinkTowards = Alignment.Top),
                label = "p2pk-recipient",
            ) {
                shownP2pkPubkey?.let { pubkey ->
                    Box(modifier = inertWhileLeaving(), propagateMinConstraints = true) {
                        P2pkRecipientConfirmation(
                            confirmedPubkey = pubkey,
                            recipientIsPrimaryKey = p2pkRecipientIsPrimaryKey,
                            onEditRecipient = onEditP2pkRecipient,
                            onRemoveRecipient = onRemoveP2pkRecipient,
                        )
                    }
                }
            }
        }

        // The selector sits under the amount and over the keypad, not under the
        // toolbar: it qualifies the amount, so it reads as a setting on the way
        // to the action rather than a second header competing with the title.
        // Stays mounted while the token is being minted: removing both rows
        // re-balances the column and drops the hero amount 64dp in a single
        // frame, then pops it back when the face exits. It goes inert while
        // sending rather than losing the picker and Max, which re-centred it.
        if (activeMint != null) {
            AmountEntryMintSelector(
                direction = MintSelectorDirection.Source,
                mint = activeMint,
                balanceText = balanceText,
                onPickMint = onPickMint,
                onUseMax = if (canUseMax) onUseMax else null,
                enabled = !sending,
            )
            Spacer(Modifier.height(CashuTheme.spacing.snug))
        }

        NumberPadFooter(
            amount = amount.raw,
            onAmountChange = onAmountChange,
            decimals = amount.decimals,
            buttonText = if (sending) "Sending…" else "Send",
            onButtonClick = onSend,
            buttonEnabled = canSend,
            buttonLoading = sending,
            buttonModifier = Modifier.testTag(UiTestTags.SendEcashSubmit),
            // The cell's minimum, with the row gap that follows it.
            modifier = Modifier.leavingRoomAbove(amountHeroHeight(AmountScale.Compact) + noteRoom + rowGap),
        )
        }
    }
}

internal enum class P2pkScannerQuickActionKind {
    LockToMyKey,
    PasteKey,
}

internal data class P2pkScannerQuickActionSpec(
    val kind: P2pkScannerQuickActionKind,
    val label: String,
    val resolveKey: () -> String?,
)

internal fun hasClipboardText(
    hasPrimaryClip: Boolean,
    hasTextMimeType: Boolean,
): Boolean = hasPrimaryClip && hasTextMimeType

internal fun hasClipboardTextWithoutReading(
    clipboardManager: ClipboardManager?,
): Boolean {
    if (clipboardManager == null) return false
    val hasPrimaryClip = clipboardManager.hasPrimaryClip()
    val hasTextMime = clipboardManager.primaryClipDescription?.hasMimeType("text/*") == true
    return hasClipboardText(hasPrimaryClip = hasPrimaryClip, hasTextMimeType = hasTextMime)
}

internal fun p2pkScannerQuickActionSpecs(
    showQuickLockToMyKey: Boolean,
    primaryPublicKey: String?,
    hasClipboardText: Boolean,
    readClipboardText: () -> String?,
): List<P2pkScannerQuickActionSpec> = buildList {
    if (showQuickLockToMyKey && primaryPublicKey != null) {
        add(
            P2pkScannerQuickActionSpec(
                kind = P2pkScannerQuickActionKind.LockToMyKey,
                label = "Lock to my key",
                resolveKey = { primaryPublicKey },
            ),
        )
    }
    if (hasClipboardText) {
        add(
            P2pkScannerQuickActionSpec(
                kind = P2pkScannerQuickActionKind.PasteKey,
                label = "Paste key",
                resolveKey = { readClipboardText()?.trim()?.takeIf { it.isNotEmpty() } },
            ),
        )
    }
}

/**
 * Quick actions for the full-screen P2PK key scanner the shell opens on this
 * sheet's behalf — the key shortcuts stay colocated with the flow. A selected
 * key takes the same return path as a scanned one. Uses a metadata-only
 * clipboard presence check on open and reads clipboard text lazily on tap so
 * Android 12+ never pops a paste toast when opening the camera.
 */
@Composable
internal fun rememberP2pkScannerQuickActions(
    settingsManager: SettingsManager,
    p2pkKeyStore: P2PKKeyStore,
    onSelectKey: (String) -> Unit,
): List<ScannerQuickAction> {
    val settings by settingsManager.state.collectAsState()
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val clipboard = LocalClipboardManager.current
    val systemClipboard = remember(context) {
        context.getSystemService(ClipboardManager::class.java)
    }
    val haptics = rememberWalletHaptics()
    val primaryPublicKey = p2pkKeyStore.primaryP2PKKeyInfo()?.publicKey
    var clipboardHasText by remember(systemClipboard) {
        mutableStateOf(hasClipboardTextWithoutReading(systemClipboard))
    }
    DisposableEffect(lifecycleOwner, systemClipboard) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                clipboardHasText = hasClipboardTextWithoutReading(systemClipboard)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    return p2pkScannerQuickActionSpecs(
        showQuickLockToMyKey = settings.showP2PKButtonInDrawer,
        primaryPublicKey = primaryPublicKey,
        hasClipboardText = clipboardHasText,
        readClipboardText = { clipboard.getText()?.text },
    ).map { spec ->
        val icon = when (spec.kind) {
            P2pkScannerQuickActionKind.LockToMyKey -> Icons.Filled.Key
            P2pkScannerQuickActionKind.PasteKey -> Icons.Outlined.ContentPaste
        }
        ScannerQuickAction(spec.label, icon) {
            haptics.perform(WalletHaptic.Selection)
            spec.resolveKey()?.let(onSelectKey)
        }
    }
}

@Composable
internal fun LockEcashToolbarAction(onClick: () -> Unit) {
    val haptics = rememberWalletHaptics()
    IconButton(
        onClick = {
            haptics.perform(WalletHaptic.Selection)
            onClick()
        },
        modifier = Modifier
            .testTag(UiTestTags.LockEcashToggle)
            .semantics {
                this[SemanticsActions.OnClick] = AccessibilityAction(LockEcashCopy.Hint, null)
            },
    ) {
        ToolbarIcon(
            imageVector = Icons.Outlined.Lock,
            contentDescription = LockEcashCopy.Label,
            tint = MaterialTheme.colorScheme.onSurface,
        )
    }
}

internal fun isPrimaryP2pkRecipient(
    recipient: String,
    primaryPublicKey: String?,
): Boolean {
    if (primaryPublicKey == null) return false
    val comparableRecipient = normalizeP2PKPublicKeyForComparison(recipient)
    return normalizeP2PKPublicKeyForComparison(primaryPublicKey) == comparableRecipient
}

@Composable
internal fun P2pkRecipientConfirmation(
    confirmedPubkey: String,
    recipientIsPrimaryKey: Boolean,
    onEditRecipient: () -> Unit,
    onRemoveRecipient: () -> Unit,
) {
    val haptics = rememberWalletHaptics()
    val recipientLabel = if (recipientIsPrimaryKey) "Your key" else P2PKKeyDisplay.shortLabel(confirmedPubkey)
    Surface(
        modifier = Modifier.fillMaxWidth().testTag(UiTestTags.P2pkRecipientConfirmation),
        shape = androidx.compose.foundation.shape.RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .clickable(onClickLabel = "Change the key") {
                        haptics.perform(WalletHaptic.Selection)
                        onEditRecipient()
                    }
                    .semantics { contentDescription = "Locked to public key" },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(30.dp)
                        .background(MaterialTheme.colorScheme.surfaceContainerHighest, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Filled.Lock, null, tint = MaterialTheme.colorScheme.onSurface, modifier = Modifier.size(18.dp))
                }
                Column(Modifier.weight(1f)) {
                    SectionHeader("Locked to")
                    Text(recipientLabel, style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium), color = MaterialTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
                }
            }
            IconButton(onClick = {
                haptics.perform(WalletHaptic.Selection)
                onRemoveRecipient()
            }) {
                Icon(Icons.Outlined.Close, "Remove lock", tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(16.dp))
            }
        }
    }
}

@Composable
private fun GeneratedFace(
    flow: SendEcashFlow,
    sent: SentEcash,
    mintName: String,
    pollingEnabled: Boolean,
    amountPresentation: PaymentConfirmationAmountPresentation,
    fiatLabel: String?,
    onDone: () -> Unit,
) {
    val copyAction = rememberCopyAction()
    LaunchedEffect(sent.token, sent.mintUrl, pollingEnabled) { flow.watchClaim(polls = pollingEnabled) }

    // Claimed resolves to the shared full-screen terminal (iOS parity), with
    // the same Amount/Fee/Mint facts shown while the token is pending. The QR
    // face fades into it instead of hard-cutting.
    AnimatedContent(
        targetState = flow.step is Step.Claimed,
        transitionSpec = { statusSwap() },
        label = "send-ecash-claimed-terminal",
    ) { claimed ->
        if (claimed) {
            val receipt = buildSendEcashReceiptDetails(
                amountLabel = amountPresentation.primary,
                fee = sent.fee,
                unit = sent.unit,
                mintUrl = sent.mintUrl,
            )
            com.cashu.me.ui.components.PaymentStatusScreen(
                phase = com.cashu.me.ui.components.PaymentStatusPhase.Success,
                title = "Claimed",
                successAmount = amountPresentation.primary,
                onDone = onDone,
                rows = {
                    receipt.fee?.let { feeLabel ->
                        com.cashu.me.ui.components.InspectorRow(
                            label = "Fee",
                            value = feeLabel,
                            valueMonospaced = true,
                        )
                    }
                    com.cashu.me.ui.components.InspectorRow(
                        label = "Mint",
                        value = mintName,
                    )
                },
            )
        } else {

    // Scroll region + pinned footer, mirroring iOS (ScrollView with the Copy
    // button outside it) and TransactionDetailScreen's Copy action. Fading
    // out under Claimed, its QR, Copy and Check Status take no taps.
    Column(modifier = Modifier.fillMaxSize().then(inertWhileLeaving())) {
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(
                    horizontal = CashuTheme.spacing.comfortable,
                    vertical = CashuTheme.spacing.comfortable,
                ),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(CashuTheme.spacing.loose),
        ) {
            QrCard(
                content = sent.token,
                shareSubject = "Cashu token",
                confirmationMessage = "Copied ecash token",
            )
            // The amount and its status line share one slot so "Checking…" can
            // grow in and shrink away (with its own gap) when polling starts or
            // gives up; removing it outright hopped the rows below up a line.
            // Only for the automatic check: a manual check already shows its
            // spinner in the Check Status button, and a second line here pushed
            // the rows down, then gave way to the result notice, so they moved
            // twice.
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                PaymentConfirmationAmount(presentation = amountPresentation, generatedReceipt = true)
                AnimatedVisibility(
                    visible = pollingEnabled && flow.isCheckingClaim,
                    // The notes' reveal: it opens on the effects fade and
                    // closes faster than it came, as a note after rows does.
                    enter = fadeIn(MaterialTheme.motionScheme.defaultEffectsSpec()) +
                        expandVertically(NoteRevealSpec),
                    exit = fadeOut(MaterialTheme.motionScheme.fastEffectsSpec()) +
                        shrinkVertically(NoteDismissSpec),
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Spacer(Modifier.height(CashuTheme.spacing.loose))
                        ClaimCheckingRow()
                    }
                }
            }
            if (!pollingEnabled) {
                PendingTokenClaimNotice(flow.claimCheckResult)
            }
            // Detail rows: Fee -> Unit -> Fiat (sat-only) -> Mint (iOS order).
            com.cashu.me.ui.components.DetailRowGroup {
                formatSendEcashFee(sent.fee, sent.unit)?.let { feeLabel ->
                    com.cashu.me.ui.components.InspectorRow(
                        label = "Fee",
                        value = feeLabel,
                        valueMonospaced = true,
                    )
                }
                com.cashu.me.ui.components.InspectorRow(
                    label = "Unit",
                    value = sent.unit.uppercase(),
                )
                if (fiatLabel != null) {
                    com.cashu.me.ui.components.InspectorRow(
                        label = "Fiat",
                        value = fiatLabel,
                        valueMonospaced = true,
                    )
                }
                com.cashu.me.ui.components.InspectorRow(
                    label = "Mint",
                    value = mintName,
                )
            }
        }
        Column(
            modifier = Modifier.padding(
                start = CashuTheme.spacing.comfortable,
                end = CashuTheme.spacing.comfortable,
                top = CashuTheme.spacing.micro,
                bottom = CashuTheme.spacing.comfortable,
            ),
        ) {
            // Gray tonal fill instead of the inverted-ink primary — the analog of
            // iOS's non-prominent glass capsule; adapts to light/dark.
            PrimaryButton(
                text = "Copy",
                onClick = { copyAction.copy(sent.token, "Copied ecash token", label = "Cashu token") },
                colors = neutralActionButtonColors(),
            )
            if (!pollingEnabled) {
                // iOS stacks Copy and Check Status 12pt apart.
                Spacer(Modifier.height(CashuTheme.spacing.default))
                // Keep manual status checks with the pinned actions, rather
                // than inline beneath the QR code.
                PrimaryButton(
                    text = if (flow.isCheckingClaim) "Checking…" else "Check Status",
                    onClick = flow::checkClaimNow,
                    loading = flow.isCheckingClaim,
                    modifier = Modifier.testTag(UiTestTags.SendEcashCheckStatus),
                )
            }
        }
        Spacer(Modifier.windowInsetsBottomHeight(WindowInsets.navigationBars))
    }
        }
    }
}

@Composable
private fun ClaimCheckingRow() {
    Row(
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(CashuTheme.spacing.tight),
    ) {
        LoadingIndicator(
            modifier = Modifier.size(CHECKING_PROGRESS_SIZE),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = "Checking…",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
