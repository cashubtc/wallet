package com.cashu.me.ui.bitcoin

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.outlined.LockOpen
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.LoadingIndicator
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
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import com.cashu.me.format.AmountFormatter
import com.cashu.me.rails.onchain.OnchainPaymentRail
import com.cashu.me.rails.onchain.OnchainUtxo
import com.cashu.me.rails.onchain.OnchainWalletException
import com.cashu.me.settings.SettingsManager
import com.cashu.me.ui.components.WalletHaptic
import com.cashu.me.ui.components.rememberWalletHaptics
import com.cashu.me.ui.components.InlineNotice
import com.cashu.me.ui.components.NoticeSeverity
import com.cashu.me.ui.components.ToolbarIcon
import com.cashu.me.ui.theme.withMonoDigits
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/**
 * Settings → Savings → Coins: every coin of the on-chain wallet with its
 * amount, confirmations and address, each with a lock chip ("Freeze" /
 * "Frozen", the same as iOS). A frozen coin is never picked by automatic coin
 * selection, Send max included; the choice is saved with the wallet.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun BitcoinCoinsScreen(
    settingsManager: SettingsManager,
    rail: OnchainPaymentRail,
    onClose: () -> Unit,
) {
    val settings by settingsManager.state.collectAsState()
    val railState by rail.state.collectAsState()
    val formatter = remember { AmountFormatter() }
    val haptics = rememberWalletHaptics()
    val scope = rememberCoroutineScope()
    var coins by remember { mutableStateOf<List<OnchainUtxo>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }

    suspend fun reload() {
        try {
            coins = rail.utxos()
            error = null
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (failure: Throwable) {
            error = (failure as? OnchainWalletException)?.message ?: "Couldn't load your coins."
        }
    }
    // Follows each sync, so new and spent coins come and go on their own.
    LaunchedEffect(railState.lastSyncEpochMillis, railState.transactions.size) { reload() }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Coins", style = MaterialTheme.typography.titleMedium) },
                navigationIcon = {
                    IconButton(onClick = onClose) {
                        ToolbarIcon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
            )
        },
    ) { padding ->
        val list = coins
        when {
            error != null && list == null -> InlineNotice(
                text = error.orEmpty(),
                severity = NoticeSeverity.Error,
                modifier = Modifier.padding(padding).padding(com.cashu.me.ui.theme.CashuTheme.spacing.comfortable),
            )
            list == null -> Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                LoadingIndicator()
            }
            else -> LazyColumn(
                modifier = Modifier.fillMaxSize().padding(padding),
                contentPadding = PaddingValues(bottom = com.cashu.me.ui.theme.CashuTheme.spacing.section),
            ) {
                error?.let { message ->
                    item("error") {
                        InlineNotice(
                            text = message,
                            severity = NoticeSeverity.Error,
                            modifier = Modifier.padding(com.cashu.me.ui.theme.CashuTheme.spacing.comfortable),
                        )
                    }
                }
                if (list.isEmpty()) {
                    item("empty") {
                        Text(
                            text = SavingsCopy.NoCoins,
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier
                                .padding(com.cashu.me.ui.theme.CashuTheme.spacing.comfortable)
                                .testTag(CoinsEmptyTag),
                        )
                    }
                }
                items(list, key = { it.outpoint.id }) { coin ->
                    val amountSpoken = formatter.formatWalletSats(coin.amountSat, useBitcoinSymbol = false)
                    ListItem(
                        modifier = Modifier.animateItem(),
                        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                        headlineContent = {
                            Text(
                                text = formatter.formatWalletSats(coin.amountSat, settings.useBitcoinSymbol),
                                style = MaterialTheme.typography.bodyLarge.withMonoDigits(),
                            )
                        },
                        supportingContent = { Text(coinSubtitle(coin, sayFrozen = false)) },
                        trailingContent = {
                            FilterChip(
                                selected = coin.isFrozen,
                                onClick = {
                                    haptics.perform(WalletHaptic.Selection)
                                    scope.launch {
                                        try {
                                            rail.setFrozen(coin.outpoint, !coin.isFrozen)
                                            error = null
                                        } catch (cancellation: CancellationException) {
                                            throw cancellation
                                        } catch (failure: Throwable) {
                                            error = (failure as? OnchainWalletException)?.message
                                                ?: "Couldn't update this coin."
                                        }
                                        reload()
                                    }
                                },
                                label = { Text(if (coin.isFrozen) "Frozen" else "Freeze") },
                                leadingIcon = {
                                    Icon(
                                        imageVector = if (coin.isFrozen) Icons.Filled.Lock else Icons.Outlined.LockOpen,
                                        contentDescription = null,
                                        modifier = Modifier.size(FilterChipDefaults.IconSize),
                                    )
                                },
                                modifier = Modifier.semantics {
                                    contentDescription = "Freeze coin of $amountSpoken"
                                    stateDescription = if (coin.isFrozen) "Frozen" else "Spendable"
                                },
                            )
                        },
                    )
                }
            }
        }
    }
}

internal const val CoinsEmptyTag = "cashu.settings.savings.coins.empty"
