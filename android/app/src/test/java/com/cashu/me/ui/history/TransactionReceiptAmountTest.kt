package com.cashu.me.ui.history

import com.cashu.me.format.AmountDisplayContext
import com.cashu.me.format.AmountDisplayPrimary
import com.cashu.me.format.AmountFormatter
import com.cashu.me.format.PriceState
import com.cashu.me.format.displayMintUnitAmount
import com.cashu.me.model.TransactionKind
import com.cashu.me.model.TransactionStatus
import com.cashu.me.model.TransactionType
import com.cashu.me.model.WalletTransaction
import com.cashu.me.settings.SettingsState
import org.junit.Assert.assertEquals
import org.junit.Test

class TransactionReceiptAmountTest {
    @Test
    fun lightningReceiptUsesHomeFiatPreference() {
        val transaction = WalletTransaction(
            id = "lightning-receive",
            amount = 1,
            type = TransactionType.Incoming,
            kind = TransactionKind.Lightning,
            dateEpochMillis = 0,
            status = TransactionStatus.Completed,
        )
        val settings = SettingsState(
            useBitcoinSymbol = false,
            showFiatBalance = true,
            amountDisplayPrimary = "sats",
            homeBalancePrimary = "fiat",
        )

        val display = AmountFormatter().displayMintUnitAmount(
            amount = transaction.amount,
            unit = transaction.unit,
            display = AmountDisplayContext.of(settings, PriceState(btcPrice = 20_000.0), settings.homeBalancePrimary),
        )

        assertEquals("<$0.01", display.primary)
        assertEquals("1 sat", display.secondary)
        assertEquals(AmountDisplayPrimary.Fiat, display.effectivePrimary)
    }
}
