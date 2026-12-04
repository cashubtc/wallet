package com.cashu.me.ui.receive

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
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
import com.cashu.me.ui.theme.statusSwap
import kotlinx.coroutines.launch
import com.cashu.me.Core.AmountDisplayPrimary
import com.cashu.me.Core.AmountFormatter
import com.cashu.me.Core.AmountParts
import com.cashu.me.Core.mintDisplayName
import com.cashu.me.Core.PriceService
import com.cashu.me.Core.Protocols.CurrencyAmount
import com.cashu.me.Core.Protocols.CurrencyRegistry
import com.cashu.me.Core.SettingsManager
import com.cashu.me.Core.TimeLock
import com.cashu.me.Core.WalletManager
import com.cashu.me.Models.PendingReceiveToken
import com.cashu.me.ui.components.AmountFlipDisplay
import com.cashu.me.ui.components.AmountHero
import com.cashu.me.ui.components.GhostButton
import com.cashu.me.ui.components.InlineNotice
import com.cashu.me.ui.components.NoticeSeverity
import com.cashu.me.ui.components.PaymentStatusPhase
import com.cashu.me.ui.components.PaymentStatusScreen
import com.cashu.me.ui.components.SpinnerRing
import com.cashu.me.ui.send.ConfirmCautionFace
import com.cashu.me.ui.components.PrimaryButton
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
    // Read with the parse, not with the async review, so time-locked ecash
    // opens on its own rows and button rather than switching in a beat later.
    val timeLock = remember(parsed) {
        (parsed as? TokenParseOutcome.Ok)?.let { timeLockOf(it.token, settingsManager) } ?: TimeLock.None
    }
    var review by remember(payload) { mutableStateOf<TokenReview?>(null) }
    var isLoadingFee by remember(payload) { mutableStateOf(true) }
    var feeAttempt by remember(payload) { mutableStateOf(0) }
    var status by remember(payload) { mutableStateOf<TokenClaimStatus?>(null) }
    val mintTrust = remember(parsed, walletState.mints) {
        (parsed as? TokenParseOutcome.Ok)?.let {
            receiveMintTrust(
                mintUrl = it.info.mint,
                knownMintUrls = walletState.mints.map { mint -> mint.url },
            )
        }
    }

    // Fee preview + P2PK lock check land async; the fee row shows the
    // skeleton fill-in until then.
    LaunchedEffect(parsed, feeAttempt) {
        isLoadingFee = true
        val ok = parsed as? TokenParseOutcome.Ok ?: return@LaunchedEffect
        review = tokenReviewDetails(
            token = ok.token,
            info = ok.info,
            walletManager = walletManager,
            settingsManager = settingsManager,
        )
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
    // Time-locked ecash already kept (opened again from History): nothing to
    // do but wait. Read once on open (iOS `claim != nil`), so keeping it
    // doesn't relabel the button while the page fades out.
    val alreadyKept = remember(parsed) {
        val token = (parsed as? TokenParseOutcome.Ok)?.token
        token != null && walletManager.state.value.pendingReceiveTokens.any { it.token == token }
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
                    timeLock = timeLock,
                    alreadyKept = alreadyKept,
                    onClose = onDone,
                    onReceive = { review?.let { target -> claim(target) } },
                    onRetryFee = { isLoadingFee = true; feeAttempt += 1 },
                    onKeepUntilUnlocked = {
                        if (timeLock is TimeLock.Until) {
                            walletManager.keepTimeLockedToken(
                                pendingReceiveTokenFrom(parsed.token, parsed.info, timeLock),
                            )
                            onDone()
                        }
                    },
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
    timeLock: TimeLock,
    alreadyKept: Boolean,
    onClose: () -> Unit,
    onReceive: () -> Unit,
    onRetryFee: () -> Unit,
    onKeepUntilUnlocked: () -> Unit,
    secondaryActionText: String,
    onSecondaryAction: () -> Unit,
    arrivalText: (Long) -> String = { TimeLock.arrivalText(it) },
) {
    val info = parsed.info
    val isSatToken = info.unit.equals("sat", ignoreCase = true)
    // Hero shows what claiming will actually credit; until the fee preview
    // lands it shows the gross amount, then rolls to net (keyed digit ticker).
    val fee = review?.fee
    val netAmount = info.amount - (fee ?: 0L).coerceIn(0L, info.amount)
    Column(modifier = Modifier.fillMaxSize()) {
        CenterAlignedTopAppBar(
            title = { Text("Receive Ecash", style = MaterialTheme.typography.titleMedium) },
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
        // screen (a small phone, the largest font, a long memo with both notices),
        // so the button stays on screen (iOS PayFlowScaffold). While it fits, the
        // weights place it exactly as before.
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .heightIn(min = maxHeight),
            ) {
                // Hero sits in the upper third (iOS PayFlowScaffold proportions).
                Spacer(Modifier.weight(HeroTopWeight))
                Box(
                    modifier = Modifier.fillMaxWidth(),
                    contentAlignment = Alignment.Center,
                ) {
                    if (review?.feeFailure != null) {
                        if (isLoadingFee) {
                            SpinnerRing()
                        } else {
                            Box(Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }) {
                                ConfirmCautionFace(
                                    message = review.feeFailure.title,
                                    detail = review.feeFailure.message,
                                )
                            }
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
                            modifier = Modifier.padding(horizontal = CashuTheme.spacing.page),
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
                            modifier = Modifier.padding(horizontal = CashuTheme.spacing.page),
                        )
                    }
                }
                Spacer(Modifier.weight(HeroBottomWeight))
                TokenInspectorRows(
                    info = info,
                    mintName = mintName,
                    fee = fee,
                    feeFailure = review?.feeFailure,
                    p2pkLock = review?.p2pkLock,
                    formatter = formatter,
                    useBitcoinSymbol = useBitcoinSymbol,
                    modifier = Modifier.padding(horizontal = CashuTheme.spacing.comfortable),
                    timeLock = timeLock,
                    arrivalText = arrivalText,
                )
                // Time-locked ecash can be kept before the fee preview lands, and its
                // mint is added when it unlocks: warn from the first frame rather than
                // after the fee, which inserted it after the button was live and moved
                // everything above it. The caution comes before the time-locked note,
                // so a small screen with a long memo still shows it (iOS order).
                val warnsNow = timeLock is TimeLock.Until || (review?.fee != null && !isLoadingFee)
                if (warnsNow && mintTrust?.showWarning == true) {
                    Spacer(Modifier.height(CashuTheme.spacing.comfortable))
                    UnknownMintTrustNotice(
                        trust = mintTrust,
                        modifier = Modifier.padding(horizontal = CashuTheme.spacing.comfortable),
                    )
                }
                if (timeLock is TimeLock.Until) {
                    Spacer(Modifier.height(CashuTheme.spacing.comfortable))
                    TimeLockedNotice(
                        alreadyKept = alreadyKept,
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
            if (timeLock is TimeLock.Until) {
                // Received like any ecash: it goes into History and arrives by
                // itself. Once it's there (opened from History, or sent over a
                // Cashu Request) there's nothing to do (iOS parity).
                if (!alreadyKept) {
                    PrimaryButton(
                        text = "Receive",
                        onClick = onKeepUntilUnlocked,
                        modifier = Modifier.testTag(UiTestTags.ReceiveKeepUntilUnlocked),
                    )
                }
            } else {
                PrimaryButton(
                    text = if (review?.feeFailure != null) {
                        if (isLoadingFee) "Retrying…" else "Retry"
                    } else "Receive",
                    onClick = if (review?.feeFailure != null) onRetryFee else onReceive,
                    // Disabled until the fee/lock preview lands (net amount must be
                    // known before committing) and while P2PK-locked to foreign keys.
                    enabled = !isLoadingFee && (review?.feeFailure != null || review?.canClaim == true),
                    // Neutral capsule, not inverted ink: iOS renders this commit as a
                    // .glassButton() frosted capsule, and solid ink stays reserved for
                    // the Send/Pay commit. PrimaryButton's default neutral fill is the
                    // Android analogue of that glass.
                )
                Spacer(Modifier.height(CashuTheme.spacing.snug))
                GhostButton(
                    context = TextButtonContext.Screen,
                    text = secondaryActionText,
                    onClick = onSecondaryAction,
                )
            }
            Spacer(Modifier.navigationBarsPadding())
        }
    }
}

@Composable
internal fun UnknownMintTrustNotice(
    trust: ReceiveMintTrust,
    modifier: Modifier = Modifier,
) {
    InlineNotice(
        text = "New mint: ${trust.host}",
        detail = "Receiving this token will add the mint to your wallet. Continue only if you trust it.",
        severity = NoticeSeverity.Caution,
        modifier = modifier,
    )
}

/** Time-locked ecash: the sender locked it until the day it's available (iOS parity). */
@Composable
internal fun TimeLockedNotice(
    alreadyKept: Boolean,
    modifier: Modifier = Modifier,
) {
    InlineNotice(
        text = "Locked by the sender",
        detail = if (alreadyKept) {
            "You can't spend it yet. Cashu adds it to your balance when it unlocks."
        } else {
            "You can't spend it yet. Receive it now, and Cashu adds it to your balance when it unlocks."
        },
        severity = NoticeSeverity.Info,
        modifier = modifier,
    )
}

// Vertical rhythm of the confirm page (approximates the iOS screenshot:
// hero ~1/3 down, rows mid, CTA bottom-anchored).
private const val HeroTopWeight = 0.8f
private const val HeroBottomWeight = 0.6f
private const val FooterWeight = 1.4f
