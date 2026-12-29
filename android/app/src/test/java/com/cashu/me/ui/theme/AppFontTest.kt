package com.cashu.me.ui.theme

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Guards the shipped font binaries.
 *
 * The failure this exists to prevent is silent. Both families are published in
 * more than one build, and some builds strip the OpenType tables. Swap one in
 * and nothing errors, but `withMonoDigits()` stops resolving, digits lose their
 * fixed advance, and every amount column in the wallet starts jittering as
 * values change.
 *
 * So rather than measuring rendered text, which needs a device, this reads the
 * font tables directly and asserts the features are actually present.
 *
 * It also pins the metrics the amount lockup aligns against. The unit sits on
 * the value's cap line; if `capHeightRatio` drifts from the shipped face the
 * lockup mis-aligns with nothing to indicate why.
 */
class AppFontTest {

    private fun fontFile(name: String): File =
        sequenceOf(File("src/main/res/font/$name"), File("app/src/main/res/font/$name"))
            .firstOrNull { it.exists() }
            ?: error("Font $name is missing from res/font — the bundle is incomplete")

    // -- Minimal TTF table reader. Enough to read the feature list and metrics,
    //    and no dependency to add for it.

    private class Ttf(val bytes: ByteArray) {
        private fun u16(o: Int) = ((bytes[o].toInt() and 0xFF) shl 8) or (bytes[o + 1].toInt() and 0xFF)
        private fun s16(o: Int) = u16(o).toShort().toInt()
        private fun u32(o: Int) = (u16(o).toLong() shl 16) or u16(o + 2).toLong()

        private val tables: Map<String, Int> = buildMap {
            repeat(u16(4)) { i ->
                val rec = 12 + i * 16
                val tag = String(bytes, rec, 4, Charsets.ISO_8859_1)
                put(tag, u32(rec + 8).toInt())
            }
        }

        val unitsPerEm: Int get() = u16(tables.getValue("head") + 18)
        val capHeightRatio: Float get() = s16(tables.getValue("OS/2") + 88) / unitsPerEm.toFloat()
        val xHeightRatio: Float get() = s16(tables.getValue("OS/2") + 86) / unitsPerEm.toFloat()
        val ascentRatio: Float get() = s16(tables.getValue("hhea") + 4) / unitsPerEm.toFloat()

        /** The vertical centre of [char]'s outline (default instance), as a fraction of the em. */
        fun glyphMidRatio(char: Char): Float {
            val glyph = glyphId(char.code)
            val loca = tables.getValue("loca")
            val longOffsets = s16(tables.getValue("head") + 50) == 1
            val offset = if (longOffsets) u32(loca + glyph * 4).toInt() else u16(loca + glyph * 2) * 2
            val header = tables.getValue("glyf") + offset
            return (s16(header + 4) + s16(header + 8)) / 2f / unitsPerEm
        }

        fun hasGlyph(char: Char): Boolean = runCatching { glyphId(char.code) }.getOrDefault(0) != 0

        /** Looks [code] up in the format 4 (Unicode BMP) character map. */
        private fun glyphId(code: Int): Int {
            val cmap = tables.getValue("cmap")
            val subtable = (0 until u16(cmap + 2))
                .map { cmap + u32(cmap + 4 + it * 8 + 4).toInt() }
                .first { u16(it) == 4 }
            val segments = u16(subtable + 6) / 2
            val ends = subtable + 14
            val starts = ends + segments * 2 + 2
            val deltas = starts + segments * 2
            val rangeOffsets = deltas + segments * 2
            val segment = (0 until segments).first { code <= u16(ends + it * 2) }
            require(code >= u16(starts + segment * 2)) { "No glyph for U+${code.toString(16)}" }
            val delta = s16(deltas + segment * 2)
            val rangeOffset = u16(rangeOffsets + segment * 2)
            if (rangeOffset == 0) return (code + delta) and 0xFFFF
            val index = rangeOffsets + segment * 2 + rangeOffset + (code - u16(starts + segment * 2)) * 2
            return (u16(index) + delta) and 0xFFFF
        }

        /** Every feature tag registered in a layout table. */
        fun features(table: String): Set<String> {
            val base = tables[table] ?: return emptySet()
            val list = base + u16(base + 6)
            return (0 until u16(list)).mapTo(mutableSetOf()) { i ->
                String(bytes, list + 2 + i * 6, 4, Charsets.ISO_8859_1)
            }
        }

        /** Variable-font axis tags. */
        fun axes(): Set<String> {
            val base = tables["fvar"] ?: return emptySet()
            val arrayOffset = u16(base + 4)
            val count = u16(base + 8)
            val size = u16(base + 10)
            return (0 until count).mapTo(mutableSetOf()) { i ->
                String(bytes, base + arrayOffset + i * size, 4, Charsets.ISO_8859_1)
            }
        }
    }

    private val sans get() = Ttf(fontFile("inter.ttf").readBytes())
    private val mono get() = Ttf(fontFile("geist_mono.ttf").readBytes())

    @Test
    fun `Inter ships tabular figures`() {
        assertTrue(
            "inter.ttf has no 'tnum' feature, so withMonoDigits() will silently no-op and " +
                "every amount column will jitter. Ship the GitHub release TTF instead.",
            "tnum" in sans.features("GSUB"),
        )
    }

    /**
     * Amounts are drawn in one face. Without its own Bitcoin sign the system
     * would pick one from another font, a different one per device.
     */
    @Test
    fun `Inter ships the Bitcoin sign`() {
        assertTrue("inter.ttf has no U+20BF", sans.hasGlyph('\u20BF'))
    }

    /**
     * The slashed zero is reached through `ss09`, not the standard `zero`
     * feature, which Geist Mono does not ship. [TextStyle.withSlashedZero]
     * depends on that being true of the bundled file. If a future release adds
     * a real `zero` feature this fails, and the helper should switch to it.
     */
    @Test
    fun `the mono face ships its slashed zero as ss09`() {
        assertTrue("geist_mono.ttf has no 'ss09'", "ss09" in mono.features("GSUB"))
        assertFalse("geist_mono.ttf now has 'zero', prefer it over ss09", "zero" in mono.features("GSUB"))
    }

    /**
     * The text and display cuts are two settings of one file's `opsz` axis. A
     * static build, or one without the axis, would draw both the same.
     */
    @Test
    fun `Inter varies on weight and optical size`() {
        assertEquals(setOf("wght", "opsz"), sans.axes())
        assertEquals(setOf("wght"), mono.axes())
    }

    /**
     * Pins the metrics [CashuFonts.App] declares. The cap-aligned unit in the
     * amount lockup is computed from these; a drift here mis-aligns it silently.
     */
    @Test
    fun `declared metrics match the shipped face`() {
        assertEquals(CashuFonts.App.capHeightRatio, sans.capHeightRatio, 0.001f)
        assertEquals(CashuFonts.App.ascentRatio, sans.ascentRatio, 0.001f)
    }

    /**
     * Pins [CashuFonts.asteriskDropRatio]: how far private mode's asterisks
     * drop for their centre to meet the digits' centre (half the cap height).
     */
    @Test
    fun `declared asterisk drop matches the shipped face`() {
        val drop = sans.glyphMidRatio('*') - sans.capHeightRatio / 2f
        assertEquals(CashuFonts.App.asteriskDropRatio, drop, 0.01f)
    }
}
