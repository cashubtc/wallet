package com.cashu.me.mints

import com.cashu.me.model.MintInfo
import java.net.URL

internal fun normalizeUserMintUrl(
    rawUrl: String,
    allowCleartextLocalTestMints: Boolean = false,
): String? {
    val value = rawUrl.trim().trim('"', '\'')
    if (value.isBlank()) return null
    val url = com.cashu.me.model.MintUrlIdentity.withDefaultScheme(value)
    if (url.any { it.isWhitespace() }) return null
    if (com.cashu.me.model.MintUrlIdentity.validationError(url, allowCleartextLocalTestMints) != null) return null
    return url
}

internal fun mintUrlCandidates(
    rawInput: String,
    allowCleartextLocalTestMints: Boolean = false,
): List<String> =
    rawInput
        .split(Regex("""[\s,;]+"""))
        .mapNotNull { normalizeUserMintUrl(it, allowCleartextLocalTestMints) }
        .distinct()

internal fun shortenMintUrl(url: String): String =
    com.cashu.me.model.MintUrlIdentity.display(url)

internal fun mintDisplayName(url: String, mints: List<MintInfo>): String =
    heldMintName(url, mints) ?: shortenMintUrl(url.trim())

/** The name the wallet holds [url] under, or null when it holds no such mint. */
internal fun heldMintName(url: String, mints: List<MintInfo>): String? =
    mints.firstOrNull {
        normalizedMintUrlForSelection(it.url) == normalizedMintUrlForSelection(url)
    }?.name?.trim()?.takeIf { it.isNotEmpty() }
