package com.cashu.me.ui.bitchat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Bluetooth
import androidx.compose.material.icons.outlined.BluetoothDisabled
import androidx.compose.material.icons.outlined.LocationOff
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import com.cashu.me.bitchat.session.BitchatSendPhase
import com.cashu.me.nearby.BitchatCopy
import com.cashu.me.ui.components.EmptyState
import com.cashu.me.ui.components.EmptyStateSize
import com.cashu.me.ui.components.GhostButton
import com.cashu.me.ui.components.TextButtonContext
import com.cashu.me.ui.theme.CashuTheme

/**
 * What Nearby needs before it can look: Bluetooth permission, Bluetooth (or,
 * on older Android, Location) switched on, or a phone that has Bluetooth LE
 * at all. One glyph, one title, one line, one way forward.
 */
@Composable
internal fun BitchatSetupFace(
    phase: BitchatSendPhase,
    actions: BitchatNearbyActions,
    permissionDenied: Boolean,
    locationOff: Boolean,
    walletStarting: Boolean = false,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = CashuTheme.spacing.comfortable)
            .padding(bottom = CashuTheme.spacing.section)
            .testTag("bitchatSetup"),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(CashuTheme.spacing.default),
    ) {
        when {
            phase == BitchatSendPhase.PermissionRequired -> {
                EmptyState(
                    icon = Icons.Outlined.Bluetooth,
                    title = BitchatCopy.PermissionTitle,
                    supporting = BitchatCopy.PermissionBody,
                    actionLabel = BitchatCopy.PermissionAction,
                    onAction = actions.onAllowBluetooth,
                    prominentAction = true,
                    fillHeight = false,
                    size = EmptyStateSize.Section,
                )
                if (permissionDenied) {
                    GhostButton(
                        text = BitchatCopy.OpenAppSettings,
                        onClick = actions.onOpenAppSettings,
                        context = TextButtonContext.Screen,
                        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            phase == BitchatSendPhase.BluetoothOff -> {
                EmptyState(
                    icon = if (locationOff) Icons.Outlined.LocationOff else Icons.Outlined.BluetoothDisabled,
                    title = if (locationOff) BitchatCopy.LocationOffTitle else BitchatCopy.BluetoothOffTitle,
                    supporting = if (locationOff) BitchatCopy.LocationOffBody else BitchatCopy.BluetoothOffBody,
                    actionLabel = if (locationOff) BitchatCopy.LocationOffAction else BitchatCopy.BluetoothOffAction,
                    onAction = if (locationOff) actions.onOpenLocationSettings else actions.onOpenBluetoothSettings,
                    prominentAction = true,
                    fillHeight = false,
                    size = EmptyStateSize.Section,
                )
                GhostButton(
                    text = BitchatCopy.CheckAgain,
                    onClick = actions.onCheckAgain,
                    context = TextButtonContext.Screen,
                    contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            else -> EmptyState(
                icon = Icons.Outlined.BluetoothDisabled,
                title = BitchatCopy.UnavailableTitle,
                supporting = if (walletStarting) BitchatCopy.WalletStarting else BitchatCopy.UnavailableBody,
                actionLabel = if (walletStarting) BitchatCopy.TryAgain else null,
                onAction = if (walletStarting) actions.onCheckAgain else null,
                fillHeight = false,
                size = EmptyStateSize.Section,
            )
        }
    }
}
