package com.cashu.me.ui.bitchat

import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import com.cashu.me.nearby.BitchatCopy
import com.cashu.me.ui.components.CashuTextField
import com.cashu.me.ui.components.GhostButton
import com.cashu.me.ui.components.TextButtonContext

/** Names are short labels on a row; the session caps them at this too. */
internal const val NearbyNameMaxLength = 32

/**
 * A name field that saves on Done or on its trailing Save, which appears
 * only once the text differs. Used for your own name (Settings and the
 * request's pill) and for a remembered receiver's. An empty own name falls
 * back to the default two-word name, so it may be saved blank when
 * [allowsBlank]; a receiver's may not. [focusOnAppear] raises the keyboard
 * at once, for a sheet that holds only this field.
 */
@Composable
internal fun NearbyNameField(
    name: String,
    onSave: (String) -> Unit,
    modifier: Modifier = Modifier,
    label: String = BitchatCopy.YourName,
    allowsBlank: Boolean = true,
    focusOnAppear: Boolean = false,
) {
    val focusRequester = remember { FocusRequester() }
    var draft by rememberSaveable(name) { mutableStateOf(name) }
    val changed = draft.trim() != name.trim() && (allowsBlank || draft.isNotBlank())
    fun save() {
        if (changed) onSave(draft.trim())
    }
    CashuTextField(
        value = draft,
        onValueChange = { draft = it.take(NearbyNameMaxLength) },
        modifier = modifier
            .focusRequester(focusRequester)
            .testTag("bitchatNicknameField"),
        label = label,
        singleLine = true,
        keyboardOptions = KeyboardOptions(
            capitalization = KeyboardCapitalization.Words,
            imeAction = ImeAction.Done,
        ),
        keyboardActions = KeyboardActions(onDone = { save() }),
        trailingIcon = if (changed) {
            { GhostButton(text = BitchatCopy.Save, onClick = ::save, context = TextButtonContext.Compact) }
        } else {
            null
        },
    )
    if (focusOnAppear) {
        LaunchedEffect(Unit) { focusRequester.requestFocus() }
    }
}
