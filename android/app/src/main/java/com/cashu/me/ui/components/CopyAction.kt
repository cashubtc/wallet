package com.cashu.me.ui.components

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import com.cashu.me.Core.SensitiveClipboard
import com.cashu.me.Core.WalletHaptic
import com.cashu.me.Core.WalletHapticPerformer
import com.cashu.me.Core.rememberWalletHaptics

/**
 * The one way the app copies. Every copy feels the same: the value lands on
 * the clipboard, a light selection tick, and the toast naming what was copied.
 * A seed phrase or private key passes `sensitive = true`, which marks the clip
 * sensitive and takes it off the clipboard after two minutes
 * ([SensitiveClipboard]). iOS twin: the shared copy helper with
 * `HapticFeedback.selection()`.
 */
@Stable
class CopyAction internal constructor(
    private val context: Context,
    private val haptics: WalletHapticPerformer,
    private val toast: ConfirmationToastController?,
) {
    /**
     * Copies [text]. [label] is the clip's description for the system,
     * [toastMessage] is what the toast says ("Copied mint URL"); pass null
     * where the screen already confirms the copy itself.
     */
    fun copy(
        text: String,
        toastMessage: String?,
        label: String = "Cashu",
        sensitive: Boolean = false,
    ) {
        val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return
        val clip = ClipData.newPlainText(label, text)
        val clipId = if (sensitive) SensitiveClipboard.markSensitive(clip) else null
        val copied = runCatching { clipboard.setPrimaryClip(clip) }.isSuccess
        if (!copied) return
        if (clipId != null) SensitiveClipboard.didCopy(context, clipId)
        haptics.perform(WalletHaptic.Selection)
        if (toastMessage != null) toast?.show(toastMessage)
    }
}

@Composable
fun rememberCopyAction(): CopyAction {
    val context = LocalContext.current
    val haptics = rememberWalletHaptics()
    val toast = LocalConfirmationToastController.current
    return remember(context, haptics, toast) { CopyAction(context, haptics, toast) }
}
