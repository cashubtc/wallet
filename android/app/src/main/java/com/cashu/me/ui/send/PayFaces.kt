package com.cashu.me.ui.send

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.cashu.me.Core.AmountDisplayPrimary
import com.cashu.me.Core.AmountFormatter
import com.cashu.me.Core.FiatDecimals
import com.cashu.me.Models.MintInfo
import com.cashu.me.ui.components.PayFlowTopSpacer
import com.cashu.me.ui.components.AmountEntryMintSelector
import com.cashu.me.ui.components.AmountFlipDisplay
import com.cashu.me.ui.components.AmountNote
import com.cashu.me.ui.components.InspectorRow
import com.cashu.me.ui.components.MintSelectorDirection
import com.cashu.me.ui.components.NoticeSeverity
import com.cashu.me.ui.components.NumberPadFooter
import com.cashu.me.ui.components.amountHeroHeight
import com.cashu.me.ui.components.entryNoteRoom
import com.cashu.me.ui.components.fittingEntryScale
import com.cashu.me.ui.components.leavingRoomAbove
import com.cashu.me.ui.components.settlesBeforePresses
import com.cashu.me.ui.theme.AmountScale
import com.cashu.me.ui.theme.CashuTheme

// The pay flow's faces, shared by Send and by Nearby (pay a phone close by):
// the pinned recipient row, the amount step, and the review's skeleton. Each
// takes what it shows as parameters or slots, so neither caller's rails leak
// into the other: Send fills them from its locked destination, Nearby from
// the receiver its Bluetooth session reached.

// PaymentStatusScreen's scaffold metrics, mirrored so the confirm face's hero
// band (amount / quote spinner / caution face) lands at the same Y as the
// status terminal's glyph — the pay transition then keeps the spinner still
// instead of jumping.
internal val ConfirmHeroMinHeight = 220.dp
private val ConfirmGlyphSlotSize = 72.dp
internal val ConfirmGlyphSize = 64.dp

/**
 * Recipient row, rendered once above the step swap so the recipient stays
 * pinned between the amount and confirm faces (iOS `toRow` parity).
 */
@Composable
internal fun ToRow(destination: String, modifier: Modifier = Modifier) {
    ToRow(accessibilityDescription = "Recipient $destination", modifier = modifier) {
        Text(
            text = destination,
            style = toRowRecipientStyle(),
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.MiddleEllipsis,
        )
    }
}

/**
 * [ToRow] with its own [recipient]: "To" in the link ink, then whoever is
 * paid. One TalkBack stop that reads [accessibilityDescription].
 */
@Composable
internal fun ToRow(
    accessibilityDescription: String,
    modifier: Modifier = Modifier,
    recipient: @Composable RowScope.() -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            // One "Recipient …" announcement (iOS parity), not "To" then the value.
            .clearAndSetSemantics { contentDescription = accessibilityDescription },
    ) {
        Text(
            text = "To",
            // iOS `.textLink`: 15pt medium in secondary ink.
            style = CashuTheme.type.mintSelector.copy(fontWeight = FontWeight.Medium),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.width(CashuTheme.spacing.snug))
        recipient()
    }
}

/** The recipient's ink in [ToRow]. */
@Composable
internal fun toRowRecipientStyle(): TextStyle =
    MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium)

/**
 * The review's skeleton (PaymentStatusScreen parity): a fixed top fraction,
 * then a [hero] band where the amount, a quote spinner or a caution face sits
 * at the status terminal's glyph height, the [details] under it in one scroll,
 * and the [footer]'s button pinned at the bottom. Send's confirm face and its
 * blocked amountless face use it, and so does Nearby's review, so all three
 * hand over to the status screen without the hero jumping.
 */
@Composable
internal fun PayReviewScaffold(
    hero: @Composable ColumnScope.() -> Unit,
    footer: @Composable ColumnScope.() -> Unit,
    details: @Composable ColumnScope.() -> Unit = {},
) {
    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val scaffoldHeight = maxHeight
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = CashuTheme.spacing.comfortable),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    // Room after the last line, as iOS PayFlowScaffold: scrolled to the end, it stops short of the buttons.
                    .padding(bottom = CashuTheme.spacing.section),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                PayFlowTopSpacer(scaffoldHeight)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = ConfirmHeroMinHeight),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                    content = hero,
                )
                details()
            }
            footer()
            Spacer(Modifier.navigationBarsPadding())
        }
    }
}

/**
 * The amount step: the entry hero over the keypad, with the paying mint's
 * selector (balance and Max) between them. Send's amount face, and Nearby's
 * when the request leaves the amount open.
 */
@Composable
internal fun AmountFace(
    amount: String,
    onAmountChange: (String) -> Unit,
    mint: MintInfo?,
    balanceText: String?,
    onPickMint: (() -> Unit)?,
    onUseMax: () -> Unit,
    isFindingMax: Boolean,
    notice: String?,
    maxFeedback: String?,
    amountSats: Long,
    entryPrimary: AmountDisplayPrimary,
    onFlipEntryPrimary: (AmountDisplayPrimary) -> Unit,
    btcPrice: Double?,
    fiatCurrencyCode: String,
    useBitcoinSymbol: Boolean,
    formatter: AmountFormatter,
    cashuRequestFeePresentation: CashuRequestFeePresentation?,
    onContinue: () -> Unit,
    // The words for a shortfall against [mint]'s balance.
    insufficientNote: String = "Insufficient balance",
    // Another rail could pay this (the route row is on review), so a
    // shortfall here is said but doesn't block Continue.
    anotherRailCanPay: Boolean = false,
    // A Bitcoin address: one "N available · Max" line for whichever rail
    // pays (§8); review's From row names it.
    balanceLineOnly: Boolean = false,
) {
    val mintBalance = mint?.balance ?: 0L
    val validation = UnifiedSendAmountEntry.validation(amountSats, mintBalance)
    val insufficient = validation == UnifiedSendAmountValidation.InsufficientBalance
    // A Max that couldn't settle explains why; otherwise the balance check.
    val noticeText = notice ?: insufficientNote.takeIf { insufficient } ?: maxFeedback
    val isFiatEntry = entryPrimary == AmountDisplayPrimary.Fiat
    // The mint selector states the available balance, so repeating it in the
    // note would add visual noise.
    val note = noticeText?.let {
        AmountNote(it, if (notice == null && !insufficient) NoticeSeverity.Info else NoticeSeverity.Caution)
    }
    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val noteRoom = entryNoteRoom(note, maxWidth - CashuTheme.spacing.comfortable * 2)
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = CashuTheme.spacing.comfortable),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            // One flexible cell, the amount centered in it (iOS SendView parity).
            // A note takes the conversion line under the amount, so it never
            // pushes the amount up. Where the cell is short the amount steps down
            // a rung instead of squeezing that line out.
            BoxWithConstraints(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                contentAlignment = Alignment.Center,
            ) {
                AmountFlipDisplay(
                    amountSats = amountSats,
                    primary = entryPrimary,
                    onFlip = onFlipEntryPrimary,
                    btcPrice = btcPrice,
                    currencyCode = fiatCurrencyCode,
                    useBitcoinSymbol = useBitcoinSymbol,
                    entryRaw = amount,
                    entryScale = fittingEntryScale(maxHeight, noteRoom),
                    primaryAccessibilityPrefix = "Send amount",
                    note = note,
                    holdsNoteLine = true,
                )
            }
            if (cashuRequestFeePresentation != null) {
                // Amount-entry metadata over the keypad, not a run of detail
                // rows, so it stays bare (iOS's scanner keypad does the same).
                EstimatedCashuRequestFeeRow(cashuRequestFeePresentation)
                Spacer(Modifier.height(CashuTheme.spacing.snug))
            }
            // Under the amount, over the keypad (Send Ecash / Receive parity).
            if (mint != null) {
                AmountEntryMintSelector(
                    direction = MintSelectorDirection.Source,
                    mint = mint,
                    balanceText = balanceText,
                    showsMint = !balanceLineOnly,
                    onPickMint = onPickMint.takeUnless { balanceLineOnly },
                    // Gated on a spendable balance, the way Send Ecash already does
                    // it — an empty mint offered a Max that filled in zero.
                    onUseMax = onUseMax.takeIf { mintBalance > 0L },
                    isFindingMax = isFindingMax,
                )
                Spacer(Modifier.height(CashuTheme.spacing.snug))
            }
            NumberPadFooter(
                amount = amount,
                onAmountChange = onAmountChange,
                buttonText = "Continue",
                onButtonClick = onContinue,
                modifier = Modifier.leavingRoomAbove(amountHeroHeight(AmountScale.Compact) + noteRoom),
                decimals = if (isFiatEntry) FiatDecimals.of(fiatCurrencyCode) else 0,
                buttonEnabled = UnifiedSendAmountEntry.canContinue(validation, anotherRailCanPay) && !isFindingMax,
                // Arrives where Change Amount was tapped on the confirm face.
                buttonModifier = Modifier.settlesBeforePresses(),
            )
        }
    }
}

@Composable
private fun EstimatedCashuRequestFeeRow(
    presentation: CashuRequestFeePresentation,
    modifier: Modifier = Modifier,
) {
    InspectorRow(
        label = "Estimated fee",
        value = presentation.value,
        valueMonospaced = presentation.valueMonospaced,
        loading = presentation.loading,
        modifier = modifier.semantics(mergeDescendants = true) {
            stateDescription = if (presentation.loading) "Calculating" else presentation.value
        },
    )
}

/**
 * Preflight caution, in the status faces' hero anatomy — glyph over a centered
 * message where the amount sits (iOS `confirmCautionFace` parity). Always the
 * orange warning triangle: a quote failure or balance shortfall spends
 * nothing, so it never wears the terminal failures' red. The recovery CTA
 * lives in the pinned bottom slot.
 */
@Composable
internal fun ConfirmCautionFace(message: String, detail: String? = null) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(CashuTheme.spacing.comfortable),
    ) {
        Box(
            modifier = Modifier.size(ConfirmGlyphSlotSize),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Rounded.Warning,
                contentDescription = null,
                tint = CashuTheme.colors.onPendingContainer,
                modifier = Modifier.size(ConfirmGlyphSize),
            )
        }
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(CashuTheme.spacing.snug),
        ) {
            Text(
                text = message,
                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(horizontal = CashuTheme.spacing.page),
            )
            detail?.let {
                Text(
                    text = it,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(horizontal = CashuTheme.spacing.page),
                )
            }
        }
    }
}
