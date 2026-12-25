package com.cashu.me.wallet

import com.cashu.me.cdk.MintQuoteGateway
import com.cashu.me.diagnostics.AppLogger
import com.cashu.me.nostr.NPCPaymentReceipt
import com.cashu.me.nostr.NPCQuote
import com.cashu.me.nostr.NPCQuoteClaimHandler
import com.cashu.me.nostr.NPCService
import com.cashu.me.settings.P2PKKeyStore
import com.cashu.me.storage.WalletStore

/** Claims payments made to the wallet's Lightning address, once each. */
internal class LightningAddressClaims(
    private val lane: WalletStateLane,
    private val ledger: LedgerProjection,
    private val operations: WalletOperations,
    private val walletStore: WalletStore,
    private val p2pkKeyStore: P2PKKeyStore,
    private val npcService: NPCService,
    private val receivedPayments: ReceivedPayments,
    private val gateway: MintQuoteGateway,
    private val mints: MintRegistry,
) : NPCQuoteClaimHandler {
    private val npcQuotesInFlight = mutableSetOf<String>()

    override fun isNPCQuoteProcessed(quoteId: String): Boolean =
        quoteId in walletStore.loadProcessedNPCQuotes()

    override suspend fun claimNPCQuote(quote: NPCQuote, p2pkPubkey: String?): Boolean = operations.walletOperation {
        if (isNPCQuoteProcessed(quote.id) || quote.id in npcQuotesInFlight) return@walletOperation true
        npcQuotesInFlight += quote.id
        val address = npcService.state.value.lightningAddress
        try {
            val mintUrl = quote.mintUrl ?: lane.current.activeMint?.url
                ?: throw IllegalStateException("npub.cash quote ${quote.id} has no mint URL.")
            val normalizedMintUrl = mints.ensureMintTracked(mintUrl)
            val amount = gateway.mintNPCQuote(quote.copy(mintUrl = normalizedMintUrl), p2pkPubkey)
            markNPCQuoteProcessed(quote.id)
            p2pkKeyStore.markP2PKKeysUsed(listOfNotNull(p2pkPubkey))
            ledger.ledgerChanged()
            val confirmationOwner = npcService.publishReceivedPayment(NPCPaymentReceipt(
                quoteId = quote.id,
                address = address,
                amount = amount,
                paidAtEpochSeconds = quote.paidAtEpochSeconds,
            ))
            receivedPayments.publishReceivedPayment(
                amount = amount,
                unit = "sat",
                confirmationOwner = confirmationOwner,
            )
            amount > 0 || isNPCQuoteProcessed(quote.id)
        } catch (error: Throwable) {
            if (error.walletFailureKind == WalletFailureKind.QuoteAlreadyIssued) {
                markNPCQuoteProcessed(quote.id)
                true
            } else {
                AppLogger.wallet.error("Failed to mint NPC quote ${quote.id}", error)
                false
            }
        } finally {
            npcQuotesInFlight -= quote.id
        }
    }

    private fun markNPCQuoteProcessed(quoteId: String) = lane.change {
        walletStore.saveProcessedNPCQuotes((walletStore.loadProcessedNPCQuotes() + quoteId).distinct().sorted())
    }
}
