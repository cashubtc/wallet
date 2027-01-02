package com.cashu.me.wallet

/** Compare BIP39 identity, never the seed's presentation or a cached UI value. */
internal fun reusesExistingWallet(previousEntropy: ByteArray?, restoredEntropy: ByteArray): Boolean =
    previousEntropy?.contentEquals(restoredEntropy) == true

/** Whether installing the restored seed takes the place of another wallet, so the user has to agree first. */
internal fun replacesAnotherWallet(previousEntropy: ByteArray?, restoredEntropy: ByteArray): Boolean =
    previousEntropy != null && !reusesExistingWallet(previousEntropy, restoredEntropy)
