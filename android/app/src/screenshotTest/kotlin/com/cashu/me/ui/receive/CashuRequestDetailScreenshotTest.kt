package com.cashu.me.ui.receive

import android.content.res.Configuration
import androidx.compose.runtime.Composable
import androidx.compose.ui.tooling.preview.Preview
import com.android.tools.screenshot.PreviewTest

// The Cashu Request page ("go with grouped lists", 2026-12-18): the QR over
// the "how to pay you" group (Nearby, Tap) and the "what you're asking for"
// group. 360 × 752 is a 360 × 800 phone under its status and gesture bars, so
// the common case must fit without scrolling. Each preview has its own
// viewport height so Layoutlib never reuses a cached layer between them.

@PreviewTest
@Preview(name = "cashu-request-any-amount", widthDp = 360, heightDp = 752)
@Composable
fun cashuRequestAnyAmountScreenshot() = CashuRequestDetailPreviewPage(CashuRequestSamples.AnyAmount)

@PreviewTest
@Preview(name = "cashu-request-amount-connected", widthDp = 360, heightDp = 753)
@Composable
fun cashuRequestAmountConnectedScreenshot() = CashuRequestDetailPreviewPage(CashuRequestSamples.AmountConnected)

@PreviewTest
@Preview(name = "cashu-request-no-nfc", widthDp = 360, heightDp = 754)
@Composable
fun cashuRequestNoNfcScreenshot() = CashuRequestDetailPreviewPage(CashuRequestSamples.NoNfc)

@PreviewTest
@Preview(name = "cashu-request-nfc-off", widthDp = 360, heightDp = 755)
@Composable
fun cashuRequestNfcOffScreenshot() = CashuRequestDetailPreviewPage(CashuRequestSamples.NfcOff)

@PreviewTest
@Preview(name = "cashu-request-needs-setup", widthDp = 360, heightDp = 756)
@Composable
fun cashuRequestNeedsSetupScreenshot() = CashuRequestDetailPreviewPage(CashuRequestSamples.NeedsSetup)

@PreviewTest
@Preview(name = "cashu-request-reusable-received", widthDp = 360, heightDp = 757)
@Composable
fun cashuRequestReusableReceivedScreenshot() = CashuRequestDetailPreviewPage(CashuRequestSamples.ReusableReceived)

@PreviewTest
@Preview(name = "cashu-request-delivery-off-error", widthDp = 360, heightDp = 758)
@Composable
fun cashuRequestDeliveryOffScreenshot() = CashuRequestDetailPreviewPage(CashuRequestSamples.DeliveryOffWithError)

@PreviewTest
@Preview(name = "cashu-request-large-text", widthDp = 360, heightDp = 759, fontScale = 2f)
@Composable
fun cashuRequestLargeTextScreenshot() = CashuRequestDetailPreviewPage(CashuRequestSamples.AmountConnected)

@PreviewTest
@Preview(name = "cashu-request-light", widthDp = 412, heightDp = 860)
@Composable
fun cashuRequestLightScreenshot() = CashuRequestDetailPreviewPage(CashuRequestSamples.AmountConnected)

@PreviewTest
@Preview(name = "cashu-request-dark", widthDp = 412, heightDp = 861, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
fun cashuRequestDarkScreenshot() = CashuRequestDetailPreviewPage(CashuRequestSamples.AnyAmount, dark = true)
