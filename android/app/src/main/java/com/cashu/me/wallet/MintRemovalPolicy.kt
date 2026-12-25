package com.cashu.me.wallet

/**
 * Removal keeps an unfinished transfer on this device, where adding the mint
 * again finishes it. A seed restore cannot recover it, because no ecash has
 * been issued for it yet.
 */
internal fun mintRemovalConfirmationMessage(mintName: String, hasUnfinishedTransfer: Boolean): String {
    val message = "Remove $mintName from your wallet? Any unspent ecash on this mint will need to be restored from your seed phrase."
    if (!hasUnfinishedTransfer) return message
    return message + "\n\nA transfer with this mint hasn't finished. Add the mint again on this device to finish it."
}

/**
 * Commit local mint metadata only after the native removal succeeds. Runs
 * inside a wallet operation, so nothing can come between the two.
 */
internal suspend fun removeMintWalletBeforeCommit(
    mintUrl: String,
    removeWallets: suspend (mintUrl: String) -> Boolean,
    commitMetadata: () -> Unit,
): Boolean {
    val nativeWalletExisted = removeWallets(mintUrl)
    commitMetadata()
    return nativeWalletExisted
}
