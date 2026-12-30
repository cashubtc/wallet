package com.cashu.me.ui.send

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Send never branches on a rail and never calls one (docs/product/onchain-wallet.md
 * §7): it asks `PaymentRouter` for a plan, shows the selected quote through
 * the rail's own review, and pays it with `router.pay`. A Send file that
 * reaches for the on-chain rail or BDK directly fails here instead of relying
 * on a reviewer.
 */
class SendRailGuardTest {
    @Test
    fun `no Send screen references the on-chain rail or BDK`() {
        val offenders = sendFiles().flatMap { file ->
            val code = file.readText().replace(BLOCK_COMMENT, "").replace(LINE_COMMENT, "")
            FORBIDDEN.filter { it.containsMatchIn(code) }.map { "${file.relativeTo(sendRoot).invariantSeparatorsPath}: ${it.pattern}" }
        }
        assertTrue(
            "Send screens go through PaymentRouter, not a rail (onchain-wallet.md §7). Offenders: $offenders",
            offenders.isEmpty(),
        )
    }

    @Test
    fun `the scan reads the Send screens`() {
        // Guards the scan itself: a broken path would pass the test above by finding nothing.
        val names = sendFiles().map { it.name }.toSet()
        assertTrue(names.toString(), "UnifiedSendScreen.kt" in names)
        assertTrue(FORBIDDEN.first().containsMatchIn("val rail: OnchainPaymentRail"))
        assertTrue(FORBIDDEN.any { it.containsMatchIn("rails?.onchain") })
    }

    private val sendRoot: File =
        sequenceOf(File("src/main/java/com/cashu/me/ui/send"), File("app/src/main/java/com/cashu/me/ui/send"))
            .firstOrNull { it.isDirectory }
            ?: error("cannot locate the ui/send source root")

    private fun sendFiles(): List<File> =
        sendRoot.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()

    private companion object {
        val FORBIDDEN = listOf(
            Regex("""\bOnchainPaymentRail\b"""),
            // The rail on LocalPaymentRails, not the `com.cashu.me.rails.onchain` package.
            Regex("""(?<![\w.])rails\??\.onchain\b"""),
            Regex("""\bBdkOnchain"""),
            Regex("""org\.bitcoindevkit"""),
        )
        val BLOCK_COMMENT = Regex("""/\*.*?\*/""", RegexOption.DOT_MATCHES_ALL)
        val LINE_COMMENT = Regex("""//[^\n]*""")
    }
}
