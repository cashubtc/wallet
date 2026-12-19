package com.cashu.me.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.spring
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.cashu.me.ui.theme.CashuTheme

/**
 * A note that follows a screen's detail rows (iOS: an `InlineNotice` inside
 * `DetailNotes`).
 *
 * @param text the note; under a [title] it is the body
 * @param title optional first line, semibold ("New mint")
 * @param detail optional last line, always secondary
 */
@Immutable
data class DetailNote(
    val text: String,
    val severity: NoticeSeverity,
    val title: String? = null,
    val detail: String? = null,
)

/**
 * The notes that follow a screen's detail rows: New mint, a failed payment, a
 * fee that changed. They sit in the rows' column, their text lined up with the
 * row labels, in the rows' type, with no glyph, under one hairline. A note
 * under a field or an amount keeps `InlineNotice`'s own look.
 *
 * Place it right after the rows, with the same outer padding as them. With no
 * notes it draws nothing, hairline included; the group fades and grows in,
 * and fades out with the last notes it held.
 *
 * @param style the rows' style: [InspectorRowStyle.Payment]'s centred column,
 *   or [InspectorRowStyle.History]'s full width
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun DetailNotes(
    notes: List<DetailNote>,
    modifier: Modifier = Modifier,
    style: InspectorRowStyle = InspectorRowStyle.Payment,
) {
    // Keep the last notes so the exit fade shows them, not an empty rule.
    // Stored in a plain holder (not Compose state) so remembering new notes
    // never schedules a redundant second recomposition.
    val lastNotes = remember { NoteCache(notes) }
    SideEffect {
        if (notes.isNotEmpty()) lastNotes.notes = notes
    }
    val shown = notes.ifEmpty { lastNotes.notes }
    val motion = MaterialTheme.motionScheme
    AnimatedVisibility(
        visible = notes.isNotEmpty(),
        modifier = modifier,
        // The height on springs with no bounce: Expressive's spatial springs are
        // under-damped (0.6 to 0.8), and a note opening or closing overshot its
        // height, bouncing whatever sits below it. A reveal is a state flip, not
        // a gesture (History's reveal is the same). It closes faster than it
        // opens.
        enter = fadeIn(motion.defaultEffectsSpec()) + expandVertically(NoteRevealSpec),
        exit = fadeOut(motion.fastEffectsSpec()) + shrinkVertically(NoteDismissSpec),
    ) {
        Column(
            modifier = Modifier
                .then(if (style == InspectorRowStyle.Payment) Modifier.paymentDetailWidth() else Modifier.fillMaxWidth())
                .padding(top = DetailNotesRuleTopGap)
                .padding(horizontal = CashuTheme.spacing.comfortable),
        ) {
            CanvasDivider(leadingInset = 0.dp, trailingInset = 0.dp)
            shown.forEachIndexed { index, note ->
                key(note) {
                    DetailNoteText(note, Modifier.padding(top = detailNoteGap(index)))
                }
            }
        }
    }
}

/**
 * One note in the detail rows' style, on its own: the rows' type, no glyph,
 * the tier in the first line's ink. [DetailNotes] stacks these under its
 * hairline; a note that leads the rows (a request's delivery notice) uses it
 * bare.
 */
@Composable
internal fun DetailNoteText(note: DetailNote, modifier: Modifier = Modifier) {
    val type = MaterialTheme.typography.bodyMedium
    val spoken = note.spokenText()
    Column(
        modifier = modifier
            .fillMaxWidth()
            // One stop with the tier first, announced on appearance without
            // stealing focus. The text stays in the tree for tests to find.
            .semantics(mergeDescendants = true) {
                contentDescription = spoken
                liveRegion = LiveRegionMode.Polite
            },
    ) {
        // A mint's host in a note wraps at its dots and hyphens, not mid-word.
        note.title?.let { title ->
            val drawnTitle = withHostBreaks(title)
            Text(
                text = drawnTitle,
                modifier = Modifier.plainTextSemantics(title, drawnTitle),
                style = type.copy(fontWeight = FontWeight.SemiBold),
                color = detailNoteTitleInk(note.severity).color(note.severity),
            )
        }
        val drawnText = withHostBreaks(note.text)
        Text(
            text = drawnText,
            modifier = Modifier.plainTextSemantics(note.text, drawnText),
            style = type,
            color = detailNoteTextInk(note.severity, hasTitle = note.title != null).color(note.severity),
        )
        note.detail?.let { detail ->
            val drawnDetail = withHostBreaks(detail)
            Text(
                text = drawnDetail,
                modifier = Modifier.plainTextSemantics(detail, drawnDetail),
                style = type,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

private class NoteCache(var notes: List<DetailNote>)

/**
 * How a note after detail rows inks its words (iOS `DetailNoteInk`). It has no
 * glyph, so a tier said in colour ([noteColor]: an error's red, a caution's
 * ink) goes on its first line: the title, or the text when there is none.
 * Everything else is the rows' own ink: a title like a row's value, a body
 * like its label.
 */
internal enum class DetailNoteInk { Primary, Secondary, Tier }

/** The tiers [noteColor] gives a colour of their own; the rest are secondary. */
private val NoticeSeverity.isSaidInColour: Boolean
    get() = this == NoticeSeverity.Error || this == NoticeSeverity.Caution

internal fun detailNoteTitleInk(severity: NoticeSeverity): DetailNoteInk =
    if (severity.isSaidInColour) DetailNoteInk.Tier else DetailNoteInk.Primary

internal fun detailNoteTextInk(severity: NoticeSeverity, hasTitle: Boolean): DetailNoteInk =
    if (!hasTitle && severity.isSaidInColour) DetailNoteInk.Tier else DetailNoteInk.Secondary

@Composable
private fun DetailNoteInk.color(severity: NoticeSeverity): Color = when (this) {
    DetailNoteInk.Primary -> MaterialTheme.colorScheme.onSurface
    DetailNoteInk.Secondary -> MaterialTheme.colorScheme.onSurfaceVariant
    DetailNoteInk.Tier -> noteColor(severity)
}

/** What TalkBack hears, with the tier first (iOS `InlineNotice.spokenText`). */
internal fun DetailNote.spokenText(): String {
    val prefix = when (severity) {
        NoticeSeverity.Error -> "Error. "
        NoticeSeverity.Caution -> "Caution. "
        NoticeSeverity.Info, NoticeSeverity.Success -> ""
    }
    val lead = prefix + (title?.let { "$it. " } ?: "") + text
    return listOfNotNull(lead, detail).joinToString(" ")
}

internal val NoteRevealSpec = spring(
    dampingRatio = Spring.DampingRatioNoBouncy,
    stiffness = Spring.StiffnessMediumLow,
    visibilityThreshold = IntSize.VisibilityThreshold,
)

internal val NoteDismissSpec = spring(
    dampingRatio = Spring.DampingRatioNoBouncy,
    stiffness = Spring.StiffnessMedium,
    visibilityThreshold = IntSize.VisibilityThreshold,
)

/** Above the hairline: with the last row's own padding, the gap a row group leaves. */
internal val DetailNotesRuleTopGap: Dp = 8.dp

/** Space above the note at [index]: under the hairline, then between notes. */
internal fun detailNoteGap(index: Int): Dp = if (index == 0) 10.dp else 12.dp
