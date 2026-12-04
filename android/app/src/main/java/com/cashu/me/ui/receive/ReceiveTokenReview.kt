package com.cashu.me.ui.receive

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import com.cashu.me.Core.AmountFormatter
import com.cashu.me.Core.mintDisplayName
import com.cashu.me.Core.Protocols.CurrencyAmount
import com.cashu.me.Core.Protocols.CurrencyRegistry
import com.cashu.me.Core.SettingsManager
import com.cashu.me.Core.TimeLock
import com.cashu.me.Core.asArrivalValue
import com.cashu.me.Core.TokenParser
import com.cashu.me.Core.Wallet.ReceiveFeeFailure
import com.cashu.me.Core.Wallet.WalletMessage
import com.cashu.me.Core.Wallet.walletMessage
import com.cashu.me.Core.WalletManager
import com.cashu.me.Models.PendingReceiveToken
import com.cashu.me.Models.MintInfo
import com.cashu.me.Models.ReceiveTokenPreview
import com.cashu.me.Models.TokenInfo
import com.cashu.me.ui.components.InspectorRow
import com.cashu.me.ui.components.PaymentStatusPhase
import com.cashu.me.ui.components.PaymentStatusScreen
import com.cashu.me.ui.settings.P2PKKeyDisplay
import com.cashu.me.ui.theme.CashuTheme

/**
 * Shared review/claim core for ecash tokens — one implementation behind both
 * surfaces (iOS ReceiveTokenDetailView):
 *  - the Receive *sheet*'s Review face (paste flow, and its in-sheet scan)
 *  - the full-screen Receive Ecash page (scanned / deep-linked / Send-bounced
 *    tokens)
 * Extracted so the two presentations can't drift apart.
 */

/** A validated token ready to claim. */
internal data class TokenReview(
    val token: String,
    val info: TokenInfo,
    val fee: Long?,
    val p2pkLock: P2PKLockState,
    val feeFailure: ReceiveFeeFailure? = null,
    val timeLock: TimeLock = TimeLock.None,
) {
    /**
     * Time-locked ecash names a key nobody holds: once its lock has run out
     * anyone may claim it, and before that no one can (it can only be kept).
     */
    val canClaim: Boolean
        get() = when (timeLock) {
            // Before its lock runs out it can only be kept, never received.
            is TimeLock.Until -> false
            // Run out: anyone may claim it, no key needed, once the fee is known.
            TimeLock.Open -> fee != null && feeFailure == null
            TimeLock.None -> fee != null && feeFailure == null &&
                (p2pkLock !is P2PKLockState.Locked || p2pkLock.claimable)
        }
}

/** The token's time lock, judged against the keys this wallet holds. */
internal fun timeLockOf(token: String, settingsManager: SettingsManager): TimeLock =
    TimeLock.of(token, isOwnKey = settingsManager::isKnownP2PKPublicKey)

/**
 * Explicit P2PK review state. Keeping the public targets is important: a
 * claimability boolean alone cannot tell the user who the token was locked to.
 */
internal sealed interface P2PKLockState {
    data object Unlocked : P2PKLockState

    data class Locked(
        val targets: List<String>,
        val claimable: Boolean,
    ) : P2PKLockState {
        init {
            require(targets.isNotEmpty()) { "A locked token must identify a P2PK target." }
        }
    }
}

/** Display-safe projection shared by the Compose rows and focused UI tests. */
internal data class P2PKLockPresentation(
    val targetLabels: List<String>,
    val statusText: String,
    val claimable: Boolean,
)

internal sealed interface TokenParseOutcome {
    data class Ok(val token: String, val info: TokenInfo) : TokenParseOutcome
    data class Invalid(val message: String) : TokenParseOutcome
}

/** Synchronous decode — cheap, safe to run in composition via `remember`. */
internal fun parseToken(raw: String): TokenParseOutcome {
    val token = TokenParser.extractToken(raw)
        ?: return TokenParseOutcome.Invalid(
            TokenParser.malformedTokenMessage(raw) ?: "Couldn't read token.",
        )
    val info = TokenInfo.parse(token)
        ?: return TokenParseOutcome.Invalid("Couldn't decode token.")
    return TokenParseOutcome.Ok(token = token, info = info)
}

/**
 * Parses the token's public P2PK targets and resolves whether this wallet has a
 * usable signing key. The callback boundary keeps private key material out of
 * the review state and makes held/unheld behavior independently testable.
 */
internal fun p2pkLockState(
    token: String,
    hasSigningKey: (List<String>) -> Boolean,
): P2PKLockState = p2pkLockStateForTargets(
    targets = TokenParser.p2pkPubkeys(token),
    hasSigningKey = hasSigningKey,
)

/** Pure state seam used to verify held/unheld behavior without native CDK I/O. */
internal fun p2pkLockStateForTargets(
    targets: List<String>,
    hasSigningKey: (List<String>) -> Boolean,
): P2PKLockState {
    val canonicalTargets = targets
        .map(P2PKKeyDisplay::canonical)
        .filter(String::isNotEmpty)
        .distinctBy(SettingsManager::normalizeP2PKPublicKeyForComparison)
    return if (canonicalTargets.isEmpty()) {
        P2PKLockState.Unlocked
    } else {
        P2PKLockState.Locked(
            targets = canonicalTargets,
            claimable = hasSigningKey(canonicalTargets),
        )
    }
}

internal fun P2PKLockState.presentation(): P2PKLockPresentation? = when (this) {
    P2PKLockState.Unlocked -> null
    is P2PKLockState.Locked -> P2PKLockPresentation(
        targetLabels = targets.map(P2PKKeyDisplay::shortLabel),
        statusText = if (claimable) {
            "Claimable · Your key"
        } else {
            "Unclaimable · Key unavailable"
        },
        claimable = claimable,
    )
}

/**
 * Async half of validation: receive-swap fee preview + P2PK lock check.
 * An unavailable fee blocks claiming but still allows saving the token.
 */
internal suspend fun tokenReviewDetails(
    token: String,
    info: TokenInfo,
    walletManager: WalletManager,
    settingsManager: SettingsManager,
): TokenReview {
    val p2pkLock = p2pkLockState(token) { targets ->
        // p2pkSigningKeysFor deliberately throws when no usable matching key is
        // held. Convert that expected guard into stable review state so an
        // unclaimable token can still identify its recipient before action.
        runCatching {
            settingsManager.p2pkSigningKeysFor(targets).isNotEmpty()
        }.getOrDefault(false)
    }
    return loadTokenReview(token, info, p2pkLock, timeLockOf(token, settingsManager)) {
        walletManager.previewReceiveToken(token)
    }
}

internal suspend fun loadTokenReview(
    token: String,
    info: TokenInfo,
    p2pkLock: P2PKLockState,
    timeLock: TimeLock = TimeLock.None,
    preview: suspend () -> ReceiveTokenPreview,
): TokenReview = try {
    val resolved = preview()
    TokenReview(token, resolved.info, resolved.fee, p2pkLock, timeLock = timeLock)
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (error: Exception) {
    TokenReview(token, info, null, p2pkLock, ReceiveFeeFailure.classify(error), timeLock)
}

/**
 * The claim terminal state (iOS ReceiveTokenDetailView phase): once Receive is
 * tapped, the surface swaps to the shared PaymentStatusScreen — spinner →
 * green check with Amount/Fee/Mint rows, or red X with mapped error copy.
 */
internal sealed interface TokenClaimStatus {
    data object Claiming : TokenClaimStatus
    data class Claimed(val amount: Long, val fee: Long, val unit: String, val mint: String) : TokenClaimStatus

    /** Carries the review preview so the failure screen shows the same
     * Amount/Fee/Mint rows as success (iOS passes successRows for every
     * phase). Amount is the net estimate (token value − previewed fee),
     * matching iOS `claimedAmount ?? netReceiveAmount`. */
    data class Failed(
        val message: WalletMessage,
        val amount: Long,
        val fee: Long,
        val unit: String,
        val mint: String,
    ) : TokenClaimStatus
}

/**
 * Reconciles the receive preview with CDK's settled credit.
 *
 * The decoded token amount is gross while [creditedAmount] is the exact net
 * amount added to the wallet. Clamp only for the subtraction so a malformed
 * value cannot produce a negative fee; the receipt still reports the
 * non-negative credited amount returned by settlement.
 */
internal fun settledTokenClaim(
    review: TokenReview,
    creditedAmount: Long,
): TokenClaimStatus.Claimed {
    val grossAmount = review.info.amount.coerceAtLeast(0L)
    val safeCreditedAmount = creditedAmount.coerceAtLeast(0L)
    val paidFee = grossAmount - safeCreditedAmount.coerceAtMost(grossAmount)
    return TokenClaimStatus.Claimed(
        amount = safeCreditedAmount,
        fee = paidFee,
        unit = review.info.unit,
        mint = review.info.mint,
    )
}

// iOS ReceiveTokenDetailView: floor the redeem at 500ms so the "Claiming…"
// spinner is legible on instant redeems. Not a fake delay — the redeem itself
// hits the mint; we only pad the *display* of an early result.
internal const val MinClaimingBeatMillis = 500L

/** Runs the redeem with the minimum "Claiming…" beat; never returns Claiming. */
internal suspend fun claimToken(
    review: TokenReview,
    walletManager: WalletManager,
    claimPendingReceiveToken: suspend (PendingReceiveToken) -> Long =
        walletManager::claimPendingReceiveToken,
): TokenClaimStatus {
    require(review.canClaim) { "Review the receive fee and token lock before claiming." }
    val previewFee = requireNotNull(review.fee)
    val startedAt = System.currentTimeMillis()
    val result = try {
        val pending = walletManager.state.value.pendingReceiveTokens
            .firstOrNull { it.token == review.token }
        Result.success(
            if (pending != null) {
                claimPendingReceiveToken(pending)
            } else {
                walletManager.receiveTokens(review.token)
            },
        )
    } catch (c: CancellationException) {
        throw c
    } catch (t: Throwable) {
        Result.failure(t)
    }
    // Hold the "Claiming…" beat so the spinner never flashes for a frame.
    val elapsed = System.currentTimeMillis() - startedAt
    if (elapsed < MinClaimingBeatMillis) delay(MinClaimingBeatMillis - elapsed)
    return result.fold(
        // The gateway's exact net credit supersedes the preview. Reconcile the
        // receipt from gross − credited so both amount and fee describe the
        // same settlement.
        onSuccess = { credited -> settledTokenClaim(review, credited) },
        onFailure = {
            TokenClaimStatus.Failed(
                message = it.walletMessage,
                amount = (review.info.amount.coerceAtLeast(0L) - previewFee).coerceAtLeast(0L),
                fee = previewFee,
                unit = review.info.unit,
                mint = review.info.mint,
            )
        },
    )
}

/**
 * "Receive later", or Receive on time-locked ecash: persist the token for a future
 * claim. Time-locked ecash carries the moment it unlocks.
 */
internal fun pendingReceiveTokenFrom(review: TokenReview): PendingReceiveToken =
    pendingReceiveTokenFrom(review.token, review.info, review.timeLock)

internal fun pendingReceiveTokenFrom(
    token: String,
    info: TokenInfo,
    timeLock: TimeLock = TimeLock.None,
    nowEpochMillis: Long = System.currentTimeMillis(),
): PendingReceiveToken =
    PendingReceiveToken(
        tokenId = PendingReceiveToken.idFor(token),
        token = token,
        amount = info.amount,
        mintUrl = info.mint,
        dateEpochMillis = nowEpochMillis,
        unit = info.unit,
        memo = info.memo,
        unlocksAtEpochMillis = (timeLock as? TimeLock.Until)?.unlocksAtEpochMillis,
    )

/**
 * Fee / Mint / P2PK / Memo inspector rows shared by the sheet Review face and
 * the full-screen detail page. A null [fee] renders the skeleton fill-in
 * (iOS: fee row spinner while the preview loads).
 */
@Composable
internal fun TokenInspectorRows(
    info: TokenInfo,
    fee: Long?,
    p2pkLock: P2PKLockState?,
    formatter: AmountFormatter,
    useBitcoinSymbol: Boolean,
    modifier: Modifier = Modifier,
    mintName: String = mintDisplayName(info.mint, emptyList()),
    feeFailure: ReceiveFeeFailure? = null,
    timeLock: TimeLock = TimeLock.None,
    arrivalText: (Long) -> String = { TimeLock.arrivalText(it) },
) {
    val isSatToken = info.unit.equals("sat", ignoreCase = true)
    val tokenCurrency = CurrencyRegistry.currencyForMintUnit(info.unit)
    // Time-locked ecash names a key nobody holds; who it is "locked to" says
    // nothing useful, when it arrives does.
    val lockPresentation = p2pkLock?.takeIf { timeLock == TimeLock.None }?.presentation()
    Column(modifier = modifier.fillMaxWidth()) {
        if (feeFailure != null) {
            InspectorRow(
                label = "Amount",
                value = if (isSatToken) formatter.formatWalletSats(info.amount, useBitcoinSymbol)
                    else CurrencyAmount(info.amount, tokenCurrency).formatted(),
            )
        } else {
            InspectorRow(
                label = "Fee",
                value = when {
                    fee == null -> ""
                    fee == 0L -> "No fee"
                    isSatToken -> formatter.formatWalletSats(fee, useBitcoinSymbol)
                    else -> CurrencyAmount(fee, tokenCurrency).formatted()
                },
                loading = fee == null,
            )
        }
        InspectorRow(
            label = "Mint",
            value = mintName,
        )
        lockPresentation?.let { lock ->
            lock.targetLabels.forEachIndexed { index, target ->
                InspectorRow(
                    label = if (index == 0) "Locked to" else "Also locked to",
                    value = target,
                    valueMonospaced = true,
                )
            }
            val statusColor = if (lock.claimable) {
                CashuTheme.colors.onReceivedContainer
            } else {
                CashuTheme.colors.onPendingContainer
            }
            InspectorRow(
                label = "Status",
                value = lock.statusText,
                trailingIcon = if (lock.claimable) {
                    Icons.Outlined.CheckCircle
                } else {
                    Icons.Outlined.WarningAmber
                },
                trailingIconTint = statusColor,
                valueColor = statusColor,
            )
        }
        if (info.memo != null) {
            InspectorRow(
                label = "Memo",
                value = info.memo,
            )
        }
        // Last, directly above "You can't spend it until then", so "then" sits
        // next to the date it means (iOS order).
        if (timeLock is TimeLock.Until) {
            InspectorRow(
                label = "Available",
                value = arrivalText(timeLock.unlocksAtEpochMillis).asArrivalValue(),
            )
        }
    }
}

/**
 * Maps a [TokenClaimStatus] to the shared [PaymentStatusScreen] terminal.
 * The caller decides the container (pinned sheet height vs. full screen).
 *
 * One call site for every status: the terminal stays mounted across
 * Claiming → Claimed/Failed, so the entrance animation runs once and the
 * spinner morphs into the check/X in place instead of a full re-entrance.
 */
@Composable
internal fun TokenClaimTerminal(
    status: TokenClaimStatus,
    formatter: AmountFormatter,
    useBitcoinSymbol: Boolean,
    onDone: () -> Unit,
    onRetry: () -> Unit,
    knownMints: List<MintInfo> = emptyList(),
) {
    val phase = when (status) {
        TokenClaimStatus.Claiming -> PaymentStatusPhase.Processing
        is TokenClaimStatus.Claimed -> PaymentStatusPhase.Success
        is TokenClaimStatus.Failed -> PaymentStatusPhase.Failure
    }
    // Amount/Fee/Mint rows render for success and failure alike (iOS passes
    // successRows for every phase). On failure they're the review preview:
    // net estimate and prospective fee; a zero fee omits the row.
    val rowData: ClaimRows? = when (status) {
        TokenClaimStatus.Claiming -> null
        is TokenClaimStatus.Claimed -> ClaimRows(status.amount, status.fee, status.unit, status.mint)
        is TokenClaimStatus.Failed -> ClaimRows(status.amount, status.fee, status.unit, status.mint)
    }
    fun formattedClaimAmount(value: Long, unit: String): String = if (unit.equals("sat", ignoreCase = true)) {
        formatter.formatWalletSats(value, useBitcoinSymbol)
    } else {
        CurrencyAmount(value, CurrencyRegistry.currencyForMintUnit(unit)).formatted()
    }
    PaymentStatusScreen(
        phase = phase,
        successAmount = rowData?.let { formattedClaimAmount(it.amount, it.unit) },
        title = when (status) {
            TokenClaimStatus.Claiming -> "Claiming…"
            is TokenClaimStatus.Claimed -> "Payment Received!"
            is TokenClaimStatus.Failed -> "Couldn't Receive"
        },
        detail = (status as? TokenClaimStatus.Failed)?.message?.text,
        // Terminal outcomes (already redeemed) can't be retried — offer Done;
        // anything else returns to Review for another attempt.
        doneLabel = if (status is TokenClaimStatus.Failed && !status.message.isTerminal) {
            "Try again"
        } else {
            "Done"
        },
        onDone = when (status) {
            TokenClaimStatus.Claiming -> null
            is TokenClaimStatus.Claimed -> onDone
            is TokenClaimStatus.Failed -> {
                { if (status.message.isTerminal) onDone() else onRetry() }
            }
        },
        rows = rowData?.let { data ->
            {
                fun formatted(value: Long) = formattedClaimAmount(value, data.unit)
                if (phase != PaymentStatusPhase.Success) {
                    InspectorRow(label = "Amount", value = formatted(data.amount))
                }
                if (data.fee > 0L) {
                    InspectorRow(
                        label = "Fee",
                        value = formatted(data.fee),
                    )
                }
                if (data.mint.isNotEmpty()) {
                    InspectorRow(
                        label = "Mint",
                        value = mintDisplayName(data.mint, knownMints),
                    )
                }
            }
        },
    )
}

private data class ClaimRows(val amount: Long, val fee: Long, val unit: String, val mint: String)
