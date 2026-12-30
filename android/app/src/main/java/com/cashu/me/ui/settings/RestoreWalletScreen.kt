package com.cashu.me.ui.settings

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import com.cashu.me.model.MintInfo
import com.cashu.me.nostr.NostrMintBackupService
import com.cashu.me.security.MnemonicInput
import com.cashu.me.ui.components.ActionConfirmationSheet
import com.cashu.me.ui.components.ToolbarIcon
import com.cashu.me.ui.components.inertWhileLeaving
import com.cashu.me.ui.restore.RestoreMintsStep
import com.cashu.me.ui.restore.RestoreProgressStep
import com.cashu.me.ui.restore.RestoreSeedStep
import com.cashu.me.ui.restore.restoreSeedInstallErrorMessage
import com.cashu.me.wallet.WalletManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

private sealed interface InAppRestoreStep {
    data object Seed : InAppRestoreStep
    data class Mints(val mnemonic: String) : InAppRestoreStep
    data class Progress(
        val mnemonic: String,
        val mintUrls: List<String>,
        val previews: Map<String, MintInfo>,
    ) : InAppRestoreStep
}

/**
 * In-app restore wizard (iOS `RestoreWalletView`): seed → mints → progress.
 * Navigation back chevron on seed/mints; progress is forward-only.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RestoreWalletScreen(
    walletManager: WalletManager,
    nostrMintBackupService: NostrMintBackupService,
    onClose: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var step: InAppRestoreStep by remember { mutableStateOf(InAppRestoreStep.Seed) }
    var restoring by remember { mutableStateOf(false) }
    var restoreGeneration by remember { mutableStateOf(0L) }
    var seedError by remember { mutableStateOf<String?>(null) }
    // A valid phrase of another wallet, waiting for the user to agree that it
    // replaces the one on this device.
    var replacementToConfirm by remember { mutableStateOf<String?>(null) }

    fun installSeed(mnemonic: String, replacementConfirmed: Boolean) {
        if (restoring) return
        val generation = ++restoreGeneration
        scope.launch {
            restoring = true
            seedError = null
            val normalized = MnemonicInput.normalize(mnemonic)
            try {
                if (!replacementConfirmed && walletManager.restoreReplacesWallet(normalized)) {
                    replacementToConfirm = normalized
                    return@launch
                }
                walletManager.initializeRestoredWallet(normalized)
                if (restoreGeneration == generation) {
                    step = InAppRestoreStep.Mints(normalized)
                }
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                if (restoreGeneration == generation) {
                    seedError = restoreSeedInstallErrorMessage(t)
                }
            } finally {
                if (restoreGeneration == generation) {
                    restoring = false
                }
            }
        }
    }

    // System back does what the on-screen Back does: from the mint step it
    // returns to the seed, and while the seed installs or the restore runs it
    // does nothing, as the hidden or disabled Back says. On the seed step,
    // it is not taken, so back leaves Restore as usual.
    BackHandler(enabled = restoring || step !is InAppRestoreStep.Seed) {
        if (step is InAppRestoreStep.Mints && !restoring) {
            seedError = null
            step = InAppRestoreStep.Seed
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Restore", style = MaterialTheme.typography.titleMedium) },
                navigationIcon = {
                    // Forward-only on progress (iOS hides the back chevron).
                    if (step !is InAppRestoreStep.Progress) {
                        IconButton(
                            onClick = {
                                when (step) {
                                    InAppRestoreStep.Seed -> onClose()
                                    is InAppRestoreStep.Mints -> {
                                        seedError = null
                                        step = InAppRestoreStep.Seed
                                    }
                                    is InAppRestoreStep.Progress -> Unit
                                }
                            },
                            enabled = !restoring,
                        ) {
                            ToolbarIcon(
                                Icons.AutoMirrored.Outlined.ArrowBack,
                                contentDescription = if (step is InAppRestoreStep.Seed) {
                                    "Back"
                                } else {
                                    "Back to seed phrase"
                                },
                            )
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                ),
            )
        },
    ) { padding ->
        AnimatedContent(
            targetState = step,
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                // The Scaffold already padded for the navigation bar, which
                // the keyboard's inset includes; consumed here so the gap
                // above the keyboard isn't counted twice.
                .consumeWindowInsets(padding)
                .imePadding(),
            transitionSpec = { fadeIn(tween(280)).togetherWith(fadeOut(tween(280))) },
            label = "restore-wallet-step",
        ) { current ->
            // The step being left keeps no live controls while it fades, as in
            // onboarding: a press where the arriving step has nothing focused
            // the old seed field or picked a mint row that was on its way out.
            Box(modifier = inertWhileLeaving(), propagateMinConstraints = true) {
                when (current) {
                    InAppRestoreStep.Seed -> RestoreSeedStep(
                        restoring = restoring,
                        errorText = seedError,
                        onClearError = { seedError = null },
                        onBack = null,
                        onValidateChecksum = { walletManager.validateMnemonic(it) },
                        onNext = { mnemonic -> installSeed(mnemonic, replacementConfirmed = false) },
                    )

                    is InAppRestoreStep.Mints -> RestoreMintsStep(
                        walletManager = walletManager,
                        nostrMintBackupService = nostrMintBackupService,
                        onBack = {
                            seedError = null
                            step = InAppRestoreStep.Seed
                        },
                        showBottomBack = false,
                        onRestore = { mintUrls, previews ->
                            step = InAppRestoreStep.Progress(current.mnemonic, mintUrls, previews)
                        },
                    )

                    is InAppRestoreStep.Progress -> RestoreProgressStep(
                        walletManager = walletManager,
                        mintUrls = current.mintUrls,
                        stagedPreviews = current.previews,
                        onContinue = { progress ->
                            scope.launch {
                                try {
                                    walletManager.completeRestore()
                                    onClose()
                                } catch (t: Throwable) {
                                    if (t is CancellationException) throw t
                                    progress.finishingFailed()
                                }
                            }
                        },
                    )
                }
            }
        }
    }
    replacementToConfirm?.let { mnemonic ->
        ActionConfirmationSheet(
            title = "Replace your wallet?",
            message = "This seed phrase belongs to a different wallet. Restoring it removes the wallet on this device, " +
                "including its ecash. Make sure you have backed up its seed phrase before continuing.",
            actionLabel = "Replace",
            destructive = true,
            onConfirm = {
                replacementToConfirm = null
                installSeed(mnemonic, replacementConfirmed = true)
            },
            onDismiss = { replacementToConfirm = null },
        )
    }
}
