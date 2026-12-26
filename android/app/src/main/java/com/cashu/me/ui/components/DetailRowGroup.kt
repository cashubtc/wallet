package com.cashu.me.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.ParentDataModifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.dp
import com.cashu.me.ui.theme.CashuTheme

private val DetailRowMinHeight = 48.dp
private val DetailRowGlyphSize = 18.dp
private const val DetailRowsStackAtFontScale = 1.3f

/**
 * The rows of a page of details: identifiers and plain facts kept for support,
 * each a small label over its value, on the bare page. Two short facts share a
 * line; one that can be copied or opened takes a line of its own. Payment
 * screens say their facts in words instead ([DetailLines]). iOS:
 * `DetailRowGroup`.
 *
 * Each row must be one child. The rows carry the page's side margin
 * themselves, so a pressed row's ripple runs the whole width: place the group
 * with no horizontal padding.
 *
 *     DetailRowGroup {
 *         DetailFactRow(label = "Method", value = "Lightning (BOLT11)")
 *         DetailFactRow(label = "Quote ID", value = shortId, onClick = { copy(id) })
 *     }
 */
@Composable
fun DetailRowGroup(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Layout(content = content, modifier = modifier.detailColumn()) { measurables, constraints ->
        val width = if (constraints.hasBoundedWidth) constraints.maxWidth else DetailColumnMaxWidth.roundToPx()
        val column = width / 2
        val pairs = fontScale <= DetailRowsStackAtFontScale
        val isShort = measurables.map { row ->
            pairs && row.parentData !== DetailRowTakesLine &&
                row.maxIntrinsicWidth(Constraints.Infinity) <= column
        }
        val lines = detailRowLines(isShort).map { rows ->
            val rowWidth = if (rows.size == 2) column else width
            rows.map { measurables[it].measure(Constraints.fixedWidth(rowWidth)) }
        }
        layout(width, constraints.constrainHeight(lines.sumOf { line -> line.maxOf { it.height } })) {
            var y = 0
            lines.forEach { line ->
                line.forEachIndexed { index, row -> row.placeRelative(index * column, y) }
                y += line.maxOf { it.height }
            }
        }
    }
}

/** A [DetailRowGroup] under its own title, lined up with the rows' text. */
@Composable
fun DetailRowSection(title: String, rows: @Composable () -> Unit) {
    Column(modifier = Modifier.detailColumn()) {
        SectionHeader(
            text = title,
            // The rows bring most of the gap under the title themselves.
            contentPadding = PaddingValues(
                start = CashuTheme.spacing.comfortable,
                end = CashuTheme.spacing.comfortable,
                bottom = CashuTheme.spacing.micro,
            ),
        )
        DetailRowGroup(content = rows)
    }
}

/** Which rows share a line: neighbours that each fit in half the width. */
internal fun detailRowLines(isShort: List<Boolean>): List<List<Int>> {
    val lines = ArrayList<List<Int>>()
    var index = 0
    while (index < isShort.size) {
        if (index + 1 < isShort.size && isShort[index] && isShort[index + 1]) {
            lines += listOf(index, index + 1)
            index += 2
        } else {
            lines += listOf(index)
            index += 1
        }
    }
    return lines
}

/** Marks a row that always takes a line of its own. */
private object DetailRowTakesLine : ParentDataModifier {
    override fun Density.modifyParentData(parentData: Any?): Any = DetailRowTakesLine
}

/**
 * One fact on a page of details: its label over its value. With an [onClick]
 * the whole row copies the value, and a glyph at the end edge says so.
 */
@Composable
fun DetailFactRow(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    maxLines: Int = Int.MAX_VALUE,
    onClickLabel: String = "Copy",
    onClick: (() -> Unit)? = null,
) {
    Row(
        modifier = modifier
            .then(
                if (onClick != null) {
                    DetailRowTakesLine.then(
                        Modifier.clickable(onClickLabel = onClickLabel, role = Role.Button, onClick = onClick),
                    )
                } else {
                    Modifier.semantics(mergeDescendants = true) {}
                },
            )
            .semantics { contentDescription = "$label, ${DetailWords.spoken(value)}" }
            .detailRowFace(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(CashuTheme.spacing.default),
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = label,
                style = CashuTheme.type.metadata,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            // A mint's host wraps at its dots and hyphens, not mid-word.
            val drawn = withHostBreaks(value)
            Text(
                text = drawn,
                modifier = Modifier.plainTextSemantics(value, drawn),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = maxLines,
                overflow = if (maxLines == 1) TextOverflow.MiddleEllipsis else TextOverflow.Ellipsis,
            )
        }
        if (onClick != null) DetailRowGlyph(Icons.Outlined.ContentCopy)
    }
}

/**
 * A row on a page of details that opens something: its name, and a glyph for
 * another page (a chevron) or the browser (an arrow).
 */
@Composable
fun DetailOpenRow(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    trailingIcon: ImageVector = Icons.AutoMirrored.Outlined.KeyboardArrowRight,
    onClickLabel: String? = null,
) {
    Row(
        modifier = modifier
            .then(DetailRowTakesLine)
            .clickable(onClickLabel = onClickLabel, role = Role.Button, onClick = onClick)
            .detailRowFace(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(CashuTheme.spacing.default),
    ) {
        Text(
            text = label,
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurface,
        )
        DetailRowGlyph(trailingIcon)
    }
}

@Composable
private fun DetailRowGlyph(icon: ImageVector) {
    Icon(
        imageVector = icon,
        contentDescription = null,
        modifier = Modifier.size(DetailRowGlyphSize),
        tint = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun Modifier.detailRowFace(): Modifier = heightIn(min = DetailRowMinHeight)
    .padding(horizontal = CashuTheme.spacing.comfortable, vertical = CashuTheme.spacing.snug)
