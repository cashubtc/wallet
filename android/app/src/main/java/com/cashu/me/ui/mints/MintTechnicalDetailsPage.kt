package com.cashu.me.ui.mints

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Remove
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.cashu.me.Models.MintInfo
import com.cashu.me.Models.NutSupport
import com.cashu.me.Models.PaymentMethodKind
import com.cashu.me.ui.components.ActivityDetailPage
import com.cashu.me.ui.components.DetailFactRow
import com.cashu.me.ui.components.DetailRowSection
import com.cashu.me.ui.components.rememberCopyAction
import com.cashu.me.ui.testing.UiTestTags
import com.cashu.me.ui.theme.CashuTheme
import com.cashu.me.ui.theme.inMono
import com.cashu.me.ui.theme.withSlashedZero

/**
 * What a mint reports about itself for support and developers: its address,
 * software, units, payment methods and the protocol features it supports.
 * Opened from the mint page's Technical details chip. iOS:
 * `MintTechnicalDetailsView`.
 *
 * @param report what the mint said when its page was open. Without one (a page
 *   restored later) the wallet's saved record stands in.
 */
@Composable
internal fun MintTechnicalDetailsPage(mint: MintInfo, report: MintInfo?, onBack: () -> Unit) {
    val copyAction = rememberCopyAction()
    val shown = report ?: mint
    val receives = shown.supportedMintMethods ?: mint.effectiveMintMethods
    val pays = shown.supportedMeltMethods ?: mint.effectiveMeltMethods
    ActivityDetailPage(
        title = "Technical details",
        onBack = onBack,
        modifier = Modifier.testTag(UiTestTags.MintTechnicalDetailsPage),
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(top = CashuTheme.spacing.snug, bottom = CashuTheme.spacing.section),
            verticalArrangement = Arrangement.spacedBy(CashuTheme.spacing.section),
        ) {
            DetailRowSection(title = "Mint") {
                DetailFactRow(
                    label = "Address",
                    value = mint.url,
                    onClickLabel = "Copy the mint URL",
                    onClick = { copyAction.copy(mint.url, "Copied mint URL", label = "Mint URL") },
                )
                shown.software?.let { DetailFactRow(label = "Software", value = "${it.name} ${it.version}") }
                if (mint.units.isNotEmpty()) {
                    DetailFactRow(
                        label = if (mint.units.size > 1) "Units" else "Unit",
                        value = mint.units.joinToString(", ").uppercase(),
                    )
                }
            }
            if (receives.isNotEmpty() || pays.isNotEmpty()) {
                DetailRowSection(title = "Payment methods") {
                    if (receives.isNotEmpty()) DetailFactRow(label = "Receive", value = names(receives))
                    if (pays.isNotEmpty()) DetailFactRow(label = "Send", value = names(pays))
                }
            }
            // A mint that has never answered has said nothing about these.
            if (shown.hasSavedReport) {
                DetailRowSection(title = "Supported features") { MintFeatures(shown.nutSupport) }
            }
        }
    }
}

private fun names(methods: List<PaymentMethodKind>): String = methods.joinToString(", ") { it.displayName }

/** A list on purpose: it is read down, feature by feature. */
@Composable
internal fun MintFeatures(nuts: NutSupport) {
    Column {
        MintFeatureRow("NUT-04", "Mint", true)
        MintFeatureRow("NUT-05", "Melt", true)
        MintFeatureRow("NUT-07", "Token state check", nuts.tokenStateCheck)
        MintFeatureRow("NUT-08", "Lightning fee return", nuts.lightningFeeReturn)
        MintFeatureRow("NUT-09", "Restore from seed", nuts.restoreFromSeed)
        MintFeatureRow("NUT-10", "Spending conditions", nuts.spendingConditions)
        MintFeatureRow("NUT-11", "P2PK locking", nuts.p2pk)
        MintFeatureRow("NUT-12", "DLEQ proofs", nuts.dleq)
        MintFeatureRow("NUT-14", "HTLCs", nuts.htlc)
        MintFeatureRow("NUT-20", "WebSocket updates", nuts.webSocket)
    }
}

@Composable
private fun MintFeatureRow(code: String, label: String, supported: Boolean) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(CashuTheme.spacing.default),
        modifier = Modifier
            .clearAndSetSemantics {
                contentDescription = "$label, $code"
                stateDescription = if (supported) "Supported" else "Not supported"
            }
            .padding(
                horizontal = CashuTheme.spacing.comfortable,
                vertical = CashuTheme.spacing.tight,
            ),
    ) {
        // The code column is at least 56dp so the labels line up, and grows
        // at large text rather than breaking "NUT-04" across two lines. The
        // label takes what is left, so the tick always keeps its place.
        Text(
            text = code,
            style = MaterialTheme.typography.labelSmall.inMono(CashuTheme.fonts).withSlashedZero(),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            softWrap = false,
            modifier = Modifier.widthIn(min = 56.dp),
        )
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = if (supported) MaterialTheme.colorScheme.onSurface
            else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        Icon(
            imageVector = if (supported) Icons.Outlined.Check else Icons.Outlined.Remove,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(16.dp),
        )
    }
}
