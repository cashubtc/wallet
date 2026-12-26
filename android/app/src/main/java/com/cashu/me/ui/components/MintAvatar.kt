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
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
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
import com.cashu.me.ui.theme.atSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

private const val MintAvatarFadeMs = 250

/** The avatar a list row leads with (Material's 40 dp leading slot). */
val RowAvatarSize = 40.dp

/** The avatar that sits inside a line of text: the mint chip, a recipient. */
val InlineAvatarSize = 22.dp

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
    size: Dp = RowAvatarSize,
    bankGlyphFallback: Boolean = false,
    // Chip and row sizes are circular; the mint page's hero squares off with
    // the iOS hero's 16pt corner. A review's avatars are circles at any size.
    shape: Shape = if (size <= 48.dp) CircleShape else HeroAvatarShape,
) {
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
                val decoded = result.drawable.toBitmap()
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
                Image(
                    bitmap = current.asImageBitmap(),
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

private const val MonogramScale = 0.42f

/**
 * The first character a reader sees in [name], upper-cased, or null for a
 * blank name. A mint name can open with an emoji (some built from several
 * code points joined together) or a letter with a combining accent, so this
 * takes the whole first character rather than the first UTF-16 unit, which
 * would be half an emoji. Written out rather than left to BreakIterator,
 * whose grouping of emoji differs between Java versions.
 */
internal fun mintMonogram(name: String): String? {
    val trimmed = name.trim()
    if (trimmed.isEmpty()) return null
    var end = Character.charCount(trimmed.codePointAt(0))
    val first = trimmed.codePointAt(0)
    // Two regional indicators make one flag.
    if (first in 0x1F1E6..0x1F1FF && end < trimmed.length) {
        val next = trimmed.codePointAt(end)
        if (next in 0x1F1E6..0x1F1FF) return trimmed.substring(0, end + Character.charCount(next))
    }
    while (end < trimmed.length) {
        val next = trimmed.codePointAt(end)
        val extends = when {
            next == 0x200D -> {
                // A joiner carries the next code point into the same character.
                val joined = end + Character.charCount(next)
                end = if (joined < trimmed.length) joined + Character.charCount(trimmed.codePointAt(joined)) else joined
                continue
            }
            next in 0xFE00..0xFE0F -> true // variation selectors
            next in 0x1F3FB..0x1F3FF -> true // skin tones
            next in 0xE0020..0xE007F -> true // tag characters
            else -> when (Character.getType(next).toByte()) {
                Character.NON_SPACING_MARK, Character.ENCLOSING_MARK, Character.COMBINING_SPACING_MARK -> true
                else -> false
            }
        }
        if (!extends) break
        end += Character.charCount(next)
    }
    return trimmed.substring(0, end).uppercase()
}

@Composable
private fun GeneratedFallback(mint: MintInfo, size: Dp, bankGlyph: Boolean) {
    MonogramFill(
        initial = mintMonogram(mint.name).takeUnless { bankGlyph },
        size = size,
        fallbackIcon = Icons.Outlined.AccountBalance,
    )
}

/**
 * A person or phone drawn the way a mint without a logo is: the name's first
 * whole character on the grey disc, sized from the avatar ([mintMonogram]),
 * in secondary ink. Colour stays reserved for payment state, so it carries
 * none. A blank name shows the person glyph.
 */
@Composable
fun NameMonogram(
    name: String,
    modifier: Modifier = Modifier,
    size: Dp = RowAvatarSize,
) {
    Box(
        modifier = modifier
            .size(size)
            .clip(CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        MonogramFill(initial = mintMonogram(name), size = size, fallbackIcon = Icons.Outlined.Person)
    }
}

@Composable
private fun MonogramFill(initial: String?, size: Dp, fallbackIcon: ImageVector) {
    val ink = MaterialTheme.colorScheme.onSurfaceVariant
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surfaceContainerHighest),
        contentAlignment = Alignment.Center,
    ) {
        if (initial.isNullOrBlank()) {
            Icon(
                imageVector = fallbackIcon,
                contentDescription = null,
                tint = ink,
                modifier = Modifier.size(size * 0.45f),
            )
        } else {
            // The letter belongs to the circle, like the logo it stands in for:
            // sized from the avatar (iOS `size * 0.42`) rather than the text
            // setting, which pushed it out of the 22dp circle at large text.
            val letterSize = with(LocalDensity.current) { (size * MonogramScale).toSp() }
            Text(
                text = initial,
                color = ink,
                style = MaterialTheme.typography.titleMedium.atSize(letterSize, leading = 1.2f)
                    .copy(fontWeight = FontWeight.SemiBold),
                maxLines = 1,
            )
        }
    }
}
