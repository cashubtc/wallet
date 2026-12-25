package com.cashu.me.requests

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TokenParserTest {
    @Test
    fun extractingATokenStripsCashuSchemesAndWhitespace() {
        assertEquals("cashuAabc", TokenParser.extractToken("  cashu:cashuAabc  "))
        assertEquals("cashuBabc", TokenParser.extractToken("cashu://cashuBabc"))
        assertEquals("CASHUCabc", TokenParser.extractToken("CASHU:CASHUCabc"))
    }

    @Test
    fun tokenRecognitionIsCaseInsensitiveAndRejectsOtherPayloads() {
        assertEquals("CASHUAabc", TokenParser.extractToken("cashu://CASHUAabc"))
        assertEquals("cashuBabc", TokenParser.extractToken("cashuBabc"))
        assertNull(TokenParser.extractToken("lnbc1invoice"))
        assertNull(TokenParser.extractToken("creqArequest"))
    }

    @Test
    fun malformedTokenMessageExplainsUnsupportedPrefixes() {
        assertNull(TokenParser.malformedTokenMessage(""))
        assertNull(TokenParser.malformedTokenMessage("cashu:cashuAabc"))
        assertEquals(
            "Token must start with cashuA, cashuB, or cashuC.",
            TokenParser.malformedTokenMessage("not-a-token"),
        )
    }
}
