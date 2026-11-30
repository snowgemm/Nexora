package com.snowgemm.nexora.saf

import java.io.File
import java.io.IOException
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SafWorkspaceTreeScannerTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun scansNestedDirectoriesAndFilesInParentFirstOrder() {
        val base = temporaryFolder.newFolder("private")
        val source = File(base, "restore").apply { mkdir() }
        File(source, "worlds").mkdir()
        File(source, "worlds/level.dat").writeBytes(byteArrayOf(1, 2, 3))
        File(source, "options.txt").writeText("ok")

        val tree = SafWorkspaceTreeScanner.scan(source, base, SafImportLimits())

        assertEquals(2, tree.fileCount)
        assertEquals(5L, tree.totalBytes)
        assertEquals(
            listOf("options.txt", "worlds", "worlds/level.dat"),
            tree.entries.map { it.relativePath }
        )
        assertEquals(listOf(false, true, false), tree.entries.map { it.isDirectory })
    }

    @Test
    fun rejectsReservedMetadataNamespaceBeforeProviderWrites() {
        val base = temporaryFolder.newFolder("private")
        val source = File(base, "restore").apply { mkdir() }
        File(source, "__nexora__").mkdir()
        File(source, "__nexora__/payload").writeText("not user data")

        assertThrows(IOException::class.java) {
            SafWorkspaceTreeScanner.scan(source, base, SafImportLimits())
        }
    }

    @Test
    fun rejectsCaseCollisionsAndOversizedFiles() {
        val base = temporaryFolder.newFolder("private")
        val source = File(base, "restore").apply { mkdir() }
        File(source, "World.dat").writeText("a")
        File(source, "world.dat").writeText("b")

        assertThrows(IOException::class.java) {
            SafWorkspaceTreeScanner.scan(source, base, SafImportLimits())
        }

        val largeSource = File(base, "large").apply { mkdir() }
        File(largeSource, "large.dat").writeText("too large")
        val limited = SafImportLimits(maxFileBytes = 1)
        assertThrows(SafTransferLimitException::class.java) {
            SafWorkspaceTreeScanner.scan(largeSource, base, limited)
        }
    }

    @Test
    fun rejectsSymbolicLinks() {
        val base = temporaryFolder.newFolder("private")
        val source = File(base, "restore").apply { mkdir() }
        val outside = File(temporaryFolder.root, "outside.txt").apply { writeText("outside") }
        Files.createSymbolicLink(File(source, "linked.txt").toPath(), outside.toPath())

        assertThrows(IOException::class.java) {
            SafWorkspaceTreeScanner.scan(source, base, SafImportLimits())
        }
    }
}
