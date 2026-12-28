package com.cashu.me.ui.mints


import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Remove
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import com.cashu.me.Core.AmountFormatter
import com.cashu.me.Core.PriceService
import com.cashu.me.Core.Protocols.CurrencyAmount
import com.cashu.me.Core.Protocols.CurrencyRegistry
import com.cashu.me.Core.SettingsManager
import com.cashu.me.Core.Wallet.userFacingWalletMessage
import com.cashu.me.Core.WalletManager
import com.cashu.me.Core.mintRemovalConfirmationMessage
import com.cashu.me.Models.MintInfo
import com.cashu.me.Models.NutSupport
import com.cashu.me.ui.components.ActionConfirmationSheet
import com.cashu.me.ui.components.DestructiveTextButton
import com.cashu.me.ui.components.GhostButton
import com.cashu.me.ui.components.InlineNotice
import com.cashu.me.ui.components.NoticeSeverity
import com.cashu.me.ui.components.PrimaryButton
import com.cashu.me.ui.components.TextButtonContext
import com.cashu.me.ui.components.ToolbarIcon
import com.cashu.me.ui.components.neutralActionButtonColors
import com.cashu.me.ui.testing.UiTestTags
import com.cashu.me.ui.theme.CashuTheme
import kotlinx.coroutines.CancellationException
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MintDetailScreen(
    walletManager: WalletManager,
    settingsManager: SettingsManager,
    priceService: PriceService,
    mintUrl: String,
    onClose: () -> Unit,
    onOpenTechnicalDetails: (report: MintInfo) -> Unit,
) {
    val walletState by walletManager.state.collectAsState()
    val settings by settingsManager.state.collectAsState()
    val priceState by priceService.state.collectAsState()
    val mint = walletState.mints.firstOrNull { it.url == mintUrl }
    val isActive = walletState.activeMint?.url == mintUrl
    var confirmingRemove by remember { mutableStateOf(false) }
    var settingDefault by remember(mintUrl) { mutableStateOf(false) }
    var setDefaultError by remember(mintUrl) { mutableStateOf<String?>(null) }
    var removingMint by remember(mintUrl) { mutableStateOf(false) }
    var removalError by remember(mintUrl) { mutableStateOf<String?>(null) }

    Scaffold(
        modifier = Modifier.testTag(UiTestTags.MintDetailScreen),
        topBar = {
            TopAppBar(
                title = { Text(mint?.name ?: "Mint", style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = {
                    IconButton(onClick = onClose) {
                        ToolbarIcon(
                            imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                            contentDescription = "Back",
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                ),
            )
        },
    ) { padding ->
        if (mint == null) {
            EmptyMintFallback(padding = padding, onClose = onClose)
            return@Scaffold
        }
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .testTag(UiTestTags.MintDetailContent),
        ) {
            var storedUnits by remember(mint.url) { mutableStateOf(emptyList<String>()) }
            LaunchedEffect(mint.url, walletState.balancesByUnit, mint.units) {
                try { storedUnits = walletManager.storedAccountUnits(mint.url) }
                catch (error: Exception) { if (error is CancellationException) throw error }
            }
            val nonSatUnits = (mint.units + storedUnits).distinct().filter { !it.equals("sat", ignoreCase = true) }.sorted()
            var unitBalances by remember(mint.url) { mutableStateOf<Map<String, Long>>(emptyMap()) }
            LaunchedEffect(mint.url, nonSatUnits) {
                nonSatUnits.forEach { unit ->
                    walletManager.unitBalance(mint.url, unit)?.let { balance ->
                        unitBalances = unitBalances + (unit to balance)
                    }
                }
            }
            // One live fetch tells both whether the mint answers and what it
            // says about itself (descriptions, message, contacts, software),
            // as iOS's `cdkInfo` does. Until it lands, the page shows what the
            // wallet saved from the mint's last report, so it is whole at once
            // and the fetch only refreshes it in place. A failed fetch
            // explains itself below the buttons with Retry, and the page keeps
            // showing the saved record, never a fake success.
            val infoLoader = remember(mint.url) { MintDetailInfoLoader<MintInfo>() }
            val liveInfo = infoLoader.info
            val connection = infoLoader.connection
            val infoError = infoLoader.errorMessage
            var refreshNonce by remember(mint.url) { mutableStateOf(0) }
            LaunchedEffect(mint.url, refreshNonce) {
                infoLoader.load { walletManager.fetchLiveMintInfo(mint.url) }
            }
            val report = liveInfo ?: mint
            val balance = AmountFormatter().formatSats(mint.balance, useBitcoinSymbol = settings.useBitcoinSymbol)
            MintDetailBody(
                mint = mint,
                report = report,
                isActive = isActive,
                balance = balance,
                otherBalances = listOfNotNull(
                    mintSatBalanceFiatSecondary(
                        balanceSats = mint.balance,
                        showFiat = settings.showFiatBalance,
                        btcPrice = priceState.btcPrice,
                        currencyCode = settings.bitcoinPriceCurrency,
                    ),
                ) + nonSatUnits.mapNotNull { unit ->
                    unitBalances[unit]?.takeIf { it > 0 }?.let {
                        "and ${CurrencyAmount(it, CurrencyRegistry.currencyForMintUnit(unit)).formatted()}"
                    }
                },
                connection = connection,
                // Nothing saved and the first fetch still running.
                awaitsReport = liveInfo == null && !mint.hasSavedReport && infoError == null &&
                    connection != MintConnectionState.Offline,
                onOpenTechnicalDetails = { onOpenTechnicalDetails(report) },
            )
            Spacer(Modifier.height(CashuTheme.spacing.comfortable))
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = CashuTheme.spacing.comfortable),
                verticalArrangement = Arrangement.spacedBy(CashuTheme.spacing.snug),
            ) {
                // When it's the default, the button disappears and the header
                // shows a "Default mint" pill instead (iOS parity).
                if (!isActive) {
                    // iOS parity: progress disables the action while in flight
                    // and a failure renders inline without flipping the
                    // apparent default (the pill/header only follow walletState).
                    PrimaryButton(
                        text = "Set as Default",
                        loading = settingDefault,
                        onClick = {
                            if (settingDefault) return@PrimaryButton
                            settingDefault = true
                            setDefaultError = null
                            walletManager.launch {
                                runCatching { walletManager.setActiveMint(mint) }
                                    .onFailure { setDefaultError = it.userFacingWalletMessage }
                                settingDefault = false
                            }
                        },
                        colors = neutralActionButtonColors(),
                    )
                }
                DestructiveTextButton(
                    context = TextButtonContext.Screen,
                    text = "Remove mint",
                    onClick = { confirmingRemove = true },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !removingMint,
                )
                // Errors sit below the buttons, so the button that was just
                // tapped never moves under the finger.
                if (setDefaultError != null) {
                    InlineNotice(text = setDefaultError.orEmpty(), severity = NoticeSeverity.Error)
                }
                if (removalError != null) {
                    InlineNotice(text = removalError.orEmpty(), severity = NoticeSeverity.Error)
                }
                if (infoError != null) {
                    MintRefreshRecovery(
                        checking = connection == MintConnectionState.Checking,
                        onRetry = { refreshNonce += 1 },
                    )
                }
            }
            Spacer(Modifier.height(CashuTheme.spacing.section))
        }
    }

    if (confirmingRemove) {
        ActionConfirmationSheet(
            title = "Remove mint?",
            message = mintRemovalConfirmationMessage(
                mintName = mint?.name ?: "this mint",
                hasUnfinishedTransfer = remember(mint?.url) {
                    mint?.let { walletManager.hasUnfinishedMintTransfer(it.url) } == true
                },
            ),
            actionLabel = "Remove",
            destructive = true,
            onConfirm = {
                confirmingRemove = false
                val target = mint ?: return@ActionConfirmationSheet
                removingMint = true
                removalError = null
                walletManager.launch {
                    try {
                        walletManager.removeMint(target)
                        onClose()
                    } catch (cancellation: CancellationException) {
                        throw cancellation
                    } catch (error: Throwable) {
                        removalError = error.userFacingWalletMessage
                    } finally {
                        removingMint = false
                    }
                }
            },
            onDismiss = { confirmingRemove = false },
        )
    }
}

@Composable
private fun EmptyMintFallback(padding: PaddingValues, onClose: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(padding)
            .padding(CashuTheme.spacing.section),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            text = "Mint not found",
            style = MaterialTheme.typography.titleMedium,
        )
        Spacer(Modifier.height(CashuTheme.spacing.comfortable))
        GhostButton(context = TextButtonContext.Screen, text = "Back to mints", onClick = onClose)
    }
}

/**
 * The fiat worth under the sat balance (iOS `showFiat`): only when the user's
 * fiat-balance preference is on and a usable BTC price is loaded. Sub-cent
 * conversions stay hidden (`AmountFormatter.formatFiat` returns null), and
 * non-sat unit balances never reach here — they render native-only.
 */
internal fun mintSatBalanceFiatSecondary(
    balanceSats: Long,
    showFiat: Boolean,
    btcPrice: Double,
    currencyCode: String,
    formatter: AmountFormatter = AmountFormatter(),
): String? {
    if (!showFiat || btcPrice <= 0) return null
    return formatter.formatFiat(balanceSats, btcPrice, currencyCode)
}

/** Whether the wallet kept something the mint said about itself from an earlier visit. */
internal val MintInfo.hasSavedReport: Boolean
    get() = software != null || nutSupport != NutSupport()
