package com.cashu.me.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.cashu.me.ui.theme.CashuTheme

/**
 * The badges of one request, centred under its code and over its rows: side by
 * side while they fit, one under the other when they don't. The line is as
 * tall as a row whether or not what is on it can be pressed, with room under it
 * so it reads with the lines about the code and not as a row.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DetailBadges(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    FlowRow(
        modifier = modifier
            .fillMaxWidth()
            .padding(bottom = CashuTheme.spacing.default)
            .heightIn(min = DetailRowMinHeight),
        horizontalArrangement = Arrangement.spacedBy(CashuTheme.spacing.snug, Alignment.CenterHorizontally),
        verticalArrangement = Arrangement.spacedBy(CashuTheme.spacing.tight, Alignment.CenterVertically),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) { content() }
}

/**
 * What a request doesn't have yet and can still be given, as a button that
 * says so ("Set an amount"): the page's own quiet capsule, small. Once it is
 * set the badge goes and the fact takes its row, so every row has a value.
 *
 * iOS draws the same (`DetailBadge`).
 */
@Composable
internal fun DetailBadge(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    SmallSecondaryButton(text = text, onClick = onClick, modifier = modifier, enabled = enabled)
}
