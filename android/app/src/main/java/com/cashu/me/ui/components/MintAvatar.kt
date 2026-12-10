package com.cashu.me.ui.components

import android.graphics.Bitmap
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AccountBalance
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import coil.imageLoader
import coil.request.ImageRequest
import coil.request.SuccessResult
import com.cashu.me.Core.MintLogoBitmapCache
import com.cashu.me.Models.MintInfo

private const val MintAvatarFadeMs = 250

/**
 * Round avatar for a mint. Loads [MintInfo.iconUrl] through Coil into
 * [MintLogoBitmapCache], keeps the last decoded bitmap across recompositions, and
 * crossfades when the visible image appears or changes. Falls back to the
 * iOS `MintAvatarView` placeholder: a grey circle holding the name's first
 * letter in secondary ink, or the bank glyph where iOS asks for one (the Mints
 * list, mint detail and mint pickers) or the name is empty. Colour stays
 * reserved for payment state, so the fallback carries none.
 *
 * The active-mint dot overlay is added by the caller via [Box] sibling, since the
 * dot color depends on theme tokens and the avatar should remain composition-shape-stable.
 */
@Composable
fun MintAvatar(
    mint: MintInfo,
    modifier: Modifier = Modifier,
    size: Dp = 40.dp,
    bankGlyphFallback: Boolean = false,
) {
    // Chip/row sizes stay circular; hero sizes (mint detail) square off with the
    // iOS hero's 16pt corner.
    val shape = if (size <= 48.dp) CircleShape else HeroAvatarShape
    val context = LocalContext.current
    val iconUrl = mint.iconUrl?.takeIf { it.isNotBlank() }

    Box(
        modifier = modifier
            .size(size)
            .clip(shape),
        contentAlignment = Alignment.Center,
    ) {
        if (iconUrl == null) {
            GeneratedFallback(mint = mint, size = size, bankGlyph = bankGlyphFallback)
            return@Box
        }

        val sizePx = with(LocalDensity.current) { size.roundToPx().coerceAtLeast(1) }
        val decodeSizePx = MintLogoBitmapCache.decodeSizePx(sizePx)
        // Sync process-wide hit — first frame after tab remount shows the logo,
        // matching iOS `CachedAsyncImage`'s memory seed.
        var bitmap by remember(iconUrl) {
            mutableStateOf(MintLogoBitmapCache.get(iconUrl))
        }

        LaunchedEffect(iconUrl, sizePx) {
            val sufficient = MintLogoBitmapCache.getIfSufficient(iconUrl, sizePx)
            if (sufficient != null) {
                if (bitmap !== sufficient) {
                    bitmap = sufficient
                }
                return@LaunchedEffect
            }
            val result = context.imageLoader.execute(
                ImageRequest.Builder(context)
                    .data(iconUrl)
                    .size(decodeSizePx)
                    .memoryCacheKey("$iconUrl@$decodeSizePx")
                    .diskCacheKey(iconUrl)
                    .build(),
            )
            if (result is SuccessResult) {
                val decoded = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                    result.drawable.toBitmap()
                }
                MintLogoBitmapCache.put(iconUrl, decoded, decodedMaxPx = decodeSizePx)
                bitmap = decoded
            }
        }

        Crossfade(
            targetState = bitmap,
            animationSpec = tween(MintAvatarFadeMs),
            label = "mintAvatar",
        ) { current: Bitmap? ->
            if (current != null) {
                val imageBitmap = remember(current) { current.asImageBitmap() }
                Image(
                    bitmap = imageBitmap,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                GeneratedFallback(mint = mint, size = size, bankGlyph = bankGlyphFallback)
            }
        }
    }
}

private val HeroAvatarShape = RoundedCornerShape(16.dp)

@Composable
private fun GeneratedFallback(mint: MintInfo, size: Dp, bankGlyph: Boolean) {
    val initial = mint.name.trim().firstOrNull()?.uppercase()
    val ink = MaterialTheme.colorScheme.onSurfaceVariant
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surfaceContainerHighest),
        contentAlignment = Alignment.Center,
    ) {
        if (bankGlyph || initial.isNullOrBlank()) {
            Icon(
                imageVector = Icons.Outlined.AccountBalance,
                contentDescription = null,
                tint = ink,
                modifier = Modifier.size(size * 0.45f),
            )
        } else {
            Text(
                text = initial,
                color = ink,
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
            )
        }
    }
}
