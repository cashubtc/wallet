package com.cashu.me.ui.mints

import android.content.res.Configuration
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.android.tools.screenshot.PreviewTest
import com.cashu.me.Models.MintContact
import com.cashu.me.Models.MintInfo
import com.cashu.me.Models.MintSoftware
import com.cashu.me.Models.NutSupport
import com.cashu.me.Models.PaymentMethodKind
import com.cashu.me.ui.theme.CashuTheme

// A mint's page above its buttons, the refresh that failed under them, and
// the Technical details behind its chip. A mint can report all of this or
// none of it. Distinct viewport sizes keep Layoutlib from reusing a layer.

private val Reported = MintInfo(
    url = "https://demo.example",
    name = "Demo mint",
    description = "A mint for trying things out.",
    descriptionLong = "Run by volunteers since 2023. Don't keep more here than you would carry in your pocket.",
    balance = 21_000,
    units = listOf("sat", "usd"),
    supportedMintMethods = listOf(PaymentMethodKind.Bolt11, PaymentMethodKind.Bolt12),
    supportedMeltMethods = listOf(PaymentMethodKind.Bolt11, PaymentMethodKind.Bolt12),
    contacts = listOf(MintContact("email", "hello@demo.example"), MintContact("twitter", "@demomint")),
    tosUrl = "https://demo.example/terms",
    software = MintSoftware("nutshell", "0.16.5"),
    motd = "The mint is down for maintenance on Sunday from 2 to 4 AM UTC.",
    nutSupport = NutSupport(tokenStateCheck = true, restoreFromSeed = true, p2pk = true, dleq = true),
)

@Composable
private fun MintPage(
    report: MintInfo,
    connection: MintConnectionState = MintConnectionState.Online,
    isActive: Boolean = false,
    others: List<String> = listOf("$14.46"),
    awaitsReport: Boolean = false,
    failed: Boolean = false,
    darkTheme: Boolean = false,
) {
    CashuTheme(darkTheme = darkTheme) {
        Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column {
                MintDetailBody(
                    mint = report,
                    report = report,
                    isActive = isActive,
                    balance = "₿21,000",
                    otherBalances = others,
                    connection = connection,
                    awaitsReport = awaitsReport,
                    onOpenTechnicalDetails = {},
                )
                if (failed) {
                    MintRefreshRecovery(
                        checking = connection == MintConnectionState.Checking,
                        onRetry = {},
                        modifier = Modifier.padding(horizontal = 16.dp),
                    )
                }
            }
        }
    }
}

@PreviewTest
@Preview(name = "mint-page", widthDp = 390, heightDp = 780)
@Composable
fun mintPageScreenshot() = MintPage(Reported, others = listOf("$14.46", "and $5.00"))

@PreviewTest
@Preview(name = "mint-page-default-dark", widthDp = 390, heightDp = 781, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
fun mintPageDarkScreenshot() = MintPage(Reported, isActive = true, darkTheme = true)

// A mint that has said nothing about itself, while it is first asked, then
// answered with little, then unreachable. The line about it is as high in each,
// so nothing below it moves.

private val Silent = MintInfo(url = "https://quiet.example", name = "Quiet Mint", balance = 21_000)

@PreviewTest
@Preview(name = "mint-page-first-visit", widthDp = 390, heightDp = 520)
@Composable
fun mintPageFirstVisitScreenshot() = MintPage(Silent, MintConnectionState.Checking, awaitsReport = true)

@PreviewTest
@Preview(name = "mint-page-little-said", widthDp = 390, heightDp = 521)
@Composable
fun mintPageLittleSaidScreenshot() = MintPage(Silent.copy(software = MintSoftware("cdk-mintd", "0.18.3")))

@PreviewTest
@Preview(name = "mint-page-offline", widthDp = 390, heightDp = 522)
@Composable
fun mintPageOfflineScreenshot() = MintPage(Silent, MintConnectionState.Offline, failed = true)

@PreviewTest
@Preview(name = "mint-page-retrying", widthDp = 390, heightDp = 523)
@Composable
fun mintPageRetryingScreenshot() = MintPage(Silent, MintConnectionState.Checking, failed = true)

@PreviewTest
@Preview(name = "mint-technical-details", widthDp = 390, heightDp = 860)
@Preview(name = "mint-technical-details-compact-large-text", widthDp = 320, heightDp = 1500, fontScale = 2f)
@Composable
fun mintTechnicalDetailsScreenshot() {
    CashuTheme {
        MintTechnicalDetailsPage(mint = Reported, report = Reported, onBack = {})
    }
}
