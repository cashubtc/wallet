package com.cashu.me.ui.send

import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.cashu.me.format.AmountDisplayContext
import com.cashu.me.format.AmountEntry
import com.cashu.me.model.MintInfo
import com.cashu.me.ui.components.WalletHaptic
import com.cashu.me.ui.components.spokenText
import com.cashu.me.wallet.PendingSendRecovery
import com.cashu.me.wallet.PendingTokenClaimCheckResult
import com.cashu.me.wallet.SendEcashFlowWallet
import com.cashu.me.wallet.WalletState
import com.cashu.me.wallet.isInsufficientBalance
import com.cashu.me.wallet.runPendingTokenClaimCheck
import com.cashu.me.wallet.userFacingWalletMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Why no token was created (iOS `SendEcashFailure`). */
internal data class SendEcashFailure(
    val message: String,
    /** Ecash that left the wallet earlier has to be settled first. */
    val recovery: PendingSendRecovery? = null,
)

/**
 * A token this flow created. Its unit and amount are the ones it was created
 * with, so its screen reads right after the entry state resets.
 */
internal data class SentEcash(
    val token: String,
    val fee: Long,
    val mintUrl: String,
    val unit: String,
    val amount: Long,
)

/**
 * Ecash as a token to hand over, from the first digit until it is claimed: the
 * mint, unit and amount, the key it is locked to, creating it, and watching
 * for the claim (iOS `SendEcashFlow`).
 *
 * The send is started in [scope], which is the screen's. The wallet finishes
 * one that has begun; closing the screen only stops the waiting.
 */
@Stable
internal class SendEcashFlow(
    private val wallet: SendEcashFlowWallet,
    private val scope: CoroutineScope,
    private val walletState: () -> WalletState,
    display: AmountDisplayContext,
    draft: SendEcashDraft?,
    private val haptics: (WalletHaptic) -> Unit,
    private val announce: (String) -> Unit,
) {
    sealed interface Step {
        data object Input : Step

        /** The token is out and not claimed yet. */
        data class Generated(val sent: SentEcash) : Step
        data class Claimed(val sent: SentEcash) : Step
        data class Failed(val failure: SendEcashFailure) : Step
    }

    var step by mutableStateOf<Step>(Step.Input)
        private set

    /** Ecash is being created or reclaimed: the screen must stay. */
    var isSending by mutableStateOf(false)
        private set

    // Identifies the latest send, so one that ends late changes nothing.
    private var sendGeneration = 0L

    /** Why the entered send cannot start, said under the amount. */
    var inputError by mutableStateOf<String?>(null)
        private set

    private var selectedMintUrl by mutableStateOf(draft?.mintUrl)
    private var selectedUnit by mutableStateOf(draft?.unit)
    private var nonSatBalance by mutableStateOf<Long?>(null)
    private var isLocked by mutableStateOf(draft?.p2pkOn ?: false)
    private var lockInput by mutableStateOf(draft?.p2pkInput ?: "")

    var isCheckingClaim by mutableStateOf(false)
        private set
    var claimCheckResult by mutableStateOf<PendingTokenClaimCheckResult?>(null)
        private set

    // MARK: - Mint and unit

    val mintUrl: String? get() = selectedMintUrl ?: walletState().activeMint?.url
    val mint: MintInfo?
        get() = walletState().run { mints.firstOrNull { it.url == mintUrl } ?: activeMint }

    /**
     * The explicit pick when the mint offers it, else the default unit that
     * actually holds balance (a USD-only wallet opens on USD).
     */
    val unit: String
        get() {
            val mint = mint
            val units = mint?.units ?: listOf("sat")
            selectedUnit?.takeIf { units.contains(it) }?.let { return it }
            fun holdsBalance(unit: String): Boolean = if (unit.equals("sat", ignoreCase = true)) {
                (mint?.balance ?: 0L) > 0L
            } else {
                (walletState().balancesByUnit[unit] ?: 0L) > 0L
            }
            val fallback = mint?.defaultUnit ?: "sat"
            return if (holdsBalance(fallback)) fallback else units.firstOrNull(::holdsBalance) ?: fallback
        }

    // Picks the balance, so it is the exact account name and not an alias.
    private val isSatUnit: Boolean get() = unit.equals("sat", ignoreCase = true)
    val balance: Long get() = if (isSatUnit) mint?.balance ?: 0L else nonSatBalance ?: 0L
    val isBalanceLoading: Boolean get() = !isSatUnit && nonSatBalance == null

    var amount by mutableStateOf(draft?.amount ?: AmountEntry(unit = unit, display = display))
        private set

    /**
     * Per-(mint, unit) spendable balance. Sat answers from cache; non-sat loads
     * through the CDK unit wallet. Runs until the mint or unit changes.
     */
    suspend fun loadUnitBalance() {
        val mintUrl = mintUrl
        val unit = unit
        nonSatBalance = null
        if (!isSatUnit && mintUrl != null) nonSatBalance = wallet.unitBalance(mintUrl, unit)
    }

    /** The unit, the display or the price changed: the amount being typed follows it. */
    fun entryContextChanged(display: AmountDisplayContext) {
        amount = amount.reexpressed(unit, display)
    }

    // MARK: - Entry actions

    fun type(raw: String) {
        amount = amount.withRaw(raw)
        inputError = null
    }

    fun useMax() {
        if (balance > 0L) amount = amount.filledMax(balance)
    }

    fun selectMint(mint: MintInfo?) {
        mint?.let { selectedMintUrl = it.url }
        selectedUnit = null
        amount = amount.withRaw("")
        nonSatBalance = null
        inputError = null
    }

    fun selectUnit(unit: String) {
        val changed = unit != this.unit
        selectedUnit = unit
        if (changed) {
            amount = amount.withRaw("")
            nonSatBalance = null
            inputError = null
        }
    }

    // Scan, paste, and the own-key shortcut all come through [lockTo], so
    // normalization and error copy cannot diverge by source.
    private val validatedLockKey by derivedStateOf { validateP2PKRecipientKey(lockInput).normalizedKey }

    /** The key the token will be locked to. */
    val lockKey: String? get() = validatedLockKey.takeIf { isLocked }

    /** False while a lock is asked for and its key is not one. */
    val isLockReady: Boolean get() = !isLocked || lockKey != null

    fun lockTo(raw: String) {
        val validation = validateP2PKRecipientKey(raw)
        val normalized = validation.normalizedKey
        if (normalized != null) {
            lockInput = normalized
            isLocked = true
            inputError = null
            haptics(WalletHaptic.Success)
        } else {
            inputError = validation.errorMessage ?: LockEcashCopy.InvalidRecipientKey
            haptics(WalletHaptic.Error)
        }
    }

    fun removeLock() {
        lockInput = ""
        isLocked = false
        inputError = null
    }

    /** What the shell keeps while this sheet yields to the key scanner. */
    fun draft() = SendEcashDraft(
        amount = amount,
        mintUrl = selectedMintUrl,
        unit = selectedUnit,
        p2pkOn = isLocked,
        p2pkInput = lockInput,
    )

    // MARK: - Send

    fun send() {
        // One read of the entry, so the amount checked, sent and shown on the
        // receipt is the same, in the same unit.
        val sent = amount
        val from = mintUrl
        when {
            from == null -> inputError = "Add a mint first."
            sent.isZero -> inputError = "Enter an amount."
            !isLockReady -> inputError = LockEcashCopy.InvalidRecipientKey
            !isSending -> send(sent, from, lockKey, held = balance)
        }
    }

    private fun send(sent: AmountEntry, from: String, lockKey: String?, held: Long) {
        val generation = ++sendGeneration
        isSending = true
        scope.launch {
            try {
                val result = wallet.sendTokens(
                    amount = sent.baseUnits,
                    // iOS Send Ecash has no memo field — always nil.
                    memo = null,
                    p2pkPubkey = lockKey,
                    mintUrl = from,
                    unit = sent.unit,
                )
                if (sendGeneration == generation) {
                    step = Step.Generated(SentEcash(result.token, result.fee, from, sent.unit, sent.baseUnits))
                    amount = amount.withRaw("")
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                if (sendGeneration == generation) {
                    val message = if (error.isInsufficientBalance && !sent.exceeds(held)) {
                        // The balance covers the amount, but the swap that makes
                        // change for it carries a fee the remainder can't absorb —
                        // the plain "Not enough balance." reads as a wallet bug
                        // when the user typed exactly what the screen says they hold.
                        "Not enough balance to cover the mint fee. Try Send Max."
                    } else {
                        error.userFacingWalletMessage
                    }
                    inputError = null
                    step = Step.Failed(SendEcashFailure(message, error as? PendingSendRecovery))
                }
            } finally {
                if (sendGeneration == generation) isSending = false
            }
        }
    }

    /** Back to the entered amount after a send that did not happen. */
    fun returnToInput() {
        step = Step.Input
    }

    /** The recovery screen is checking or reclaiming the earlier ecash. */
    fun recoveryIsWorking(working: Boolean) {
        isSending = working
    }

    // MARK: - Claim

    /**
     * Polls the mint until the recipient redeems the token. The spinner shows
     * for the whole watch (flipping it per probe made the row flicker), and
     * intervals back off 5s → 15s. Runs until claimed, or until the token face
     * or the setting goes; without [polls] it only takes the spinner away.
     */
    suspend fun watchClaim(polls: Boolean) {
        val sent = (step as? Step.Generated)?.sent ?: return
        isCheckingClaim = polls
        var interval = 5_000L
        while (polls) {
            delay(interval)
            // A spent proof moves the tracked token to claimed. Probe failures
            // keep the spinner and the watcher keeps trying.
            if (checkClaim(sent) == PendingTokenClaimCheckResult.Claimed) {
                claimed(sent)
                return
            }
            interval = (interval + 1_000L).coerceAtMost(15_000L)
        }
    }

    /** Check Status, offered while the automatic watch is off. */
    fun checkClaimNow() {
        val sent = (step as? Step.Generated)?.sent ?: return
        // The last result stays on screen until the new one arrives, so
        // nothing hops while the check runs.
        isCheckingClaim = true
        scope.launch {
            val outcome = checkClaim(sent)
            // An unchanged notice does not announce itself again.
            if (outcome == claimCheckResult) outcome.spokenText()?.let(announce)
            claimCheckResult = outcome
            // The watcher may have seen the claim while this check was out: its
            // late "not yet" must not take the receipt back to the token.
            if (step !is Step.Claimed) {
                if (outcome == PendingTokenClaimCheckResult.Claimed) claimed(sent) else isCheckingClaim = false
            }
        }
    }

    private suspend fun checkClaim(sent: SentEcash): PendingTokenClaimCheckResult = runPendingTokenClaimCheck {
        // CDK flips the send transaction to completed when the mint reports the
        // proofs spent; the token-string probe covers tokens this install did
        // not send itself (iOS SendEcashFlow parity).
        wallet.checkSentTokenClaim(sent.token, sent.mintUrl)
    }

    private fun claimed(sent: SentEcash) {
        isCheckingClaim = false
        step = Step.Claimed(sent)
    }
}

/** The token on screen, claimed or not. */
internal val SendEcashFlow.Step.sentEcash: SentEcash?
    get() = when (this) {
        is SendEcashFlow.Step.Generated -> sent
        is SendEcashFlow.Step.Claimed -> sent
        SendEcashFlow.Step.Input, is SendEcashFlow.Step.Failed -> null
    }
