package com.cashu.me.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf

/**
 * Scopes the opaque compact-sheet control vocabulary without changing global
 * fields or full-screen surfaces. The native Material sheet remains responsible
 * for shape, elevation, dimming, and gesture behavior.
 */
internal val LocalCompactSheetStyle = compositionLocalOf { false }

/**
 * True while content sits on a sheet's own grey (the compact sheet's
 * `compactSheetContainer`, or Material's default sheet colour) rather than on
 * the white or black canvas. [LocalCompactSheetStyle] can't tell: a flow sheet
 * keeps it when it grows to the full-height canvas. [CashuModalBottomSheet]
 * sets it from the colour it draws.
 */
internal val LocalOnSheetGround = compositionLocalOf { false }

@Composable
fun CompactSheetContent(content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalCompactSheetStyle provides true, content = content)
}
