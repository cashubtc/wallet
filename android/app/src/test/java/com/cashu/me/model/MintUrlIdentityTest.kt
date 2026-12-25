package com.cashu.me.model

import com.cashu.me.mints.normalizeUserMintUrl
import org.junit.Assert.*
import org.junit.Test

class MintUrlIdentityTest {
    @Test fun identityNormalizesAuthorityWithoutMergingDistinctMints() {
        assertEquals(MintUrlIdentity.comparisonKey("HTTPS://MINT.EXAMPLE/Case/"), MintUrlIdentity.comparisonKey("https://mint.example/Case"))
        assertNotEquals(MintUrlIdentity.comparisonKey("https://mint.example/Case"), MintUrlIdentity.comparisonKey("https://mint.example/case"))
        assertNotEquals(MintUrlIdentity.comparisonKey("http://mint.example"), MintUrlIdentity.comparisonKey("https://mint.example"))
        assertNotEquals(MintUrlIdentity.comparisonKey("https://mint.example?q=A"), MintUrlIdentity.comparisonKey("https://mint.example?q=a"))
    }

    @Test fun identityPreservesEscapedPathsAndPorts() {
        assertEquals("https://mint.example:8443/Mint%2FOne", MintUrlIdentity.comparisonKey("https://MINT.EXAMPLE:8443/Mint%2FOne/"))
        assertNull(MintUrlIdentity.comparisonKey("  "))
    }

    @Test fun validationAllowsCleartextOnlyForExplicitLocalTestPolicy() {
        assertNotNull(MintUrlIdentity.validationError("http://localhost"))
        assertNull(MintUrlIdentity.validationError("http://localhost", true))
        assertNotNull(MintUrlIdentity.validationError("http://mint.example", true))
        assertEquals("https://mint.example/Case", MintUrlIdentity.withDefaultScheme(" mint.example/Case/ "))
        assertEquals("mint.example/Case", MintUrlIdentity.display("HTTPS://mint.example/Case/"))
    }

    @Test fun aUrlWithAnotherSchemeIsRejectedInsteadOfBecomingAnHttpsHost() {
        // "ftp://nope" used to become "https://ftp://nope": a valid HTTPS URL
        // whose host is "ftp", so the wallet tried to add it as a mint.
        assertEquals("ftp://nope", MintUrlIdentity.withDefaultScheme("ftp://nope"))
        assertNotNull(MintUrlIdentity.validationError(MintUrlIdentity.withDefaultScheme("ftp://nope")))
        assertNotNull(MintUrlIdentity.validationError(MintUrlIdentity.withDefaultScheme("cashu://mint.example")))
        assertNull(normalizeUserMintUrl("wss://mint.example"))
        // A bare host with a port still gets the default scheme.
        assertEquals("https://mint.example:8443", MintUrlIdentity.withDefaultScheme("mint.example:8443"))
    }

    @Test fun aMistypedSchemeIsRejectedInsteadOfBecomingTheHost() {
        // Without "://" these got https:// put in front, and the host read as "https".
        for (typo in listOf("https:/mint.example", "https//mint.example", "HTTP:/mint.example", "https:mint.example")) {
            assertNull(typo, normalizeUserMintUrl(typo))
            assertNull(typo, com.cashu.me.ui.restore.normalizeMintUrl(typo))
        }
        assertEquals("https://mint.example", normalizeUserMintUrl("mint.example"))
        assertEquals("https://mint.example", com.cashu.me.ui.restore.normalizeMintUrl("mint.example/"))
        assertEquals("http://mint.example", com.cashu.me.ui.restore.normalizeMintUrl("http://mint.example"))
    }
}
