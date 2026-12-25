package com.cashu.me.Core

import com.cashu.me.Core.CDK.MintQuoteGateway
import com.cashu.me.Core.WalletAreaFixture.Companion.MintUrl
import com.cashu.me.Core.WalletAreaFixture.Companion.withArea
import com.cashu.me.Models.CashuRequest
import com.cashu.me.Models.MintQuoteInfo
import com.cashu.me.Models.PaymentMethodKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class StoredQuoteReaderTest {
    @Test
    fun `a request shows the quote it was made with`() = withArea {
        val quote = gateway.createMintQuote(21, PaymentMethodKind.Bolt11, MintUrl)
        val request = CashuRequest(id = "request", encoded = "creqA", quoteId = quote.id)

        assertEquals(quote, StoredQuoteReader(gateway, gateway).requestMintQuoteSnapshot(request))
    }

    @Test
    fun `a quote that cannot be read leaves the sheet without it`() = withArea {
        val unreadable = object : MintQuoteGateway by gateway {
            override suspend fun storedMintQuote(quoteId: String): MintQuoteInfo? = error("The database is busy.")
        }
        val request = CashuRequest(id = "request", encoded = "creqA", quoteId = "quote")

        assertNull(StoredQuoteReader(unreadable, gateway).requestMintQuoteSnapshot(request))
    }
}
