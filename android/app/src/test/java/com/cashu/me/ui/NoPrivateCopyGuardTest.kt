package com.cashu.me.ui

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The two places money sits are Spending and Savings
 * (docs/product/onchain-wallet.md §1): user-facing text never calls a payment
 * "Private" or "non-private". Fails on any string literal under `ui/` that
 * contains "Private". Identifiers, comments and template expressions are not
 * text a user sees, so they are ignored.
 */
class NoPrivateCopyGuardTest {
    @Test
    fun `no user-facing string in ui says Private`() {
        val offenders = sources().flatMap { (path, text) ->
            stringLiterals(text)
                .filter { "Private" in it.withoutTemplates() }
                .filterNot { it in Allowed }
                .map { "$path: \"$it\"" }
        }
        assertTrue(
            "User-facing text names the sources Spending and Savings, never Private. Offenders:\n" +
                offenders.joinToString("\n"),
            offenders.isEmpty(),
        )
    }

    @Test
    fun `the scan sees the ui's strings`() {
        val literals = sources().sumOf { (_, text) -> stringLiterals(text).size }
        assertTrue("expected to find string literals under ui/, found $literals", literals > 1_000)
        // It would catch the old switch's label.
        assertTrue(stringLiterals("""val a = "Private" // "Private" in a comment""").single() == "Private")
        assertTrue(stringLiterals("""/* "Private" */ val b = isPrivate""").isEmpty())
    }

    private val uiRoot: File =
        sequenceOf(File("src/main/java/com/cashu/me/ui"), File("app/src/main/java/com/cashu/me/ui"))
            .firstOrNull { it.isDirectory }
            ?: error("cannot locate the ui source root")

    private fun sources(): List<Pair<String, String>> =
        uiRoot.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .map { it.relativeTo(uiRoot).path to it.readText() }
            .toList()

    /** The contents of every string literal in [source], comments removed first. */
    private fun stringLiterals(source: String): List<String> {
        val code = source.replace(BLOCK_COMMENT, "").replace(LINE_COMMENT, "")
        val raw = RAW_STRING.findAll(code).map { it.groupValues[1] }.toList()
        val rest = code.replace(RAW_STRING, "")
        return raw + STRING.findAll(rest).map { it.groupValues[1] }.toList()
    }

    private fun String.withoutTemplates(): String = replace(TEMPLATE, "")

    private companion object {
        /**
         * Not the payment taxonomy: the name of a key type (a Nostr or P2PK
         * private key, which must be called what it is) and the onboarding
         * headline about ecash itself.
         */
        val Allowed = setOf(
            "Copy Private Key",
            "Reveal Private Key",
            "Nostr Private Key",
            "Private key",
            "Private cash.\\nIn your pocket.",
        )

        val BLOCK_COMMENT = Regex("""/\*.*?\*/""", RegexOption.DOT_MATCHES_ALL)

        // A `//` outside a string: not preceded by ':' (URLs in strings stay).
        val LINE_COMMENT = Regex("""(?<![:"])//[^\n]*""")
        val RAW_STRING = Regex("\"\"\"(.*?)\"\"\"", RegexOption.DOT_MATCHES_ALL)
        val STRING = Regex(""""((?:\\.|[^"\\\n])*)"""")
        val TEMPLATE = Regex("""\$\{[^}]*\}""")
    }
}
