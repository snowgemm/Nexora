package com.snowgemm.nexora.core

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class NexoraNativeInstrumentedTest {
    @Test fun loadsRustCoreAndValidatesPortableArchivePaths() {
        val version=NexoraNative.coreVersionOrNull()
        assertNotNull(version)
        assertTrue(requireNotNull(version).startsWith("Nexora Core "))
        assertEquals("worlds/primary/level.dat",NexoraNative.validateArchivePath("worlds\\primary\\level.dat").getOrThrow())
        assertTrue(NexoraNative.validateArchivePath("../outside").isFailure)
        assertTrue(NexoraNative.validateArchivePath("C:\\outside\\file.dat").isFailure)
    }

    @Test fun createsVerifiesPlansAndRestoresBackupThroughJni() = withTempDir { root ->
        val source=File(root,"source")
        writeFile(source,"worlds/primary/level.dat","level-data")
        writeFile(source,"options.txt","options")
        val archive=File(root,"backup.nexora.zip")
        val created=NexoraNative.createBackup(source,archive)
        assertTrue(archive.isFile)
        assertEquals(2,created.fileCount)
        assertEquals(17L,created.totalSizeBytes)
        val verified=NexoraNative.verifyBackup(archive)
        assertEquals(created.fileCount,verified.fileCount)
        assertEquals(created.totalSizeBytes,verified.totalSizeBytes)
        assertEquals(1,verified.formatVersion)
        val destination=File(root,"restored-world")
        val plan=NexoraNative.planRestore(archive,destination)
        assertTrue(plan.canRestoreAtomically)
        assertFalse(plan.destinationRootExists)
        assertEquals(2,plan.fileCount)
        assertEquals(2,plan.filesToCreate)
        assertEquals(0,plan.conflictCount)
        val restored=NexoraNative.restoreBackup(archive,destination)
        assertEquals(2,restored.fileCount)
        assertEquals(17L,restored.totalSizeBytes)
        assertEquals("level-data",File(destination,"worlds/primary/level.dat").readText())
        assertEquals("options",File(destination,"options.txt").readText())
        val existing=File(root,"existing-world").apply { mkdirs() }
        File(existing,"keep.txt").writeText("preserve")
        assertFalse(NexoraNative.planRestore(archive,existing).canRestoreAtomically)
        assertThrows(IOException::class.java) { NexoraNative.restoreBackup(archive,existing) }
        assertEquals("preserve",File(existing,"keep.txt").readText())
        val oldSize=archive.length()
        assertThrows(IOException::class.java) { NexoraNative.createBackup(source,archive) }
        assertEquals(oldSize,archive.length())
    }

    @Test fun inspectsAndExtractsWorldArchiveThroughJni() = withTempDir { root ->
        val archive=File(root,"sample.mcworld")
        ZipOutputStream(FileOutputStream(archive)).use { zip ->
            listOf("level.dat" to "level-data","db/000001.ldb" to "chunk-data").forEach { (name,data) ->
                zip.putNextEntry(ZipEntry(name)); zip.write(data.toByteArray()); zip.closeEntry()
            }
        }
        val inspection=NexoraNative.inspectWorldArchive(archive)
        assertEquals(2,inspection.fileCount)
        assertEquals(0,inspection.directoryCount)
        assertEquals(20L,inspection.totalSizeBytes)
        assertTrue(inspection.hasLevelDat)
        assertTrue(inspection.hasDatabaseFiles)
        val destination=File(root,"extracted-world")
        val result=NexoraNative.extractWorldArchive(archive,destination)
        assertEquals(2,result.fileCount)
        assertEquals(20L,result.totalSizeBytes)
        assertEquals("level-data",File(destination,"level.dat").readText())
        assertEquals("chunk-data",File(destination,"db/000001.ldb").readText())
    }

    @Test fun rejectsTruncatedAndZip64ArchivesWithoutCreatingDestinations() = withTempDir { root ->
        val truncated=File(root,"truncated.zip").apply { writeBytes(byteArrayOf(0x50,0x4b,0x03,0x04)) }
        val tr=File(root,"truncated-restore"); val te=File(root,"truncated-extract")
        assertThrows(IOException::class.java) { NexoraNative.verifyBackup(truncated) }
        assertThrows(IOException::class.java) { NexoraNative.planRestore(truncated,tr) }
        assertThrows(IOException::class.java) { NexoraNative.restoreBackup(truncated,tr) }
        assertThrows(IOException::class.java) { NexoraNative.inspectWorldArchive(truncated) }
        assertThrows(IOException::class.java) { NexoraNative.extractWorldArchive(truncated,te) }
        assertFalse(tr.exists()); assertFalse(te.exists())
        val zip64=File(root,"zip64.zip").apply { writeBytes(zip64Fixture()) }
        val zr=File(root,"zip64-restore"); val ze=File(root,"zip64-extract")
        val bf=assertThrows(IOException::class.java) { NexoraNative.verifyBackup(zip64) }
        assertTrue(bf.message.orEmpty().contains("ZIP64",ignoreCase=true))
        val wf=assertThrows(IOException::class.java) { NexoraNative.inspectWorldArchive(zip64) }
        assertTrue(wf.message.orEmpty().contains("ZIP64",ignoreCase=true))
        assertThrows(IOException::class.java) { NexoraNative.planRestore(zip64,zr) }
        assertThrows(IOException::class.java) { NexoraNative.restoreBackup(zip64,zr) }
        assertThrows(IOException::class.java) { NexoraNative.extractWorldArchive(zip64,ze) }
        assertFalse(zr.exists()); assertFalse(ze.exists())
    }

    private fun withTempDir(block:(File)->Unit) {
        val context=ApplicationProvider.getApplicationContext<Context>()
        val root=File(context.cacheDir,"nexora-jni-${UUID.randomUUID()}")
        assertTrue(root.mkdirs())
        try { block(root) } finally { root.deleteRecursively() }
    }
    private fun writeFile(root:File,path:String,contents:String) {
        val file=File(root,path)
        assertTrue(file.parentFile?.let { it.isDirectory || it.mkdirs() } == true)
        file.writeText(contents)
    }
    private fun zip64Fixture():ByteArray = ByteArrayOutputStream().use { out ->
        out.write(byteArrayOf(0x50,0x4b,0x06,0x07)); out.write(ByteArray(16))
        out.write(byteArrayOf(0x50,0x4b,0x05,0x06)); out.write(ByteArray(18))
        out.toByteArray()
    }
}
