package com.cashu.me.mints

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MintUrlInputTest {
    @Test
    fun normalizeUserMintUrlAddsHttpsAndTrimsSlashAndQuotes() {
        assertEquals("https://mint.example.com/path", normalizeUserMintUrl(" 'mint.example.com/path/' "))
    }

    @Test
    fun normalizeUserMintUrlRejectsHttpAndMalformedUrls() {
        assertNull(normalizeUserMintUrl("http://mint.example.com"))
        assertNull(normalizeUserMintUrl("not a url"))
    }

    @Test
    fun normalizeUserMintUrlRejectsMalformedOrMissingHosts() {
        assertNull(normalizeUserMintUrl("https:///mint.example.com"))
        assertNull(normalizeUserMintUrl("https://"))
        assertNull(normalizeUserMintUrl("https://mint example.com"))
        assertNull(normalizeUserMintUrl("https://[not-an-ipv6-address]"))
    }

    @Test
    fun mintUrlCandidatesParsesClipboardSeparatorsAndDeduplicates() {
        assertEquals(
            listOf("https://mint.one", "https://mint.two/path"),
            mintUrlCandidates("mint.one, https://mint.two/path/; mint.one\nhttp://insecure.example"),
        )
    }

    @Test
    fun mintUrlCandidatesTakeLocalTestMintsOnlyWhereTypingDoes() {
        val local = "http://10.0.2.2:3342/some/path"
        assertEquals(emptyList<String>(), mintUrlCandidates(local))
        assertEquals(
            listOf("http://10.0.2.2:3342/some/path"),
            mintUrlCandidates(local, allowCleartextLocalTestMints = true),
        )
    }

    @Test
    fun shortenMintUrlRemovesSchemeAndTrailingSlash() {
        assertEquals("mint.example.com/path", shortenMintUrl("https://mint.example.com/path/"))
    }
}
