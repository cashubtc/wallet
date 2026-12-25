package com.cashu.me.Core.CDK

import com.cashu.me.Core.Wallet.WalletFailureKind
import com.cashu.me.Core.Wallet.walletFailureKind
import org.cashudevkit.FfiException

/** LNURL first, even for BOLT12 mints. Only a missing discovery endpoint permits DNS fallback. */
internal object LightningAddressResolver {
    suspend fun <T> quote(lnurl: suspend () -> T, bip353: suspend () -> T): T = try {
        lnurl()
    } catch (error: FfiException.Cdk) {
        if (error.walletFailureKind != WalletFailureKind.LightningAddressNotFound) throw error
        bip353()
    }
}
