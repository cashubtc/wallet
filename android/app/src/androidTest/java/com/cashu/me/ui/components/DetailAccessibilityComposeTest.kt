package com.cashu.me.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTouchHeightIsEqualTo
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.cashu.me.ui.setCashuContent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * What TalkBack says and what a finger finds on the pieces every detail screen
 * is made of: centred lines and chips, and the rows of the Details pages.
 */
@RunWith(AndroidJUnit4::class)
class DetailAccessibilityComposeTest {
    @get:Rule
    val compose = createComposeRule()

    /** A tap that copies says so ("double tap to copy"), not only "to activate". */
    @Test
    fun aFactThatCopiesIsOneButtonThatSaysSo() {
        var copies = 0
        compose.setCashuContent {
            DetailRowGroup {
                DetailFactRow(
                    label = "Quote ID",
                    value = "9f2c…71be",
                    onClick = { copies++ },
                    modifier = Modifier.testTag("row"),
                )
            }
        }
        val row = compose.onNodeWithTag("row")
        assertIsButton(row, action = "Copy")
        row.assertContentDescriptionEquals("Quote ID, 9f2c…71be")
        row.performClick()
        assertEquals(1, copies)
    }

    /** One stop with its label, also when two of them share a line. */
    @Test
    fun aPlainFactReadsWithItsLabelAndIsNoButton() {
        compose.setCashuContent {
            Box(Modifier.width(360.dp)) {
                DetailRowGroup {
                    DetailFactRow(label = "Amount", value = "₿2,100", modifier = Modifier.testTag("amount"))
                    DetailFactRow(label = "Unit", value = "SAT", modifier = Modifier.testTag("unit"))
                }
            }
        }
        val amount = compose.onNodeWithTag("amount")
        val unit = compose.onNodeWithTag("unit")
        amount.assertContentDescriptionEquals("Amount, 2,100 sats").assertHasNoClickAction()
        unit.assertContentDescriptionEquals("Unit, SAT").assertHasNoClickAction()
        assertEquals(amount.fetchSemanticsNode().boundsInRoot.top, unit.fetchSemanticsNode().boundsInRoot.top, 1f)
    }

    /** A chip that shows a fact is named by it, and says what a tap does. */
    @Test
    fun aChipThatShowsAFactNamesItAndItsAction() {
        var edits = 0
        compose.setCashuContent {
            DetailChips {
                DetailChip(
                    title = "₿2,100",
                    onClick = { edits++ },
                    trailingIcon = Icons.Outlined.Edit,
                    label = "Amount",
                    onClickLabel = "Edit the amount",
                    modifier = Modifier.testTag("chip"),
                )
            }
        }
        val chip = compose.onNodeWithTag("chip")
        assertIsButton(chip, action = "Edit the amount")
        chip.assertContentDescriptionEquals("Amount, 2,100 sats").assertTouchHeightIsEqualTo(48.dp)
        chip.performClick()
        assertEquals(1, edits)
    }

    /** With nothing chosen the chip is an action, and that is all it says. */
    @Test
    fun aChipThatPromptsIsNamedByItsWordsAlone() {
        compose.setCashuContent {
            DetailChips {
                DetailChip(
                    title = "Set an amount",
                    onClick = {},
                    trailingIcon = Icons.Outlined.Edit,
                    onClickLabel = "Edit the amount",
                    modifier = Modifier.testTag("chip"),
                )
            }
        }
        compose.onNodeWithTag("chip").assertContentDescriptionEquals("Set an amount")
    }

    /** ₿ alone means nothing out loud, so a line's amounts are spoken as words. */
    @Test
    fun aLineSpeaksItsAmountsAndIsOneStop() {
        compose.setCashuContent {
            DetailLines { DetailLine("From Demo mint, ₿2 network fee", modifier = Modifier.testTag("line")) }
        }
        compose.onNodeWithTag("line")
            .assertContentDescriptionEquals("From Demo mint, 2 sats network fee")
            .assertHasNoClickAction()
    }

    /** A small phone at the largest text size: long names wrap, and nothing is cut. */
    @Test
    fun linesChipsAndFactsShowLongWordsWholeAtTheLargestText() {
        val host = "mint.northwind-industries.example.com"
        val amount = "₿1,234,567,890"
        compose.setCashuContent(fontScale = 2f) {
            Box(Modifier.width(320.dp)) {
                Column {
                    DetailLines { DetailLine("From $host, $amount network fee") }
                    DetailChips { DetailChip(title = "$amount received", onClick = {}) }
                    DetailRowGroup { DetailFactRow(label = "Balance", value = amount) }
                }
            }
        }
        for (words in listOf("From $host, $amount network fee", "$amount received", amount)) {
            val layout = textLayout(compose.onNodeWithText(words, useUnmergedTree = true))
            val lines = 0 until layout.lineCount
            assertFalse("\"$words\" ends in an ellipsis", lines.any { layout.isLineEllipsized(it) })
            // Not `hasVisualOverflow`: a plain Text is laid out again for tests, as
            // wide as its column, and then every short line counts as cut.
            assertFalse("\"$words\" loses lines", layout.didOverflowHeight)
            assertTrue(
                "\"$words\" is wider than its place",
                lines.all { layout.getLineRight(it) - layout.getLineLeft(it) <= layout.size.width + 1 },
            )
        }
        assertEquals(
            "An amount on a Details page stays on one line",
            1,
            textLayout(compose.onNodeWithText(amount, useUnmergedTree = true)).lineCount,
        )
    }

    /** "Read more" is there only for words that were cut, and opens all of them. */
    @Test
    fun onlyAQuoteThatIsCutOffersToReadMore() {
        val long = "Coffee tips for the whole team this week, " +
            "with thanks for every early morning shift. ".repeat(6) + "See you Monday."
        compose.setCashuContent {
            Box(Modifier.width(320.dp)) {
                Column {
                    DetailLines { DetailQuote("Flat white", testTag = "short") }
                    DetailLines { DetailQuote(long, testTag = "long") }
                }
            }
        }
        // One button for two quotes: the short one has nothing more to say.
        compose.onAllNodesWithText("Read more").let { assertEquals(1, it.fetchSemanticsNodes().size) }
        compose.onNodeWithTag("short", useUnmergedTree = true).assertContentDescriptionEquals("Description: Flat white")
        compose.onNodeWithText("Read more").performClick()
        compose.onAllNodesWithText(long, substring = true, useUnmergedTree = true).onLast().assertIsDisplayed()
    }

    private fun assertIsButton(node: SemanticsNodeInteraction, action: String) {
        val config = node.fetchSemanticsNode().config
        assertEquals(Role.Button, config.getOrNull(SemanticsProperties.Role))
        assertEquals(action, config.getOrNull(SemanticsActions.OnClick)?.label)
        assertTrue(
            "At least 48dp to press",
            with(compose.density) { node.fetchSemanticsNode().touchBoundsInRoot.height.toDp() } >= 47.5.dp,
        )
    }

    private fun textLayout(node: SemanticsNodeInteraction): TextLayoutResult {
        val layouts = mutableListOf<TextLayoutResult>()
        node.fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
        return layouts.single()
    }
}
