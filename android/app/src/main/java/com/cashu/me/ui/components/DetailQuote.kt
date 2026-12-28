package com.cashu.me.ui.components

import android.content.res.Configuration
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.constrainWidth
import com.cashu.me.ui.testing.UiTestTags
import com.cashu.me.ui.theme.CashuTheme

/**
 * A person's or a mint's own words (a memo, a description), as a line of
 * [DetailLines]: in quotes and the primary ink. Up to three lines; anything
 * longer opens whole under "Read more". iOS: `DetailQuote`.
 *
 * @param label what the words are, for TalkBack and the reader's title.
 * @param more the rest of what was written, shown only by the reader.
 * @param showsAll never cut: something to read before going on.
 */
@Composable
fun DetailQuote(
    text: String,
    modifier: Modifier = Modifier,
    label: String = "Description",
    more: String? = null,
    showsAll: Boolean = false,
    testTag: String = "payment-description-preview",
) {
    var readsAll by remember(text) { mutableStateOf(false) }
    val whole = listOfNotNull(text, more).joinToString("\n\n")
    // On a receipt page "Read more" pushes the reader as a page of its own.
    val pageReader = LocalDescriptionReader.current
    val maxLines = if (showsAll) Int.MAX_VALUE else quotePreviewLines()
    val measured = remember(text) { QuoteMeasure() }

    // Only measuring the words tells whether they were cut. "Read more" is
    // composed in that same pass, so what follows never steps down for it a
    // frame later.
    SubcomposeLayout(modifier = modifier.detailQuoteLine()) { constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val words = subcompose(QuoteSlot.Words) {
            SelectionContainer {
                Text(
                    text = DetailWords.quoted(text),
                    modifier = Modifier
                        // Its own TalkBack stop, also inside a block that reads
                        // as one (the status screen's title and amount).
                        .semantics(mergeDescendants = true) { contentDescription = "$label: $text" }
                        .testTag(testTag),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    textAlign = TextAlign.Center,
                    maxLines = maxLines,
                    overflow = TextOverflow.Ellipsis,
                    onTextLayout = { measured.isCut = it.hasVisualOverflow },
                )
            }
        }.map { it.measure(loose) }
        val readMore = if (measured.isCut || more != null) {
            subcompose(QuoteSlot.ReadMore) {
                GhostButton(
                    text = "Read more",
                    onClick = { if (pageReader != null) pageReader(label, whole) else readsAll = true },
                    context = TextButtonContext.Compact,
                    modifier = Modifier.semantics {
                        onClick(label = "Open the full ${label.lowercase()}", action = null)
                    },
                )
            }.map { it.measure(loose) }
        } else {
            emptyList()
        }
        val stack = words + readMore
        val width = constraints.constrainWidth(stack.maxOf { it.width })
        layout(width, constraints.constrainHeight(stack.sumOf { it.height })) {
            var y = 0
            stack.forEach {
                it.place((width - it.width) / 2, y)
                y += it.height
            }
        }
    }
    if (readsAll) {
        DescriptionReaderSheet(label = label, description = whole, onDismiss = { readsAll = false })
    }
}

private enum class QuoteSlot { Words, ReadMore }

/** What measuring a quote found out. No state: the pass that writes it reads it. */
private class QuoteMeasure {
    var isCut = false
}

/** How many lines a quote shows before "Read more": one when room is short. */
@Composable
private fun quotePreviewLines(): Int {
    val configuration = LocalConfiguration.current
    val isShort = LocalCompactPaymentDetails.current ||
        configuration.orientation == Configuration.ORIENTATION_LANDSCAPE ||
        configuration.fontScale > 1.3f
    return if (isShort) 1 else 3
}

/** The whole of a description that its quote shows only the start of ("Read more"). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DescriptionReaderSheet(label: String, description: String, onDismiss: () -> Unit) {
    CashuModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = CashuTheme.spacing.comfortable)
                .padding(bottom = CashuTheme.spacing.section),
            verticalArrangement = Arrangement.spacedBy(CashuTheme.spacing.section),
        ) {
            SheetHeader(title = label)
            SelectionContainer {
                Text(description, style = MaterialTheme.typography.bodyLarge)
            }
            PrimaryButton("Done", onClick = onDismiss)
        }
    }
}

/**
 * The whole of a description, pushed as a page from a receipt page's "Read
 * more". Back closes it, so it has no Done of its own.
 */
@Composable
fun DescriptionReaderPage(label: String, description: String, onBack: () -> Unit) {
    ActivityDetailPage(title = label, onBack = onBack, modifier = Modifier.testTag(UiTestTags.DescriptionPage)) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = CashuTheme.spacing.comfortable)
                .padding(top = CashuTheme.spacing.snug, bottom = CashuTheme.spacing.section),
        ) {
            SelectionContainer {
                Text(description, style = MaterialTheme.typography.bodyLarge)
            }
        }
    }
}
