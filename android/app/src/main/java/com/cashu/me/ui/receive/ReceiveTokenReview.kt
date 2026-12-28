package com.cashu.me.ui.receive

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Verified
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.cashu.me.ui.send.PayReviewLinesGap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import com.cashu.me.Core.AmountFormatter
import com.cashu.me.Core.formatMintUnitAmount
import com.cashu.me.Core.mintDisplayName
import com.cashu.me.Core.SettingsManager
import com.cashu.me.Core.TokenParser
import com.cashu.me.Core.Wallet.ReceiveFeeFailure
import com.cashu.me.Core.Wallet.WalletMessage
import com.cashu.me.Core.Wallet.walletMessage
import com.cashu.me.Core.WalletManager
import com.cashu.me.Models.PendingReceiveToken
import com.cashu.me.Models.MintInfo
import com.cashu.me.Models.ReceiveTokenPreview
import com.cashu.me.Models.TokenInfo
import com.cashu.me.ui.components.DetailFee
import com.cashu.me.ui.components.DetailLine
import com.cashu.me.ui.components.DetailLines
import com.cashu.me.ui.components.DetailNote
import com.cashu.me.ui.components.DetailQuote
import com.cashu.me.ui.components.DetailWords
import com.cashu.me.ui.components.NoticeSeverity
import com.cashu.me.ui.components.PaymentStatusFacts
import com.cashu.me.ui.components.rememberLastNonNull
import com.cashu.me.ui.components.PaymentStatusPhase
import com.cashu.me.ui.components.PaymentStatusScreen
import com.cashu.me.ui.components.QuietReveal
import com.cashu.me.ui.settings.P2PKKeyDisplay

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
) {
    val canClaim: Boolean
        get() = fee != null && feeFailure == null &&
            (p2pkLock !is P2PKLockState.Locked || p2pkLock.claimable)
}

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

/**
 * What the review says of a lock: the person's own key, or a key the wallet
 * doesn't hold, which stops the claim.
 */
internal data class P2PKLockPresentation(
    val text: String,
    val claimable: Boolean,
) {
    /** Why Receive is off, word for word as iOS says it. */
    val note: DetailNote?
        get() = if (claimable) null else DetailNote(
            text = "This ecash is locked to a key you don't hold. Ask the sender to lock it to your key instead.",
            severity = NoticeSeverity.Error,
        )
}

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
        text = if (claimable) "Locked to your key" else "Locked to ${P2PKKeyDisplay.shortLabel(targets.first())}",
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
    return loadTokenReview(token, info, p2pkLock) { walletManager.previewReceiveToken(token) }
}

internal suspend fun loadTokenReview(
    token: String,
    info: TokenInfo,
    p2pkLock: P2PKLockState,
    preview: suspend () -> ReceiveTokenPreview,
): TokenReview = try {
    val resolved = preview()
    TokenReview(token, resolved.info, resolved.fee, p2pkLock)
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (error: Exception) {
    TokenReview(token, info, null, p2pkLock, ReceiveFeeFailure.classify(error))
}

/**
 * The claim terminal state (iOS ReceiveTokenDetailView phase): once Receive is
 * tapped, the surface swaps to the shared PaymentStatusScreen — spinner →
 * green check with the amount and its lines, or red X with mapped error copy.
 */
internal sealed interface TokenClaimStatus {
    data object Claiming : TokenClaimStatus
    data class Claimed(val amount: Long, val fee: Long, val unit: String, val mint: String) : TokenClaimStatus

    /** Carries the review preview so the failure screen says what didn't
     * arrive (iOS gives the status screen its facts in every phase). Amount
     * is the net estimate (token value − previewed fee), matching iOS
     * `claimedAmount ?? netReceiveAmount`. */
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

/** "Receive later": persist the token for a future claim. */
internal fun pendingReceiveTokenFrom(review: TokenReview): PendingReceiveToken =
    pendingReceiveTokenFrom(review.token, review.info)

internal fun pendingReceiveTokenFrom(token: String, info: TokenInfo): PendingReceiveToken =
    PendingReceiveToken(
        tokenId = PendingReceiveToken.idFor(token),
        token = token,
        amount = info.amount,
        mintUrl = info.mint,
        dateEpochMillis = System.currentTimeMillis(),
        unit = info.unit,
        memo = info.memo,
    )

/**
 * Under a token's amount: the mint it goes to, the sender's memo, read whole
 * before the claim and never cut, and what it is locked to.
 *
 * @param amount leads the first line while a warning holds the amount's place:
 *   "₿5,001 to Demo mint".
 */
@Composable
internal fun TokenReviewLines(
    mintName: String,
    memo: String?,
    p2pkLock: P2PKLockState?,
    modifier: Modifier = Modifier,
    amount: String? = null,
) {
    val lock = p2pkLock?.presentation()
    val shownLock = rememberLastNonNull(lock)
    DetailLines(modifier = modifier, topGap = PayReviewLinesGap) {
        DetailWords.parties(amount = amount, to = mintName).forEach { DetailLine(it) }
        memo?.trim()?.takeIf { it.isNotEmpty() }?.let { DetailQuote(it, label = "Memo", showsAll = true) }
        // Known only once the mint has answered, so it opens in place.
        QuietReveal(visible = lock != null) {
            if (shownLock != null) {
                DetailLine(
                    text = shownLock.text,
                    trailingIcon = if (shownLock.claimable) Icons.Rounded.Verified else Icons.Rounded.Warning,
                    isCaution = !shownLock.claimable,
                )
            }
        }
    }
}

/**
 * The line above Receive: that the fee is being checked, or what the mint
 * takes and from how much. Only a fee known to be zero has no line, so a fee
 * not yet known never reads as none. While the fee can't be fetched the
 * warning in the amount's place says so.
 */
internal fun receiveCost(review: TokenReview?, format: (Long) -> String): String? = when {
    review == null -> DetailWords.cost(DetailFee.Checking)
    review.feeFailure != null || review.fee == null || review.fee <= 0L -> null
    else -> DetailWords.deducted(fee = format(review.fee), gross = format(review.info.amount))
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
    /** What is being claimed: the amount is up from the first frame of "Claiming…". */
    review: TokenReview? = null,
) {
    PaymentStatusScreen(
        phase = when (status) {
            TokenClaimStatus.Claiming -> PaymentStatusPhase.Processing
            is TokenClaimStatus.Claimed -> PaymentStatusPhase.Success
            is TokenClaimStatus.Failed -> PaymentStatusPhase.Failure
        },
        title = when (status) {
            TokenClaimStatus.Claiming -> "Claiming…"
            is TokenClaimStatus.Claimed -> "Payment received"
            is TokenClaimStatus.Failed -> "Couldn't Receive"
        },
        facts = tokenClaimFacts(
            status = status,
            review = review,
            format = { amount, unit -> formatter.formatMintUnitAmount(amount, unit, useBitcoinSymbol) },
            mintName = { url -> mintDisplayName(url, knownMints) },
        ),
        detail = (status as? TokenClaimStatus.Failed)?.message?.text,
        // Terminal outcomes (already redeemed) can't be retried — offer Done;
        // anything else returns to Review for another attempt.
        doneLabel = if (status is TokenClaimStatus.Failed && !status.message.isTerminal) {
            "Try Again"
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
    )
}

/**
 * What the claim's status screen says. While it runs, and if it fails, the
 * amount is the review's estimate (token value less the previewed fee); then
 * it is the exact net the mint credited, and the fee the one it took. A fee of
 * zero isn't said (docs/product/copy-guidance.md).
 */
internal fun tokenClaimFacts(
    status: TokenClaimStatus,
    review: TokenReview?,
    format: (Long, String) -> String,
    mintName: (String) -> String,
): PaymentStatusFacts {
    fun facts(amount: Long, fee: Long, unit: String, mint: String) = PaymentStatusFacts(
        amount = format(amount, unit),
        to = mint.takeIf { it.isNotEmpty() }?.let(mintName),
        fee = fee.takeIf { it > 0L }?.let { DetailFee.Amount(format(it, unit), isNetwork = false) },
    )
    return when (status) {
        TokenClaimStatus.Claiming -> review?.let {
            val fee = it.fee ?: 0L
            facts((it.info.amount.coerceAtLeast(0L) - fee).coerceAtLeast(0L), fee, it.info.unit, it.info.mint)
        } ?: PaymentStatusFacts.None
        is TokenClaimStatus.Claimed -> facts(status.amount, status.fee, status.unit, status.mint)
        is TokenClaimStatus.Failed -> facts(status.amount, status.fee, status.unit, status.mint)
    }
}
