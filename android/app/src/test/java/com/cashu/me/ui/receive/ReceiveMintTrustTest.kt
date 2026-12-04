package com.cashu.me.ui.receive

import com.cashu.me.Models.MintInfo
import com.cashu.me.Models.TokenInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReceiveMintTrustTest {
    @Test
    fun unknownMintShowsWarning() {
        val trust = receiveMintTrust(
            mintUrl = "https://new-mint.example/path/",
            knownMintUrls = listOf("https://trusted.example"),
        )

        assertTrue(trust.showWarning)
        assertEquals("new-mint.example", trust.host)
    }

    @Test
    fun knownMintSkipsWarning() {
        val trust = receiveMintTrust(
            mintUrl = " HTTPS://MINT.EXAMPLE.COM/wallet/ ",
            knownMintUrls = listOf("https://mint.example.com/wallet"),
        )

        assertFalse(trust.showWarning)
        assertEquals("mint.example.com", trust.host)
    }

    @Test
    fun theReceivePageKnowsTheMintIsNewFromTheTokenAloneBeforeAnyFee() {
        // All the page has on its first frame: the parsed token and the wallet's
        // mints. The fee preview isn't an input, so the notice can't wait for it.
        val token = TokenParseOutcome.Ok(
            token = "cashuAfixture",
            info = TokenInfo(amount = 2_100, mint = "https://new-mint.example/Bitcoin", unit = "sat", memo = null, proofCount = 1),
        )
        val wallet = listOf(MintInfo(url = "https://trusted.example"))

        val trust = receiveMintTrust(token, wallet)
        assertTrue(trust!!.showWarning)
        assertEquals("new-mint.example", trust.host)

        val known = receiveMintTrust(token, wallet + MintInfo(url = "https://NEW-MINT.example/Bitcoin/"))
        assertFalse(known!!.showWarning)

        assertNull(receiveMintTrust(TokenParseOutcome.Invalid("Not a Cashu token"), wallet))
    }

    @Test
    fun mintHostIsNormalizedForTrustCopy() {
        assertEquals(
            "mint.example.com",
            normalizedMintHost("HTTPS://user@Mint.Example.COM.:443/nuts/path/"),
        )
        assertEquals(
            "mint.example.com",
            normalizedMintHost("Mint.Example.COM/nuts/path/"),
        )
    }
}
