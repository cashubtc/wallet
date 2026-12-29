package com.cashu.me.ui.components

import android.content.Context
import android.content.Intent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.IosShare
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.cashu.me.Views.Components.QRCodeView
import com.cashu.me.ui.theme.CashuTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

/**
 * White-cushioned wrapper around the legacy QRCodeView (which is off-limits per memory).
 * Long-press exposes a Copy / Share dropdown — the Share-At-Top toolbar still owns the
 * primary share affordance per UX_SPEC §0. The 20dp corner matches the iOS QR card
 * (Material's 'large' token is 16dp); 16dp padding cushions the QR off the white surface.
 */
private val QrCardShape = RoundedCornerShape(20.dp)

@OptIn(ExperimentalFoundationApi::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun QrCard(
    content: String,
    modifier: Modifier = Modifier,
    size: Dp = 280.dp,
    showQrControls: Boolean = false,
    staticOnly: Boolean = false,
    loading: Boolean = false,
    shareSubject: String = "Cashu",
    confirmationMessage: String = "Copied",
    /** Called when the long-press menu copies or shares [content]. */
    onContentUsed: () -> Unit = {},
    // Content that can spend or sign (a Wallet Connect code) is copied like a
    // private key: marked sensitive and cleared after two minutes.
    sensitive: Boolean = false,
) {
    val context = LocalContext.current
    val copyAction = rememberCopyAction()
    val haptics = LocalHapticFeedback.current
    var menuOpen by remember { mutableStateOf(false) }
    val qrAlpha by animateFloatAsState(
        targetValue = if (loading) 0.25f else 1f,
        label = "qr-loading-alpha",
    )
    LaunchedEffect(loading) {
        if (loading) menuOpen = false
    }
    // On a light page the white card is the page's own colour and its edge
    // disappears, so it takes a hairline there. A sheet's grey or the dark
    // canvas already sets the card off, and there it stays bare.
    val outlined = !LocalOnSheetGround.current && MaterialTheme.colorScheme.background.luminance() > 0.5f
    val outlineColor = MaterialTheme.colorScheme.outlineVariant

    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        Box(
            modifier = Modifier
                .clip(QrCardShape)
                .background(Color.White)
                .then(if (outlined) Modifier.border(Dp.Hairline, outlineColor, QrCardShape) else Modifier)
                .semantics {
                    contentDescription = if (loading) {
                        "Updating QR code"
                    } else {
                        "QR code. Long press for copy and share options."
                    }
                }
                .combinedClickable(
                    enabled = !loading,
                    onClick = {},
                    onLongClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        menuOpen = true
                    },
                    onClickLabel = null,
                    onLongClickLabel = "Show options",
                )
                .padding(CashuTheme.spacing.comfortable)
                .size(size),
            contentAlignment = Alignment.Center,
        ) {
            QRCodeView(
                content = content,
                modifier = Modifier.fillMaxWidth().alpha(qrAlpha),
                showControls = showQrControls,
                staticOnly = staticOnly,
            )
            if (loading) {
                LoadingIndicator(
                    modifier = Modifier.size(48.dp),
                    color = Color.Black,
                )
            }
        }
        DropdownMenu(
            expanded = menuOpen && !loading,
            onDismissRequest = { menuOpen = false },
            shape = MaterialTheme.shapes.large,
        ) {
            DropdownMenuItem(
                text = { Text("Copy") },
                leadingIcon = { Icon(Icons.Outlined.ContentCopy, contentDescription = null) },
                onClick = {
                    menuOpen = false
                    copyAction.copy(content, confirmationMessage, label = shareSubject, sensitive = sensitive)
                    onContentUsed()
                },
            )
            DropdownMenuItem(
                text = { Text("Share") },
                leadingIcon = { Icon(Icons.Outlined.IosShare, contentDescription = null) },
                onClick = {
                    menuOpen = false
                    context.shareText(content, shareSubject)
                    onContentUsed()
                },
            )
        }
    }
}

internal fun Context.shareText(text: String, subject: String) {
    val send = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_SUBJECT, subject)
        putExtra(Intent.EXTRA_TEXT, text)
    }
    val chooser = Intent.createChooser(send, null).apply {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    startActivity(chooser)
}
