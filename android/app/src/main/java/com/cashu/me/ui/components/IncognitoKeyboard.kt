package com.cashu.me.ui.components

import android.view.inputmethod.EditorInfo
import androidx.compose.runtime.Composable
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.platform.PlatformTextInputMethodRequest

/**
 * Fields inside this open the keyboard in incognito mode: the keyboard is
 * asked not to learn what is typed, so a private key or a seed word never
 * comes back later as a suggestion in another app (Gboard shows its incognito
 * icon). Compose's `KeyboardOptions` has no switch for this, so the request
 * to the keyboard is amended on its way out.
 *
 * This is used instead of the password keyboard on purpose: a password field
 * invites password managers to offer to save the value, and hides it as dots.
 * Use it for private keys (nsec) and seed words only.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun IncognitoKeyboard(content: @Composable () -> Unit) {
    InterceptPlatformTextInput(
        interceptor = { request, nextHandler ->
            val incognito = PlatformTextInputMethodRequest { outAttributes ->
                request.createInputConnection(outAttributes).also {
                    outAttributes.imeOptions =
                        outAttributes.imeOptions or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
                }
            }
            nextHandler.startInputMethod(incognito)
        },
        content = content,
    )
}
