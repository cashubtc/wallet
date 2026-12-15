package com.cashu.me.ui.screenshots

import android.content.res.Configuration
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import com.android.tools.screenshot.PreviewTest
import com.cashu.me.ui.navigation.TopTab
import com.cashu.me.ui.shell.CashuNavigationBar
import com.cashu.me.ui.theme.CashuTheme

/**
 * The floating tab bar, sized and drawn after the iPhone's: the capsule, the
 * pill on the chosen tab, and a larger text size that grows the bar instead of
 * cutting the names.
 */
@PreviewTest
@Preview(name = "tab-bar-wallet-light", widthDp = 390, heightDp = 120)
@Preview(name = "tab-bar-wallet-dark", widthDp = 390, heightDp = 120, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Preview(name = "tab-bar-wallet-large-text", widthDp = 320, heightDp = 160, fontScale = 2f)
@Composable
fun tabBarWalletScreenshot() {
    TabBarPreview(TopTab.Home)
}

@PreviewTest
@Preview(name = "tab-bar-mints-light", widthDp = 390, heightDp = 120)
@Preview(name = "tab-bar-mints-dark", widthDp = 390, heightDp = 120, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
fun tabBarMintsScreenshot() {
    TabBarPreview(TopTab.Mints)
}

@Composable
private fun TabBarPreview(selected: TopTab) {
    CashuTheme {
        Surface {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
                CashuNavigationBar(selected = selected, onSelect = {})
            }
        }
    }
}
