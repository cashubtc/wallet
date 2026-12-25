package com.cashu.me.ui.receive

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import com.cashu.me.ui.theme.fadeThrough
import com.cashu.me.ui.theme.statusSwap
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource
import com.cashu.me.Core.AmountDisplayPrimary
import com.cashu.me.Core.AmountFormatter
import com.cashu.me.Core.AmountParts
import com.cashu.me.Core.mintDisplayName
import com.cashu.me.Core.PriceService
import com.cashu.me.Core.Protocols.CurrencyAmount
import com.cashu.me.Core.Protocols.CurrencyRegistry
import com.cashu.me.Core.SettingsManager
import com.cashu.me.Core.WalletManager
import com.cashu.me.Models.PendingReceiveToken
import com.cashu.me.ui.components.inertWhileLeaving
import com.cashu.me.ui.components.AmountFlipDisplay
import com.cashu.me.ui.components.AmountHero
import com.cashu.me.ui.components.GhostButton
import com.cashu.me.ui.components.DetailNote
import com.cashu.me.ui.components.DetailNotes
import com.cashu.me.ui.components.NoticeSeverity
import com.cashu.me.ui.components.scrollEndDivider
import com.cashu.me.ui.components.PaymentStatusPhase
import com.cashu.me.ui.components.PaymentStatusScreen
import com.cashu.me.ui.send.ConfirmCautionFace
import com.cashu.me.ui.components.PrimaryButton
import com.cashu.me.ui.components.minHeightWithEndRoom
import com.cashu.me.ui.components.TextButtonContext
import com.cashu.me.ui.components.ToolbarIcon
import com.cashu.me.ui.theme.CashuTheme
import com.cashu.me.ui.theme.AmountScale
import com.cashu.me.ui.testing.UiTestTags

/**
 * Full-screen "Receive Ecash" page — the iOS `ReceiveTokenDetailView`
 * presented via `.fullScreenCover`. Used for every token that arrives from
 * *outside* the paste flow: the scanner, a `cashu:` deep link, or a token
 * pasted into Send. (Pasting inside the Receive sheet keeps the sheet's
 * Review face — iOS parity.)
 *
 * Composition mirrors iOS: X close (top-left, disabled mid-claim), centered
 * "Receive Ecash" title, hero amount with the unit-flip pill, Fee/Mint rows
 * (fee skeleton while the preview loads), Receive CTA + "Receive later", and
 * a full-height claim terminal.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReceiveEcashDetailScreen(
    walletManager: WalletManager,
    settingsManager: SettingsManager,
    priceService: PriceService,
    payload: String,
    onDone: () -> Unit,
    onDismissLockChanged: (Boolean) -> Unit = {},
    claimPendingReceiveToken: suspend (PendingReceiveToken) -> Long =
        walletManager::claimPendingReceiveToken,
    onDeclinePendingReceiveToken: (PendingReceiveToken) -> Unit =
        { walletManager.removePendingReceiveToken(it.tokenId) },
) {
    val settings by settingsManager.state.collectAsState()
    val walletState by walletManager.state.collectAsState()
    val priceState by priceService.state.collectAsState()
    val formatter = remember { AmountFormatter() }
    val scope = rememberCoroutineScope()

    // Parse synchronously so the hero renders on the first frame (iOS parses
    // eagerly in init — no spurious 0 → N roll on mount).
    val parsed = remember(payload) { parseToken(payload) }
    var review by remember(payload) { mutableStateOf<TokenReview?>(null) }
    var isLoadingFee by remember(payload) { mutableStateOf(true) }
    var feeAttempt by remember(payload) { mutableStateOf(0) }
    var status by remember(payload) { mutableStateOf<TokenClaimStatus?>(null) }
    val mintTrust = remember(parsed, walletState.mints) { receiveMintTrust(parsed, walletState.mints) }

    // Fee preview + P2PK lock check land async; the fee row shows the
    // skeleton fill-in until then.
    LaunchedEffect(parsed, feeAttempt) {
        isLoadingFee = true
        val ok = parsed as? TokenParseOutcome.Ok ?: return@LaunchedEffect
        val started = TimeSource.Monotonic.markNow()
        val next = tokenReviewDetails(
            token = ok.token,
            info = ok.info,
            walletManager = walletManager,
            settingsManager = settingsManager,
        )
        // A retry shows "Retrying…" for at least this long, so one that fails at
        // once (offline) reads as a check rather than a flicker, as on iOS. The
        // first load isn't held: it has no button to answer.
        if (feeAttempt > 0) delay(RetryHold - started.elapsedNow())
        review = next
        isLoadingFee = false
    }

    // The shell's overlay BackHandler owns dismissal; it consults this lock.
    LaunchedEffect(status) {
        onDismissLockChanged(status == TokenClaimStatus.Claiming)
    }
    // Belt-and-braces: swallow back directly while the redeem is in flight.
    BackHandler(enabled = status == TokenClaimStatus.Claiming) {}

    fun claim(target: TokenReview) {
        if (status != null || isLoadingFee || !target.canClaim) return
        status = TokenClaimStatus.Claiming
        scope.launch {
            status = claimToken(target, walletManager, claimPendingReceiveToken)
        }
    }

    val heldPayment = walletState.pendingReceiveTokens.firstOrNull {
        it.token == (parsed as? TokenParseOutcome.Ok)?.token && it.isCashuRequestPayment
    }

    // Surface (not a bare Box): the overlay renders outside any Material
    // container, so this also establishes LocalContentColor = onBackground —
    // without it, default content color is black on the dark canvas.
    Surface(
        modifier = Modifier
            .fillMaxSize()
            .testTag(UiTestTags.ReceiveEcashDetail),
        color = MaterialTheme.colorScheme.background,
    ) {
        // One content key for every claim status keeps a single terminal
        // mounted across Claiming → Claimed/Failed (TokenClaimTerminal morphs
        // the spinner into the check/X in place); confirm ↔ terminal fades
        // through instead of hard-cutting (iOS: the full-screen page morphs
        // to PaymentStatusView).
        AnimatedContent(
            targetState = status,
            transitionSpec = { statusSwap() },
            label = "receive-ecash-terminal",
            contentKey = { it != null },
        ) { current ->
            // The confirm face fades out under Claiming and keeps no live
            // controls while it does: a quick tap on Receive later (or
            // Decline) there closed the page on the redeem just started.
            Box(modifier = inertWhileLeaving(), propagateMinConstraints = true) {
                if (current != null) {
                    TokenClaimTerminal(
                        status = current,
                        formatter = formatter,
                        useBitcoinSymbol = settings.useBitcoinSymbol,
                        onDone = onDone,
                        onRetry = { status = null },
                        knownMints = walletState.mints,
                    )
                } else when (parsed) {
                    is TokenParseOutcome.Invalid -> PaymentStatusScreen(
                        phase = PaymentStatusPhase.Failure,
                        title = "Couldn't read token",
                        detail = parsed.message,
                        onDone = onDone,
                    )

                    is TokenParseOutcome.Ok -> ConfirmContent(
                        parsed = parsed,
                        review = review,
                        isLoadingFee = isLoadingFee,
                        formatter = formatter,
                        fiatPrice = if (settings.showFiatBalance) priceState.btcPrice.takeIf { it > 0 } else null,
                        currencyCode = settings.bitcoinPriceCurrency,
                        useBitcoinSymbol = settings.useBitcoinSymbol,
                        amountPrimary = AmountDisplayPrimary.fromRaw(settings.amountDisplayPrimary),
                        onFlipPrimary = { settingsManager.setAmountDisplayPrimary(it.rawValue) },
                        mintTrust = mintTrust,
                        mintName = mintDisplayName(parsed.info.mint, walletState.mints),
                        onClose = onDone,
                        onReceive = { review?.let { target -> claim(target) } },
                        onRetryFee = { isLoadingFee = true; feeAttempt += 1 },
                        fadesFeeOutcome = feeAttempt > 0,
                        secondaryActionText = if (heldPayment != null) "Decline" else "Receive later",
                        onSecondaryAction = {
                            if (heldPayment != null) {
                                onDeclinePendingReceiveToken(heldPayment)
                                onDone()
                            } else {
                                val alreadyPending = walletManager.state.value.pendingReceiveTokens
                                    .any { pending -> pending.token == parsed.token }
                                if (!alreadyPending) {
                                    walletManager.savePendingReceiveToken(pendingReceiveTokenFrom(parsed.token, parsed.info))
                                }
                                onDone()
                            }
                        },
                    )
                }
            }
        }
    }

}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ConfirmContent(
    parsed: TokenParseOutcome.Ok,
    review: TokenReview?,
    isLoadingFee: Boolean,
    formatter: AmountFormatter,
    fiatPrice: Double?,
    currencyCode: String,
    useBitcoinSymbol: Boolean,
    amountPrimary: AmountDisplayPrimary,
    onFlipPrimary: (AmountDisplayPrimary) -> Unit,
    mintTrust: ReceiveMintTrust?,
    mintName: String,
    onClose: () -> Unit,
    onReceive: () -> Unit,
    onRetryFee: () -> Unit,
    secondaryActionText: String,
    onSecondaryAction: () -> Unit,
    // After a Retry the answer fades through (warning to amount, Amount to Fee)
    // instead of cutting. The first load has nothing to fade from.
    fadesFeeOutcome: Boolean = false,
) {
    val info = parsed.info
    val isSatToken = info.unit.equals("sat", ignoreCase = true)
    // Hero shows what claiming will actually credit; until the fee preview
    // lands it shows the gross amount, then rolls to net (keyed digit ticker).
    val fee = review?.fee
    val netAmount = info.amount - (fee ?: 0L).coerceIn(0L, info.amount)
    Column(modifier = Modifier.fillMaxSize()) {
        CenterAlignedTopAppBar(
            title = { Text("Receive Ecash", style = CashuTheme.type.sheetTitle) },
            navigationIcon = {
                IconButton(onClick = onClose) {
                    ToolbarIcon(Icons.Outlined.Close, contentDescription = "Close")
                }
            },
            colors = TopAppBarDefaults.centerAlignedTopAppBarColors(
                containerColor = MaterialTheme.colorScheme.background,
            ),
        )
        // Everything between the bar and the button scrolls once it outgrows the
        // screen (a small phone, the largest font, a long memo with a notice),
        // so the button stays on screen (iOS PayFlowScaffold). While it fits, the
        // weights place it exactly as before.
        // While the details run on below the buttons (a New mint note among
        // them), a hairline over the buttons says so, Material's way. iOS shows
        // them behind its buttons instead (PayFlowScaffold).
        val scroll = rememberScrollState()
        BoxWithConstraints(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .scrollEndDivider(scroll, CashuTheme.colors.canvasDivider),
        ) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(scroll)
                    // Scrolled to the end, the last line (a New mint note) stops
                    // short of Receive rather than on the line over it.
                    .minHeightWithEndRoom(maxHeight, CashuTheme.spacing.section),
            ) {
                // Hero sits in the upper third (iOS PayFlowScaffold proportions).
                Spacer(Modifier.weight(HeroTopWeight))
                // One slot: the warning and the amount fade through each other
                // in place, the warning leaving before the amount arrives (iOS
                // `SharedAxis.fadeThrough`).
                AnimatedContent(
                    targetState = review?.feeFailure,
                    transitionSpec = {
                        if (fadesFeeOutcome) fadeThrough() else (EnterTransition.None togetherWith ExitTransition.None).using(null)
                    },
                    modifier = Modifier.fillMaxWidth(),
                    contentAlignment = Alignment.Center,
                    label = "receive-fee-outcome",
                ) { feeFailure ->
                    if (feeFailure != null) {
                        // Holds still through Retry: only the button says
                        // "Retrying…". Swapping in a spinner flashed it for a
                        // frame when the retry failed at once (offline).
                        Box(Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }) {
                            ConfirmCautionFace(
                                message = feeFailure.title,
                                detail = feeFailure.message,
                            )
                        }
                    } else if (isSatToken) {
                        AmountFlipDisplay(
                            amountSats = netAmount,
                            primary = amountPrimary,
                            onFlip = onFlipPrimary,
                            btcPrice = fiatPrice,
                            currencyCode = currencyCode,
                            useBitcoinSymbol = useBitcoinSymbol,
                            primaryScale = AmountScale.Hero,
                            // Fading out under the fee warning, it no longer
                            // flips on a tap meant for the warning.
                            modifier = Modifier
                                .padding(horizontal = CashuTheme.spacing.page)
                                .then(inertWhileLeaving()),
                        )
                    } else {
                        // Non-sat units render plainly in their own currency — eur is
                        // already fiat, nothing to flip to (iOS parity).
                        AmountHero(
                            parts = AmountParts.parse(
                                CurrencyAmount(
                                    netAmount,
                                    CurrencyRegistry.currencyForMintUnit(info.unit),
                                ).formatted(),
                            ),
                            scale = AmountScale.Hero,
                            rollDigits = true,
                            modifier = Modifier.padding(horizontal = CashuTheme.spacing.page),
                        )
                    }
                }
                Spacer(Modifier.weight(HeroBottomWeight))
                TokenInspectorRows(
                    fadesFeeOutcome = fadesFeeOutcome,
                    info = info,
                    mintName = mintName,
                    fee = fee,
                    feeFailure = review?.feeFailure,
                    p2pkLock = review?.p2pkLock,
                    formatter = formatter,
                    useBitcoinSymbol = useBitcoinSymbol,
                    modifier = Modifier.padding(horizontal = CashuTheme.spacing.comfortable),
                )
                // Whether the mint is new is known from the token, so the note is
                // there from the first frame. Waiting for the fee preview put it in
                // after Receive was live and pushed everything above it up. It stays
                // if the fee fails: the mint is no less new, and the page holds still
                // through Retry. It follows the rows, in their column.
                if (mintTrust != null) {
                    UnknownMintTrustNotice(
                        trust = mintTrust,
                        modifier = Modifier.padding(horizontal = CashuTheme.spacing.comfortable),
                    )
                }
                Spacer(Modifier.weight(FooterWeight))
            }
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = CashuTheme.spacing.comfortable),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            PrimaryButton(
                text = if (review?.feeFailure != null) {
                    if (isLoadingFee) "Retrying…" else "Retry"
                } else "Receive",
                onClick = if (review?.feeFailure != null) onRetryFee else onReceive,
                // The failure stays on screen through a retry, so TalkBack hears
                // the button go to "Retrying…" and back instead.
                modifier = if (review?.feeFailure != null) {
                    Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                } else Modifier,
                // Disabled until the fee/lock preview lands (net amount must be
                // known before committing) and while P2PK-locked to foreign keys.
                enabled = !isLoadingFee && (review?.feeFailure != null || review?.canClaim == true),
                // Neutral capsule, not inverted ink: iOS renders this commit as a
                // .glassButton() frosted capsule, and solid ink stays reserved for
                // the Send/Pay commit. PrimaryButton's default neutral fill is the
                // Android analogue of that glass.
            )
            // iOS: 12pt between Receive and Receive Later.
            Spacer(Modifier.height(CashuTheme.spacing.default))
            GhostButton(
                context = TextButtonContext.Screen,
                text = secondaryActionText,
                onClick = onSecondaryAction,
            )
            Spacer(Modifier.navigationBarsPadding())
        }
    }
}

/** The New mint note after the rows, or nothing for a mint the wallet has. */
@Composable
internal fun UnknownMintTrustNotice(
    trust: ReceiveMintTrust,
    modifier: Modifier = Modifier,
) {
    DetailNotes(notes = listOfNotNull(trust.newMintNote()), modifier = modifier)
}

/** The New mint note, word for word as iOS says it, when the mint is new. */
internal fun ReceiveMintTrust.newMintNote(): DetailNote? = if (showWarning) {
    DetailNote(
        title = "New mint",
        text = "You haven't used $host before. Receiving adds it to your wallet, so only continue if you trust it.",
        severity = NoticeSeverity.Caution,
    )
} else null

// Vertical rhythm of the confirm page (approximates the iOS screenshot:
// hero ~1/3 down, rows mid, CTA bottom-anchored).
private const val HeroTopWeight = 0.8f
/** The least time a fee retry shows "Retrying…"; iOS holds the same. */
private val RetryHold = 500.milliseconds
private const val HeroBottomWeight = 0.6f
private const val FooterWeight = 1.4f
