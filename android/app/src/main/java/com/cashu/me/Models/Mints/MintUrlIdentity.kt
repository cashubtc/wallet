package com.cashu.me.Models

import java.net.URI
import java.net.URL
import java.util.Locale

object MintUrlIdentity {
    fun normalized(url: String): String = url.trim().trimEnd('/')

    fun comparisonKey(url: String?): String? {
        val value = url?.let(::normalized)?.takeIf { it.isNotBlank() } ?: return null
        val parsed = runCatching { URI(value) }.getOrNull() ?: return value
        val scheme = parsed.scheme ?: return value
        val host = parsed.host ?: return value
        val authority = buildString {
            parsed.rawUserInfo?.let { append(it); append('@') }
            append(host.lowercase(Locale.ROOT))
            if (parsed.port != -1) { append(':'); append(parsed.port) }
        }
        return buildString {
            append(scheme.lowercase(Locale.ROOT)); append("://"); append(authority)
            append(parsed.rawPath.orEmpty())
            parsed.rawQuery?.let { append('?'); append(it) }
            parsed.rawFragment?.let { append('#'); append(it) }
        }
    }

    fun withDefaultScheme(url: String): String {
        val value = url.trim()
        // Only a bare host gets https. A URL that names another scheme keeps it,
        // so validation rejects it rather than reading the scheme as a host
        // ("ftp://nope" must not become https://ftp//nope).
        return normalized(if (explicitScheme.containsMatchIn(value)) value else "https://$value")
    }

    private val explicitScheme = Regex("^[a-z][a-z0-9+.-]*://", RegexOption.IGNORE_CASE)

    /**
     * True when a parsed host is really a mistyped scheme. "https:/mint.example"
     * or "https//mint.example" has no "://", so it gets https:// put in front
     * and its host reads as "https". No mint lives at such a host.
     */
    fun isMistypedSchemeHost(host: String?): Boolean =
        host?.lowercase(Locale.ROOT).let { it == "http" || it == "https" }

    fun display(url: String): String = normalized(url).replaceFirst(Regex("^https?://", RegexOption.IGNORE_CASE), "")

    fun validationError(url: String, allowCleartextLocalTestMints: Boolean = false): String? {
        val parsed = runCatching { URL(url) }.getOrNull() ?: return "Invalid URL format."
        if (parsed.host.isNullOrBlank() || isMistypedSchemeHost(parsed.host)) return "Invalid URL format."
        val localHost = parsed.host in setOf("localhost", "127.0.0.1", "10.0.2.2", "::1", "[::1]")
        if (parsed.protocol != "https" && !(allowCleartextLocalTestMints && parsed.protocol == "http" && localHost)) {
            return "Mint URL must use HTTPS for security."
        }
        return null
    }
}
