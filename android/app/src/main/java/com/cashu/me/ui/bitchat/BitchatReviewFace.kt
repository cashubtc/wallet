package com.cashu.me.ui.bitchat

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.cashu.me.Core.AmountParts
import com.cashu.me.Core.compatibleMintsForCashuPaymentRequest
import com.cashu.me.Core.selectMintForCashuPaymentRequest
import com.cashu.me.bitchat.session.NearbyPaymentRequest
import com.cashu.me.bitchat.store.PeerTrustState
import com.cashu.me.ui.components.AmountEntryMintSelector
import com.cashu.me.ui.components.AmountHero
import com.cashu.me.ui.components.AmountText
import com.cashu.me.ui.components.CashuTextField
import com.cashu.me.ui.components.DescriptionDetailRow
import com.cashu.me.ui.components.DetailActionFooter
import com.cashu.me.ui.components.DetailNote
import com.cashu.me.ui.components.DetailNotes
import com.cashu.me.ui.components.InlineNotice
import com.cashu.me.ui.components.InspectorRow
import com.cashu.me.ui.components.MintPickerSheet
import com.cashu.me.ui.components.MintSelectorDirection
import com.cashu.me.ui.components.NoticeSeverity
import com.cashu.me.ui.components.PrimaryButton
import com.cashu.me.ui.components.minHeightWithEndRoom
import com.cashu.me.ui.components.paymentDetailWidth
import com.cashu.me.ui.components.scrollEndDivider
import com.cashu.me.ui.theme.AmountScale
import com.cashu.me.ui.theme.CashuTheme
import com.cashu.me.ui.theme.withMonoDigits

/**
 * Verify & Send: who the authenticated Noise session reached, the safety code
 * to compare face to face, the amount (entered here when the request leaves
 * it open), the mint it is paid from, and whether to remember this receiver.
 * Laid out like Send's review: identity and amount over the payment facts,
 * one primary action pinned at the foot.
 */
@Composable
internal fun BitchatReviewFace(
    offer: NearbyPaymentRequest,
    context: BitchatPayContext,
    submitting: Boolean,
    onConfirm: (amountSats: Long, mintUrl: String, rememberLabel: String?) -> Unit,
    modifier: Modifier = Modifier,
) {
    val formatter = context.formatter
    val trust = offer.trustState
    val needsVerification = BitchatPresentation.needsVerification(trust)
    val isSat = offer.unit.equals("sat", ignoreCase = true)
    val fixedAmount = offer.amount?.takeIf { it > 0L }

    var amountText by rememberSaveable(offer.requestId) { mutableStateOf("") }
    var chosenMintUrl by rememberSaveable(offer.requestId) { mutableStateOf<String?>(null) }
    var rememberReceiver by rememberSaveable(offer.requestId, offer.noisePublicKeyHex) {
        mutableStateOf(BitchatPresentation.rememberByDefault(trust))
    }
    var rememberLabel by rememberSaveable(offer.requestId, offer.noisePublicKeyHex) {
        mutableStateOf(offer.advertisedNickname)
    }
    var mintPickerOpen by remember { mutableStateOf(false) }

    val amount: Long? = fixedAmount ?: amountText.toLongOrNull()?.takeIf { it > 0L }
    val summary = remember(offer) { BitchatPresentation.summaryOf(offer) }
    val compatible = remember(summary, context.mints) {
        compatibleMintsForCashuPaymentRequest(summary, context.mints)
    }
    val payingMint = selectMintForCashuPaymentRequest(
        request = summary,
        mints = context.mints,
        selectedMintUrl = chosenMintUrl,
        activeMintUrl = context.activeMintUrl,
        amountSats = amount,
    )
    // Shown even when it can't cover the amount, so the row never jumps.
    val shownMint = payingMint ?: selectMintForCashuPaymentRequest(
        request = summary,
        mints = context.mints,
        selectedMintUrl = chosenMintUrl,
        activeMintUrl = context.activeMintUrl,
        amountSats = null,
    )

    val notes = buildList {
        when {
            !isSat -> add(
                DetailNote(
                    text = "Only sat requests can be paid over Bitchat.",
                    severity = NoticeSeverity.Error,
                ),
            )
            compatible.isEmpty() -> add(
                DetailNote(
                    title = "No accepted mint",
                    text = "This receiver only accepts mints you haven't added.",
                    severity = NoticeSeverity.Caution,
                ),
            )
            amount != null && payingMint == null -> add(
                DetailNote(
                    title = "Not enough balance",
                    text = "None of the mints this receiver accepts holds enough to pay this amount.",
                    severity = NoticeSeverity.Caution,
                ),
            )
        }
    }
    val canSend = isSat && amount != null && payingMint != null && !submitting
    val sendLabel = amount?.let { "Send ${BitchatPresentation.formatAmount(it, offer.unit, formatter, context.useBitcoinSymbol)}" }
        ?: "Send"

    Column(modifier = modifier.fillMaxSize().testTag("bitchatReview")) {
        val scroll = rememberScrollState()
        BoxWithConstraints(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .scrollEndDivider(scroll, CashuTheme.colors.canvasDivider),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(scroll)
                    .minHeightWithEndRoom(maxHeight, CashuTheme.spacing.section)
                    .padding(horizontal = CashuTheme.spacing.comfortable),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Spacer(Modifier.height(CashuTheme.spacing.snug))
                ReceiverIdentity(offer)

                if (trust is PeerTrustState.PossibleImpersonation) {
                    Spacer(Modifier.height(CashuTheme.spacing.default))
                    InlineNotice(
                        title = "Different key",
                        text = "This phone uses a different key than your saved receiver " +
                            "“${trust.conflictingLabel}”. Only pay if the safety code below matches " +
                            "the code on their screen.",
                        severity = NoticeSeverity.Caution,
                        showsContainer = true,
                        modifier = Modifier.paymentDetailWidth(),
                    )
                }

                Spacer(Modifier.height(CashuTheme.spacing.section))
                if (fixedAmount != null) {
                    AmountHero(
                        parts = if (isSat) {
                            formatter.satsParts(fixedAmount, context.useBitcoinSymbol)
                        } else {
                            AmountParts.parse(
                                BitchatPresentation.formatAmount(fixedAmount, offer.unit, formatter, context.useBitcoinSymbol),
                            )
                        },
                        scale = AmountScale.Confirm,
                        accessibilityPrefix = "Amount",
                    )
                } else if (isSat) {
                    CashuTextField(
                        value = amountText,
                        onValueChange = { typed -> amountText = typed.filter(Char::isDigit).take(MaxAmountDigits) },
                        modifier = Modifier
                            .paymentDetailWidth()
                            .testTag("bitchatAmountField"),
                        label = "Amount (sat)",
                        placeholder = "0",
                        singleLine = true,
                        textStyle = MaterialTheme.typography.headlineSmall.withMonoDigits(),
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Number,
                            imeAction = ImeAction.Done,
                        ),
                    )
                }
                amount?.takeIf { isSat }?.let(context.fiatFor)?.let { fiat ->
                    Spacer(Modifier.height(CashuTheme.spacing.micro))
                    AmountText(
                        text = fiat,
                        style = CashuTheme.type.amountSecondary,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                shownMint?.let { mint ->
                    Spacer(Modifier.height(CashuTheme.spacing.snug))
                    AmountEntryMintSelector(
                        direction = MintSelectorDirection.Source,
                        mint = mint,
                        // An open amount is typed against what the mint holds.
                        balanceText = if (fixedAmount == null) {
                            formatter.formatWalletSats(mint.balance, context.useBitcoinSymbol)
                        } else {
                            null
                        },
                        onPickMint = if (compatible.size > 1) ({ mintPickerOpen = true }) else null,
                        enabled = !submitting,
                    )
                }

                Spacer(Modifier.height(CashuTheme.spacing.section))
                Column(modifier = Modifier.paymentDetailWidth()) {
                    InspectorRow(
                        label = "Safety code",
                        value = offer.safetyCode,
                        valueMonospaced = true,
                        modifier = Modifier.testTag("bitchatSafetyCode"),
                    )
                    InspectorRow(
                        label = "Key",
                        value = offer.shortFingerprint,
                        valueMonospaced = true,
                    )
                    if (needsVerification) {
                        Text(
                            text = "Match this code with the receiver's screen",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(vertical = CashuTheme.spacing.micro),
                        )
                    }
                    offer.description?.takeIf { it.isNotBlank() }?.let { memo ->
                        DescriptionDetailRow(description = memo, label = "Memo")
                    }
                    DetailNotes(notes = notes)
                    if (needsVerification) {
                        Spacer(Modifier.height(CashuTheme.spacing.snug))
                        RememberReceiverControl(
                            checked = rememberReceiver,
                            onCheckedChange = { rememberReceiver = it },
                            label = rememberLabel,
                            onLabelChange = { rememberLabel = it.take(MaxLabelLength) },
                            enabled = !submitting,
                        )
                    }
                }
            }
        }

        DetailActionFooter {
            PrimaryButton(
                text = sendLabel,
                onClick = {
                    val mint = payingMint ?: return@PrimaryButton
                    val sats = amount ?: return@PrimaryButton
                    val label = rememberLabel.trim()
                        .ifEmpty { offer.advertisedNickname }
                        .takeIf { needsVerification && rememberReceiver }
                    onConfirm(sats, mint.url, label)
                },
                enabled = canSend,
                loading = submitting,
                modifier = Modifier.fillMaxWidth().testTag("bitchatSend"),
            )
        }
    }

    if (mintPickerOpen) {
        MintPickerSheet(
            mints = compatible,
            activeMintUrl = shownMint?.url,
            title = "From",
            onSelect = { mint -> chosenMintUrl = mint?.url },
            onDismiss = { mintPickerOpen = false },
            unavailableReason = { mint ->
                if (amount != null && mint.balance < amount) "Not enough balance" else null
            },
        )
    }
}

/** Monogram, name and trust for the receiver the Noise session authenticated. */
@Composable
private fun ReceiverIdentity(offer: NearbyPaymentRequest) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(CashuTheme.spacing.tight),
    ) {
        BitchatMonogram(name = offer.displayName, trust = offer.trustState, size = 56.dp)
        Text(
            text = offer.displayName,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        when (offer.trustState) {
            PeerTrustState.New -> Text(
                text = "New receiver",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            else -> BitchatTrustLabel(trust = offer.trustState)
        }
    }
}

/** A switch row; when on, the local name this receiver is saved under. */
@Composable
private fun RememberReceiverControl(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    label: String,
    onLabelChange: (String) -> Unit,
    enabled: Boolean,
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .toggleable(
                    value = checked,
                    enabled = enabled,
                    role = Role.Switch,
                    onValueChange = onCheckedChange,
                )
                .testTag("bitchatRememberReceiver"),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f).padding(end = CashuTheme.spacing.default)) {
                Text(
                    text = "Remember receiver",
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = "Recognize this phone's key next time",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            // The row is the control; a null callback keeps the thumb from
            // becoming a second TalkBack stop (as Settings' switch rows do).
            Switch(checked = checked, onCheckedChange = null, enabled = enabled)
        }
        AnimatedVisibility(
            visible = checked,
            enter = fadeIn() + expandVertically(),
            exit = fadeOut() + shrinkVertically(),
        ) {
            CashuTextField(
                value = label,
                onValueChange = onLabelChange,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = CashuTheme.spacing.micro)
                    .testTag("bitchatRememberLabel"),
                enabled = enabled,
                label = "Save as",
                singleLine = true,
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.Words,
                    imeAction = ImeAction.Done,
                ),
            )
        }
    }
}

/** 21 million BTC in sats has 16 digits. */
private const val MaxAmountDigits = 16
private const val MaxLabelLength = 32
