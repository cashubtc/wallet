package com.cashu.me.ui.components

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertTouchHeightIsEqualTo
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.cashu.me.ui.setCashuContent
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The badge under a request's code, as TalkBack and a finger find it. */
@RunWith(AndroidJUnit4::class)
class DetailBadgeComposeTest {
    @get:Rule
    val compose = createComposeRule()

    /** A small capsule to look at, a full target to press, and one button to TalkBack. */
    @Test
    fun badgeIsAButtonNamedByItsWords() {
        var taps = 0
        compose.setCashuContent {
            DetailBadges {
                DetailBadge("Set an amount", onClick = { taps++ }, modifier = Modifier.testTag("badge"))
            }
        }
        val badge = compose.onNodeWithTag("badge")
        badge.assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
        badge.assert(hasText("Set an amount"))
        badge.assertTouchHeightIsEqualTo(48.dp)
        badge.performClick()
        assertEquals(1, taps)
    }

    /** Words with nothing to press stand as tall as the button they take over from, so no row moves. */
    @Test
    fun theLineIsAsTallWithAButtonAsWithout() {
        compose.setCashuContent {
            Column {
                DetailBadges(Modifier.testTag("button")) { DetailBadge("Set an amount", onClick = {}) }
                DetailBadges(Modifier.testTag("words")) { Text("Hold the phones together") }
            }
        }
        // The row's height, then the room to the rows under it.
        compose.onNodeWithTag("button").assertHeightIsEqualTo(60.dp)
        compose.onNodeWithTag("words").assertHeightIsEqualTo(60.dp)
    }
}
