package com.cashu.me.ui.mints

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cancel
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SheetValue
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardCapitalization
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import com.cashu.me.Core.Wallet.userFacingWalletMessage
import com.cashu.me.Core.WalletManager
import com.cashu.me.Core.mintUrlCandidates
import com.cashu.me.Core.normalizeUserMintUrl
import com.cashu.me.ui.components.CashuModalBottomSheet
import com.cashu.me.ui.components.CashuTextField
import com.cashu.me.ui.components.CompactSheetContent
import com.cashu.me.ui.components.FlowSheetTitle
import com.cashu.me.ui.components.ReservedNoticeSlot
import com.cashu.me.ui.components.PrimaryButton
import com.cashu.me.ui.components.SecondaryButton
import com.cashu.me.ui.components.rememberSheetDismissAction
import com.cashu.me.ui.theme.CashuTheme
import com.cashu.me.ui.testing.UiTestTags
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.foundation.text.KeyboardActions
import com.cashu.me.ui.components.NoticeSeverity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

/**
 * URL entry for connecting a mint, without any sheet chrome of its own — the
 * host supplies the title, padding and dismissal. Used standalone by
 * [AddMintSheet] (Mints tab) and as the pushed step of
 * [ConnectMintSheetContent].
 *
 * There is no scanner here: the home scanner already answers a mint QR by
 * putting the URL on the clipboard, so the field's paste affordance is the
 * second half of that gesture. A scanned URL can still arrive via [initialUrl].
 */
/** The longest message the add-mint faces usually show, to size their error slot. */
internal const val AddMintErrorReserve =
    "No mint URL in your clipboard. Copy the mint's address, then paste."

@Composable
fun AddMintFormBody(
    walletManager: WalletManager,
    onAdded: () -> Unit,
    modifier: Modifier = Modifier,
    initialUrl: String = "",
    allowCleartextLocalTestMints: Boolean = false,
) {
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    val haptics = LocalHapticFeedback.current

    var url by remember(initialUrl) { mutableStateOf(initialUrl) }
    var error by remember { mutableStateOf<String?>(null) }
    // Only a malformed address is the field's fault; a mint that can't be
    // reached or an unusable clipboard is not, so the field isn't tinted.
    var fieldAtFault by remember { mutableStateOf(false) }
    var isAdding by remember { mutableStateOf(false) }

    fun pasteFromClipboard() {
        val clipboardText = clipboard.getText()?.text
        val candidate = clipboardText?.let {
            mintUrlCandidates(it, allowCleartextLocalTestMints).firstOrNull()
        }
        when {
            // The affordance only shows when the clipboard holds something, so
            // this branch is a guard against the clipboard changing underneath
            // rather than a case the user can normally reach.
            clipboardText.isNullOrBlank() -> error = "Clipboard is empty."
            candidate == null ->
                error = "No mint URL in your clipboard. Copy the mint's address, then paste."
            else -> {
                url = candidate
                error = null
            }
        }
        fieldAtFault = false
    }

    fun addMint() {
        val normalized = normalizeUserMintUrl(
            url,
            allowCleartextLocalTestMints = allowCleartextLocalTestMints,
        )
        if (normalized == null) {
            // Names the requirement, which no earlier copy does — the field's
            // placeholder is the only other place https:// appears.
            error = "That doesn't look like a mint address. Mint URLs start with https://."
            fieldAtFault = true
            return
        }
        error = null
        fieldAtFault = false
        isAdding = true
        scope.launch {
            // The add itself finishes even if the sheet is swiped away first
            // (it runs on the wallet's scope); this coroutine then ends with
            // the sheet, so a late result closes nothing that is open by then.
            runCatching { walletManager.addMint(normalized) }
                .onSuccess {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    url = ""
                    onAdded()
                }
                .onFailure {
                    if (it is CancellationException) throw it
                    error = it.userFacingWalletMessage
                }
            isAdding = false
        }
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(CashuTheme.spacing.snug),
    ) {
        CashuTextField(
            value = url,
            onValueChange = {
                url = it
                error = null
                fieldAtFault = false
            },
            label = "Mint URL",
            placeholder = "https://…",
            singleLine = true,
            // The words go below the buttons (see the end of this column);
            // the field only tints when its address is the problem.
            isError = error != null && fieldAtFault,
            modifier = Modifier
                .fillMaxWidth()
                .testTag(UiTestTags.AddMintUrl),
            // An address: the URL keyboard puts the slash and the dot on the
            // first layer, nothing is corrected, and the enter key adds the
            // mint, as the button does.
            keyboardOptions = KeyboardOptions(
                capitalization = KeyboardCapitalization.None,
                autoCorrectEnabled = false,
                keyboardType = KeyboardType.Uri,
                imeAction = ImeAction.Done,
            ),
            keyboardActions = KeyboardActions(
                onDone = { if (url.isNotBlank() && !isAdding) addMint() },
            ),
            // Clear stays where users expect it after typing, while Paste moves
            // to the sheet's secondary action slot so the text field itself
            // stays focused on URL entry.
            trailingIcon = if (url.isNotBlank()) {
                {
                    IconButton(
                        onClick = {
                            url = ""
                            error = null
                            fieldAtFault = false
                        },
                        modifier = Modifier.testTag(UiTestTags.AddMintClear),
                    ) {
                        Icon(Icons.Filled.Cancel, contentDescription = "Clear")
                    }
                }
            } else {
                null
            },
        )

        Text(
            // The label and placeholder already say "enter a mint URL"; the only
            // load-bearing sentence here is the trust one.
            text = "Mints are run by third parties; this wallet isn't affiliated " +
                "with any of them. Only add a mint you trust.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        Spacer(modifier = Modifier.height(CashuTheme.spacing.tight))

        val paste: @Composable (Modifier) -> Unit = { m ->
            SecondaryButton(
                text = "Paste",
                onClick = ::pasteFromClipboard,
                enabled = !isAdding,
                modifier = m.testTag(UiTestTags.AddMintPaste),
            )
        }
        val add: @Composable (Modifier) -> Unit = { m ->
            PrimaryButton(
                text = "Add mint",
                onClick = ::addMint,
                enabled = url.isNotBlank() && !isAdding,
                loading = isAdding,
                colors = ButtonDefaults.buttonColors(),
                modifier = m.testTag(UiTestTags.AddMintSubmit),
            )
        }
        // At large text the two halves can't hold their words: they stack,
        // the main action on top, as the confirmation sheets do.
        if (LocalDensity.current.fontScale >= 1.3f) {
            Column(verticalArrangement = Arrangement.spacedBy(CashuTheme.spacing.snug)) {
                add(Modifier.fillMaxWidth())
                paste(Modifier.fillMaxWidth())
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(CashuTheme.spacing.snug),
            ) {
                paste(Modifier.weight(1f))
                add(Modifier.weight(1f))
            }
        }

        // Every error here answers Paste or Add mint, so it sits below them,
        // in room held for it: the sheet keeps its height when one appears,
        // so the button just tapped never moves under the finger.
        ReservedNoticeSlot(
            text = error,
            reserveText = AddMintErrorReserve,
            severity = NoticeSeverity.Error,
        )
    }
}

/**
 * Bottom sheet for pasting/typing a mint URL — mirrors iOS `AddMintSheet`.
 * The Mints tab entry point; the wallet-home and Send entry points go through
 * [ConnectMintSheetContent] instead.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddMintSheet(
    walletManager: WalletManager,
    initialUrl: String = "",
    allowCleartextLocalTestMints: Boolean = false,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberBottomSheetState(
        initialValue = SheetValue.Hidden,
        enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
    )
    val dismiss = rememberSheetDismissAction(sheetState)
    CashuModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        sheetGesturesEnabled = !dismiss.isDismissing,
        containerColor = CashuTheme.colors.compactSheetContainer,
    ) {
        CompactSheetContent {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag(UiTestTags.AddMintSheet)
                    // At the largest sizes the form outgrows the screen; the
                    // error under the buttons must still be reachable.
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = CashuTheme.spacing.comfortable)
                    .navigationBarsPadding()
                    .padding(bottom = CashuTheme.spacing.comfortable),
                verticalArrangement = Arrangement.spacedBy(CashuTheme.spacing.snug),
            ) {
                // Reached from the Mints tab, not through the "Add by URL" link, so
                // this one keeps the plain name.
                FlowSheetTitle(title = "Add mint")

                AddMintFormBody(
                    walletManager = walletManager,
                    initialUrl = initialUrl,
                    allowCleartextLocalTestMints = allowCleartextLocalTestMints,
                    // A finished add closes the sheet on its way down, as the
                    // home Add mint does. Dropping it from composition took the
                    // window away in one frame, mid-slide if the user had
                    // already started to swipe it away during a slow add.
                    onAdded = { dismiss(onDismiss) },
                )
            }
        }
    }
}
