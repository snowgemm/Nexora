package com.snowgemm.nexora.packages

import java.io.File
import java.util.zip.ZipFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

@RunWith(JUnit4::class)
class BedrockWorldArchiveTest {
    @get:Rule
    val temporary = TemporaryFolder()

    @Test
    fun createsMcworldWithBedrockFilesAtArchiveRoot() {
        val world = temporary.newFolder("Survival")
        val database = File(world, "db")
        assertTrue(database.mkdir())
        File(world, "level.dat").writeBytes(byteArrayOf(1, 2, 3, 4))
        File(database, "CURRENT").writeText("MANIFEST-000001\n")
        File(world, "resource_packs").mkdir()

        val archive = File(temporary.root, "Survival.mcworld")
        val report = BedrockWorldArchive.createArchive(world, archive)

        assertEquals(2, report.fileCount)
        assertEquals(2, report.directoryCount)
        assertTrue(report.archiveSizeBytes > 0)
        ZipFile(archive).use { zip ->
            assertTrue(zip.getEntry("level.dat") != null)
            assertTrue(zip.getEntry("db/CURRENT") != null)
            assertTrue(zip.getEntry("resource_packs/") != null)
            assertFalse(zip.getEntry("Survival/level.dat") != null)
        }
    }

    @Test(expected = java.io.IOException::class)
    fun refusesFoldersWithoutBedrockDatabase() {
        val world = temporary.newFolder("incomplete")
        File(world, "level.dat").writeBytes(byteArrayOf(1))
        BedrockWorldArchive.validateWorldDirectory(world)
    }

    @Test
    fun estimatesArchiveSpaceWithoutAlwaysReservingOneGiB() {
        val estimate = BedrockWorldArchive.estimateArchiveBytes(
            uncompressedBytes = 128L * 1024 * 1024,
            fileCount = 2_000
        )
        assertTrue(estimate in (128L * 1024 * 1024)..(256L * 1024 * 1024))
        assertEquals(
            BedrockWorldArchive.MAX_ARCHIVE_BYTES,
            BedrockWorldArchive.estimateArchiveBytes(
                uncompressedBytes = 2L * 1024 * 1024 * 1024,
                fileCount = 20_000
            )
        )
    }

    @Test
    fun createsUniquePortableFolderNames() {
        assertEquals(
            "My World (2)",
            BedrockWorldArchive.uniqueFolderName("My World", listOf("My World"))
        )
        assertEquals(
            "_CON",
            BedrockWorldArchive.uniqueFolderName("CON", emptyList())
        )
    }
}
