package com.cashu.me.ui.onboarding

import com.cashu.me.mints.normalizeUserMintUrl

internal const val InvalidFirstMintUrlMessage = "That doesn't look like a mint URL."

internal data class FirstMintUrlDraft(
    val input: String = "",
    val error: String? = null,
) {
    fun updateInput(value: String): FirstMintUrlDraft =
        if (value == input) this else copy(input = value, error = null)

    /**
     * [allowCleartextLocalTestMints] follows the build's runtime policy, so
     * onboarding accepts the same URLs as the Mints tab: http only for local
     * test mints in builds that allow them, https everywhere else.
     */
    fun stage(
        existingUrls: Collection<String>,
        allowCleartextLocalTestMints: Boolean = false,
    ): FirstMintUrlStage {
        val normalized = normalizeUserMintUrl(input, allowCleartextLocalTestMints)
            ?: return FirstMintUrlStage(
                draft = copy(error = InvalidFirstMintUrlMessage),
            )
        if (existingUrls.any { it.equals(normalized, ignoreCase = true) }) {
            return FirstMintUrlStage(
                draft = copy(error = "That mint is already in the list."),
            )
        }
        return FirstMintUrlStage(
            draft = FirstMintUrlDraft(),
            stagedUrl = normalized,
        )
    }
}

internal data class FirstMintUrlStage(
    val draft: FirstMintUrlDraft,
    val stagedUrl: String? = null,
)
