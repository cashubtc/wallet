package com.cashu.me.Core.Rails

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Only the BDK adapter may import BDK (docs/product/onchain-wallet.md §3):
 * screens and the rails see `OnchainWalletService`, so leaving the on-chain
 * rail out, or replacing BDK, never touches them. A new `org.bitcoindevkit`
 * import anywhere else fails here instead of relying on a reviewer.
 */
class BdkImportGuardTest {
    @Test
    fun `only Bdk files import org bitcoindevkit`() {
        val offenders = importingFiles().filterNot { it.name.startsWith("Bdk") }
        assertTrue(
            "Only the Bdk* adapter in Core/Rails/Onchain may import BDK; go through OnchainWalletService. " +
                "Offenders: ${offenders.map { it.relativeTo(mainRoot).invariantSeparatorsPath }}",
            offenders.isEmpty(),
        )
    }

    @Test
    fun `the adapter lives in Core Rails Onchain`() {
        // Guards the scan itself: a broken path or pattern would pass the test above by finding nothing.
        assertEquals(
            listOf("Core/Rails/Onchain/BdkOnchainWalletService.kt"),
            importingFiles().map { it.relativeTo(mainRoot).invariantSeparatorsPath }.sorted(),
        )
    }

    private val mainRoot: File =
        sequenceOf(File("src/main/java/com/cashu/me"), File("app/src/main/java/com/cashu/me"))
            .firstOrNull { it.isDirectory }
            ?: error("cannot locate the main source root")

    private fun importingFiles(): List<File> =
        mainRoot.walkTopDown()
            .filter { it.isFile && (it.extension == "kt" || it.extension == "java") }
            .filter { file -> BDK_REFERENCE.containsMatchIn(file.readText()) }
            .toList()

    private companion object {
        // An import or a fully qualified use: both reach BDK directly.
        val BDK_REFERENCE = Regex("""\borg\.bitcoindevkit\b""")
    }
}

/** Keys and descriptors never reach a log line, whatever an error quotes. */
class OnchainLogRedactionTest {
    @Test
    fun `extended keys and descriptors are redacted`() {
        val descriptor = "wpkh(xprv9s21ZrQH143K3GJpoapnV8SFfukcVBSfeCficPSGfubmSFDxo1kuHnLisriDvSnRRuL2Qrg5ggqHKNVpxR86QEC8w35uxmGoggxtQTPvfUu/84'/0'/0'/0/*)"
        val safe = com.cashu.me.Core.AppLogger.privacySafeMessage("Descriptor error: $descriptor")
        assertTrue(safe, !safe.contains("xprv9s21"))
        val pub = com.cashu.me.Core.AppLogger.privacySafeMessage("tpubD6NzVbkrYhZ4XgiXtGrdW5XDAPFCL9h7we1vwNCpn8tGbBcgfVYjXyhWo4E1xkh56hjod1RhGjxbaTLV3X4FyWuejifB9jusQ46QzG87VKp")
        assertTrue(pub, !pub.contains("tpubD6"))
    }
}
