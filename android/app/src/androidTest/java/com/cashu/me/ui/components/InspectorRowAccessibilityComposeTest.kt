package com.cashu.me.ui.components

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.cashu.me.ui.setCashuContent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
}
