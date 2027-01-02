package com.cashu.me.ui.components

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.IosShare
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheetDefaults
import androidx.compose.material3.ModalBottomSheetProperties
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SheetValue
import androidx.compose.material3.IconButton
import androidx.compose.material3.SheetState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import com.cashu.me.ui.theme.CashuTheme

/** Shared native presentation; bodies retain their QR sizing and pinned actions. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ActivityDetailSheet(
    title: String,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    fitsContent: Boolean = false,
    onShare: (() -> Unit)? = null,
    sheetState: SheetState = rememberBottomSheetState(
        initialValue = SheetValue.Hidden,
        enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
    ),
    onBackdropVisibilityChanged: (Boolean) -> Unit = {},
    sheetGesturesEnabled: Boolean = true,
    properties: ModalBottomSheetProperties = ModalBottomSheetDefaults.properties,
    content: @Composable ColumnScope.() -> Unit,
) {
    CashuModalBottomSheet(
        onDismissRequest = onDismissRequest,
        sheetState = sheetState,
        containerColor = if (fitsContent) CashuTheme.colors.compactSheetContainer
            else MaterialTheme.colorScheme.background,
        onBackdropVisibilityChanged = onBackdropVisibilityChanged,
        sheetGesturesEnabled = sheetGesturesEnabled,
        properties = properties,
    ) {
        CompactSheetContent {
            Column(modifier = modifier.fillMaxWidth()) {
                SheetHeader(title = title, actions = {
                    if (onShare != null) {
                        IconButton(onClick = onShare) {
                            ToolbarIcon(imageVector = Icons.Outlined.IosShare, contentDescription = "Share")
                        }
                    }
                })
                content()
            }
        }
    }
}

/**
 * True inside an activity detail pushed as a page from Home or History. A
 * Cashu Request reads it to keep its code at full size and let the rows
 * scroll; one just made in Receive fits the code to its window.
 */
internal val LocalActivityDetailPage = compositionLocalOf { false }

/**
 * Opens a long description's full text. A receipt page sets it so "Read more"
 * pushes a page over the receipt instead of raising a sheet on it; elsewhere it
 * is null and the row keeps its sheet.
 */
internal val LocalDescriptionReader = compositionLocalOf<((label: String, description: String) -> Unit)?> { null }

/**
 * The top bar every activity detail page wears: the title it had as a sheet,
 * centred, Back on the leading edge as the app's other pages draw it, and at
 * most one trailing action (Share, or the menu of a live request). A request
 * just made in Receive [closes] instead: it ends that flow rather than sitting
 * over a list.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ActivityDetailTopBar(
    title: String,
    onBack: () -> Unit,
    backEnabled: Boolean = true,
    closes: Boolean = false,
    actions: @Composable RowScope.() -> Unit = {},
) {
    CenterAlignedTopAppBar(
        title = {
            Text(
                text = title,
                style = CashuTheme.type.sheetTitle,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        },
        navigationIcon = {
            IconButton(onClick = onBack, enabled = backEnabled) {
                if (closes) {
                    ToolbarIcon(Icons.Outlined.Close, contentDescription = "Close")
                } else {
                    ToolbarIcon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back")
                }
            }
        },
        actions = actions,
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = MaterialTheme.colorScheme.background,
        ),
    )
}

/**
 * A transaction's or request's details pushed as a page, on the app's canvas
 * rather than the compact sheet's grey. [bottomBar] holds the page's buttons,
 * pinned above the navigation bar while the content scrolls above them.
 */
@Composable
fun ActivityDetailPage(
    title: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    backEnabled: Boolean = true,
    onShare: (() -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {
        if (onShare != null) {
            IconButton(onClick = onShare) {
                ToolbarIcon(imageVector = Icons.Outlined.IosShare, contentDescription = "Share")
            }
        }
    },
    bottomBar: (@Composable () -> Unit)? = null,
    content: @Composable (PaddingValues) -> Unit,
) {
    Scaffold(
        modifier = modifier,
        containerColor = MaterialTheme.colorScheme.background,
        topBar = { ActivityDetailTopBar(title = title, onBack = onBack, backEnabled = backEnabled, actions = actions) },
        bottomBar = {
            if (bottomBar != null) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(horizontal = CashuTheme.spacing.comfortable)
                        .padding(top = CashuTheme.spacing.snug, bottom = CashuTheme.spacing.comfortable),
                ) { bottomBar() }
            }
        },
    ) { padding ->
        CompositionLocalProvider(LocalActivityDetailPage provides true) {
            content(padding)
        }
    }
}
