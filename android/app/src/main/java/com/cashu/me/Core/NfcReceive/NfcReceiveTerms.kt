package com.cashu.me.Core.NfcReceive

import com.cashu.me.Models.CashuRequest
import com.cashu.me.Models.MintUrlIdentity
import java.net.Inet6Address
import java.net.InetAddress
import java.net.URI
import java.util.Locale

internal enum class NfcSettlementRoute { Direct, Foreign }

internal fun CashuRequest.shouldOfferNfcReceive(): Boolean = isEcashRequest || receivedPayments.isEmpty()

internal fun CashuRequest.canReceiveByNfc(): Boolean =
    shouldOfferNfcReceive() && amount?.let { it > 0 } == true

internal fun validateNfcReceiveTerms(
    request: CashuRequest,
    sourceMint: String,
    tokenUnit: String,
    grossAmount: Long,
    settlementMint: String,
    requireKnownForeignMint: Boolean = false,
    isMintKnown: ((String) -> Boolean)? = null,
): NfcSettlementRoute {
    require(grossAmount > 0) { "The received token has no value." }
    require(tokenUnit.equals(request.unit, ignoreCase = true)) {
        "Expected ${request.unit.uppercase()} but received ${tokenUnit.uppercase()}."
    }
    request.amount?.takeIf { it > 0 }?.let { required ->
        require(grossAmount >= required) { "Expected at least $required ${request.unit}." }
    }
    val source = normalizeNfcMint(sourceMint)
    val target = normalizeNfcMint(settlementMint)
    val allowed = request.mints.map(::normalizeNfcMint)
    if (allowed.isNotEmpty()) {
        require(source in allowed) { "This request only accepts ecash from the selected mint." }
        return NfcSettlementRoute.Direct
    }
    if (source == target) return NfcSettlementRoute.Direct
    require(tokenUnit.equals("sat", ignoreCase = true)) {
        "Foreign-mint conversion is currently available for sat requests only."
    }
    validateForeignMintUrl(source, allowLocalTestHost = isLocalTestMintUrl(target))
    if (requireKnownForeignMint) {
        require(isMintKnown?.invoke(source) == true) {
            "This wallet doesn't accept tokens from that mint automatically. Add the mint first or pay from an accepted mint."
        }
    }
    return NfcSettlementRoute.Foreign
}

internal fun normalizeNfcMint(url: String): String = MintUrlIdentity.normalized(url)

private val LOCAL_TEST_HOSTS = setOf("localhost", "127.0.0.1", "10.0.2.2", "::1")

internal fun isLocalTestMintUrl(url: String): Boolean {
    val parsed = runCatching { URI(url.trim()) }.getOrNull() ?: return false
    val scheme = parsed.scheme?.lowercase(Locale.ROOT) ?: return false
    val host = parsed.host?.lowercase(Locale.ROOT)?.removePrefix("[")?.removeSuffix("]") ?: return false
    return (scheme == "http" || scheme == "https") && host in LOCAL_TEST_HOSTS
}

/**
 * Validates that a foreign mint URL uses HTTPS and targets a public hostname/address
 * rather than cleartext HTTP, loopback, link-local, or private network endpoints.
 */
internal fun validateForeignMintUrl(
    url: String,
    allowLocalTestHost: Boolean = false,
) {
    val parsed = runCatching { URI(url.trim()) }.getOrNull()
        ?: throw IllegalArgumentException("Foreign mint URL is invalid.")
    require(parsed.rawUserInfo == null) { "Foreign mint URL must not contain credentials." }
    val scheme = parsed.scheme?.lowercase(Locale.ROOT)
        ?: throw IllegalArgumentException("Foreign mint URL must use HTTPS.")
    val rawHost = parsed.host?.trim()?.lowercase(Locale.ROOT)
        ?.takeIf { it.isNotEmpty() }
        ?: throw IllegalArgumentException("Foreign mint URL is invalid.")
    require(!MintUrlIdentity.isMistypedSchemeHost(rawHost)) { "Foreign mint URL is invalid." }

    val host = rawHost.removePrefix("[").removeSuffix("]").trimEnd('.')
    require(host.isNotEmpty()) { "Foreign mint URL is invalid." }

    if (allowLocalTestHost && (scheme == "http" || scheme == "https") && host in LOCAL_TEST_HOSTS) {
        return
    }

    require(scheme == "https") { "Foreign mint URL must use HTTPS." }
    require(!isRestrictedHostName(host)) { "Foreign mint host is not allowed." }

    if (host.contains(':')) {
        require(isPublicIpv6Literal(host)) { "Foreign mint host is not allowed." }
        return
    }

    val labels = host.split('.')
    require(labels.size >= 2 && labels.none { it.isEmpty() }) {
        "Foreign mint host is not allowed."
    }
    if (labels.all(::looksNumericLabel)) {
        require(isPublicIpv4Literal(labels)) { "Foreign mint host is not allowed." }
    }
}

private fun isRestrictedHostName(host: String): Boolean =
    host == "localhost" ||
        host.endsWith(".localhost") ||
        host.endsWith(".local") ||
        host.endsWith(".internal") ||
        host.endsWith(".localdomain") ||
        host.endsWith(".home.arpa")

private fun looksNumericLabel(label: String): Boolean {
    if (label.isEmpty()) return false
    if (label.startsWith("0x", ignoreCase = true)) {
        return label.length > 2 && label.substring(2).all { it.digitToIntOrNull(16) != null }
    }
    return label.all { it in '0'..'9' }
}

private fun isPublicIpv4Literal(labels: List<String>): Boolean {
    if (labels.size != 4) return false
    val octets = IntArray(4)
    for (i in 0 until 4) {
        val part = labels[i]
        // Reject hex/octal-prefixed forms (e.g. 0177.0.0.1, 0x7f.0.0.1).
        if (part.length > 1 && part[0] == '0') return false
        val value = part.toIntOrNull() ?: return false
        if (value !in 0..255) return false
        octets[i] = value
    }
    return isPublicIpv4Bytes(octets[0], octets[1], octets[2], octets[3])
}

private fun isPublicIpv4Bytes(a: Int, b: Int, c: Int, d: Int): Boolean {
    if (a == 0) return false // 0.0.0.0/8
    if (a == 10) return false // 10.0.0.0/8
    if (a == 100 && b in 64..127) return false // 100.64.0.0/10 (CGNAT)
    if (a == 127) return false // 127.0.0.0/8 (loopback)
    if (a == 169 && b == 254) return false // 169.254.0.0/16 (link-local)
    if (a == 172 && b in 16..31) return false // 172.16.0.0/12
    if (a == 192 && b == 0 && c == 0) return false // 192.0.0.0/24
    if (a == 192 && b == 0 && c == 2) return false // 192.0.2.0/24
    if (a == 192 && b == 168) return false // 192.168.0.0/16
    if (a == 198 && b in 18..19) return false // 198.18.0.0/15
    if (a == 198 && b == 51 && c == 100) return false // 198.51.100.0/24
    if (a == 203 && b == 0 && c == 113) return false // 203.0.113.0/24
    if (a >= 224) return false // 224.0.0.0/4 multicast + 240.0.0.0/4 reserved
    return true
}

private fun isPublicIpv6Literal(host: String): Boolean {
    // Strip optional zone id before validating strictly numeric IPv6 characters.
    if (host.contains('%')) return false
    if (!host.all { it in '0'..'9' || it in 'a'..'f' || it == ':' || it == '.' }) return false
    val addr = runCatching { InetAddress.getByName("[$host]") }.getOrNull() ?: return false
    val bytes = addr.address
    if (bytes.size == 4) {
        return isPublicIpv4Bytes(
            bytes[0].toInt() and 0xFF,
            bytes[1].toInt() and 0xFF,
            bytes[2].toInt() and 0xFF,
            bytes[3].toInt() and 0xFF,
        )
    }
    if (addr !is Inet6Address || bytes.size != 16) return false
    if (addr.isAnyLocalAddress ||
        addr.isLoopbackAddress ||
        addr.isLinkLocalAddress ||
        addr.isSiteLocalAddress ||
        addr.isMulticastAddress
    ) {
        return false
    }
    val b0 = bytes[0].toInt() and 0xFF
    val b1 = bytes[1].toInt() and 0xFF
    val b2 = bytes[2].toInt() and 0xFF
    val b3 = bytes[3].toInt() and 0xFF
    // Unique local (fc00::/7)
    if ((b0 and 0xFE) == 0xFC) return false
    // Documentation (2001:db8::/32)
    if (b0 == 0x20 && b1 == 0x01 && b2 == 0x0D && b3 == 0xB8) return false
    // IPv4-mapped (::ffff:0:0/96) or IPv4-compatible (::/96)
    val prefixZero = (0 until 10).all { bytes[it].toInt() == 0 }
    if (prefixZero && ((bytes[10].toInt() == -1 && bytes[11].toInt() == -1) ||
            (bytes[10].toInt() == 0 && bytes[11].toInt() == 0))
    ) {
        return isPublicIpv4Bytes(
            bytes[12].toInt() and 0xFF,
            bytes[13].toInt() and 0xFF,
            bytes[14].toInt() and 0xFF,
            bytes[15].toInt() and 0xFF,
        )
    }
    // 6to4 (2002::/16) embedding an IPv4 address in bytes 2..5
    if (b0 == 0x20 && b1 == 0x02) {
        return isPublicIpv4Bytes(b2, b3, bytes[4].toInt() and 0xFF, bytes[5].toInt() and 0xFF)
    }
    // Only allow global unicast (2000::/3)
    return (b0 and 0xE0) == 0x20
}
