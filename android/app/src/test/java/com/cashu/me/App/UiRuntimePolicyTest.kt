package com.cashu.me.App

import com.cashu.me.mints.normalizeUserMintUrl
import com.cashu.me.model.MintUrlIdentity
import com.cashu.me.ui.onboarding.FirstMintUrlDraft
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Debug builds may add a local `http://` test mint on a loopback host; release builds never. */
class UiRuntimePolicyTest {
    @Test
    fun `release builds are https only`() {
        val release = UiRuntimePolicy.production(debugBuild = false)
        assertFalse(release.allowCleartextLocalTestMints)
        assertNull(normalizeUserMintUrl("http://127.0.0.1:3350", release.allowCleartextLocalTestMints))
        assertNull(FirstMintUrlDraft("http://127.0.0.1:3350").stage(emptyList(), release.allowCleartextLocalTestMints).stagedUrl)
    }

    @Test
    fun `debug builds accept cleartext on loopback hosts only`() {
        val debug = UiRuntimePolicy.production(debugBuild = true)
        assertTrue(debug.allowCleartextLocalTestMints)
        for (url in listOf("http://127.0.0.1:3350", "http://localhost:3338", "http://10.0.2.2:3338")) {
            assertNull(url, MintUrlIdentity.validationError(url, debug.allowCleartextLocalTestMints))
            assertNotNull(url, normalizeUserMintUrl(url, debug.allowCleartextLocalTestMints))
        }
        assertEquals(
            "http://127.0.0.1:3350",
            FirstMintUrlDraft("http://127.0.0.1:3350").stage(emptyList(), debug.allowCleartextLocalTestMints).stagedUrl,
        )
        // Any other host still needs HTTPS.
        assertNull(normalizeUserMintUrl("http://mint.example.com", debug.allowCleartextLocalTestMints))
        assertNull(normalizeUserMintUrl("http://192.168.1.20:3338", debug.allowCleartextLocalTestMints))
    }

    @Test
    fun `the shipped policy follows the build type`() {
        assertEquals(com.cashu.me.BuildConfig.DEBUG, UiRuntimePolicy.Production.allowCleartextLocalTestMints)
    }

    @Test
    fun `Savings is on by default in the app and off in deterministic UI tests`() {
        assertTrue(UiRuntimePolicy.production(debugBuild = false).savingsOnByDefault)
        assertTrue(UiRuntimePolicy.production(debugBuild = true).savingsOnByDefault)
        assertFalse(UiRuntimePolicy.DeterministicTest.savingsOnByDefault)
        assertFalse(UiRuntimePolicy.DeterministicTest.syncOnchainRail)
    }
}
