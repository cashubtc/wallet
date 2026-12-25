package com.cashu.me.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.cashu.me.ui.setCashuContent
import com.cashu.me.ui.shell.WalletFlow
import com.cashu.me.ui.shell.WalletFlowSheetHost
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The status icon starts at one height on the screen whichever way the face
 * is hosted: in the flow sheet under its title, in a full-screen dialog (the
 * NFC and Nearby receive overlays), or on a page under the status bar. It
 * used to start at 16% of the space under the host's header, which put a
 * full screen's icon well above a sheet's.
 */
@RunWith(AndroidJUnit4::class)
class PaymentStatusAnchorComposeTest {
    @get:Rule val compose = createComposeRule()

    private enum class Host { Sheet, Dialog, Page }

    @Test
    fun theIconStartsAtOneScreenHeightInEveryHost() {
        var host by mutableStateOf(Host.Sheet)
        var windowHeight = 0
        compose.setCashuContent {
            windowHeight = LocalWindowInfo.current.containerSize.height
            when (host) {
                Host.Sheet -> WalletFlowSheetHost(
                    flow = WalletFlow.Send,
                    dismissLocked = false,
                    onBackdropVisibilityChanged = {},
                    onDismissed = {},
                    snackbarHostState = remember { SnackbarHostState() },
                    compactContent = false,
                ) { _, _ ->
                    Column(Modifier.fillMaxSize()) {
                        FlowSheetTitle(title = "Send")
                        Status(Modifier.weight(1f))
                    }
                }
                Host.Dialog -> Dialog(
                    onDismissRequest = {},
                    properties = DialogProperties(
                        usePlatformDefaultWidth = false,
                        decorFitsSystemWindows = false,
                    ),
                ) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                        Status()
                    }
                }
                Host.Page -> Box(Modifier.fillMaxSize().statusBarsPadding()) {
                    Status()
                }
            }
        }

        val tops = Host.entries.associateWith { shown ->
            compose.runOnIdle { host = shown }
            compose.waitForIdle()
            compose.onNodeWithText(TITLE).assertExists()
            compose.onNodeWithTag("payment-status-icon").fetchSemanticsNode().boundsInWindow.top
        }

        val sheet = tops.getValue(Host.Sheet)
        assertEquals(windowHeight * PayFlowScreenAnchorFraction, sheet, 2f)
        assertEquals("dialog", sheet, tops.getValue(Host.Dialog), 2f)
        assertEquals("page", sheet, tops.getValue(Host.Page), 2f)
    }

    @androidx.compose.runtime.Composable
    private fun Status(modifier: Modifier = Modifier) {
        PaymentStatusScreen(
            phase = PaymentStatusPhase.Success,
            title = TITLE,
            successAmount = "2,100 sat",
            onDone = {},
            modifier = modifier,
            rows = { InspectorRow(label = "Mint", value = "Testnut mint") },
        )
    }

    private companion object {
        const val TITLE = "Payment received"
    }
}
