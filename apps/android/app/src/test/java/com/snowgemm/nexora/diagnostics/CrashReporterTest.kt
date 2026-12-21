package com.snowgemm.nexora.diagnostics

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CrashReporterTest {
    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun listsOnlyCrashFilesNewestFirst() {
        val directory = folder.newFolder("crash-reports")
        val older = File(directory, "crash-older.txt").apply {
            writeText("old")
            setLastModified(1_000L)
        }
        val newer = File(directory, "crash-newer.txt").apply {
            writeText("new")
            setLastModified(2_000L)
        }
        File(directory, "notes.txt").writeText("ignored")

        val listed = CrashReporter.listReports(directory)

        assertEquals(listOf(newer, older), listed)
    }

    @Test
    fun returnsEmptyListForMissingDirectory() {
        val missing = File(folder.root, "does-not-exist")
        assertEquals(emptyList<File>(), CrashReporter.listReports(missing))
    }

    @Test
    fun readTailKeepsHeadAndRedactsPaths() {
        val report = folder.newFile("crash-sample.txt")
        report.writeText(
            "time=20261221-101500\n" +
                "java.lang.IllegalStateException: boom at /data/user/0/com.snowgemm.nexora/files/x\n" +
                "z".repeat(20_000)
        )

        val tail = CrashReporter.readTail(report, maxChars = 512)

        assertTrue(tail.startsWith("time=20261221-101500"))
        assertTrue(tail.contains("java.lang.IllegalStateException"))
        assertTrue(tail.contains("<path>"))
        assertFalse(tail.contains("/data/user/0"))
        assertTrue(tail.length <= 512)
    }

    @Test
    fun pruneKeepsNewestReportsOnly() {
        val directory = folder.newFolder("crash-reports")
        val files = (1..5).map { index ->
            File(directory, "crash-$index.txt").apply {
                writeText("report $index")
                setLastModified(index * 1_000L)
            }
        }

        CrashReporter.prune(directory, maxFiles = 2)

        val remaining = CrashReporter.listReports(directory).map { it.name }
        assertEquals(listOf("crash-5.txt", "crash-4.txt"), remaining)
        assertFalse(files[0].exists())
        assertFalse(files[2].exists())
        assertTrue(files[4].exists())
    }
}
