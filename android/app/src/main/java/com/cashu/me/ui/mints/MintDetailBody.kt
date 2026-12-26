package com.cashu.me.ui.mints

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.outlined.AlternateEmail
import androidx.compose.material.icons.outlined.ArrowOutward
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.MailOutline
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.cashu.me.Core.shortenMintUrl
import com.cashu.me.Models.MintInfo
import com.cashu.me.ui.components.AmountHero
import com.cashu.me.Core.AmountParts
import com.cashu.me.ui.components.AmountText
import com.cashu.me.ui.components.DetailChip
import com.cashu.me.ui.components.DetailChips
import com.cashu.me.ui.components.DetailLine
import com.cashu.me.ui.components.DetailLines
import com.cashu.me.ui.components.DetailQuote
import com.cashu.me.ui.components.DetailWords
import com.cashu.me.ui.components.MintAvatar
import com.cashu.me.ui.components.SectionHeader
import com.cashu.me.ui.components.openInBrowser
import com.cashu.me.ui.components.rememberCopyAction
import com.cashu.me.ui.components.shrinkToFit
import com.cashu.me.ui.theme.AmountScale
import com.cashu.me.ui.theme.CapsuleShape
import com.cashu.me.ui.theme.CashuTheme

/**
 * Everything the mint page says above its buttons: who the mint is and what it
 * holds, then the mint in its own words, whether it answers, how money gets in
 * and out, what it runs, and the ways to reach whoever runs it. iOS:
 * `MintDetailView`.
 *
 * @param report what the mint last said about itself: live, or as the wallet
 *   saved it.
 * @param otherBalances under the balance: its worth in fiat, then any money
 *   held here in another unit.
 * @param awaitsReport nothing is saved and the first answer is on its way. The
 *   line every mint has (its software) then holds its place, unseen, so the
 *   buttons below don't drop when the answer lands. Contacts can't: how many
 *   there are isn't known until then.
 */
@Composable
internal fun MintDetailBody(
    mint: MintInfo,
    report: MintInfo,
    isActive: Boolean,
    balance: String,
    otherBalances: List<String>,
    connection: MintConnectionState,
    awaitsReport: Boolean,
    onOpenTechnicalDetails: () -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        MintDetailHeader(mint = mint, isActive = isActive)
        MintBalance(balance = balance, others = otherBalances)
        Spacer(Modifier.height(CashuTheme.spacing.section))
        MintAbout(mint = mint, report = report, connection = connection, awaitsReport = awaitsReport)
        MintChips(report = report, onOpenTechnicalDetails = onOpenTechnicalDetails)
        Spacer(Modifier.height(CashuTheme.spacing.loose))
        report.motd?.takeIf { it.isNotBlank() }?.let { MintMessage(it) }
        // Provenance: everything but the balance is the mint's own claim, not
        // something the wallet has checked.
        Text(
            text = "Information reported by the mint.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = CashuTheme.spacing.comfortable)
                .padding(top = CashuTheme.spacing.micro, bottom = CashuTheme.spacing.loose),
        )
    }
}

/** The mint's icon, name and address. */
@Composable
private fun MintDetailHeader(mint: MintInfo, isActive: Boolean) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = CashuTheme.spacing.comfortable)
            .padding(top = CashuTheme.spacing.comfortable, bottom = CashuTheme.spacing.section),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(CashuTheme.spacing.default),
    ) {
        Box {
            MintAvatar(mint = mint, size = 72.dp, bankGlyphFallback = true)
            if (isActive) {
                // The Mints list's green default dot, at the iOS hero's 18pt with
                // a 3pt ring of the canvas (iOS `MintDetailView.defaultDot`).
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .offset(x = 3.dp, y = 3.dp)
                        .size(18.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.surface)
                        .semantics { contentDescription = "Default mint" },
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        modifier = Modifier
                            .size(12.dp)
                            .clip(CircleShape)
                            .background(CashuTheme.colors.received),
                    )
                }
            }
        }
        Text(
            text = mint.name,
            style = MaterialTheme.typography.headlineSmall,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        CopyUrlChip(url = mint.url)
        if (isActive) {
            Text(
                text = "Default mint",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier
                    .clip(CapsuleShape)
                    .background(MaterialTheme.colorScheme.surfaceContainerHighest)
                    .padding(
                        horizontal = CashuTheme.spacing.default,
                        vertical = CashuTheme.spacing.tight,
                    ),
            )
        }
    }
}

/**
 * The mint's address, shortened, which copies in full. Its Copy glyph stays:
 * the shared toast says it was copied.
 */
@Composable
private fun CopyUrlChip(url: String) {
    val copyAction = rememberCopyAction()
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(CashuTheme.spacing.tight),
        modifier = Modifier
            // A full 48dp tap height; the chip's own look stays compact.
            .heightIn(min = 48.dp)
            .clip(CircleShape)
            .clickable { copyAction.copy(url, "Copied mint URL", label = "Mint URL") }
            .padding(
                horizontal = CashuTheme.spacing.snug,
                vertical = CashuTheme.spacing.tight,
            ),
    ) {
        Text(
            text = shortenMintUrl(url),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.MiddleEllipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
        Icon(
            imageVector = Icons.Outlined.ContentCopy,
            contentDescription = "Copy URL",
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(COPY_GLYPH_SIZE),
        )
    }
}

/** The mint's balance as the page's one figure, and the lines under it. */
@Composable
private fun MintBalance(balance: String, others: List<String>) {
    Column(
        modifier = Modifier.padding(horizontal = CashuTheme.spacing.comfortable),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(CashuTheme.spacing.micro),
    ) {
        AmountHero(
            parts = AmountParts.parse(balance),
            scale = AmountScale.Compact,
            rollDigits = true,
            accessibilityPrefix = "Balance",
        )
        val style = CashuTheme.type.amountSecondary
        others.forEach { other ->
            AmountText(
                text = other,
                style = style.copy(textAlign = TextAlign.Center),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                animated = false,
                maxLines = 1,
                // A balance is never cut short, however long its currency.
                autoSize = style.shrinkToFit(),
            )
        }
    }
}

@Composable
private fun MintAbout(
    mint: MintInfo,
    report: MintInfo,
    connection: MintConnectionState,
    awaitsReport: Boolean,
) {
    val description = mintDescription(report)
    val software = report.software
    DetailLines {
        if (description != null) DetailQuote(description.short, more = description.more)
        // A direction the mint reported as absent is left out; only a mint
        // that was never asked is taken to do Lightning.
        DetailLine(
            text = DetailWords.mint(
                connection.words,
                receives = report.supportedMintMethods ?: mint.effectiveMintMethods,
                pays = report.supportedMeltMethods ?: mint.effectiveMeltMethods,
            ),
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            isPending = connection.isPending,
        )
        if (software != null) {
            DetailLine("Runs ${software.name} ${software.version}.")
        } else if (awaitsReport) {
            DetailLine(" ", modifier = Modifier.alpha(0f).clearAndSetSemantics {})
        }
    }
}

/** A mint's short description, and the long one to read on when it has both. */
internal data class MintDescription(val short: String, val more: String? = null)

internal fun mintDescription(report: MintInfo): MintDescription? {
    val texts = listOfNotNull(report.description, report.descriptionLong)
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .distinct()
    return texts.firstOrNull()?.let { MintDescription(short = it, more = texts.getOrNull(1)) }
}

/**
 * The ways to reach whoever runs the mint, its terms, and the page of what only
 * support or a developer needs.
 */
@Composable
private fun MintChips(report: MintInfo, onOpenTechnicalDetails: () -> Unit) {
    val context = LocalContext.current
    val copyAction = rememberCopyAction()
    DetailChips(
        modifier = Modifier.padding(horizontal = CashuTheme.spacing.comfortable),
        topGap = CashuTheme.spacing.comfortable,
    ) {
        // Opens what the phone can open (mail, a site, a profile). Anything
        // else, such as a Nostr key, is copied; a link of any other scheme is
        // never followed.
        report.contacts.filter { it.info.isNotBlank() }.forEach { contact ->
            val link = mintContactLink(contact.method, contact.info)
            DetailChip(
                title = contact.info,
                onClick = {
                    if (link != null) {
                        context.openInBrowser(link)
                    } else {
                        copyAction.copy(contact.info, "Copied contact", label = "Mint contact")
                    }
                },
                trailingIcon = if (link != null) mintContactIcon(contact.method) else Icons.Outlined.ContentCopy,
                label = contact.method.replaceFirstChar { it.uppercase() },
                onClickLabel = if (link != null) "Open" else "Copy",
            )
        }
        safeExternalHttpUrl(report.tosUrl)?.let { url ->
            DetailChip(
                title = "Terms of Service",
                onClick = { context.openInBrowser(url) },
                trailingIcon = Icons.Outlined.ArrowOutward,
                onClickLabel = "Open in your browser",
            )
        }
        DetailChip(
            title = "Technical details",
            onClick = onOpenTechnicalDetails,
            trailingIcon = Icons.AutoMirrored.Outlined.KeyboardArrowRight,
            onClickLabel = "Show the mint's address, software and supported features",
        )
    }
}

private fun mintContactIcon(method: String): ImageVector = when (method.trim().lowercase()) {
    "email" -> Icons.Outlined.MailOutline
    "twitter", "x" -> Icons.Outlined.AlternateEmail
    "nostr" -> Icons.Outlined.Key
    "website", "url", "web" -> Icons.Outlined.Public
    "telegram" -> Icons.AutoMirrored.Outlined.Send
    else -> Icons.Outlined.Person
}

/** The mint's notice to its users: prose, so it reads as a paragraph. */
@Composable
private fun MintMessage(message: String) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = CashuTheme.spacing.comfortable)
            .padding(bottom = CashuTheme.spacing.section),
    ) {
        SectionHeader(
            text = "Message from the mint",
            contentPadding = PaddingValues(bottom = CashuTheme.spacing.snug),
        )
        Text(
            text = message,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** The address's Copy glyph, a little smaller than a row's 20dp. */
private val COPY_GLYPH_SIZE = 18.dp
