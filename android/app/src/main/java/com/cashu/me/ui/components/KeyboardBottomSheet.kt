package com.cashu.me.ui.components

import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imeAnimationTarget
import androidx.compose.foundation.layout.union
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.SheetValue
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import com.cashu.me.ui.theme.CashuTheme
import kotlinx.coroutines.flow.first

/**
 * A compact sheet that is there to be typed in: [content] focuses its field as
 * it appears, and the sheet and the keyboard rise and leave as one move, as on
 * iOS. [content] closes the sheet through the action it is given, which runs
 * its follow-up once the sheet has gone.
 *
 * Material restarts the sheet's slide each time its content changes height.
 * Padding for the keyboard frame by frame therefore held the sheet still, under
 * the keyboard, until the keyboard had finished moving. So on the way in the
 * sheet aims for where the keyboard is going, and on the way out it keeps the
 * room it had. Between the two it follows the keyboard's frames, so putting the
 * keyboard away on its own takes the sheet down with it.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun KeyboardBottomSheet(
    onDismissRequest: () -> Unit,
    content: @Composable (dismiss: SheetDismissAction) -> Unit,
) {
    val sheetState = rememberBottomSheetState(
        initialValue = SheetValue.Hidden,
        enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
    )
    val dismiss = rememberSheetDismissAction(sheetState)
    var arrived by remember { mutableStateOf(false) }
    LaunchedEffect(sheetState) {
        snapshotFlow { sheetState.currentValue == SheetValue.Expanded && !sheetState.isAnimationRunning }
            .first { it }
        arrived = true
    }
    // Close, Back, a tap outside or a swipe. Hidden before the first show is
    // the sheet's starting point, not a close.
    var shown by remember { mutableStateOf(false) }
    LaunchedEffect(sheetState) {
        snapshotFlow { sheetState.targetValue }.first { it != SheetValue.Hidden }
        shown = true
    }
    val closing = shown && sheetState.targetValue == SheetValue.Hidden
    CashuModalBottomSheet(
        onDismissRequest = onDismissRequest,
        sheetState = sheetState,
        sheetGesturesEnabled = !dismiss.isDismissing,
        containerColor = CashuTheme.colors.compactSheetContainer,
        contentWindowInsets = {
            val insets = BottomSheetDefaults.modalWindowInsets
            val ime = WindowInsets.ime
            val density = LocalDensity.current
            val heldKeyboard = remember(closing) { WindowInsets(bottom = ime.getBottom(density)) }
            when {
                closing -> insets.union(heldKeyboard)
                arrived -> insets
                else -> insets.union(WindowInsets.imeAnimationTarget)
            }
        },
    ) {
        val keyboard = LocalSoftwareKeyboardController.current
        LaunchedEffect(closing) { if (closing) keyboard?.hide() }
        CompactSheetContent { content(dismiss) }
    }
}
