package com.cashu.me.Core.Rails.Onchain

import java.net.URI

/**
 * Where the on-chain rail reads the chain and broadcasts: an Esplora HTTP API
 * or an Electrum server. The server sees the wallet's addresses and balance,
 * which Settings → Bitcoin → Server says in its footer.
 */
sealed interface OnchainChainServer {
    val url: String
    val kind: Kind

    data class Esplora(override val url: String) : OnchainChainServer {
        override val kind: Kind get() = Kind.Esplora
    }

    data class Electrum(override val url: String) : OnchainChainServer {
        override val kind: Kind get() = Kind.Electrum
    }

    enum class Kind(val raw: String, val title: String) {
        Esplora("esplora", "Esplora"),
        Electrum("electrum", "Electrum"),
    }

    /** The stored form: "esplora|https://…" or "electrum|ssl://…". */
    fun encoded(): String = "${kind.raw}|$url"

    /** The server's host, for status lines that should not show a whole URL. */
    val host: String
        get() = runCatching { URI.create(url).host }.getOrNull()?.takeIf { it.isNotBlank() } ?: url

    companion object {
        fun of(kind: Kind, url: String): OnchainChainServer = when (kind) {
            Kind.Esplora -> Esplora(url)
            Kind.Electrum -> Electrum(url)
        }

        fun decode(encoded: String?): OnchainChainServer? {
            val value = encoded?.takeIf { it.isNotBlank() } ?: return null
            val kind = Kind.entries.firstOrNull { it.raw == value.substringBefore('|') } ?: return null
            val url = value.substringAfter('|', missingDelimiterValue = "").trim()
            if (url.isEmpty()) return null
            return of(kind, url)
        }

        /**
         * Checks a typed server address and returns it normalized, or a
         * plain-language reason it can't be used. Cleartext (`http://`,
         * `tcp://`) is refused unless [allowCleartext]: the server learns every
         * address of the wallet, and on a network path anyone could read it.
         */
        fun validate(kind: Kind, raw: String, allowCleartext: Boolean): ServerValidation {
            val trimmed = raw.trim().trimEnd('/')
            if (trimmed.isEmpty()) return ServerValidation.Invalid("Enter a server address.")
            val (secureSchemes, cleartextSchemes) = when (kind) {
                Kind.Esplora -> listOf("https") to listOf("http")
                Kind.Electrum -> listOf("ssl") to listOf("tcp")
            }
            val scheme = trimmed.substringBefore("://", missingDelimiterValue = "").lowercase()
            val withScheme = if (scheme.isEmpty()) "${secureSchemes.first()}://$trimmed" else trimmed
            val resolvedScheme = withScheme.substringBefore("://").lowercase()
            if (resolvedScheme !in secureSchemes + cleartextSchemes) {
                return ServerValidation.Invalid(
                    when (kind) {
                        Kind.Esplora -> "An Esplora address starts with https://."
                        Kind.Electrum -> "An Electrum address starts with ssl://."
                    },
                )
            }
            if (resolvedScheme in cleartextSchemes && !allowCleartext) {
                return ServerValidation.Invalid(
                    when (kind) {
                        Kind.Esplora -> "Use https:// so the connection is encrypted."
                        Kind.Electrum -> "Use ssl:// so the connection is encrypted."
                    },
                )
            }
            val host = runCatching {
                // Electrum addresses are host:port; URI parses them once the
                // scheme is there.
                URI.create(withScheme).host
            }.getOrNull()
            if (host.isNullOrBlank()) return ServerValidation.Invalid("That server address isn't valid.")
            if (kind == Kind.Electrum && runCatching { URI.create(withScheme).port }.getOrDefault(-1) <= 0) {
                return ServerValidation.Invalid("Add the port, like ssl://example.com:50002.")
            }
            return ServerValidation.Valid(of(kind, withScheme))
        }
    }
}

sealed interface ServerValidation {
    data class Valid(val server: OnchainChainServer) : ServerValidation
    data class Invalid(val message: String) : ServerValidation
}
