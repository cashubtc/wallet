package com.cashu.me.Core.CDK

/** NUT-27: the encrypted mint list kept on Nostr relays for the open seed. */
interface MintBackupGateway {
    /** Whether the repository currently tracks any mint wallets. */
    suspend fun hasWallets(): Boolean

    /** NUT-27: publish the encrypted mint-list backup for the open seed to the given relays. */
    suspend fun backupMints(relays: List<String>, client: String)

    /** NUT-27: fetch the newest mint-list backup for the open seed; returns the backed-up mint URLs. */
    suspend fun fetchMintBackup(relays: List<String>, timeoutSecs: ULong): List<String>
}
