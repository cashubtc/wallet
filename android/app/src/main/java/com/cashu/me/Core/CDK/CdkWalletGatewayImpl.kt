package com.cashu.me.Core.CDK

import com.cashu.me.Core.NPCQuote
import com.cashu.me.Core.PendingSendRecovery
import com.cashu.me.Core.Services.ContactlessSendCallbacks
import com.cashu.me.Models.MeltQuoteInfo
import com.cashu.me.Models.MintInfo
import com.cashu.me.Models.MintQuoteInfo
import com.cashu.me.Models.PaymentMethodKind
import com.cashu.me.Models.ReceiveTokenPreview
import com.cashu.me.Models.RestoreMintResult
import com.cashu.me.Models.SendTokenResult
import com.cashu.me.Models.WalletTransaction
import kotlinx.coroutines.flow.Flow
import org.cashudevkit.NwcService as CdkNwcService
import org.cashudevkit.Wallet as CdkWallet
import org.cashudevkit.WalletRepository as CdkWalletRepository
import org.cashudevkit.WalletSqliteDatabase as CdkWalletSqliteDatabase
import org.cashudevkit.customWalletStore

/**
 * The production gateway: one session shared by a delegate per area. The
 * constructor parameters open CDK's native objects, which only load on a device.
 */
class CdkWalletGatewayImpl internal constructor(
    openRepository: (String, CdkWalletSqliteDatabase) -> CdkWalletRepository =
        { mnemonic, db -> CdkWalletRepository(mnemonic, customWalletStore(db)) },
    openNwcService: (CdkWallet, List<String>, ByteArray, String?, ULong?) -> CdkNwcService =
        ::openCdkNwcService,
    openDatabase: (String) -> CdkWalletSqliteDatabase,
) : WalletGateway {
    constructor() : this(openDatabase = { CdkWalletSqliteDatabase(it) })

    private val session = CdkWalletSession(openDatabase, openRepository)
    private val repository = CdkRepositoryDelegate(session)
    private val mintQuotes = CdkMintQuoteDelegate(session)
    private val melts = CdkMeltDelegate(session)
    private val ecash = CdkEcashDelegate(session)
    private val nwc = CdkNwcDelegate(session, openNwcService)

    override suspend fun initializeLogging(level: String) =
        repository.initializeLogging(level)

    override suspend fun generateMnemonic(): String =
        repository.generateMnemonic()

    override suspend fun mnemonicEntropy(mnemonic: String): ByteArray =
        repository.mnemonicEntropy(mnemonic)

    override suspend fun validateMnemonic(mnemonic: String): Boolean =
        repository.validateMnemonic(mnemonic)

    override suspend fun openWalletRepository(mnemonic: String, databasePath: String) =
        repository.openWalletRepository(mnemonic, databasePath)

    override suspend fun closeWalletRepository() =
        repository.closeWalletRepository()

    override suspend fun hasWallets(): Boolean =
        repository.hasWallets()

    override suspend fun backupMints(relays: List<String>, client: String) =
        repository.backupMints(relays, client)

    override suspend fun fetchMintBackup(relays: List<String>, timeoutSecs: ULong): List<String> =
        repository.fetchMintBackup(relays, timeoutSecs)

    override suspend fun ensureWallet(mintUrl: String, unit: String) =
        repository.ensureWallet(mintUrl, unit)

    override suspend fun removeWallets(mintUrl: String): Boolean =
        repository.removeWallets(mintUrl)

    override suspend fun fetchMintInfo(mintUrl: String): MintInfo? =
        repository.fetchMintInfo(mintUrl)

    override suspend fun activeMintInputFeePpk(mintUrl: String): Long? =
        repository.activeMintInputFeePpk(mintUrl)

    override suspend fun restoreMint(mintUrl: String): RestoreMintResult =
        repository.restoreMint(mintUrl)

    override suspend fun storedAccounts(): List<WalletAccountReference> =
        repository.storedAccounts()

    override suspend fun storedAccountBalance(account: WalletAccountReference): Long =
        repository.storedAccountBalance(account)

    override suspend fun totalBalance(mintUrl: String): Long =
        repository.totalBalance(mintUrl)

    override suspend fun unitBalance(mintUrl: String, unit: String): Long =
        repository.unitBalance(mintUrl, unit)

    override suspend fun listTransactions(unitsByMint: Map<String, List<String>>): List<WalletTransaction> =
        repository.listTransactions(unitsByMint)

    override suspend fun createMintQuote(amount: Long?, method: PaymentMethodKind, mintUrl: String, unit: String, description: String?): MintQuoteInfo =
        mintQuotes.createMintQuote(amount, method, mintUrl, unit, description)

    override suspend fun checkMintQuote(quoteId: String): MintQuoteInfo =
        mintQuotes.checkMintQuote(quoteId)

    override suspend fun recoverDepositKey(request: com.cashu.me.Core.DepositRecoveryRequest): com.cashu.me.Core.DepositRecoveryLookup =
        mintQuotes.recoverDepositKey(request)

    override suspend fun storedMintQuote(quoteId: String): MintQuoteInfo? =
        mintQuotes.storedMintQuote(quoteId)

    override fun subscribeToMintQuote(quoteId: String, mayRefresh: () -> Boolean): Flow<MintQuoteInfo> =
        mintQuotes.subscribeToMintQuote(quoteId, mayRefresh)

    override suspend fun listUnissuedMintQuotes(): List<MintQuoteInfo> =
        mintQuotes.listUnissuedMintQuotes()

    override suspend fun mintTokens(quoteId: String): Long =
        mintQuotes.mintTokens(quoteId)

    override suspend fun mintNPCQuote(quote: NPCQuote, p2pkPubkey: String?): Long =
        mintQuotes.mintNPCQuote(quote, p2pkPubkey)

    override suspend fun mintUnissuedQuotes(mintUrl: String, unit: String): Long =
        mintQuotes.mintUnissuedQuotes(mintUrl, unit)

    override suspend fun createMeltQuote(request: String, amountSats: Long?, preferredMintURL: String?): MeltQuoteInfo =
        melts.createMeltQuote(request, amountSats, preferredMintURL)

    override suspend fun listMeltQuotes(): List<MeltQuoteInfo> =
        melts.listMeltQuotes()

    override suspend fun checkMeltQuoteStatus(quoteId: String, mintUrl: String?): MeltQuoteInfo =
        melts.checkMeltQuoteStatus(quoteId, mintUrl)

    override suspend fun meltTokens(quoteId: String, mintUrl: String?): MeltConfirmation =
        melts.meltTokens(quoteId, mintUrl)

    override suspend fun createMaxCrossMintQuotes(sourceMintUrl: String, destinationMintUrl: String): CrossMintQuotes =
        melts.createMaxCrossMintQuotes(sourceMintUrl, destinationMintUrl)

    override suspend fun meltAllUnspentSkippingSwap(quoteId: String, mintUrl: String, expectedInputFee: Long): MeltConfirmation =
        melts.meltAllUnspentSkippingSwap(quoteId, mintUrl, expectedInputFee)

    override suspend fun removeUnusedQuotes(mintQuoteId: String, meltQuoteId: String?): Boolean =
        melts.removeUnusedQuotes(mintQuoteId, meltQuoteId)

    override suspend fun meltEndedUnpaid(meltQuoteId: String?): Boolean =
        melts.meltEndedUnpaid(meltQuoteId)

    override suspend fun recoverIncompleteSagas(mintUrl: String): SagaRecoveryReport =
        melts.recoverIncompleteSagas(mintUrl)

    override suspend fun sendEcashToken(amount: Long, memo: String?, p2pkPubkey: String?, mintUrl: String, unit: String, p2pkSigningKeys: List<String>): SendTokenResult =
        ecash.sendEcashToken(amount, memo, p2pkPubkey, mintUrl, unit, p2pkSigningKeys)

    override suspend fun sendContactlessToken(amount: Long, mintUrl: String, p2pkSigningKeys: List<String>, callbacks: ContactlessSendCallbacks): SendTokenResult =
        ecash.sendContactlessToken(amount, mintUrl, p2pkSigningKeys, callbacks)

    override suspend fun receiveEcashToken(tokenString: String, p2pkSigningKeys: List<String>): Long =
        ecash.receiveEcashToken(tokenString, p2pkSigningKeys)

    override suspend fun receiveNfcEcashToken(
        tokenString: String,
        p2pkSigningKeys: List<String>,
    ): NfcReceiveReceipt =
        ecash.receiveNfcEcashToken(tokenString, p2pkSigningKeys)

    override suspend fun settleForeignNfcToken(
        tokenString: String,
        settlementMintUrl: String,
    ): ForeignNfcSettlement =
        ecash.settleForeignNfcToken(tokenString, settlementMintUrl)

    override suspend fun previewReceiveToken(tokenString: String): ReceiveTokenPreview =
        ecash.previewReceiveToken(tokenString)

    override suspend fun receiveRecoveryCandidates(): List<ReceiveRecoveryCandidate> =
        ecash.receiveRecoveryCandidates()

    override suspend fun recoverReceiveAccount(candidate: ReceiveRecoveryCandidate): SagaRecoveryReport =
        ecash.recoverReceiveAccount(candidate)

    override suspend fun estimateCashuPaymentRequestFee(amountSats: Long, mintUrl: String): Long =
        ecash.estimateCashuPaymentRequestFee(amountSats, mintUrl)

    override suspend fun payCashuPaymentRequest(encoded: String, customAmountSats: Long?, preferredMintURL: String?) =
        ecash.payCashuPaymentRequest(encoded, customAmountSats, preferredMintURL)

    override suspend fun checkTokenSpendable(token: String, mintUrl: String): Boolean =
        ecash.checkTokenSpendable(token, mintUrl)

    override suspend fun checkSendRecovery(context: PendingSendRecovery): PendingSendRecovery =
        ecash.checkSendRecovery(context)

    override suspend fun listPendingSendOperationIds(mintUrl: String, unit: String): List<String> =
        ecash.listPendingSendOperationIds(mintUrl, unit)

    override suspend fun checkPendingSendClaimed(mintUrl: String, operationId: String, unit: String): Boolean =
        ecash.checkPendingSendClaimed(mintUrl, operationId, unit)

    override suspend fun revokePendingSend(mintUrl: String, operationId: String, unit: String): Long =
        ecash.revokePendingSend(mintUrl, operationId, unit)

    override suspend fun pendingSendTokenFromSaga(operationId: String): String? =
        ecash.pendingSendTokenFromSaga(operationId)

    override suspend fun createOrRestoreNwcService(
        mintUrl: String,
        relays: List<String>,
        seed: ByteArray,
        clientSecretKey: String?,
        maxPaymentMsat: ULong?,
    ): NwcServiceHandle =
        nwc.createOrRestoreNwcService(mintUrl, relays, seed, clientSecretKey, maxPaymentMsat)
}
