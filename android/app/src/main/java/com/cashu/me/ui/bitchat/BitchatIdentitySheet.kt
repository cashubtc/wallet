package com.cashu.me.ui.bitchat

import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.cashu.me.Core.Bitchat.BitchatPaymentCoordinator
import com.cashu.me.bitchat.store.PeerTrustState
import com.cashu.me.bitchat.store.RememberedBitchatPeer
import com.cashu.me.ui.components.CashuModalBottomSheet
import com.cashu.me.ui.components.CashuTextField
import com.cashu.me.ui.components.CompactSheetContent
import com.cashu.me.ui.components.DestructiveTextButton
import com.cashu.me.ui.components.GhostButton
import com.cashu.me.ui.components.InspectorRow
import com.cashu.me.ui.components.PrimaryButton
import com.cashu.me.ui.components.SheetHeader
import com.cashu.me.ui.components.TextButtonContext
import com.cashu.me.ui.components.rememberSheetDismissAction
import com.cashu.me.ui.theme.CashuTheme
import com.cashu.me.ui.theme.fadeThrough

/**
 * Your Bitchat identity: the nickname nearby phones see, the safety code a
 * payer compares against, and (from the sender's side) the receivers you have
 * chosen to remember, each renamable or forgettable. Opened from the Nearby
 * sheet's header and, without the receivers, from a request's Bitchat pill.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BitchatIdentitySheet(
    coordinator: BitchatPaymentCoordinator,
    onDismiss: () -> Unit,
    includeRememberedReceivers: Boolean = true,
) {
    val nickname by coordinator.localNickname.collectAsState()
    val safetyCode by coordinator.localSafetyCode.collectAsState()
    val shortFingerprint by coordinator.localShortFingerprint.collectAsState()
    val peers by coordinator.rememberedPeers.collectAsState()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val dismiss = rememberSheetDismissAction(sheetState)

    CashuModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        sheetGesturesEnabled = !dismiss.isDismissing,
        containerColor = CashuTheme.colors.compactSheetContainer,
    ) {
        CompactSheetContent {
            BitchatIdentityContent(
                nickname = nickname,
                safetyCode = safetyCode,
                shortFingerprint = shortFingerprint,
                peers = peers.takeIf { includeRememberedReceivers },
                onClose = { dismiss(onDismiss) },
                onSaveNickname = coordinator::updateLocalNickname,
                onRenamePeer = coordinator::renameRememberedPeer,
                onForgetPeer = coordinator::forgetRememberedPeer,
            )
        }
    }
}

/** Stateless body of [BitchatIdentitySheet]; [peers] null hides the receivers section. */
@Composable
internal fun BitchatIdentityContent(
    nickname: String,
    safetyCode: String,
    shortFingerprint: String,
    peers: List<RememberedBitchatPeer>?,
    onClose: () -> Unit,
    onSaveNickname: (String) -> Unit,
    onRenamePeer: (noisePublicKeyHex: String, label: String) -> Unit,
    onForgetPeer: (noisePublicKeyHex: String) -> Unit,
) {
    var editingKey by rememberSaveable { mutableStateOf<String?>(null) }
    val editing = peers?.firstOrNull { it.noisePublicKeyHex == editingKey }
    AnimatedContent(
        targetState = editing,
        transitionSpec = { fadeThrough() },
        contentKey = { it?.noisePublicKeyHex },
        label = "bitchat-identity-face",
    ) { peer ->
        if (peer == null) {
            IdentityMainFace(
                nickname = nickname,
                safetyCode = safetyCode,
                shortFingerprint = shortFingerprint,
                peers = peers,
                onClose = onClose,
                onSaveNickname = onSaveNickname,
                onEditPeer = { editingKey = it.noisePublicKeyHex },
            )
        } else {
            RememberedPeerFace(
                peer = peer,
                onBack = { editingKey = null },
                onRename = { label ->
                    onRenamePeer(peer.noisePublicKeyHex, label)
                    editingKey = null
                },
                onForget = {
                    onForgetPeer(peer.noisePublicKeyHex)
                    editingKey = null
                },
            )
        }
    }
}

@Composable
private fun IdentityMainFace(
    nickname: String,
    safetyCode: String,
    shortFingerprint: String,
    peers: List<RememberedBitchatPeer>?,
    onClose: () -> Unit,
    onSaveNickname: (String) -> Unit,
    onEditPeer: (RememberedBitchatPeer) -> Unit,
) {
    var draft by rememberSaveable(nickname) { mutableStateOf(nickname) }
    val changed = draft.trim() != nickname.trim()
    fun save() {
        if (changed) onSaveNickname(draft)
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .testTag("bitchatIdentity"),
    ) {
        SheetHeader(
            title = "Bitchat",
            navigationIcon = Icons.Outlined.Close,
            navigationContentDescription = "Close",
            onNavigationClick = onClose,
        )
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = CashuTheme.spacing.comfortable)
                .padding(bottom = CashuTheme.spacing.section),
        ) {
            CashuTextField(
                value = draft,
                onValueChange = { draft = it.take(MaxNicknameLength) },
                modifier = Modifier.fillMaxWidth().testTag("bitchatNicknameField"),
                label = "Your name",
                supportingText = "Nearby phones see this name next to your requests.",
                singleLine = true,
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.Words,
                    imeAction = ImeAction.Done,
                ),
                keyboardActions = KeyboardActions(onDone = { save() }),
                trailingIcon = if (changed) {
                    {
                        GhostButton(
                            text = "Save",
                            onClick = ::save,
                            context = TextButtonContext.Compact,
                        )
                    }
                } else {
                    null
                },
            )
            Spacer(Modifier.height(CashuTheme.spacing.default))
            if (safetyCode.isNotBlank()) {
                InspectorRow(label = "Your safety code", value = safetyCode, valueMonospaced = true)
            }
            if (shortFingerprint.isNotBlank()) {
                InspectorRow(label = "Key", value = shortFingerprint, valueMonospaced = true)
            }

            if (peers != null) {
                Spacer(Modifier.height(CashuTheme.spacing.section))
                Text(
                    text = "Remembered receivers",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(CashuTheme.spacing.micro))
                if (peers.isEmpty()) {
                    Text(
                        text = "Receivers you choose to remember when paying appear here, " +
                            "so a different phone using their name is flagged.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = CashuTheme.spacing.snug),
                    )
                } else {
                    peers.forEach { peer ->
                        ListItem(
                            modifier = Modifier
                                .clickable(onClickLabel = "Edit receiver") { onEditPeer(peer) }
                                .testTag("bitchatRememberedPeer"),
                            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                            leadingContent = {
                                BitchatMonogram(
                                    name = peer.savedLabel,
                                    trust = PeerTrustState.Remembered(peer),
                                    size = 40.dp,
                                )
                            },
                            headlineContent = {
                                Text(peer.savedLabel, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            },
                            supportingContent = {
                                Text(
                                    text = "Code ${peer.safetyCode}",
                                    style = CashuTheme.type.monoCaption,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            },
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
            }
        }
    }
}

@Composable
private fun RememberedPeerFace(
    peer: RememberedBitchatPeer,
    onBack: () -> Unit,
    onRename: (String) -> Unit,
    onForget: () -> Unit,
) {
    var label by rememberSaveable(peer.noisePublicKeyHex) { mutableStateOf(peer.savedLabel) }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding(),
    ) {
        SheetHeader(
            title = "Receiver",
            navigationIcon = Icons.AutoMirrored.Outlined.ArrowBack,
            navigationContentDescription = "Back",
            onNavigationClick = onBack,
        )
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = CashuTheme.spacing.comfortable)
                .padding(bottom = CashuTheme.spacing.comfortable),
            verticalArrangement = Arrangement.spacedBy(CashuTheme.spacing.default),
        ) {
            CashuTextField(
                value = label,
                onValueChange = { label = it.take(MaxNicknameLength) },
                modifier = Modifier.fillMaxWidth(),
                label = "Name",
                singleLine = true,
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.Words,
                    imeAction = ImeAction.Done,
                ),
                keyboardActions = KeyboardActions(
                    onDone = {
                        if (label.isNotBlank() && label.trim() != peer.savedLabel) {
                            onRename(label)
                        }
                    },
                ),
            )
            Column {
                InspectorRow(label = "Safety code", value = peer.safetyCode, valueMonospaced = true)
                InspectorRow(label = "Key", value = peer.shortFingerprint, valueMonospaced = true)
                if (peer.lastSeenNickname.isNotBlank() && peer.lastSeenNickname != peer.savedLabel) {
                    InspectorRow(label = "Calls itself", value = peer.lastSeenNickname)
                }
            }
            PrimaryButton(
                text = "Save",
                onClick = { onRename(label) },
                enabled = label.isNotBlank() && label.trim() != peer.savedLabel,
                modifier = Modifier.fillMaxWidth(),
            )
            Box(modifier = Modifier.fillMaxWidth(), contentAlignment = androidx.compose.ui.Alignment.Center) {
                DestructiveTextButton(
                    text = "Forget Receiver",
                    onClick = onForget,
                    context = TextButtonContext.Screen,
                )
            }
        }
    }
}

private const val MaxNicknameLength = 32
