package com.cashu.me.ui.components

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.cashu.me.format.PhoneClock

/**
 * The phone's clock as Compose state, so a screen that shows a time redraws when
 * the clock changes. There is one, as there is one phone.
 */
internal object ComposePhoneClock : PhoneClock {
    override var uses24Hours: Boolean? by mutableStateOf(null)
}
