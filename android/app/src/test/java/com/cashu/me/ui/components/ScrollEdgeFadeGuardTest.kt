package com.cashu.me.ui.components

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Android recreates no iOS visual effect with custom drawing: where content
 * meets a bar or fixed buttons it uses Material's sign (`scrollEndDivider`), or
 * none (DESIGN-ANDROID.md, the charter). `scrollEdgeFade` is the iOS scroll
 * mask drawn by hand, so a new call fails here instead of relying on a
 * reviewer. The uses that predate the rule are allowed until they are settled
 * on their own.
 */
class ScrollEdgeFadeGuardTest {
    @Test
    fun `no screen adds a hand-drawn scroll edge fade`() {
        val calls = fadeCallsByFile()
        val offenders = calls.filter { (path, count) -> count > (ALLOWED[path] ?: 0) }

        assertTrue(
            "Don't draw an iOS-style scroll edge fade on Android: use Material's sign " +
                "(scrollEndDivider under fixed buttons) or none. See DESIGN-ANDROID.md, the charter. " +
                "Offenders: $offenders",
            offenders.isEmpty(),
        )
    }

    @Test
    fun `the scan finds the fades it allows`() {
        // Guards the scan itself: a broken path or pattern would pass the test above by finding nothing.
        assertEquals(ALLOWED, fadeCallsByFile())
    }

    private val sourceRoot: File =
        sequenceOf(File("src/main/java/com/cashu/me"), File("app/src/main/java/com/cashu/me"))
            .firstOrNull { it.isDirectory }
            ?: error("cannot locate the source root")

    /** How many fade calls each file makes, comments removed, by path under `com/cashu/me/`. */
    private fun fadeCallsByFile(): Map<String, Int> =
        sourceRoot.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .map { file ->
                val code = file.readText().replace(BLOCK_COMMENT, "").replace(LINE_COMMENT, "")
                file.relativeTo(sourceRoot).invariantSeparatorsPath to FADE_CALL.findAll(code).count()
            }
            .filter { (_, count) -> count > 0 }
            .toMap()

    private companion object {
        /** The fades that predate the rule (DESIGN-ANDROID.md, the charter). */
        val ALLOWED = mapOf(
            "ui/home/HomeScreen.kt" to 1,
            "ui/restore/RestoreWalletFlow.kt" to 3,
        )

        // A call, not the `fun Modifier.scrollEdgeFade(` declaration.
        val FADE_CALL = Regex("""(?<!fun Modifier)\.(scrollEdgeFade|listEdgeFade|scrollEndFade)\(""")
        val BLOCK_COMMENT = Regex("""/\*.*?\*/""", RegexOption.DOT_MATCHES_ALL)
        val LINE_COMMENT = Regex("""//[^\n]*""")
    }
}
