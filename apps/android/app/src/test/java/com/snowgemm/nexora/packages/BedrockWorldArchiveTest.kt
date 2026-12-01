package com.snowgemm.nexora.packages

import java.io.File
import java.util.zip.ZipFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

@RunWith(JUnit4::class)
class BedrockWorldArchiveTest {
    private val temporary = TemporaryFolder()

    @Test
    fun createsMcworldWithBedrockFilesAtArchiveRoot() {
        temporary.create()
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
        temporary.create()
        val world = temporary.newFolder("incomplete")
        File(world, "level.dat").writeBytes(byteArrayOf(1))
        BedrockWorldArchive.validateWorldDirectory(world)
    }

    @Test
    fun createsUniquePortableFolderNames() {
        assertEquals(
            "My World (2)",
            BedrockWorldArchive.uniqueFolderName("My World", listOf("My World"))
        )
        assertEquals(
            "Imported World",
            BedrockWorldArchive.uniqueFolderName("CON", emptyList())
        )
    }
}
