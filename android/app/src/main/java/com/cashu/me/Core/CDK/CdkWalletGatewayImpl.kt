package com.cashu.me.Core.CDK

import org.cashudevkit.NwcService as CdkNwcService
import org.cashudevkit.Wallet as CdkWallet
import org.cashudevkit.WalletRepository as CdkWalletRepository
import org.cashudevkit.WalletSqliteDatabase as CdkWalletSqliteDatabase
import org.cashudevkit.customWalletStore

/** The production gateway: a delegate per area, all running in one session's lane. */
class CdkWalletGatewayImpl private constructor(
    session: CdkWalletSession,
    openNwcService: (CdkWallet, List<String>, ByteArray, String?, ULong?) -> CdkNwcService,
) : WalletGateway,
    WalletRepositoryGateway by CdkRepositoryDelegate(session),
    MintBackupGateway by CdkMintBackupDelegate(session),
    MintQuoteGateway by CdkMintQuoteDelegate(session),
    MeltGateway by CdkMeltDelegate(session),
    EcashGateway by CdkEcashDelegate(session),
    NwcServiceGateway by CdkNwcDelegate(session, openNwcService) {

    constructor() : this(openDatabase = { CdkWalletSqliteDatabase(it) })

    /** The parameters open CDK's native objects, which only load on a device. */
    internal constructor(
        openRepository: (String, CdkWalletSqliteDatabase) -> CdkWalletRepository =
            { mnemonic, db -> CdkWalletRepository(mnemonic, customWalletStore(db)) },
        openNwcService: (CdkWallet, List<String>, ByteArray, String?, ULong?) -> CdkNwcService =
            ::openCdkNwcService,
        openDatabase: (String) -> CdkWalletSqliteDatabase,
    ) : this(CdkWalletSession(openDatabase, openRepository), openNwcService)
}
