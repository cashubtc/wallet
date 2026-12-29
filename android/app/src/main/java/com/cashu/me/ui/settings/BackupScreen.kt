package com.cashu.me.ui.settings

import androidx.compose.foundation.background
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.cashu.me.security.AppLockManager
import com.cashu.me.wallet.WalletManager
import com.cashu.me.ui.components.SheetHeader
import com.cashu.me.ui.components.PrimaryButton
import com.cashu.me.ui.components.SecondaryButton
import com.cashu.me.ui.components.inertWhileLeaving
import com.cashu.me.ui.security.rememberWalletAuthenticationLauncher
import com.cashu.me.ui.theme.CashuTheme
import com.cashu.me.ui.theme.rememberReducedMotion
import com.cashu.me.ui.components.rememberCopyAction
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

/**
 * Settings → Backup & Restore → "Backup seed phrase" (iOS `BackupView`): a quiet
 * bottom sheet. It reveals an ordered recovery-word grid after authentication,
 * and grows with the content instead of replacing the sheet.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BackupSeedSheet(
    walletManager: WalletManager,
    appLockManager: AppLockManager,
    onDismiss: () -> Unit,
) {
    val mnemonic = remember { walletManager.backupMnemonic().orEmpty() }
    val words = remember(mnemonic) { mnemonic.trim().split(' ').filter { it.isNotBlank() } }
    val wordStyle = MaterialTheme.typography.labelSmall
    val textMeasurer = rememberTextMeasurer()
    val minimumWordWidth = with(LocalDensity.current) {
        textMeasurer.measure("12. " + "m".repeat(maxOf(8, words.maxOfOrNull { it.length } ?: 8)), wordStyle).size.width.toDp()
    } + CashuTheme.spacing.default * 2
    val revealedText = remember(words) { words.joinToString(" ") }

    val copyAction = rememberCopyAction()
    val authenticate = rememberWalletAuthenticationLauncher(appLockManager)
    val reduceMotion = rememberReducedMotion()
    val revealEnterSpec = MaterialTheme.motionScheme.defaultEffectsSpec<Float>()
    val revealExitSpec = MaterialTheme.motionScheme.fastEffectsSpec<Float>()
    val contentSizeSpec = MaterialTheme.motionScheme.defaultSpatialSpec<IntSize>()

    var revealed by remember { mutableStateOf(false) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        scrimColor = CashuTheme.colors.sheetScrim,
        sheetState = rememberBottomSheetState(
            initialValue = SheetValue.Hidden,
            enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
        ),
    ) {
        Box(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier
                    .navigationBarsPadding()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = CashuTheme.spacing.comfortable)
                    .padding(bottom = CashuTheme.spacing.section)
                    .then(
                        if (reduceMotion) {
                            Modifier
                        } else {
                            Modifier.animateContentSize(animationSpec = contentSizeSpec)
                        },
                    ),
                verticalArrangement = Arrangement.spacedBy(CashuTheme.spacing.section),
            ) {
                SheetHeader(title = "Backup Wallet")

                Text(
                    text = if (revealed) {
                        "Write down these words in order and store them somewhere safe. Do not share them with anyone."
                    } else {
                        "Your recovery phrase is the only way to restore your wallet. Keep it private and stored somewhere safe. Never share it with anyone."
                    },
                    // iOS sets this in the body size.
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth(),
                )

                AnimatedVisibility(
                    visible = revealed,
                    enter = fadeIn(revealEnterSpec),
                    exit = fadeOut(revealExitSpec),
                ) {
                    LazyVerticalGrid(
                        columns = GridCells.Adaptive(minSize = minimumWordWidth),
                        horizontalArrangement = Arrangement.spacedBy(CashuTheme.spacing.snug),
                        verticalArrangement = Arrangement.spacedBy(CashuTheme.spacing.snug),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 260.dp),
                    ) {
                        itemsIndexed(words, key = { index, _ -> index }) { index, word ->
                            Text(
                                text = "${index + 1}. $word",
                                style = wordStyle,
                                maxLines = 1,
                                softWrap = false,
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(
                                        color = MaterialTheme.colorScheme.surfaceContainer,
                                        shape = MaterialTheme.shapes.medium,
                                    )
                                    .padding(CashuTheme.spacing.default),
                            )
                        }
                    }
                }

                // Reveal is the sheet's one main action, in the inverted ink of
                // the private-key reveal sheet; once the words are showing, Copy
                // is a quieter follow-up and drops to the secondary style. The
                // two cross-fade like the word grid, and the leaving one takes
                // no presses.
                AnimatedContent(
                    targetState = revealed,
                    transitionSpec = {
                        fadeIn(revealEnterSpec).togetherWith(fadeOut(revealExitSpec))
                    },
                    contentAlignment = Alignment.Center,
                    label = "backup-seed-action",
                ) { showingWords ->
                    Box(modifier = inertWhileLeaving(), propagateMinConstraints = true) {
                        if (showingWords) {
                            SecondaryButton(
                                text = "Copy Recovery Phrase",
                                onClick = {
                                    authenticate("Copy your seed phrase") {
                                        copyAction.copy(
                                            revealedText,
                                            "Copied recovery phrase",
                                            label = "Recovery phrase",
                                            sensitive = true,
                                        )
                                    }
                                },
                            )
                        } else {
                            PrimaryButton(
                                text = "Reveal Recovery Phrase",
                                onClick = {
                                    authenticate("Reveal your seed phrase") { revealed = true }
                                },
                                colors = ButtonDefaults.buttonColors(),
                            )
                        }
                    }
                }
            }
        }
    }
}
