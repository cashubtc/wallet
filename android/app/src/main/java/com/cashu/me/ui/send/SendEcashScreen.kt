package com.cashu.me.ui.send

import android.content.ClipboardManager
import com.cashu.me.ui.components.inertWhileLeaving
import com.cashu.me.ui.components.PendingTokenClaimNotice
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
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
import com.cashu.me.Core.AmountFormatter
import com.cashu.me.Core.AmountDisplayPrimary
import com.cashu.me.Core.PendingTokenClaimCheckResult
import com.cashu.me.Core.Protocols.CurrencyAmount
import com.cashu.me.Core.Protocols.CurrencyRegistry
import com.cashu.me.Core.SettingsManager
import com.cashu.me.Core.Wallet.isInsufficientBalance
import com.cashu.me.Core.Wallet.userFacingWalletMessage
import com.cashu.me.Core.WalletHaptic
import com.cashu.me.Core.WalletManager
import com.cashu.me.Core.rememberWalletHaptics
import com.cashu.me.Core.runPendingTokenClaimCheck
import com.cashu.me.Models.SendTokenResult
import com.cashu.me.Views.Components.ScannerQuickAction
import com.cashu.me.ui.components.SectionHeader
import com.cashu.me.ui.components.AmountEntryHero
import com.cashu.me.ui.components.AmountFlipDisplay
import com.cashu.me.ui.components.AmountNote
import com.cashu.me.ui.components.AmountNoteLine
import com.cashu.me.ui.components.AmountNoteLinePlaceholder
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
import com.cashu.me.ui.settings.P2PKKeyDisplay
import com.cashu.me.ui.testing.UiTestTags
import com.cashu.me.ui.theme.CashuTheme
import com.cashu.me.ui.theme.quietSpec
import com.cashu.me.ui.theme.statusSwap
import com.cashu.me.ui.theme.AmountScale
import com.cashu.me.Core.PendingSendRecovery
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import com.cashu.me.ui.components.rememberCopyAction
import com.cashu.me.ui.components.rememberAccessibilityAnnouncer
import com.cashu.me.ui.components.spokenText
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
    val amount: String,
    val mintUrl: String?,
    val unit: String?,
    val p2pkOn: Boolean,
    val p2pkInput: String,
)

private sealed interface SendFace {
    data object Input : SendFace

    data class Failure(val detail: String, val recovery: PendingSendRecovery? = null) : SendFace

    // Unit and amount are captured at generation time so the token face keeps
    // rendering correctly after the entry state resets.
    data class Generated(
        val result: SendTokenResult,
        val mintUrl: String,
        val unit: String,
        val amount: Long,
    ) : SendFace
}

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
        SettingsManager.normalizeP2PKPublicKeyForSend(raw)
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
    priceService: com.cashu.me.Core.PriceService,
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

    var face: SendFace by remember { mutableStateOf(SendFace.Input) }
    var amount by remember { mutableStateOf(initialDraft?.amount ?: "") }
    var sending by remember { mutableStateOf(false) }
    var sendGeneration by remember { mutableStateOf(0L) }
    var errorText by remember { mutableStateOf<String?>(null) }
    var pickerOpen by remember { mutableStateOf(false) }
    var selectedMintUrl by remember { mutableStateOf(initialDraft?.mintUrl) }
    var unitPickerOpen by remember { mutableStateOf(false) }
    var selectedUnit by remember { mutableStateOf(initialDraft?.unit) }
    var nonSatBalance by remember { mutableStateOf<Long?>(null) }
    var p2pkOn by remember { mutableStateOf(initialDraft?.p2pkOn ?: false) }
    var p2pkInput by remember { mutableStateOf(initialDraft?.p2pkInput ?: "") }

    val activeMintUrl = selectedMintUrl ?: walletState.activeMint?.url
    val activeMint = walletState.mints.firstOrNull { it.url == activeMintUrl } ?: walletState.activeMint

    // Effective send unit: explicit pick when the mint offers it, else the
    // default unit that actually holds balance (a USD-only wallet opens on USD).
    val effectiveUnit = run {
        val units = activeMint?.units ?: listOf("sat")
        val explicit = selectedUnit?.takeIf { units.contains(it) }
        explicit ?: run {
            fun holdsBalance(unit: String): Boolean = if (unit.equals("sat", ignoreCase = true)) {
                (activeMint?.balance ?: 0L) > 0L
            } else {
                (walletState.balancesByUnit[unit] ?: 0L) > 0L
            }
            val fallback = activeMint?.defaultUnit ?: "sat"
            if (holdsBalance(fallback)) fallback
            else units.firstOrNull(::holdsBalance) ?: fallback
        }
    }
    val currency = CurrencyRegistry.currencyForMintUnit(effectiveUnit)
    val isSatUnit = effectiveUnit.equals("sat", ignoreCase = true)
    val entryFiatPrice = priceState.btcPrice.takeIf {
        settings.showFiatBalance && it > 0
    }
    val amountEntryContext = SendEcashAmountEntry.context(
        unit = effectiveUnit,
        unitDecimals = currency.decimals,
        preferredPrimary = settings.amountDisplayPrimary,
        btcPrice = entryFiatPrice ?: 0.0,
        fiatCurrencyCode = priceState.currencyCode,
    )
    var previousAmountEntryContext by remember { mutableStateOf(amountEntryContext) }
    val amountValue = amountEntryContext.amountBaseUnits(amount)

    // Per-(mint, unit) spendable balance. Sat answers from cache; non-sat loads
    // through the CDK unit wallet on demand.
    LaunchedEffect(activeMintUrl, effectiveUnit) {
        nonSatBalance = null
        if (!isSatUnit && activeMintUrl != null) {
            nonSatBalance = walletManager.unitBalance(activeMintUrl, effectiveUnit)
        }
    }
    val mintBalance = if (isSatUnit) activeMint?.balance ?: 0L else nonSatBalance ?: 0L
    val balanceLoading = !isSatUnit && nonSatBalance == null

    // Re-express a live sat amount when fiat entry becomes available or the
    // saved primary changes. The conversion boundary preserves its sat value.
    LaunchedEffect(amountEntryContext) {
        amount = SendEcashAmountEntry.convert(
            raw = amount,
            from = previousAmountEntryContext,
            to = amountEntryContext,
        )
        previousAmountEntryContext = amountEntryContext
    }

    // Scan, paste, and the own-key shortcut all update [p2pkInput], so
    // normalization and error copy cannot diverge by source.
    val p2pkValidation = remember(p2pkInput) { validateP2PKRecipientKey(p2pkInput) }
    val validatedP2pkPubkey = p2pkValidation.normalizedKey.takeIf { p2pkOn }
    val primaryP2pkPublicKey = settingsManager.primaryP2PKKeyInfo()?.publicKey
    val p2pkRecipientIsPrimaryKey = validatedP2pkPubkey?.let { recipient ->
        isPrimaryP2pkRecipient(
            recipient = recipient,
            primaryPublicKey = primaryP2pkPublicKey,
        )
    } == true
    fun selectP2pkRecipient(raw: String) {
        val validation = validateP2PKRecipientKey(raw)
        val normalized = validation.normalizedKey
        if (normalized != null) {
            p2pkInput = normalized
            p2pkOn = true
            errorText = null
            haptics.perform(WalletHaptic.Success)
        } else {
            errorText = validation.errorMessage ?: LockEcashCopy.InvalidRecipientKey
            haptics.perform(WalletHaptic.Error)
        }
    }

    // The key scanned (or shortcut-picked) on the shell's full-screen scanner
    // arrives here when the flow reopens — the single validation path judges
    // it, so an invalid code surfaces as the usual inline error.
    LaunchedEffect(prefilledP2pkKey) {
        val key = prefilledP2pkKey?.takeIf { it.isNotBlank() } ?: return@LaunchedEffect
        selectP2pkRecipient(key)
        onPrefilledP2pkConsumed()
    }

    fun currentDraft() = SendEcashDraft(
        amount = amount,
        mintUrl = selectedMintUrl,
        unit = selectedUnit,
        p2pkOn = p2pkOn,
        p2pkInput = p2pkInput,
    )

    // Generation counts as money-in-motion: block sheet dismissal.
    LaunchedEffect(sending) { onDismissLockChanged(sending) }

    // Dismissal contract: system back = swipe = abandon to the wallet, so the
    // sheet handles it. A generated token completes the flow and closes to the
    // wallet too. Only failure returns to input for another attempt.
    // Swallow back while a token is being generated.
    BackHandler(enabled = sending) {}

    Column(
        modifier = Modifier
            .fillMaxHeight()
            .testTag(UiTestTags.SendEcashScreen),
    ) {
        SheetHeader(
            title = when (face) {
                SendFace.Input -> "Send Ecash"
                is SendFace.Generated -> "Pending Ecash"
                is SendFace.Failure -> "Send Ecash"
            },
            navigationIcon = if ((face as? SendFace.Failure)?.recovery == null && face is SendFace.Failure) {
                Icons.AutoMirrored.Outlined.ArrowBack
            } else {
                Icons.Outlined.Close
            },
            navigationContentDescription = if ((face as? SendFace.Failure)?.recovery == null && face is SendFace.Failure) "Back" else "Close",
            onNavigationClick = {
                if (!sending) when (face) {
                    SendFace.Input -> onClose()
                    is SendFace.Generated -> onClose()
                    is SendFace.Failure -> if ((face as SendFace.Failure).recovery != null) onClose() else { face = SendFace.Input }
                }
            },
            actions = {
                val current = face
                if (current is SendFace.Generated) {
                    IconButton(onClick = {
                        context.shareText(current.result.token, subject = "Cashu token")
                    }) {
                        ToolbarIcon(Icons.Outlined.IosShare, contentDescription = "Share")
                    }
                } else if (current is SendFace.Input) {
                    // iOS toolbar order: lock, then unit (unit sits to the lock's right).
                    LockEcashToolbarAction(
                        onClick = { onScanP2pk(currentDraft()) },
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
            targetState = face,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            forward = { initial, target ->
                initial is SendFace.Input &&
                    (target is SendFace.Generated || target is SendFace.Failure)
            },
            label = "send-ecash-face",
        ) { current ->
            when (current) {
                is SendFace.Input -> InputFace(
                    amount = amount,
                    onAmountChange = {
                        amount = it
                        errorText = null
                    },
                    activeMint = activeMint,
                    // One mint means nothing to choose between, so the row drops
                    // its chevron and stops opening a single-row picker.
                    onPickMint = { pickerOpen = true }.takeIf { walletState.mints.size > 1 },
                    onUseMax = {
                        if (mintBalance > 0L) {
                            amount = amountEntryContext.maxRawForBalance(mintBalance)
                        }
                    },
                    canUseMax = mintBalance > 0L,
                    amountValue = amountValue,
                    mintBalance = mintBalance,
                    balanceLoading = balanceLoading,
                    // Per-mint spendable balance. No longer rendered in the
                    // selector row — it feeds the row's accessibility label and
                    // the insufficient-balance notice.
                    balanceText = when {
                        balanceLoading -> "…"
                        isSatUnit -> formatter.formatWalletSats(mintBalance, settings.useBitcoinSymbol)
                        else -> CurrencyAmount(mintBalance, currency).formatted()
                    },
                    isSatUnit = isSatUnit,
                    unit = effectiveUnit,
                    amountSats = amountValue,
                    entryPrimary = amountEntryContext.satEntry.primary,
                    onFlipEntryPrimary = {
                        settingsManager.setAmountDisplayPrimary(it.rawValue)
                    },
                    btcPrice = entryFiatPrice,
                    useBitcoinSymbol = settings.useBitcoinSymbol,
                    formatter = formatter,
                    decimals = amountEntryContext.keypadDecimals,
                    fiatCurrencyCode = priceState.currencyCode,
                    sending = sending,
                    errorText = errorText,
                    confirmedP2pkPubkey = validatedP2pkPubkey,
                    p2pkRecipientIsPrimaryKey = p2pkRecipientIsPrimaryKey,
                    onEditP2pkRecipient = { onScanP2pk(currentDraft()) },
                    onRemoveP2pkRecipient = {
                        p2pkInput = ""
                        p2pkOn = false
                        errorText = null
                    },
                    canSendWithP2pk = !p2pkOn || validatedP2pkPubkey != null,
                    onSend = {
                        val mintUrl = activeMintUrl ?: walletState.activeMint?.url
                        if (mintUrl == null) {
                            errorText = "Add a mint first."
                            return@InputFace
                        }
                        if (amountValue <= 0L) {
                            errorText = "Enter an amount."
                            return@InputFace
                        }
                        if (p2pkOn && validatedP2pkPubkey == null) {
                            errorText = LockEcashCopy.InvalidRecipientKey
                            return@InputFace
                        }
                        if (sending) return@InputFace
                        val generation = ++sendGeneration
                        sending = true
                        scope.launch {
                            try {
                                val result = walletManager.sendTokens(
                                    amount = amountValue,
                                    // iOS Send Ecash has no memo field — always nil.
                                    memo = null,
                                    p2pkPubkey = validatedP2pkPubkey,
                                    mintUrl = mintUrl,
                                    unit = effectiveUnit,
                                )
                                if (sendGeneration == generation) {
                                    face = SendFace.Generated(result, mintUrl, effectiveUnit, amountValue)
                                    amount = ""
                                }
                            } catch (t: Throwable) {
                                if (t is CancellationException) throw t
                                if (sendGeneration == generation) {
                                    val detail = if (t.isInsufficientBalance && amountValue <= mintBalance) {
                                        // The balance covers the amount, but the
                                        // swap that makes change for it carries a
                                        // fee the remainder can't absorb — the
                                        // plain "Not enough balance." reads as a
                                        // wallet bug when the user typed exactly
                                        // what the screen says they hold.
                                        "Not enough balance to cover the mint fee. Try Send Max."
                                    } else {
                                        t.userFacingWalletMessage
                                    }
                                    errorText = null
                                    face = SendFace.Failure(detail, t as? PendingSendRecovery)
                                }
                            } finally {
                                if (sendGeneration == generation) {
                                    sending = false
                                }
                            }
                        }
                    },
                )

                is SendFace.Generated -> GeneratedFace(
                    walletManager = walletManager,
                    result = current.result,
                    mintUrl = current.mintUrl,
                    mintName = com.cashu.me.Core.mintDisplayName(current.mintUrl, walletState.mints),
                    unit = current.unit,
                    pollingEnabled = settings.checkSentTokens,
                    amountPresentation = paymentConfirmationAmountPresentation(
                        amount = current.amount,
                        unit = current.unit,
                        preferredPrimary = settings.amountDisplayPrimary,
                        showFiat = settings.showFiatBalance,
                        btcPrice = priceState.btcPrice,
                        currencyCode = priceState.currencyCode,
                        useBitcoinSymbol = settings.useBitcoinSymbol,
                        formatter = formatter,
                    ),
                    fiatLabel = if (current.unit.equals("sat", ignoreCase = true) &&
                        settings.showFiatBalance && priceState.btcPrice > 0
                    ) {
                        formatter.formatFiat(
                            current.amount,
                            priceState.btcPrice,
                            priceState.currencyCode,
                        )
                    } else {
                        null
                    },
                    onDone = onClose,
                )

                is SendFace.Failure -> if (current.recovery != null) {
                    PendingSendRecoveryContent(
                        current.recovery, walletManager, settingsManager, priceService,
                        // Stopped before sending: back to the entered amount.
                        // After a real attempt, closing keeps it from being sent twice.
                        onDone = { if (current.recovery.preventedNewSend) face = SendFace.Input else onClose() },
                        onWorkingChanged = { sending = it },
                    )
                } else PaymentStatusScreen(
                    phase = PaymentStatusPhase.Failure,
                    title = "Couldn't Create Ecash",
                    detail = current.detail,
                    doneLabel = "Try Again",
                    onDone = { face = SendFace.Input },
                )
            }
        }
    }

    if (pickerOpen) {
        MintPickerSheet(
            mints = walletState.mints,
            activeMintUrl = activeMintUrl,
            onSelect = { mint ->
                mint?.let { selectedMintUrl = it.url }
                selectedUnit = null
                amount = ""
                nonSatBalance = null
                errorText = null
            },
            onDismiss = { pickerOpen = false },
        )
    }

    if (unitPickerOpen) {
        UnitPickerSheet(
            units = activeMint?.units ?: listOf("sat"),
            selectedUnit = effectiveUnit,
            onSelect = {
                val changedUnit = it != effectiveUnit
                selectedUnit = it
                if (changedUnit) {
                    amount = ""
                    nonSatBalance = null
                    errorText = null
                }
            },
            onDismiss = { unitPickerOpen = false },
        )
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun InputFace(
    amount: String,
    onAmountChange: (String) -> Unit,
    activeMint: com.cashu.me.Models.MintInfo?,
    onPickMint: (() -> Unit)?,
    onUseMax: () -> Unit,
    canUseMax: Boolean,
    amountValue: Long,
    mintBalance: Long,
    balanceLoading: Boolean,
    balanceText: String,
    isSatUnit: Boolean,
    unit: String,
    amountSats: Long,
    entryPrimary: AmountDisplayPrimary,
    onFlipEntryPrimary: (AmountDisplayPrimary) -> Unit,
    btcPrice: Double?,
    useBitcoinSymbol: Boolean,
    formatter: AmountFormatter,
    decimals: Int,
    fiatCurrencyCode: String,
    sending: Boolean,
    errorText: String?,
    confirmedP2pkPubkey: String?,
    p2pkRecipientIsPrimaryKey: Boolean,
    onEditP2pkRecipient: () -> Unit,
    onRemoveP2pkRecipient: () -> Unit,
    canSendWithP2pk: Boolean,
    onSend: () -> Unit,
) {
    val canSend = amountValue in 1..mintBalance && !sending && !balanceLoading && canSendWithP2pk
    val insufficient = !balanceLoading && amountValue > 0 && amountValue > mintBalance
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
                if (isSatUnit) {
                    AmountFlipDisplay(
                        amountSats = amountSats,
                        primary = entryPrimary,
                        onFlip = onFlipEntryPrimary,
                        btcPrice = btcPrice,
                        currencyCode = fiatCurrencyCode,
                        useBitcoinSymbol = useBitcoinSymbol,
                        entryRaw = amount,
                        entryScale = entryScale,
                        primaryAccessibilityPrefix = "Send amount",
                        color = amountColor,
                        note = note,
                        holdsNoteLine = true,
                    )
                } else {
                    // A unit with no conversion keeps the line for its notes.
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(CashuTheme.spacing.default),
                    ) {
                        AmountEntryHero(
                            entryRaw = amount,
                            isSat = false,
                            unit = unit,
                            useBitcoinSymbol = useBitcoinSymbol,
                            formatter = formatter,
                            color = amountColor,
                            scale = entryScale,
                        )
                        if (note != null) AmountNoteLine(note) else AmountNoteLinePlaceholder()
                    }
                }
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
            amount = amount,
            onAmountChange = onAmountChange,
            decimals = decimals,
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
    val primaryPublicKey = settingsManager.primaryP2PKKeyInfo()?.publicKey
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
    val comparableRecipient = SettingsManager.normalizeP2PKPublicKeyForComparison(recipient)
    return SettingsManager.normalizeP2PKPublicKeyForComparison(primaryPublicKey) == comparableRecipient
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
    walletManager: com.cashu.me.Core.WalletManager,
    result: SendTokenResult,
    mintUrl: String,
    mintName: String,
    unit: String,
    pollingEnabled: Boolean,
    amountPresentation: PaymentConfirmationAmountPresentation,
    fiatLabel: String?,
    onDone: () -> Unit,
) {
    val copyAction = rememberCopyAction()
    val scope = rememberCoroutineScope()
    var claimState: ClaimState by remember(result.token) { mutableStateOf(ClaimState.Pending) }
    val announce = rememberAccessibilityAnnouncer()
    var manualCheckResult: PendingTokenClaimCheckResult? by remember(result.token) {
        mutableStateOf(null)
    }
    // Poll the mint to detect when the recipient redeems the token. Mirrors
    // iOS startClaimPolling: the spinner shows for the whole watch session
    // (flipping Pending↔Checking per probe made the row flicker), and intervals
    // back off 5s → 15s until claimed or the screen leaves composition.
    LaunchedEffect(result.token, mintUrl, pollingEnabled) {
        if (!pollingEnabled) {
            if (claimState != ClaimState.Claimed) claimState = ClaimState.Pending
            return@LaunchedEffect
        }
        claimState = ClaimState.Checking
        var interval = 5_000L
        while (true) {
            delay(interval)
            // A spent proof moves the tracked token to Claimed. Probe failures
            // keep Checking and the automatic watcher keeps trying.
            when (checkGeneratedTokenClaim(walletManager, result.token, mintUrl)) {
                PendingTokenClaimCheckResult.Claimed -> {
                    claimState = ClaimState.Claimed
                    return@LaunchedEffect
                }
                PendingTokenClaimCheckResult.NotClaimed -> Unit
                is PendingTokenClaimCheckResult.Failed -> Unit
            }
            interval = (interval + 1_000L).coerceAtMost(15_000L)
        }
    }

    // Claimed resolves to the shared full-screen terminal (iOS parity), with
    // the same Amount/Fee/Mint facts shown while the token is pending. The QR
    // face fades into it instead of hard-cutting.
    AnimatedContent(
        targetState = claimState == ClaimState.Claimed,
        transitionSpec = { statusSwap() },
        label = "send-ecash-claimed-terminal",
    ) { claimed ->
        if (claimed) {
            val receipt = buildSendEcashReceiptDetails(
                amountLabel = amountPresentation.primary,
                fee = result.fee,
                unit = unit,
                mintUrl = mintUrl,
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
                content = result.token,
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
                    visible = pollingEnabled && claimState == ClaimState.Checking,
                    // The notes' reveal: it opens on the effects fade and
                    // closes faster than it came, as a note after rows does.
                    enter = fadeIn(MaterialTheme.motionScheme.defaultEffectsSpec()) +
                        expandVertically(NoteRevealSpec),
                    exit = fadeOut(MaterialTheme.motionScheme.fastEffectsSpec()) +
                        shrinkVertically(NoteDismissSpec),
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Spacer(Modifier.height(CashuTheme.spacing.loose))
                        ClaimStatusRow(claimState = ClaimState.Checking)
                    }
                }
            }
            if (!pollingEnabled) {
                PendingTokenClaimNotice(manualCheckResult)
            }
            // Detail rows: Fee -> Unit -> Fiat (sat-only) -> Mint (iOS order).
            Column(modifier = Modifier.fillMaxWidth()) {
                formatSendEcashFee(result.fee, unit)?.let { feeLabel ->
                    com.cashu.me.ui.components.InspectorRow(
                        label = "Fee",
                        value = feeLabel,
                        valueMonospaced = true,
                    )
                }
                com.cashu.me.ui.components.InspectorRow(
                    label = "Unit",
                    value = unit.uppercase(),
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
                onClick = { copyAction.copy(result.token, "Copied ecash token", label = "Cashu token") },
                colors = neutralActionButtonColors(),
            )
            if (!pollingEnabled) {
                // iOS stacks Copy and Check Status 12pt apart.
                Spacer(Modifier.height(CashuTheme.spacing.default))
                // Keep manual status checks with the pinned actions, rather
                // than inline beneath the QR code.
                PrimaryButton(
                    text = if (claimState == ClaimState.Checking) "Checking…" else "Check Status",
                    onClick = {
                        claimState = ClaimState.Checking
                        // The last result stays on screen until the new one
                        // arrives, so nothing hops while the check runs.
                        scope.launch {
                            val outcome = checkGeneratedTokenClaim(
                                walletManager = walletManager,
                                token = result.token,
                                mintUrl = mintUrl,
                            )
                            if (outcome == manualCheckResult) outcome.spokenText()?.let(announce)
                            manualCheckResult = outcome
                            // The watcher may have seen the claim while this
                            // check was out: its late "not yet" must not take
                            // the Claimed receipt back to the token.
                            if (claimState != ClaimState.Claimed) {
                                claimState = if (outcome == PendingTokenClaimCheckResult.Claimed) {
                                    ClaimState.Claimed
                                } else {
                                    ClaimState.Pending
                                }
                            }
                        }
                    },
                    loading = claimState == ClaimState.Checking,
                    modifier = Modifier.testTag(UiTestTags.SendEcashCheckStatus),
                )
            }
        }
        Spacer(Modifier.windowInsetsBottomHeight(WindowInsets.navigationBars))
    }
        }
    }
}

private enum class ClaimState { Pending, Checking, Claimed }

@Composable
private fun ClaimStatusRow(
    claimState: ClaimState,
    modifier: Modifier = Modifier,
) {
    AnimatedContent(
        targetState = claimState,
        modifier = modifier.semantics { liveRegion = LiveRegionMode.Polite },
        transitionSpec = { fadeIn(tween(220)) togetherWith fadeOut(tween(220)) },
        label = "claim-state",
    ) { state ->
        when (state) {
            ClaimState.Pending -> Unit
            ClaimState.Checking -> {
                Row(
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
            ClaimState.Claimed -> Unit
        }
    }
}

private suspend fun checkGeneratedTokenClaim(
    walletManager: WalletManager,
    token: String,
    mintUrl: String,
): PendingTokenClaimCheckResult = runPendingTokenClaimCheck {
    // CDK flips the send transaction to completed when the mint reports the
    // proofs spent; the token-string probe covers tokens this install did not
    // send itself (iOS SendView parity).
    walletManager.checkSentTokenClaim(token, mintUrl)
}
