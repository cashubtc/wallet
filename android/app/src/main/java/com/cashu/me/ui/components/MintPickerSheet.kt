package com.cashu.me.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.AllInclusive
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.cashu.me.Core.AmountFormatter
import com.cashu.me.Models.MintInfo
import com.cashu.me.ui.theme.CashuTheme
import com.cashu.me.ui.theme.withMonoDigits
import com.cashu.me.Models.MintUrlIdentity

// Matches iOS CashuRequestMintPickerSheet / MintSelectorSheet: 40pt avatar.
private val AvatarSize = 40.dp
// Keep the picker stable as mints are added: this fits its title and roughly
// four selection rows. The list below owns any overflow scrolling.
private val MintPickerSheetHeight = 360.dp
private const val UnavailableRowAlpha = 0.38f

/**
 * Mint chooser bottom sheet — mirrors iOS `MintSelectorSheet` /
 * `CashuRequestMintPickerSheet`: avatar + name + balance per row, optional
 * "Any mint" entry, checkmark on the active selection.
 *
 * [unavailableReason] keeps a mint that can't be chosen in the list, dimmed
 * and inert, with the reason in place of its balance, so the user can see why
 * (iOS `MintTransferMintPicker`). Null for every mint by default.
 *
 * [onSelect] applies the choice on the tap, so the screen behind shows it
 * while the sheet slides away (iOS); the sheet then calls [onDismiss]. A
 * choice that starts something rather than setting a value (paying through
 * the chosen mint) sets [actsAfterClose] and runs once the sheet has gone,
 * followed by [onDismiss].
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MintPickerSheet(
    mints: List<MintInfo>,
    activeMintUrl: String?,
    onSelect: (MintInfo?) -> Unit,
    onDismiss: () -> Unit,
    title: String = "Choose mint",
    allowAnyMint: Boolean = false,
    mintSubtitle: ((MintInfo) -> String)? = null,
    unavailableReason: ((MintInfo) -> String?)? = null,
    actsAfterClose: Boolean = false,
    // [mintSubtitle] is an address: keep it to one line, cut in the middle.
    truncatesSubtitle: Boolean = false,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val dismiss = rememberSheetDismissAction(sheetState)
    fun choose(mint: MintInfo?) {
        if (actsAfterClose) {
            dismiss {
                onSelect(mint)
                onDismiss()
            }
        } else {
            dismiss.choose({ onSelect(mint) }, onDismiss)
        }
    }
    val formatter = remember { AmountFormatter() }
    CashuModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        sheetGesturesEnabled = !dismiss.isDismissing,
        containerColor = CashuTheme.colors.compactSheetContainer,
    ) {
        CompactSheetContent {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(MintPickerSheetHeight)
                    .padding(horizontal = CashuTheme.spacing.comfortable)
                    .navigationBarsPadding(),
            ) {
                FlowSheetTitle(title = title)
                // When the line under the name is already an address, a
                // second one would only repeat it.
                val sameNameAddresses = remember(mints, truncatesSubtitle) {
                    if (truncatesSubtitle && mintSubtitle != null) emptyMap() else sameNameAddresses(mints)
                }
                // Keep mint identities crisp at rest. The header already supplies
                // the breathing room above this list; an always-on fade only made
                // the selected row look washed out.
                LazyColumn(modifier = Modifier.weight(1f).testTag("mintPickerList")) {
                    if (allowAnyMint) {
                        item(key = "any-mint") {
                            MintPickerAnyRow(
                                selected = activeMintUrl == null,
                                onClick = { choose(null) },
                            )
                        }
                    }
                    // Mints that can't be chosen go after the ones that can,
                    // each group in its own order (iOS `MintSelectorSheet`).
                    val listed = unavailableReason?.let { reasonFor ->
                        mints.sortedBy { reasonFor(it) != null }
                    } ?: mints
                    items(listed, key = { it.url }) { mint ->
                        val reason = unavailableReason?.invoke(mint)
                        MintPickerMintRow(
                            mint = mint,
                            address = sameNameAddresses[mint.url],
                            balanceText = reason
                                ?: mintSubtitle?.invoke(mint)
                                ?: formatter.formatSats(mint.balance),
                            selected = mint.url == activeMintUrl,
                            enabled = reason == null,
                            onClick = { choose(mint) },
                            truncatesSubtitle = truncatesSubtitle && reason == null && mintSubtitle != null,
                        )
                    }
                }
                Spacer(Modifier.height(CashuTheme.spacing.default))
            }
        }
    }
}

@Composable
private fun MintPickerAnyRow(
    selected: Boolean,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(
                horizontal = CashuTheme.spacing.snug,
                vertical = CashuTheme.spacing.default,
            ),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(CashuTheme.spacing.default),
    ) {
        // iOS: quaternary circle + infinity glyph.
        Box(
            modifier = Modifier
                .size(AvatarSize)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.surfaceContainerHighest),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Outlined.AllInclusive,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(CashuTheme.spacing.loose),
            )
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = "Any mint",
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
            )
            Text(
                text = "Sender chooses the mint",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (selected) {
            SelectedCheck()
        }
    }
}

@Composable
internal fun MintPickerMintRow(
    mint: MintInfo,
    balanceText: String,
    selected: Boolean,
    onClick: () -> Unit,
    enabled: Boolean = true,
    truncatesSubtitle: Boolean = false,
    // Set only when another mint in the list has the same name.
    address: String? = null,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled, onClick = onClick)
            .padding(
                horizontal = CashuTheme.spacing.snug,
                vertical = CashuTheme.spacing.default,
            )
            .alpha(if (enabled) 1f else UnavailableRowAlpha),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(CashuTheme.spacing.default),
    ) {
        MintAvatar(mint = mint, size = AvatarSize, bankGlyphFallback = true)
        Column(modifier = Modifier.weight(1f)) {
            // The name and the line under it wrap, as on iOS: the line can be
            // a balance (never cut short) or the reason a mint can't be
            // chosen, which must be read whole. Only an address keeps to one
            // line, cut in the middle where two hosts differ least.
            Text(
                text = mint.name,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
            )
            if (address != null) {
                Text(
                    text = address,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.MiddleEllipsis,
                )
            }
            Text(
                text = balanceText,
                style = MaterialTheme.typography.bodySmall.withMonoDigits(),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = if (truncatesSubtitle) 1 else Int.MAX_VALUE,
                overflow = if (truncatesSubtitle) TextOverflow.MiddleEllipsis else TextOverflow.Clip,
            )
        }
        if (selected) {
            SelectedCheck()
        }
    }
}

/**
 * The address to show under each mint whose name another mint in the list
 * shares, keyed by URL, so two "Cashu Mint" rows can be told apart. It is the
 * host, or the host and path when the hosts match too, so the part that
 * differs is shown. The row cuts it in the middle. Mints with a name of their
 * own get no entry. iOS twin: the same rule in `MintSelectorSheet`.
 */
internal fun sameNameAddresses(mints: List<MintInfo>): Map<String, String> {
    val groups = mints.groupBy { it.name.trim().lowercase() }.values.filter { it.size > 1 }
    if (groups.isEmpty()) return emptyMap()
    val result = HashMap<String, String>()
    for (group in groups) {
        val hosts = group.map { mintHost(it.url) }
        val hostsRepeat = hosts.size != hosts.map { it.lowercase() }.toSet().size
        group.forEachIndexed { index, mint ->
            result[mint.url] = if (hostsRepeat) MintUrlIdentity.display(mint.url) else hosts[index]
        }
    }
    return result
}

private fun mintHost(url: String): String {
    val withScheme = MintUrlIdentity.withDefaultScheme(url)
    return runCatching { java.net.URI(withScheme).host }.getOrNull()?.takeIf { it.isNotBlank() }
        ?: MintUrlIdentity.display(url)
}

@Composable
private fun SelectedCheck() {
    Icon(
        imageVector = Icons.Filled.Check,
        contentDescription = "Selected",
        tint = MaterialTheme.colorScheme.onSurface,
        modifier = Modifier.size(CashuTheme.spacing.loose),
    )
}
