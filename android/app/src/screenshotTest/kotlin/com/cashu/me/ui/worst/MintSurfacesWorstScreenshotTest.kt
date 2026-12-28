package com.cashu.me.ui.worst

import android.content.res.Configuration
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.android.tools.screenshot.PreviewTest
import com.cashu.me.Core.AmountFormatter
import com.cashu.me.Core.Protocols.CurrencyAmount
import com.cashu.me.Core.Protocols.CurrencyRegistry
import com.cashu.me.Models.MintContact
import com.cashu.me.Models.MintInfo
import com.cashu.me.Models.MintSoftware
import com.cashu.me.Models.PaymentMethodKind
import com.cashu.me.ui.components.MintAvatar
import com.cashu.me.ui.components.MintPickerMintRow
import com.cashu.me.ui.mints.ConnectMintContext
import com.cashu.me.ui.mints.ListEntryRow
import com.cashu.me.ui.mints.MintConnectionState
import com.cashu.me.ui.mints.MintDetailBody
import com.cashu.me.ui.mints.MintRow
import com.cashu.me.ui.mints.SuggestedMintsFace
import com.cashu.me.ui.theme.CashuTheme

// Mint surfaces with demo data beside the worst realistic case. A mint names
// itself in NUT-06 and neither CDK nor the NUTs cap the name, URL, icon or
// MOTD, so the worst case uses real shapes rather than a limit: a long name
// with a region, a mint served under a deep path, a name that opens with an
// emoji and has no icon, an icon URL that never loads, a host standing in for
// a missing name, one sat, one bitcoin and the whole 21 million in sats.
// Distinct viewport sizes keep Layoutlib from reusing a cached layer.

internal val DemoMints = listOf(
    MintInfo(url = "https://testnut.cashu.space", name = "Testnut", balance = 2_500),
    MintInfo(url = "https://mint.minibits.cash/Bitcoin", name = "Minibits", balance = 21_000),
)

internal val WorstMints = listOf(
    MintInfo(
        url = "https://mint.northwind-industries-holdings.example.com/cashu/api/v1/eu-west",
        name = "Northwind Industries Holdings Mint (EU-West)",
        balance = 100_000_000,
        iconUrl = "https://mint.northwind-industries-holdings.example.com/static/logo-missing.png",
    ),
    MintInfo(url = "https://nuts.example.org", name = "🥜 Nutshell Mint", balance = 1),
    MintInfo(
        url = "https://mint.northwind-industries-holdings.example.com",
        name = "mint.northwind-industries-holdings.example.com",
        balance = 2_100_000_000_000_000,
    ),
    MintInfo(url = "https://j.example.com", name = "J", balance = 0),
)

private val formatter = AmountFormatter()

private fun balance(sats: Long) = formatter.formatSats(sats, useBitcoinSymbol = true)

@Composable
private fun Frame(darkTheme: Boolean = false, content: @Composable () -> Unit) {
    CashuTheme(darkTheme = darkTheme) {
        Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(modifier = Modifier.padding(vertical = 16.dp)) { content() }
        }
    }
}

// Mints tab rows -------------------------------------------------------------

@Composable
private fun MintRows(mints: List<MintInfo>, darkTheme: Boolean = false) {
    Frame(darkTheme) {
        Column(
            modifier = Modifier.padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            mints.forEachIndexed { index, mint ->
                MintRow(
                    mint = mint,
                    balanceLabel = balance(mint.balance),
                    isActive = index == 0,
                    shape = RoundedCornerShape(12.dp),
                    onClick = {},
                )
            }
        }
    }
}

@PreviewTest
@Preview(name = "mint-rows-demo", widthDp = 390, heightDp = 200)
@Composable
fun mintRowsDemoScreenshot() = MintRows(DemoMints)

@PreviewTest
@Preview(name = "mint-rows-one", widthDp = 390, heightDp = 120)
@Composable
fun mintRowsOneScreenshot() = MintRows(DemoMints.take(1))

@PreviewTest
@Preview(name = "mint-rows-worst", widthDp = 390, heightDp = 360)
@Preview(name = "mint-rows-worst-compact", widthDp = 320, heightDp = 361)
@Preview(name = "mint-rows-worst-compact-large-text", widthDp = 320, heightDp = 900, fontScale = 2f)
@Composable
fun mintRowsWorstScreenshot() = MintRows(WorstMints)

@PreviewTest
@Preview(name = "mint-rows-worst-dark", widthDp = 390, heightDp = 362, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
fun mintRowsWorstDarkScreenshot() = MintRows(WorstMints, darkTheme = true)

// Mint picker rows (Send, Receive, Transfer, Lightning address) ---------------

@Composable
private fun PickerRows(rows: List<Pair<MintInfo, String>>, truncatesSubtitle: Boolean = false) {
    Frame {
        Column(modifier = Modifier.padding(horizontal = 16.dp)) {
            rows.forEachIndexed { index, (mint, subtitle) ->
                MintPickerMintRow(
                    mint = mint,
                    balanceText = subtitle,
                    selected = index == 0,
                    enabled = !subtitle.startsWith("Can't"),
                    onClick = {},
                    truncatesSubtitle = truncatesSubtitle,
                )
            }
        }
    }
}

private val WorstPickerRows = listOf(
    WorstMints[0] to balance(WorstMints[0].balance),
    WorstMints[1] to "Can't receive over Lightning",
    WorstMints[2] to balance(WorstMints[2].balance),
)

@PreviewTest
@Preview(name = "mint-picker-demo", widthDp = 390, heightDp = 180)
@Composable
fun mintPickerDemoScreenshot() = PickerRows(DemoMints.map { it to balance(it.balance) })

@PreviewTest
@Preview(name = "mint-picker-worst", widthDp = 390, heightDp = 300)
@Preview(name = "mint-picker-worst-compact", widthDp = 320, heightDp = 301)
@Preview(name = "mint-picker-worst-compact-large-text", widthDp = 320, heightDp = 760, fontScale = 2f)
@Composable
fun mintPickerWorstScreenshot() = PickerRows(WorstPickerRows)

@PreviewTest
@Preview(name = "mint-picker-urls", widthDp = 320, heightDp = 240)
@Composable
fun mintPickerUrlScreenshot() = PickerRows(
    WorstMints.take(3).map { it to it.url.removePrefix("https://") },
    truncatesSubtitle = true,
)

// Mint detail ----------------------------------------------------------------

@Composable
private fun MintDetail(mint: MintInfo, others: List<String>) {
    Frame {
        MintDetailBody(
            mint = mint,
            report = mint,
            isActive = true,
            balance = balance(mint.balance),
            otherBalances = others,
            connection = MintConnectionState.Online,
            awaitsReport = false,
            onOpenTechnicalDetails = {},
        )
    }
}

/** Every field a mint can report, as long as real ones get. */
private val WorstReport = WorstMints[0].copy(
    description = "The community mint of Northwind Industries Holdings, for staff, partners and guests of the " +
        "EU-West region. Please read the terms before you deposit.",
    supportedMintMethods = listOf(PaymentMethodKind.Bolt11, PaymentMethodKind.Bolt12, PaymentMethodKind.Onchain),
    supportedMeltMethods = listOf(PaymentMethodKind.Bolt11),
    contacts = listOf(
        MintContact("nostr", "npub1qqqsyqcyq5rqwzqfpg9scrgwpugpzysnzs23v9ccrydpk8qarc0jqgx6kvgr"),
        MintContact("email", "bartholomew.fitzgerald@northwind-industries-holdings.example.com"),
        MintContact("twitter", "@thisisaverylongusernamethatisallowed"),
    ),
    tosUrl = "https://legal.northwind-industries-holdings.example.com",
    software = MintSoftware("cdk-mintd", "0.13.0-rc.2+northwind.build.20261209"),
)

@PreviewTest
@Preview(name = "mint-detail-demo", widthDp = 390, heightDp = 420)
@Composable
fun mintDetailDemoScreenshot() = MintDetail(DemoMints[0], others = listOf("$1.72"))

@PreviewTest
@Preview(name = "mint-detail-worst", widthDp = 390, heightDp = 900)
@Preview(name = "mint-detail-worst-compact", widthDp = 320, heightDp = 960)
@Preview(name = "mint-detail-worst-compact-large-text", widthDp = 320, heightDp = 1800, fontScale = 2f)
@Composable
fun mintDetailWorstScreenshot() = MintDetail(
    WorstReport,
    others = listOfNotNull(formatter.formatFiat(100_000_000, 1_580_000_000.0, "IDR")) +
        listOf("msat" to 2_500_000L, "usd" to 1_234_567L).map { (unit, amount) ->
            "and ${CurrencyAmount(amount, CurrencyRegistry.currencyForMintUnit(unit)).formatted()}"
        },
)

// Avatar fallbacks: an emoji-first name, a blank name, an icon that never
// loads, at the sizes the app draws them.

@PreviewTest
@Preview(name = "mint-avatar-fallbacks", widthDp = 320, heightDp = 120)
@Preview(name = "mint-avatar-fallbacks-large-text", widthDp = 320, heightDp = 121, fontScale = 2f)
@Composable
fun mintAvatarFallbacksScreenshot() {
    Frame {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            listOf(22, 36, 40).forEach { size ->
                MintAvatar(mint = WorstMints[1], size = size.dp)
            }
            MintAvatar(mint = MintInfo(url = "https://a.example.com", name = " "), size = 36.dp)
            MintAvatar(mint = WorstMints[0], size = 40.dp)
            MintAvatar(mint = MintInfo(url = "https://o.example.com", name = "Ólafur's Mint"), size = 36.dp)
        }
        Spacer(Modifier.height(8.dp))
    }
}

// Mints tab action rows at the largest text: every word wraps whole or the
// row stacks; none breaks inside.

@PreviewTest
@Preview(name = "mint-actions-compact-large-text", widthDp = 320, heightDp = 360, fontScale = 2f)
@Composable
fun mintActionsLargeTextScreenshot() {
    Frame {
        Column(
            modifier = Modifier.padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            ListEntryRow(
                shape = RoundedCornerShape(12.dp),
                leadingIcon = { Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(24.dp)) },
                title = "Add mint",
                onClick = {},
            )
            ListEntryRow(
                shape = RoundedCornerShape(12.dp),
                leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null, modifier = Modifier.size(24.dp)) },
                title = "Discover mints",
                onClick = {},
            )
        }
    }
}

// The connect-a-mint face with and without a failed add. The line under the
// face lands at the same height in both: the error fills room already held.

@Composable
private fun ConnectFace(error: String?) {
    Frame {
        SuggestedMintsFace(
            context = ConnectMintContext.AddMint,
            existingUrls = emptySet(),
            discoveryAvailable = true,
            error = error,
            enabled = true,
            onAdd = {},
            onAddCustom = {},
            onDiscover = {},
        )
        HorizontalDivider(color = Color.Red, thickness = 2.dp)
    }
}

@PreviewTest
@Preview(name = "connect-mint-no-error", widthDp = 390, heightDp = 1000)
@Composable
fun connectMintNoErrorScreenshot() = ConnectFace(error = null)

@PreviewTest
@Preview(name = "connect-mint-error", widthDp = 390, heightDp = 1001)
@Composable
fun connectMintErrorScreenshot() = ConnectFace(
    error = "Couldn't reach the mint. Check your connection and try again.",
)
