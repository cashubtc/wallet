package com.cashu.me.ui.bitchat

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Radar
import androidx.compose.ui.graphics.vector.ImageVector

/**
 * The one glyph for Nearby wherever it appears: Send's method row, the
 * receiver's pill on a Cashu Request and Settings › Nearby payments. A radar
 * previews the sheet it opens and says "someone close by" without naming a
 * transport. Bluetooth glyphs stay only where Bluetooth itself is the problem
 * (permission, Bluetooth off, unavailable).
 */
internal val NearbyIcon: ImageVector
    get() = Icons.Outlined.Radar
