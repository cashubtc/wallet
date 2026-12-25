package com.cashu.me.ui.journeys

import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.cashu.me.test.UiFailureArtifactsRule
import com.cashu.me.test.WalletJourneyRobot
import com.cashu.me.test.fixtures.AppTestFixture
import com.cashu.me.test.fixtures.FixtureMode
import com.cashu.me.test.fixtures.LaunchedFixture
import com.cashu.me.ui.settings.P2PKKeyDisplay
import com.cashu.me.ui.testing.UiTestTags
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class P2PKKeysJourneyTest {
    @get:Rule(order = 0) val compose = createEmptyComposeRule()
    @get:Rule(order = 1) val artifacts = UiFailureArtifactsRule(compose) { fixture?.close() }
    private val robot by lazy { WalletJourneyRobot(compose) }
    private var fixture: LaunchedFixture? = null

    private fun advancedKeys(): LaunchedFixture = AppTestFixture.launch(FixtureMode.SeededWithMint).also {
        fixture = it
        robot.awaitTag(UiTestTags.WalletScreen).tapDescription("Settings")
            .scrollToText(UiTestTags.SettingsList, "Locked Ecash").tapText("Locked Ecash")
        robot.awaitDescription("How locking works")
        compose.onNodeWithText("Advanced keys").performScrollTo().performClick()
        robot.awaitText("Generate a key")
    }

    @Test fun aGeneratedKeyCanBeRenamedAndRemoved() {
        val keys = advancedKeys().container.p2pkKeyStore
        robot.tapText("Generate a key")
        compose.waitUntil(WalletJourneyRobot.DefaultTimeout) { keys.state.value.p2pkKeys.size == 1 }
        val key = keys.state.value.p2pkKeys.single()

        robot.awaitText("DEVICE KEYS").tapText("Device only")
        compose.onNode(hasSetTextAction()).performScrollTo().performTextReplacement("Savings")
        compose.waitUntil(WalletJourneyRobot.DefaultTimeout) {
            keys.state.value.p2pkKeys.single().label == "Savings"
        }
        fixture!!.scenario.recreate()
        compose.waitUntil(WalletJourneyRobot.DefaultTimeout) {
            compose.onAllNodes(hasSetTextAction() and hasText("Savings")).fetchSemanticsNodes().isNotEmpty()
        }

        compose.onNodeWithText("Remove Key").performScrollTo().performClick()
        robot.awaitText("Remove this key?")
        compose.onNode(hasText("Remove Key") and hasAnyAncestor(isDialog())).performClick()
        compose.waitUntil(WalletJourneyRobot.DefaultTimeout) { keys.state.value.p2pkKeys.isEmpty() }
        assertNull(keys.p2pkPrivateKeyHex(key.id))
    }

    @Test fun aKeyIsImportedOnceItsSecretIsSaved() {
        val keys = advancedKeys().container.p2pkKeyStore
        robot.tapText("Import a key").awaitText("Import key")
        val field = compose.onNode(hasSetTextAction())
        field.performTextInput("not a key")
        robot.tapText("Import key").awaitText("That doesn't look like an nsec key", substring = true)
        assertEquals(emptyList<Any>(), keys.state.value.p2pkKeys)

        field.performTextReplacement(checkNotNull(P2PKKeyDisplay.nsec(PrivateKeyHex)))
        robot.tapText("Import key")
        // The sheet closes only after the key is stored.
        robot.assertTextDoesNotExist("Import key").awaitText("DEVICE KEYS")
        assertEquals(PrivateKeyHex, keys.p2pkPrivateKeyHex(keys.state.value.p2pkKeys.single().id))
    }

    private companion object {
        const val PrivateKeyHex = "0000000000000000000000000000000000000000000000000000000000000003"
    }
}
