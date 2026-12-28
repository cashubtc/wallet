package com.cashu.me.ui.shell

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountBalance
import androidx.compose.material.icons.filled.AccountBalanceWallet
import androidx.compose.material.icons.filled.History
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.cashu.me.App.AppContainer
import com.cashu.me.Models.MintQuoteInfo
import com.cashu.me.ui.components.inertWhileLeaving
import com.cashu.me.ui.home.HomeArrivalCoordinator
import com.cashu.me.ui.navigation.CashuNavHost
import com.cashu.me.ui.navigation.LocalTabBarPadding
import com.cashu.me.ui.navigation.Routes
import com.cashu.me.ui.navigation.TopTab
import com.cashu.me.ui.navigation.navigateToTab
import com.cashu.me.ui.testing.UiTestTags
import com.cashu.me.ui.theme.CashuTheme
import com.cashu.me.ui.theme.quietSpec
@Composable
fun WalletScaffold(
    container: AppContainer,
    onScan: () -> Unit,
    onReceiveEcash: () -> Unit,
    onAddMint: () -> Unit,
    onTransfer: (fromMintUrl: String?) -> Unit,
    onSend: () -> Unit,
    pendingMintScan: String?,
    onPendingMintScanConsumed: () -> Unit,
    onClaimReceiveToken: (String) -> Unit,
    homeArrival: HomeArrivalCoordinator,
    resolvedQuotes: MutableMap<String, MintQuoteInfo?>,
    navController: NavHostController = rememberNavController(),
    modifier: Modifier = Modifier,
) {
    val backStack by navController.currentBackStackEntryAsState()
    val currentRoute = backStack?.destination?.route
    val selectedTab = Routes.TopTabs.firstOrNull { it.route == currentRoute }
    // The bar stays in place on pushed pages, as the iPhone's tab bar does,
    // still showing the tab the page was opened from.
    var lastTab by remember { mutableStateOf(TopTab.Home) }
    if (selectedTab != null) lastTab = selectedTab
    Scaffold(
        modifier = modifier,
        bottomBar = {
            // Only Restore hides it, as on iOS: its Back walks its own steps,
            // and a tab would leave a restore half done.
            AnimatedVisibility(
                visible = currentRoute != Routes.SETTINGS_RESTORE,
                // A fade, not a slide: the bar never moves.
                enter = fadeIn(quietSpec()),
                exit = fadeOut(quietSpec()),
            ) {
                // Fading out for Restore, the bar takes no taps: one meant for
                // the bottom of the page arriving would land on a tab.
                Box(modifier = inertWhileLeaving(), propagateMinConstraints = true) {
                    CashuNavigationBar(
                        selected = selectedTab ?: lastTab,
                        onSelect = { tab ->
                            when {
                                tab == selectedTab -> Unit
                                // On a page opened from this tab, the tab goes
                                // back to its main screen, as on iOS.
                                selectedTab == null && tab == lastTab &&
                                    navController.popBackStack(tab.route, inclusive = false) -> Unit
                                else -> navController.navigateToTab(tab)
                            }
                        },
                    )
                }
            }
        },
    ) { padding ->
        CompositionLocalProvider(LocalTabBarPadding provides padding) {
            CashuNavHost(
                navController = navController,
                container = container,
                contentPadding = padding,
                onScan = onScan,
                onReceiveEcash = onReceiveEcash,
                onAddMint = onAddMint,
                onTransfer = onTransfer,
                onSend = onSend,
                pendingMintScan = pendingMintScan,
                onPendingMintScanConsumed = onPendingMintScanConsumed,
                onClaimReceiveToken = onClaimReceiveToken,
                homeArrival = homeArrival,
                resolvedQuotes = resolvedQuotes,
            )
        }
    }
}

/**
 * Wallet, History, Mints in a capsule floating over the bottom of the screen,
 * as the iPhone's tab bar is (iOS 26 `TabView`): 275 by 62, 21 above the
 * screen's bottom edge, each tab an icon over its name, the chosen tab on a
 * grey pill that slides to the next one. Drawn flat, a filled capsule with a
 * faint edge and a soft shadow, never glass (felt's Android bar is the same).
 * The bar keeps its width and height at default text size and grows with a
 * larger one, so the names are never cut.
 */
@Composable
internal fun CashuNavigationBar(
    selected: TopTab,
    onSelect: (TopTab) -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    val colors = CashuTheme.colors
    val tabs = Routes.TopTabs
    val pillIndex = animateFloatAsState(
        targetValue = tabs.indexOf(selected).toFloat(),
        animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
        label = "tabBarPill",
    )
    // The iPhone's 21 above the bottom edge, or above the system's own
    // navigation where that is taller (three-button navigation).
    val navInset = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val grow = LocalDensity.current.fontScale.coerceIn(1f, TabBarMaxGrowth)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .testTag(UiTestTags.TabBar)
            .padding(start = 16.dp, end = 16.dp, bottom = maxOf(TabBarBottomGap, navInset)),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            modifier = Modifier
                .width(TabBarWidth * grow)
                .shadow(16.dp, CircleShape, ambientColor = TabBarShadow, spotColor = TabBarShadow)
                .background(colors.tabBarFill, CircleShape)
                .border(0.5.dp, colors.tabBarEdge, CircleShape)
                .drawBehind {
                    val inset = TabBarInset.toPx()
                    val cell = (size.width - inset * 2) / tabs.size
                    val pill = Size(cell, size.height - inset * 2)
                    val visualIndex = if (layoutDirection == LayoutDirection.Rtl) {
                        tabs.lastIndex - pillIndex.value
                    } else {
                        pillIndex.value
                    }
                    drawRoundRect(
                        color = colors.tabBarSelection,
                        topLeft = Offset(inset + cell * visualIndex, inset),
                        size = pill,
                        cornerRadius = CornerRadius(pill.height / 2),
                    )
                }
                .padding(TabBarInset)
                .selectableGroup(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            tabs.forEach { tab ->
                val isSelected = tab == selected
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = TabBarHeight - TabBarInset * 2)
                        .clip(CircleShape)
                        .selectable(
                            selected = isSelected,
                            role = Role.Tab,
                            onClick = {
                                if (!isSelected) haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onSelect(tab)
                            },
                        )
                        .padding(vertical = 4.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically),
                ) {
                    // Always filled, as on the iPhone: the pill says which tab is
                    // chosen, and the icon and name keep the ink.
                    Icon(
                        imageVector = tab.iconFilled,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.size(CashuTheme.iconSizes.navigation),
                    )
                    Text(
                        text = tab.label,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

private val TabBarWidth = 275.dp
private val TabBarHeight = 62.dp
private val TabBarInset = 4.dp
private val TabBarBottomGap = 21.dp
private const val TabBarMaxGrowth = 1.4f
private val TabBarShadow = Color.Black.copy(alpha = 0.08f)

private val TopTab.iconFilled: ImageVector
    get() = when (this) {
        TopTab.Home -> Icons.Filled.AccountBalanceWallet
        TopTab.History -> Icons.Filled.History
        TopTab.Mints -> Icons.Filled.AccountBalance
    }

@Suppress("unused")
internal val DefaultStartTabRoute = Routes.HOME
