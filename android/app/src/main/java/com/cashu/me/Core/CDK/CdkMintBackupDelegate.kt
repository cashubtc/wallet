package com.cashu.me.Core.CDK

import org.cashudevkit.BackupOptions as CdkBackupOptions
import org.cashudevkit.RestoreOptions as CdkRestoreOptions

/** CDK derives the backup's keys and talks to the relays; the repository holds the seed. */
internal class CdkMintBackupDelegate(private val session: CdkWalletSession) : MintBackupGateway {
    override suspend fun hasWallets(): Boolean = session.cdkCall {
        requireRepository().getWallets().isNotEmpty()
    }

    override suspend fun backupMints(relays: List<String>, client: String) = session.cdkCall {
        requireRepository().backupMints(relays, CdkBackupOptions(client = client))
        Unit
    }

    override suspend fun fetchMintBackup(relays: List<String>, timeoutSecs: ULong): List<String> = session.cdkCall {
        requireRepository().fetchMintBackup(relays, CdkRestoreOptions(timeoutSecs = timeoutSecs))
            .mints
            .map { it.url }
    }
}
