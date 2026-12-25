package com.cashu.me.Core.CDK

import com.cashu.me.Core.toDomainUnit
import com.cashu.me.Models.MintInfo
import com.cashu.me.Models.RestoreMintResult
import com.cashu.me.Models.WalletTransaction
import org.cashudevkit.BackupOptions as CdkBackupOptions
import org.cashudevkit.CurrencyUnit as CdkCurrencyUnit
import org.cashudevkit.KeysetLoadPolicy as CdkKeysetLoadPolicy
import org.cashudevkit.MintUrl as CdkMintUrl
import org.cashudevkit.RestoreOptions as CdkRestoreOptions
import org.cashudevkit.generateMnemonic as cdkGenerateMnemonic
import org.cashudevkit.initLogging
import org.cashudevkit.mnemonicToEntropy

/** The wallet repository itself: its seed, lifecycle, mints and stored accounts. */
internal class CdkRepositoryDelegate(private val session: CdkWalletSession) {
    suspend fun initializeLogging(level: String) = session.cdkCall {
        initLogging(level)
    }

    suspend fun generateMnemonic(): String = session.cdkCall { cdkGenerateMnemonic() }

    suspend fun mnemonicEntropy(mnemonic: String): ByteArray = session.cdkCall { mnemonicToEntropy(mnemonic) }

    suspend fun validateMnemonic(mnemonic: String): Boolean = session.cdkCall {
        runCatching { mnemonicToEntropy(mnemonic); true }.getOrDefault(false)
    }

    suspend fun openWalletRepository(mnemonic: String, databasePath: String) = session.cdkCall {
        openWallet(mnemonic, databasePath)
    }

    suspend fun closeWalletRepository() = session.cdkCall { closeWallet() }

    suspend fun hasWallets(): Boolean = session.cdkCall {
        requireRepository().getWallets().isNotEmpty()
    }

    suspend fun backupMints(relays: List<String>, client: String) = session.cdkCall {
        requireRepository().backupMints(relays, CdkBackupOptions(client = client))
        Unit
    }

    suspend fun fetchMintBackup(relays: List<String>, timeoutSecs: ULong): List<String> = session.cdkCall {
        requireRepository().fetchMintBackup(relays, CdkRestoreOptions(timeoutSecs = timeoutSecs))
            .mints
            .map { it.url }
    }

    suspend fun ensureWallet(mintUrl: String, unit: String) = session.cdkCall {
        ensureWalletUnlocked(mintUrl, cdkUnit(unit))
    }

    suspend fun removeWallets(mintUrl: String): Boolean = session.cdkCall {
        val repository = requireRepository()
        val registeredWallets = repository.getWallets()
            .filter { wallet ->
                mintRemovalUrlsMatch(wallet.mintUrl().url, mintUrl)
            }
        // CDK's removeWallet only drops the in-memory (mint, unit) entry;
        // proofs stay in the database. Removing units one at a time cannot
        // lose funds, and a failure part-way keeps the mint listed so a retry
        // removes only the units still registered.
        registeredWallets.forEach { wallet ->
            repository.removeWallet(wallet.mintUrl(), wallet.unit())
        }
        registeredWallets.isNotEmpty()
    }

    suspend fun fetchMintInfo(mintUrl: String): MintInfo? = session.cdkCall {
        // iOS `fetchMintPreviewInfo`: CDK requires a wallet entry before
        // fetchMintInfo() — create one if needed. Does not add the mint to the
        // app's saved list (callers own that).
        ensureWalletUnlocked(mintUrl)
        walletFor(mintUrl).fetchMintInfo()?.toDomain(mintUrl)
    }

    suspend fun activeMintInputFeePpk(mintUrl: String): Long? = session.cdkCall {
        val keysets = walletFor(mintUrl, CdkCurrencyUnit.Sat)
            .keysets(CdkKeysetLoadPolicy.REFRESH)
        val active = keysets.firstOrNull { it.active == true } ?: keysets.firstOrNull()
        active?.inputFeePpk?.toLong()
    }

    suspend fun restoreMint(mintUrl: String): RestoreMintResult = session.cdkCall {
        ensureWalletUnlocked(mintUrl)
        val wallet = walletFor(mintUrl)
        val info = runCatching { wallet.fetchMintInfo() }.getOrNull()
        wallet.recoverIncompleteSagas()
        requireSafeMintRestore(checkNotNull(database), mintUrl)
        val restored = wallet.restore()
        RestoreMintResult(
            mintUrl = mintUrl,
            mintName = info?.name ?: "Unknown Mint",
            iconUrl = info?.iconUrl,
            spent = restored.spent.value.toLong(),
            unspent = restored.unspent.value.toLong(),
            pending = restored.pending.value.toLong(),
        )
    }

    suspend fun storedAccounts(): List<WalletAccountReference> = session.cdkCall {
        val db = checkNotNull(database)
        // Do not suppress discovery failures: callers must retain their last
        // complete projection instead of interpreting an incomplete scan as zero.
        buildList {
            addAll(requireRepository().getWallets().map { WalletAccountReference(it.mintUrl().url, it.unit().toDomainUnit()) })
            addAll(db.getProofs(null, null, null, null).map { WalletAccountReference(it.mintUrl.url, it.unit.toDomainUnit()) })
            addAll(db.listTransactions(null, null, null).map { WalletAccountReference(it.mintUrl.url, it.unit.toDomainUnit()) })
            addAll(db.getMintQuotes().map { WalletAccountReference(it.mintUrl.url, it.unit.toDomainUnit()) })
            addAll(db.getMeltQuotes().mapNotNull { quote -> quote.mintUrl?.let { WalletAccountReference(it.url, quote.unit.toDomainUnit()) } })
        }.distinct()
    }

    suspend fun storedAccountBalance(account: WalletAccountReference): Long = session.cdkCall {
        checkNotNull(database).getBalance(CdkMintUrl(account.mintUrl), cdkUnit(account.unit), listOf(org.cashudevkit.ProofState.UNSPENT)).toLong()
    }

    suspend fun totalBalance(mintUrl: String): Long = session.cdkCall {
        walletFor(mintUrl).totalBalance().value.toLong()
    }

    suspend fun unitBalance(mintUrl: String, unit: String): Long = session.cdkCall {
        checkNotNull(database).getBalance(CdkMintUrl(mintUrl), cdkUnit(unit), listOf(org.cashudevkit.ProofState.UNSPENT)).toLong()
    }

    suspend fun listTransactions(unitsByMint: Map<String, List<String>>): List<WalletTransaction> = session.cdkCall {
        unitsByMint.flatMap { (mintUrl, units) ->
            units.flatMap { unit ->
                checkNotNull(database).listTransactions(CdkMintUrl(mintUrl), null, cdkUnit(unit))
                    .map { it.toDomain(it.unit.toDomainUnit()) }
            }
        }
    }
}
