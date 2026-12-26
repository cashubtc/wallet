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
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.cashu.me.Core.AmountDisplayPrimary
import com.cashu.me.Core.AmountFormatter
import com.cashu.me.Core.FiatDecimals
import com.cashu.me.Models.MintInfo
import com.cashu.me.ui.components.AmountEntryMintSelector
import com.cashu.me.ui.components.AmountFlipDisplay
import com.cashu.me.ui.components.AmountNote
import com.cashu.me.ui.components.DetailCostLine
import com.cashu.me.ui.components.DetailLine
import com.cashu.me.ui.components.DetailLines
import com.cashu.me.ui.components.DetailQuote
import com.cashu.me.ui.components.DetailWords
import com.cashu.me.ui.components.MintSelectorDirection
import com.cashu.me.ui.components.NoticeSeverity
import com.cashu.me.ui.components.NumberPadFooter
import com.cashu.me.ui.components.PayFlowTopSpacer
import com.cashu.me.ui.components.amountHeroHeight
import com.cashu.me.ui.components.entryNoteRoom
import com.cashu.me.ui.components.fittingEntryScale
import com.cashu.me.ui.components.leavingRoomAbove
import com.cashu.me.ui.components.scrollEndDivider
import com.cashu.me.ui.components.settlesBeforePresses
import com.cashu.me.ui.theme.AmountScale
import com.cashu.me.ui.theme.CashuTheme

// The pay flow's faces, shared by Send and by Nearby (pay a phone close by):
// the pinned recipient row, the amount step, and the review's skeleton. Each
// takes what it shows as parameters or slots, so neither caller's rails leak
// into the other: Send fills them from its locked destination, Nearby from
// the receiver its Bluetooth session reached.

// The status terminal's glyph, mirrored, so a caution on a review sits where
// the status screen's icon does.
private val ConfirmGlyphSlotSize = 72.dp
internal val ConfirmGlyphSize = 64.dp

// A review's metrics, iOS `PayReviewHeroMetrics`.

/** Clear space above the amount in a review. */
internal val PayReviewAmountInset = 40.dp

/**
 * How far a review's avatars may reach into that space, leaving 16dp between
 * them and the amount.
 */
private val PayReviewAccessoryReach = 24.dp

/** Above the avatars at the top of a review. */
internal val PayReviewAccessoryTopPadding = 20.dp

/**
 * From the amount to the first line, where no mint selector sits between
 * them. The selector brings its own room.
 */
internal val PayReviewLinesGap = 14.dp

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
 * A review's skeleton. The [content] starts where every pay flow's hero does
 * ([PayFlowTopSpacer]) and scrolls: the amount, the mint that pays and what is
 * worth saying about the payment, in lines. The [footer] is pinned under it
 * with the button, and what the payment costs right above that
 * ([com.cashu.me.ui.components.DetailCostLine]). Send's review and its blocked
 * amountless face use it, and so do Nearby's and Transfer's, so all of them
 * hand over to the status screen from the same place.
 *
 * The content column has no side margin: lines and notes bring their own, and
 * the amount and the mint selector take the screen's.
 *
 * @param topAccessory who or which mints the payment is about, above the
 *   amount ([com.cashu.me.ui.components.DetailParty]).
 */
@Composable
internal fun PayReviewScaffold(
    footer: @Composable ColumnScope.() -> Unit,
    modifier: Modifier = Modifier,
    topAccessory: @Composable () -> Unit = {},
    content: @Composable ColumnScope.() -> Unit,
) {
    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val scaffoldHeight = maxHeight
        // While the lines run on below the buttons (a New mint note among
        // them), a hairline over the buttons says so, Material's way. iOS
        // shows them behind its buttons instead (PayFlowScaffold).
        val scroll = rememberScrollState()
        Column(modifier = Modifier.fillMaxSize()) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .scrollEndDivider(scroll, CashuTheme.colors.canvasDivider)
                    .verticalScroll(scroll)
                    // Room after the last line, as iOS PayFlowScaffold: scrolled to the end, it stops short of the buttons.
                    .padding(bottom = CashuTheme.spacing.section),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                PayFlowTopSpacer(
                    containerHeight = scaffoldHeight,
                    reach = PayReviewAccessoryReach,
                    accessory = topAccessory,
                )
                content()
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = CashuTheme.spacing.comfortable),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                // A line cut off at the hairline never touches what the payment
                // costs or the first button (iOS PayFlowScaffold's footerGap).
                Spacer(Modifier.height(CashuTheme.spacing.default))
                footer()
                // The status screen's footer inset, so the button holds the
                // place Done takes.
                Spacer(Modifier.height(CashuTheme.spacing.comfortable))
                Spacer(Modifier.navigationBarsPadding())
            }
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
    onContinue: () -> Unit,
    // What paying a Cashu Request will cost, over Continue. Null for a payment
    // whose fee the review quotes.
    requestCost: PaymentCost? = null,
) {
    val mintBalance = mint?.balance ?: 0L
    val validation = UnifiedSendAmountEntry.validation(amountSats, mintBalance)
    val insufficient = validation == UnifiedSendAmountValidation.InsufficientBalance
    // A Max that couldn't settle explains why; otherwise the balance check.
    val noticeText = notice ?: "Insufficient balance".takeIf { insufficient } ?: maxFeedback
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
            // Under the amount, over the keypad (Send Ecash / Receive parity).
            if (mint != null) {
                AmountEntryMintSelector(
                    direction = MintSelectorDirection.Source,
                    mint = mint,
                    balanceText = balanceText,
                    onPickMint = onPickMint,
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
                buttonEnabled = validation == UnifiedSendAmountValidation.Valid && !isFindingMax,
                // Arrives where Change Amount was tapped on the confirm face.
                buttonModifier = Modifier.settlesBeforePresses(),
                aboveButton = {
                    if (requestCost != null) {
                        // Keeps its room while an amount is typed, so the
                        // keypad above it never moves.
                        DetailCostLine(
                            text = requestCost.text,
                            isPending = requestCost.isPending,
                            holdsPlace = true,
                        )
                    }
                },
            )
        }
    }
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

/**
 * Under a Cashu Request's amount: what has to happen before it can be paid,
 * when its mint can't pay as it stands, and what the request is for. iOS:
 * `CashuRequestReviewLines`.
 *
 * @param followsMint the mint selector is above, and brings its own room.
 */
@Composable
internal fun CashuRequestReviewLines(
    mint: DetailWords.RequestMint?,
    memo: String?,
    followsMint: Boolean = true,
) {
    DetailLines(topGap = if (followsMint) 0.dp else PayReviewLinesGap) {
        mint?.let { DetailLine(it.text, isCaution = it.isCaution) }
        memo?.trim()?.takeIf { it.isNotEmpty() }?.let { DetailQuote(it, label = "Memo") }
    }
}
