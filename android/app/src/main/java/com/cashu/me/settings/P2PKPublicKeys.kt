package com.cashu.me.settings

fun normalizeP2PKPublicKeyForSend(pubkey: String?): String? {
    val trimmed = pubkey?.trim()?.lowercase().orEmpty()
    if (trimmed.isEmpty()) return null

    val isHex = trimmed.all { it in '0'..'9' || it in 'a'..'f' }
    if (trimmed.length == 64 && isHex) {
        return "02$trimmed"
    }

    require(
        trimmed.length == 66 &&
            (trimmed.startsWith("02") || trimmed.startsWith("03")) &&
            isHex,
    ) {
        "Invalid P2PK pubkey. Use a 66-character hex key with 02/03 prefix."
    }
    return trimmed
}

fun normalizeP2PKPublicKeyForComparison(pubkey: String): String {
    val trimmed = pubkey.trim().lowercase()
    return if (trimmed.length == 66 && (trimmed.startsWith("02") || trimmed.startsWith("03"))) {
        trimmed.drop(2)
    } else {
        trimmed
    }
}
