package com.cashu.me.ui.onboarding

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FirstMintUrlDraftTest {
    @Test
    fun validUrlIsNormalizedAndStaged() {
        val result = FirstMintUrlDraft(" 'mint.example.com/path/' ").stage(emptyList())

        assertEquals("https://mint.example.com/path", result.stagedUrl)
        assertEquals(FirstMintUrlDraft(), result.draft)
    }

    @Test
    fun malformedHostIsRejectedWithoutStaging() {
        val result = FirstMintUrlDraft("https:///missing-host").stage(emptyList())

        assertNull(result.stagedUrl)
        assertEquals(InvalidFirstMintUrlMessage, result.draft.error)
        assertEquals("https:///missing-host", result.draft.input)
    }

    @Test
    fun normalizedDuplicateIsRejectedWithoutStaging() {
        val result = FirstMintUrlDraft("MINT.EXAMPLE.COM/").stage(
            existingUrls = listOf("https://mint.example.com"),
        )

        assertNull(result.stagedUrl)
        assertEquals("That mint is already in the list.", result.draft.error)
    }

    @Test
    fun validationErrorRemainsUntilInputActuallyChanges() {
        val rejected = FirstMintUrlDraft("not a url").stage(emptyList()).draft

        assertEquals(InvalidFirstMintUrlMessage, rejected.error)
        assertEquals(InvalidFirstMintUrlMessage, rejected.updateInput("not a url").error)
        assertNull(rejected.updateInput("mint.example.com").error)
    }

    @Test
    fun localTestMintFollowsTheBuildPolicy() {
        val local = "http://10.0.2.2:3342"

        val release = FirstMintUrlDraft(local).stage(emptyList())
        assertNull(release.stagedUrl)
        assertEquals(InvalidFirstMintUrlMessage, release.draft.error)

        val testBuild = FirstMintUrlDraft(local).stage(
            existingUrls = emptyList(),
            allowCleartextLocalTestMints = true,
        )
        assertEquals(local, testBuild.stagedUrl)
    }

    @Test
    fun remoteCleartextMintStaysRejectedEvenWhenLocalTestMintsAreAllowed() {
        val result = FirstMintUrlDraft("http://insecure.example").stage(
            existingUrls = emptyList(),
            allowCleartextLocalTestMints = true,
        )

        assertNull(result.stagedUrl)
    }
}
