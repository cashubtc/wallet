package com.cashu.me.Core

import com.cashu.me.Models.TokenInfo
import org.cashudevkit.SpendingConditions
import org.cashudevkit.CurrencyUnit as CdkCurrencyUnit
import org.cashudevkit.Token as CdkToken

object TokenParser {
    private val tokenPrefixes = listOf("cashuA", "cashuB", "cashuC")

    fun extractToken(raw: String): String? {
        val withoutScheme = stripCashuScheme(raw.trim())
        return withoutScheme.takeIf { tokenPrefixes.any { prefix -> it.startsWith(prefix, ignoreCase = true) } }
    }

    fun normalizedToken(raw: String): String? = extractToken(raw)

    fun isCashuToken(raw: String): Boolean = extractToken(raw) != null

    fun malformedTokenMessage(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        val withoutScheme = stripCashuScheme(trimmed)
        return if (tokenPrefixes.any { prefix -> withoutScheme.startsWith(prefix, ignoreCase = true) }) {
            null
        } else {
            "Token must start with cashuA, cashuB, or cashuC."
        }
    }

    fun tokenInfo(from: String): TokenInfo? {
        val token = extractToken(from) ?: return null
        val decoded = runCatching { CdkToken.decode(token) }.getOrNull() ?: return null
        val proofs = runCatching { decoded.proofsSimple() }.getOrDefault(emptyList())
        return TokenInfo(
            amount = runCatching { decoded.value().value.toLong() }.getOrDefault(0),
            mint = runCatching { decoded.mintUrl().url }.getOrDefault("Unknown mint"),
            unit = decoded.unit()?.toDomainUnit() ?: "sat",
            memo = decoded.memo(),
            proofCount = proofs.size,
        )
    }

    fun p2pkPubkeys(from: String): List<String> {
        val token = extractToken(from) ?: return emptyList()
        val decoded = runCatching { CdkToken.decode(token) }.getOrNull() ?: return emptyList()
        return runCatching { decoded.p2pkPubkeys() }.getOrDefault(emptyList())
    }

    /**
     * The token's distinct NUT-10 spending conditions (P2PK, HTLC). Proofs
     * without any are left out, so plain ecash reads as an empty list.
     */
    fun spendingConditions(from: String): List<SpendingConditions> {
        val token = extractToken(from) ?: return emptyList()
        val decoded = runCatching { CdkToken.decode(token) }.getOrNull() ?: return emptyList()
        return runCatching { decoded.spendingConditions() }.getOrDefault(emptyList())
    }

    /**
     * Decode only the token's mint URL — enough to scope a NUT-07 spent check
     * without expanding proofs (`proofsSimple()` can fail for IDv2 keysets even
     * though the token itself is valid).
     */
    fun mintUrl(from: String): String? {
        val token = extractToken(from) ?: return null
        val decoded = runCatching { CdkToken.decode(token) }.getOrNull() ?: return null
        return runCatching { decoded.mintUrl().url }.getOrNull()
    }

    private fun stripCashuScheme(token: String): String = when {
        token.startsWith("cashu://", ignoreCase = true) -> token.drop("cashu://".length)
        token.startsWith("cashu:", ignoreCase = true) -> token.drop("cashu:".length)
        else -> token
    }

}
