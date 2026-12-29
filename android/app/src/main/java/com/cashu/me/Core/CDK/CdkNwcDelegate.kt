package com.cashu.me.Core.CDK

import com.cashu.me.Models.MintUrlIdentity
import org.cashudevkit.NwcService as CdkNwcService
import org.cashudevkit.Wallet as CdkWallet
import org.cashudevkit.nwcDeriveServiceSecretKeyFromSeed

/** Creates CDK's wallet service, or restores it when the client already holds a secret key. */
internal fun openCdkNwcService(
    wallet: CdkWallet,
    relays: List<String>,
    seed: ByteArray,
    clientSecretKey: String?,
    maxPaymentMsat: ULong?,
): CdkNwcService {
    val serviceSecretKey = nwcDeriveServiceSecretKeyFromSeed(seed)
    return if (clientSecretKey.isNullOrBlank()) {
        CdkNwcService.create(
            wallet = wallet,
            relays = relays,
            serviceSecretKey = serviceSecretKey,
            maxPaymentMsat = maxPaymentMsat,
        )
    } else {
        CdkNwcService.restore(
            wallet = wallet,
            relays = relays,
            serviceSecretKey = serviceSecretKey,
            clientSecretKey = clientSecretKey,
            maxPaymentMsat = maxPaymentMsat,
        )
    }
}

/** NWC services run on the same native wallet, so every call on one shares the session's lane. */
internal class CdkNwcDelegate(
    private val session: CdkWalletSession,
    private val openNwcService: (CdkWallet, List<String>, ByteArray, String?, ULong?) -> CdkNwcService,
) : NwcServiceGateway {
    /**
     * Creates or restores CDK's NIP-47 wallet service against the same native
     * sat wallet used by the rest of the app. CDK owns relay protocol handling,
     * invoice creation/payment, balance responses, and payment-limit checks.
     */
    override suspend fun createOrRestoreNwcService(
        mintUrl: String,
        relays: List<String>,
        seed: ByteArray,
        clientSecretKey: String?,
        maxPaymentMsat: ULong?,
    ): NwcServiceHandle = session.cdkCall {
        val normalizedMintUrl = MintUrlIdentity.normalized(mintUrl)
        ensureWalletUnlocked(normalizedMintUrl)
        val wallet = walletFor(normalizedMintUrl)
        val nativeService = openNwcService(wallet, relays, seed, clientSecretKey, maxPaymentMsat)
        CdkNwcServiceHandle(
            session = session,
            service = nativeService,
            connectionUri = nativeService.connectionUri(),
        )
    }
}

private class CdkNwcServiceHandle(
    private val session: CdkWalletSession,
    private val service: CdkNwcService,
    override val connectionUri: String,
) : NwcServiceHandle {
    override suspend fun start() = session.cdkCall { service.start() }

    override suspend fun stop() = session.cdkCall { service.stop() }

    override suspend fun isRunning(): Boolean = session.cdkCall { service.isRunning() }

    override suspend fun close() = session.cdkCall { service.close() }
}
