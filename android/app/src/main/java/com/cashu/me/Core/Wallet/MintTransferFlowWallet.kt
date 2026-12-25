package com.cashu.me.Core

import com.cashu.me.Models.MintTransferOutcome
import com.cashu.me.Models.MintTransferPlan
import com.cashu.me.Models.MintTransferStage

/** The wallet calls a mint transfer makes. [WalletManager] in the app, a fake in tests. */
interface MintTransferFlowWallet {
    suspend fun prepareMintTransfer(sourceMintUrl: String, destinationMintUrl: String, amount: Long): MintTransferPlan

    suspend fun prepareMaxMintTransfer(sourceMintUrl: String, destinationMintUrl: String): MintTransferPlan

    suspend fun executeMintTransfer(plan: MintTransferPlan, onStage: (MintTransferStage) -> Unit = {}): MintTransferOutcome

    fun discardMintTransferPlan(plan: MintTransferPlan)
}
