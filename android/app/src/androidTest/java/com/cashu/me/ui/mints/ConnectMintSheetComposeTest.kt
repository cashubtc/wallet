package com.cashu.me.ui.mints

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.cashu.me.Core.DiscoveredMint
import com.cashu.me.Core.MintDirectory
import com.cashu.me.Core.MintRating
import com.cashu.me.Models.MintInfo
import com.cashu.me.ui.setCashuContent
import com.cashu.me.ui.testing.UiTestTags
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ConnectMintSheetComposeTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val listed = listOf(
        DiscoveredMint(MintInfo("https://mint.one.example", "One"), MintRating(4.8, 31)),
        DiscoveredMint(MintInfo("https://mint.two.example", "Two"), MintRating(4.6, 10)),
        DiscoveredMint(MintInfo("https://mint.three.example", "Three"), MintRating(4.5, 7)),
    )

    private fun setFace(
        context: ConnectMintContext,
        mints: List<DiscoveredMint>? = listed,
        existingUrls: Set<String> = emptySet(),
        error: String? = null,
        onAdd: (String) -> Unit = {},
    ) {
        compose.setCashuContent {
            SuggestedMintsFace(
                context = context,
                mints = mints,
                existingUrls = existingUrls,
                error = error,
                enabled = true,
                onAdd = onAdd,
                onAddCustom = {},
                onDiscover = {},
            )
        }
    }

    @Test
    fun sendContextExplainsWhyTheFlowStalled() {
        setFace(ConnectMintContext.Send)

        compose.onNodeWithText("Add a mint first").assertIsDisplayed()
        compose.onNodeWithText(
            "Mints issue the ecash you send and receive. Add one to get started.",
        ).assertIsDisplayed()
    }

    @Test
    fun addMintContextDropsTheRedundantHeadline() {
        // The CTA that opened this already said "Add mint", and so does the sheet
        // title — a third restatement is what made the header read as three
        // stacked titles.
        setFace(ConnectMintContext.AddMint)

        compose.onNodeWithText("Add a mint first").assertDoesNotExist()
        compose.onNodeWithText(
            "Mints issue the ecash you send and receive. Add one to get started.",
        ).assertIsDisplayed()
    }

    @Test
    fun topRatedListShowsEveryMintTheWalletDoesNotHave() {
        setFace(ConnectMintContext.AddMint)

        compose.onNodeWithText("Top rated").assertIsDisplayed()
        listed.forEach { mint ->
            compose.onNodeWithText(mint.info.name).assertIsDisplayed()
        }
        compose.onNode(hasContentDescription("Rated 4.8 out of 5 from 31 reviews", substring = true))
            .assertExists()
    }

    @Test
    fun alreadyAddedMintsAreFilteredOut() {
        val added = listed.first()
        setFace(ConnectMintContext.AddMint, existingUrls = setOf("${added.url}/"))

        compose.onNodeWithText(added.info.name).assertDoesNotExist()
        listed.drop(1).forEach { mint ->
            compose.onNodeWithText(mint.info.name).assertIsDisplayed()
        }
    }

    @Test
    fun tappingASuggestionAddsThatMintUrl() {
        val tapped = mutableListOf<String>()
        val target = listed.first()
        setFace(ConnectMintContext.AddMint, onAdd = { tapped += it })

        compose.onNode(hasContentDescription("Add ${target.info.name}")).performClick()

        assertEquals(listOf(target.url), tapped)
    }

    @Test
    fun loadingKeepsTheListShapeWithoutTappableRows() {
        setFace(ConnectMintContext.AddMint, mints = null)

        compose.onNodeWithText("Top rated").assertIsDisplayed()
        compose.onNode(hasContentDescription("Add ", substring = true)).assertDoesNotExist()
    }

    @Test
    fun unratedFallbackIsNotCalledTopRated() {
        setFace(ConnectMintContext.AddMint, mints = MintDirectory.FallbackRecommendations)

        compose.onNodeWithText("Known mints").assertIsDisplayed()
        compose.onNodeWithText("Top rated").assertDoesNotExist()
    }

    @Test
    fun urlEntryAndDiscoveryAreAlwaysOffered() {
        setFace(ConnectMintContext.AddMint)

        compose.onNodeWithTag(UiTestTags.ConnectMintAddCustom).assertIsDisplayed()
        compose.onNodeWithTag(UiTestTags.ConnectMintDiscover).assertIsDisplayed()
    }

    @Test
    fun quickAddFailureSurfacesInline() {
        setFace(ConnectMintContext.AddMint, error = "Couldn't reach that mint.")

        compose.onNodeWithText("Couldn't reach that mint.").assertIsDisplayed()
    }
}
