package com.cashu.me.ui.receive

import com.cashu.me.Models.MintInfo

/**
 * The mint a Receive Bitcoin request uses. Picking a mint on that screen
 * applies to this receive only, so the pick lives on the screen and the
 * wallet's default mint is never changed by it.
 *
 * With no pick, or once the picked mint has been removed, the receive falls
 * back to the default mint (which itself falls back to the first mint).
 */
internal fun receiveMintSelection(
    mints: List<MintInfo>,
    pickedMintUrl: String?,
    defaultMint: MintInfo?,
): MintInfo? {
    val picked = pickedMintUrl?.let { url -> mints.firstOrNull { it.url == url } }
    return picked ?: defaultMint ?: mints.firstOrNull()
}
