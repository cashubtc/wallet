package com.cashu.me.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.CurrencyBitcoin
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.cashu.me.ui.setCashuContent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A tap-to-copy row must tell TalkBack what the tap does ("double tap to
 * copy"), not only "double tap to activate".
 */
@RunWith(AndroidJUnit4::class)
class InspectorRowAccessibilityComposeTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun tapToCopyRowAnnouncesCopyAsItsAction() {
        compose.setCashuContent {
            InspectorRow(
                label = "Mint",
                value = "https://mint.test",
                onClick = {},
                trailingIcon = Icons.Outlined.ContentCopy,
                style = InspectorRowStyle.History,
                modifier = Modifier.testTag("copyRow"),
            )
        }
        val label = compose.onNodeWithTag("copyRow", useUnmergedTree = true)
            .fetchSemanticsNode().let { node ->
                generateSequence(listOf(node)) { level -> level.flatMap { it.children }.takeIf { it.isNotEmpty() } }
                    .flatten()
                    .firstNotNullOfOrNull { it.config.getOrNull(SemanticsActions.OnClick) }
            }?.label
        assertEquals("Copy", label)
    }

    @Test
    fun otherTappableRowsKeepTheDefaultAnnouncement() {
        compose.setCashuContent {
            InspectorRow(
                label = "Description",
                value = "Lunch",
                onClick = {},
                trailingIcon = Icons.Outlined.Edit,
                style = InspectorRowStyle.History,
                modifier = Modifier.testTag("editRow"),
            )
        }
        val label = compose.onNodeWithTag("editRow", useUnmergedTree = true)
            .fetchSemanticsNode().let { node ->
                generateSequence(listOf(node)) { level -> level.flatMap { it.children }.takeIf { it.isNotEmpty() } }
                    .flatten()
                    .firstNotNullOfOrNull { it.config.getOrNull(SemanticsActions.OnClick) }
            }?.label
        assertNull(label)
    }

    /**
     * An editable row with nothing set is one button named by its action: no
     * label, no value, and no "Edit" from the pencil.
     */
    @Test
    fun unsetEditableRowIsAButtonNamedByItsAction() {
        var taps = 0
        compose.setCashuContent {
            InspectorRow(
                label = "Amount",
                value = "Any amount",
                editable = true,
                onClick = { taps++ },
                unsetAction = "Set an amount",
                modifier = Modifier.testTag("amountRow"),
            )
        }
        val row = compose.onNodeWithTag("amountRow")
        row.assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
        row.assert(hasText("Set an amount"))
        row.assert(hasText("Any amount").not())
        row.assert(hasText("Amount").not())
        row.assert(hasContentDescription("Edit", substring = true).not())
        row.performClick()
        assertEquals(1, taps)
    }

    /** A row that can't be changed has no action to offer: it keeps its value. */
    @Test
    fun readOnlyRowIgnoresTheUnsetAction() {
        compose.setCashuContent {
            InspectorRow(
                label = "Amount",
                value = "Any amount",
                unsetAction = "Set an amount",
                modifier = Modifier.testTag("amountRow"),
            )
        }
        compose.onNode(hasText("Any amount"), useUnmergedTree = true).assertExists()
        compose.onNode(hasText("Set an amount"), useUnmergedTree = true).assertDoesNotExist()
    }

    /**
     * Mint detail's balance row on a 360dp phone at the largest text size:
     * the amount must be shown whole, never cut to an ellipsis.
     */
    @Test
    fun mintBalanceRowNeverTruncatesTheAmountAtTheLargestText() {
        val amount = "\u20BF1,234,567,890"
        compose.setCashuContent(fontScale = 2f) {
            Box(Modifier.width(360.dp)) {
                InspectorRow(
                    label = "Balance",
                    value = amount,
                    leadingIcon = Icons.Outlined.CurrencyBitcoin,
                    valueMonospaced = true,
                    style = InspectorRowStyle.Standard,
                    canStack = true,
                )
            }
        }
        val node = compose.onNode(hasText(amount), useUnmergedTree = true).fetchSemanticsNode()
        val layouts = mutableListOf<TextLayoutResult>()
        node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
        val layout = layouts.single()
        assertFalse("The balance is cut to an ellipsis", (0 until layout.lineCount).any { layout.isLineEllipsized(it) })
        assertEquals("The balance breaks across lines", 1, layout.lineCount)
    }

    /**
     * A stacked row keeps its leading icon on the label's line; the value below
     * starts at the row's edge, under the icon.
     */
    @Test
    fun stackedRowKeepsItsIconWithTheLabel() {
        val amount = "\u20BF1,234,567,890"
        compose.setCashuContent(fontScale = 2f) {
            Box(Modifier.width(360.dp)) {
                InspectorRow(
                    label = "Balance",
                    value = amount,
                    leadingIcon = Icons.Outlined.CurrencyBitcoin,
                    valueMonospaced = true,
                    style = InspectorRowStyle.Standard,
                    canStack = true,
                )
            }
        }
        val label = compose.onNode(hasText("Balance"), useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val value = compose.onNode(hasText(amount), useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        assertTrue("The value should sit below the label", value.top >= label.bottom)
        // 16dp row padding plus the 18dp icon come before the label's text.
        val iconEnd = with(compose.density) { 34.dp.toPx() }
        assertTrue("The icon should sit before the label on its line", label.left >= iconEnd)
        val rowStart = with(compose.density) { 16.dp.toPx() }
        assertEquals("The value should start at the row's edge", rowStart, value.left, 1f)
    }
}
