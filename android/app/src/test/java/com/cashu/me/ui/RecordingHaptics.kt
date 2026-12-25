package com.cashu.me.ui

import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import com.cashu.me.ui.components.WalletHaptic

/** What a flow made the phone do, in order. */
internal class RecordingHaptics : HapticFeedback {
    val taps = mutableListOf<HapticFeedbackType>()
    val outcomes = mutableListOf<WalletHaptic>()

    override fun performHapticFeedback(hapticFeedbackType: HapticFeedbackType) {
        taps += hapticFeedbackType
    }

    fun perform(haptic: WalletHaptic) {
        outcomes += haptic
    }
}
