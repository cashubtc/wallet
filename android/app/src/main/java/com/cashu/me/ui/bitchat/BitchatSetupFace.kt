package com.cashu.me.ui.bitchat

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Sensors
import androidx.compose.material.icons.outlined.SensorsOff
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import com.cashu.me.bitchat.session.BitchatSendPhase
import com.cashu.me.ui.components.GhostButton
import com.cashu.me.ui.components.SecondaryButton
import com.cashu.me.ui.components.TextButtonContext
import com.cashu.me.ui.theme.CashuTheme

/**
 * What Nearby needs before it can look: Bluetooth permission, Bluetooth (or,
 * on older Android, Location) switched on, or a phone that has Bluetooth LE
 * at all. The Cashu Request's radar, still and dim, with you at its centre;
 * one title that says what Nearby does or what is missing; one line; one way
 * forward, in the pay screens' quiet button. iOS draws the same
 * (`NearbySetupView`).
 *
 * After a refusal Android may still show its permission dialog once more, so
 * Allow Bluetooth stays and Open Settings joins it as the way out when it
 * won't ([permissionDenied]).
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
    ) {
        NearbyOffField(
            icon = if (phase == BitchatSendPhase.PermissionRequired) Icons.Outlined.Sensors else Icons.Outlined.SensorsOff,
            ringColor = CashuTheme.colors.compactSheetContainer,
        )
        Spacer(Modifier.height(CashuTheme.spacing.default))
        when {
            phase == BitchatSendPhase.PermissionRequired -> {
                SetupCopy(title = BitchatCopy.PermissionTitle, body = BitchatCopy.PermissionBody)
                SetupAction(text = BitchatCopy.PermissionAction, onClick = actions.onAllowBluetooth)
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
                SetupCopy(
                    title = if (locationOff) BitchatCopy.LocationOffTitle else BitchatCopy.BluetoothOffTitle,
                    body = if (locationOff) BitchatCopy.LocationOffBody else BitchatCopy.BluetoothOffBody,
                )
                SetupAction(
                    text = if (locationOff) BitchatCopy.LocationOffAction else BitchatCopy.BluetoothOffAction,
                    onClick = if (locationOff) actions.onOpenLocationSettings else actions.onOpenBluetoothSettings,
                )
                GhostButton(
                    text = BitchatCopy.CheckAgain,
                    onClick = actions.onCheckAgain,
                    context = TextButtonContext.Screen,
                    contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            else -> {
                SetupCopy(
                    title = BitchatCopy.UnavailableTitle,
                    body = if (walletStarting) BitchatCopy.WalletStarting else BitchatCopy.UnavailableBody,
                )
                if (walletStarting) SetupAction(text = BitchatCopy.TryAgain, onClick = actions.onCheckAgain)
            }
        }
    }
}

/** The setup face's title and line, in the sheet empty state's type. */
@Composable
private fun SetupCopy(title: String, body: String) {
    Text(
        text = title,
        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
        color = MaterialTheme.colorScheme.onSurface,
        textAlign = TextAlign.Center,
        modifier = Modifier.padding(horizontal = CashuTheme.spacing.default),
    )
    Spacer(Modifier.height(CashuTheme.spacing.micro))
    Text(
        text = body,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
        modifier = Modifier.padding(horizontal = CashuTheme.spacing.default),
    )
}

/** The way forward: the pay screens' quiet filled button, 20dp under the copy. */
@Composable
private fun SetupAction(text: String, onClick: () -> Unit) {
    Spacer(Modifier.height(CashuTheme.spacing.loose))
    SecondaryButton(text = text, onClick = onClick)
}
