package com.cashu.me.rails.move

import com.cashu.me.model.MintInfo
import com.cashu.me.model.SavingsMoveRecord
import com.cashu.me.quotes.largestPayableMeltAmount
import com.cashu.me.rails.RailPaymentResult
import com.cashu.me.rails.RailQuote
import com.cashu.me.rails.RailQuoteRequest
import com.cashu.me.rails.RailQuoteResult
import com.cashu.me.rails.cashu.CashuPaymentRail
import com.cashu.me.rails.onchain.OnchainNetwork
import com.cashu.me.requests.PaymentRequestParser
import com.cashu.me.storage.WalletStore
import com.cashu.me.wallet.WalletManager

/**
 * The mints as the wallet holds them, and the ecash rail's melt (iOS
 * `WalletSavingsMoveMints`): quotes and payouts go through [cashu] exactly as
 * Send's do, so its quote validation and fee re-check always apply.
 */
class WalletSavingsMoveMints(
    private val walletManager: WalletManager,
    private val cashu: CashuPaymentRail,
    private val mintNetwork: (String) -> OnchainNetwork?,
) : SavingsMoveMints {
    override val mints: List<MintInfo> get() = walletManager.state.value.mints
    override val activeMintUrl: String? get() = walletManager.state.value.activeMint?.url

    override fun network(mintUrl: String): OnchainNetwork? = mintNetwork(mintUrl)

    override suspend fun createDepositQuote(
        mintUrl: String,
        onCreated: (quoteId: String, address: String) -> Unit,
    ): DepositQuote {
        val quote = walletManager.createOnchainDepositQuote(mintUrl) {
            onCreated(it.id, PaymentRequestParser.normalizeBitcoinRequest(it.request))
        }
        return DepositQuote(quote.id, PaymentRequestParser.normalizeBitcoinRequest(quote.request))
    }

    override suspend fun quoteMelt(request: RailQuoteRequest): RailQuoteResult = cashu.quote(request)

    override suspend fun maxMelt(address: String, mintUrl: String, balance: Long): Long? =
        largestPayableMeltAmount(balance) { candidate ->
            walletManager.createMeltQuote(request = address, amountSats = candidate, preferredMintURL = mintUrl)
        }?.amount

    override suspend fun payMelt(quote: RailQuote): RailPaymentResult = cashu.pay(quote)
}

/** The wallet's store of move records. */
class WalletSavingsMoveStore(private val walletStore: WalletStore) : SavingsMoveStore {
    override fun load(): List<SavingsMoveRecord> = walletStore.loadSavingsMoves()
    override fun save(records: List<SavingsMoveRecord>) = walletStore.saveSavingsMoves(records)
}
