package com.cashu.me.ui.settings

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import com.cashu.me.Core.Bitchat.BitchatPaymentCoordinator
import com.cashu.me.bitchat.store.RememberedBitchatPeer
import com.cashu.me.ui.bitchat.BitchatCopy
import com.cashu.me.ui.bitchat.NearbyNameField
import com.cashu.me.ui.components.DestructiveTextButton
import com.cashu.me.ui.components.NameMonogram
import com.cashu.me.ui.components.RowAvatarSize
import com.cashu.me.ui.components.SectionHeader
import com.cashu.me.ui.components.SettingsFooterText
import com.cashu.me.ui.components.TextButtonContext
import com.cashu.me.ui.components.ToolbarIcon
import com.cashu.me.ui.theme.CashuTheme
import com.cashu.me.ui.theme.quietSizeSpec
import com.cashu.me.ui.theme.quietSpec

/**
 * Settings › Nearby payments: the name nearby phones see, the receivers you
 * remembered when the emojis matched, and (folded away) your own key.
 */
@Composable
fun NearbyPaymentsScreen(
    coordinator: BitchatPaymentCoordinator,
    onClose: () -> Unit,
    onOpenReceiver: (noisePublicKeyHex: String) -> Unit,
) {
    LaunchedEffect(coordinator) { coordinator.refreshIdentityMetadata() }
    val name by coordinator.localNickname.collectAsState()
    val fingerprint by coordinator.localShortFingerprint.collectAsState()
    val peers by coordinator.rememberedPeers.collectAsState()
    SettingsPage(title = BitchatCopy.SettingsTitle, onClose = onClose) {
        NearbyPaymentsContent(
            name = name,
            fingerprint = fingerprint,
            peers = peers,
            onSaveName = coordinator::updateLocalNickname,
            onOpenReceiver = { onOpenReceiver(it.noisePublicKeyHex) },
        )
    }
}

/** Stateless body of [NearbyPaymentsScreen], for previews and screenshot tests. */
@Composable
internal fun NearbyPaymentsContent(
    name: String,
    fingerprint: String,
    peers: List<RememberedBitchatPeer>,
    onSaveName: (String) -> Unit,
    onOpenReceiver: (RememberedBitchatPeer) -> Unit,
    initiallyShowsDetails: Boolean = false,
) {
    var detailsOpen by rememberSaveable { mutableStateOf(initiallyShowsDetails) }
    Column(modifier = Modifier.fillMaxWidth().testTag("nearbyPayments")) {
        Spacer(Modifier.height(CashuTheme.spacing.snug))
        NearbyNameField(
            name = name,
            onSave = onSaveName,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = CashuTheme.spacing.comfortable),
        )

        SectionHeader(BitchatCopy.RememberedReceivers)
        if (peers.isEmpty()) {
            SettingsFooterText(BitchatCopy.RememberedEmpty)
        } else {
            peers.forEach { peer ->
                ListItem(
                    modifier = Modifier
                        .clickable(onClickLabel = BitchatCopy.OpenReceiver) { onOpenReceiver(peer) }
                        .testTag("nearbyRememberedReceiver"),
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    leadingContent = { NameMonogram(name = peer.savedLabel, size = RowAvatarSize) },
                    headlineContent = { Text(peer.savedLabel, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    trailingContent = {
                        Icon(
                            Icons.AutoMirrored.Outlined.KeyboardArrowRight,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    },
                )
            }
        }

        if (fingerprint.isNotBlank()) {
            Spacer(Modifier.height(CashuTheme.spacing.snug))
            ListItem(
                modifier = Modifier
                    .clickable { detailsOpen = !detailsOpen }
                    .semantics { stateDescription = if (detailsOpen) "Expanded" else "Collapsed" }
                    .testTag("nearbyDetails"),
                colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                headlineContent = { Text(BitchatCopy.Details) },
                trailingContent = {
                    Icon(
                        if (detailsOpen) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                },
            )
            AnimatedVisibility(
                visible = detailsOpen,
                enter = fadeIn(quietSpec()) + expandVertically(quietSizeSpec()),
                exit = fadeOut(quietSpec()) + shrinkVertically(quietSizeSpec()),
            ) {
                Column {
                    ValueRow(label = BitchatCopy.Key, value = fingerprint)
                }
            }
        }
        Spacer(Modifier.height(CashuTheme.spacing.section))
    }
}

/**
 * One remembered receiver: rename, the name their phone gives itself when it
 * differs, its key, and Forget. Pops once forgotten.
 */
@Composable
fun NearbyReceiverScreen(
    coordinator: BitchatPaymentCoordinator,
    noisePublicKeyHex: String,
    onClose: () -> Unit,
) {
    val peers by coordinator.rememberedPeers.collectAsState()
    val peer = peers.firstOrNull { it.noisePublicKeyHex.equals(noisePublicKeyHex, ignoreCase = true) }
    LaunchedEffect(peer == null) { if (peer == null) onClose() }
    if (peer == null) return
    SettingsPage(title = peer.savedLabel, onClose = onClose) {
        NearbyReceiverContent(
            peer = peer,
            onRename = { coordinator.renameRememberedPeer(peer.noisePublicKeyHex, it) },
            onForget = { coordinator.forgetRememberedPeer(peer.noisePublicKeyHex) },
        )
    }
}

/** Stateless body of [NearbyReceiverScreen]. */
@Composable
internal fun NearbyReceiverContent(
    peer: RememberedBitchatPeer,
    onRename: (String) -> Unit,
    onForget: () -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth().testTag("nearbyReceiver")) {
        Spacer(Modifier.height(CashuTheme.spacing.snug))
        NearbyNameField(
            name = peer.savedLabel,
            onSave = onRename,
            label = BitchatCopy.Name,
            allowsBlank = false,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = CashuTheme.spacing.comfortable),
        )
        Spacer(Modifier.height(CashuTheme.spacing.snug))
        val theirName = peer.lastSeenNickname.trim()
        if (theirName.isNotEmpty() && !theirName.equals(peer.savedLabel.trim(), ignoreCase = false)) {
            ValueRow(label = BitchatCopy.TheirName, value = theirName, monospaced = false)
        }
        if (peer.shortFingerprint.isNotBlank()) {
            ValueRow(label = BitchatCopy.Key, value = peer.shortFingerprint)
        }
        Spacer(Modifier.height(CashuTheme.spacing.section))
        Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            DestructiveTextButton(
                text = BitchatCopy.ForgetReceiver,
                onClick = onForget,
                context = TextButtonContext.Screen,
            )
        }
        Spacer(Modifier.height(CashuTheme.spacing.section))
    }
}

/** A label and its value on one M3 row; one TalkBack stop. */
@Composable
private fun ValueRow(label: String, value: String, monospaced: Boolean = true) {
    // With large text the value moves under its label, so neither has to break mid-word.
    val stacked = LocalDensity.current.fontScale > 1.3f
    val valueText: @Composable () -> Unit = {
        Text(
            text = value,
            style = if (monospaced) CashuTheme.type.monoBody else MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
    ListItem(
        modifier = Modifier.clearAndSetSemantics { contentDescription = "$label, $value" },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        headlineContent = { Text(label) },
        supportingContent = if (stacked) valueText else null,
        trailingContent = if (stacked) null else valueText,
    )
}

/** The settings sub-page frame: Contactless and Lightning's top bar over one scrolling column. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SettingsPage(title: String, onClose: () -> Unit, content: @Composable () -> Unit) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                },
                navigationIcon = {
                    IconButton(onClick = onClose) {
                        ToolbarIcon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = BitchatCopy.Back)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .consumeWindowInsets(padding)
                .imePadding()
                .verticalScroll(rememberScrollState()),
        ) { content() }
    }
}
