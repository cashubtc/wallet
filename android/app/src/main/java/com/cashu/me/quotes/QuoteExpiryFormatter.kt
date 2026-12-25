package com.cashu.me.quotes

internal fun quoteExpiryText(expiryEpochSeconds: Long?, nowEpochSeconds: Long): String? {
    val expiry = mintQuoteDisplayExpiry(expiryEpochSeconds) ?: return null
    val remaining = expiry - nowEpochSeconds
    if (remaining <= 0) return "Expired"

    val hours = remaining / 3_600
    val minutes = (remaining % 3_600) / 60
    val seconds = remaining % 60
    return when {
        hours > 0 -> "${hours}h ${minutes}m"
        // Two-digit seconds, so the line keeps its length as it counts down.
        minutes > 0 -> "${minutes}m ${seconds.toString().padStart(2, '0')}s"
        else -> "${seconds}s"
    }
}
