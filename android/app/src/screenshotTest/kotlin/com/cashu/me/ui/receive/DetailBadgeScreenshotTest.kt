package com.cashu.me.ui.receive

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import com.android.tools.screenshot.PreviewTest
import com.cashu.me.ui.components.DetailBadge
import com.cashu.me.ui.components.DetailBadges
import com.cashu.me.ui.components.DetailRowGroup
import com.cashu.me.ui.components.InspectorRow
import com.cashu.me.ui.theme.CashuTheme

// The badges over a reusable invoice's rows: two on one line on a 360 dp phone,
// one under the other on a narrow one with 200% text.

@Composable
private fun ReusableInvoiceBadges() {
    CashuTheme {
        Surface(color = MaterialTheme.colorScheme.background) {
            Column(Modifier.padding(horizontal = CashuTheme.spacing.comfortable)) {
                DetailBadges {
                    DetailBadge("Set an amount", onClick = {})
                    DetailBadge("Add a description", onClick = {})
                }
                DetailRowGroup {
                    InspectorRow(label = "Mint", value = "Testnut")
                }
            }
        }
    }
}

@PreviewTest
@Preview(name = "detail-badges", widthDp = 360, heightDp = 140)
@Composable
fun detailBadgesScreenshot() = ReusableInvoiceBadges()

@PreviewTest
@Preview(name = "detail-badges-compact-large-text", widthDp = 320, heightDp = 300, fontScale = 2f)
@Composable
fun detailBadgesCompactLargeTextScreenshot() = ReusableInvoiceBadges()
