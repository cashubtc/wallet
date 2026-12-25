package com.cashu.me.App

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A file's folder is its package, and the wallet's logic knows nothing of the
 * screens. The compiler accepts both mistakes, so these tests look for them.
 */
class PackageLayoutTest {
    @Test
    fun `every file is in the folder of its package`() {
        val files = sourceSets().flatMap { root ->
            kotlinFiles(root).map { root to it }
        }
        assertTrue("expected to find the app's sources, found ${files.size}", files.size >= 600)

        val offenders = files.mapNotNull { (root, file) ->
            val folder = file.parentFile.relativeTo(root).path.replace(File.separatorChar, '.')
            val declared = PACKAGE.find(file.readText())?.groupValues?.get(1)
            file.path.takeIf { declared != folder }
        }
        assertEquals("Move the file to its package's folder, or correct the package", emptyList<String>(), offenders)
    }

    @Test
    fun `only the screens and the app itself use Compose or the ui packages`() {
        val main = File(sourceDirectory(), "main/java")
        val (allowed, checked) = kotlinFiles(main).partition { file ->
            val path = file.relativeTo(main).invariantSeparatorsPath
            path.startsWith("com/cashu/me/ui/") || path.startsWith("com/cashu/me/App/")
        }
        assertTrue("expected the screens to use Compose", allowed.any { usesUi(it) })
        assertTrue("expected to find files outside the ui, found ${checked.size}", checked.size >= 100)

        assertEquals(
            "Move what the screen needs into ui, or hand it in from App",
            emptyList<String>(),
            checked.filter(::usesUi).map { it.path },
        )
    }

    private fun usesUi(file: File): Boolean = UI_IMPORT.containsMatchIn(file.readText())

    private fun sourceSets(): List<File> =
        sourceDirectory().listFiles().orEmpty()
            .flatMap { listOf(File(it, "java"), File(it, "kotlin")) }
            .filter { it.isDirectory }

    private fun sourceDirectory(): File =
        sequenceOf(File("src"), File("app/src"))
            .firstOrNull { File(it, "main/java/com/cashu/me").isDirectory }
            ?: error("cannot locate the source directory")

    private fun kotlinFiles(root: File): List<File> =
        root.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()

    private companion object {
        val PACKAGE = Regex("""^package ([\w.]+)""", RegexOption.MULTILINE)
        val UI_IMPORT = Regex("""^import (androidx\.compose|com\.cashu\.me\.ui)\.""", RegexOption.MULTILINE)
    }
}
