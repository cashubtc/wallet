package com.cashu.me.ui.mints

import android.content.res.Configuration
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.android.tools.screenshot.PreviewTest
import com.cashu.me.ui.theme.CashuTheme

@PreviewTest
@Preview(name = "connection-light", widthDp = 390)
@Preview(name = "connection-dark", widthDp = 390, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Preview(name = "connection-large-text", widthDp = 320, fontScale = 2f, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
fun mintConnectionStates() {
    CashuTheme {
        Surface {
            Column {
                MintConnectionStatus(MintConnectionState.Offline, showsRecovery = true)
                MintRefreshRecovery(checking = false, onRetry = {}, modifier = Modifier.padding(horizontal = 16.dp))
                MintConnectionStatus(MintConnectionState.Checking, showsRecovery = true)
                MintRefreshRecovery(checking = true, onRetry = {}, modifier = Modifier.padding(horizontal = 16.dp))
                MintConnectionStatus(MintConnectionState.Online, showsRecovery = false)
            }
        }
    }
}
