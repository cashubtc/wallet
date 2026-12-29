package com.cashu.me.Core.CDK

import com.cashu.me.Models.MintInfo
import com.cashu.me.Models.RestoreMintResult
import com.cashu.me.Models.WalletTransaction

/** The wallet repository itself: its seed, lifecycle, mints and stored accounts. */
interface WalletRepositoryGateway {
    suspend fun initializeLogging(level: String = "info")
    suspend fun generateMnemonic(): String
    suspend fun mnemonicEntropy(mnemonic: String): ByteArray
    suspend fun validateMnemonic(mnemonic: String): Boolean
    suspend fun openWalletRepository(mnemonic: String, databasePath: String)
    suspend fun closeWalletRepository()
    suspend fun ensureWallet(mintUrl: String, unit: String = "sat")

    /**
     * Removes every unit wallet registered for [mintUrl] from the native
     * repository. Returns false when no native wallet existed.
     */
    suspend fun removeWallets(mintUrl: String): Boolean

    suspend fun fetchMintInfo(mintUrl: String): MintInfo?

    /** Active sat keyset input fee in parts per thousand, or null when unavailable. */
    suspend fun activeMintInputFeePpk(mintUrl: String): Long?

    suspend fun restoreMint(mintUrl: String): RestoreMintResult

    /** Local CDK accounts, independent of the mint's current advertisements. */
    suspend fun storedAccounts(): List<WalletAccountReference>

    suspend fun storedAccountBalance(account: WalletAccountReference): Long
    suspend fun totalBalance(mintUrl: String): Long

    /** Balance of the (mint, unit) wallet, registering the unit wallet if needed. */
    suspend fun unitBalance(mintUrl: String, unit: String): Long

    suspend fun listTransactions(unitsByMint: Map<String, List<String>>): List<WalletTransaction>
}
