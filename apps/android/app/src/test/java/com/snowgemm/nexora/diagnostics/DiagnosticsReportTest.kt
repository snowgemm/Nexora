package com.snowgemm.nexora.diagnostics

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DiagnosticsReportTest {
    private fun sampleInput(
        lastOperationStatus: String? = null,
        lastOperationError: String? = null,
        crashReports: List<DiagnosticsCrashSummary> = emptyList(),
        abis: List<String> = listOf("arm64-v8a", "x86_64")
    ) = DiagnosticsInput(
        generatedAtMs = 1_700_000_000_000L,
        app = DiagnosticsAppInfo(
            versionName = "0.1.0",
            versionCode = 42L,
            flavor = "nightly",
            debug = true
        ),
        device = DiagnosticsDeviceInfo(
            sdkInt = 36,
            release = "16",
            manufacturer = "Google",
            model = "Pixel 9",
            abis = abis
        ),
        coreVersion = "0.1.0",
        storage = DiagnosticsStorageInfo(
            libraryGrantPresent = true,
            worldsGrantPresent = false,
            setupGuideDismissed = false
        ),
        lastOperationStatus = lastOperationStatus,
        lastOperationError = lastOperationError,
        crashReports = crashReports
    )

    @Test
    fun buildsBoundedStructuredJson() {
        val json = DiagnosticsReport.build(sampleInput())

        assertTrue(json.startsWith("{"))
        assertTrue(json.endsWith("}"))
        assertTrue(json.contains("\"schemaVersion\":1"))
        assertTrue(json.contains("\"versionName\":\"0.1.0\""))
        assertTrue(json.contains("\"versionCode\":42"))
        assertTrue(json.contains("\"flavor\":\"nightly\""))
        assertTrue(json.contains("\"debug\":true"))
        assertTrue(json.contains("\"sdkInt\":36"))
        assertTrue(json.contains("\"libraryGrantPresent\":true"))
        assertTrue(json.contains("\"worldsGrantPresent\":false"))
        assertTrue(json.contains("\"core\":{\"version\":\"0.1.0\"}"))
        assertFalse("report must not contain raw newlines", json.contains('\n'))
    }

    @Test
    fun emitsNullForMissingOptionalFields() {
        val input = sampleInput().copy(coreVersion = null, lastOperationStatus = null)
        val json = DiagnosticsReport.build(input)

        assertTrue(json.contains("\"core\":{\"version\":null}"))
        assertTrue(json.contains("\"status\":null"))
        assertTrue(json.contains("\"error\":null"))
    }

    @Test
    fun escapesControlAndQuoteCharacters() {
        val json = DiagnosticsReport.build(
            sampleInput(lastOperationError = "boom \"quoted\"\nline\ttwo\\end")
        )

        assertTrue(json.contains("boom \\\"quoted\\\"\\nline\\ttwo\\\\end"))
        assertFalse(json.contains('\n'))
        assertFalse(json.contains('\t'))
    }

    @Test
    fun redactsUrisAndAbsolutePathsWithoutLosingMessageText() {
        val json = DiagnosticsReport.build(
            sampleInput(
                lastOperationStatus = "Staged /storage/emulated/0/Minecraft/worlds",
                lastOperationError = "content://com.android.externalstorage.documents/tree/primary%3AX failed"
            )
        )

        assertTrue(json.contains("Staged <path>"))
        assertTrue(json.contains("<uri> failed"))
        assertFalse(json.contains("/storage/emulated/0"))
        assertFalse(json.contains("content://"))
    }

    @Test
    fun redactsWindowsPaths() {
        val json = DiagnosticsReport.build(
            sampleInput(lastOperationError = "cannot open C:\\Users\\player\\saves")
        )

        assertTrue(json.contains("cannot open <path>"))
        assertFalse(json.contains("C:\\\\Users"))
    }

    @Test
    fun boundsLongStringsAndListSizes() {
        val crashes = (1..8).map { index ->
            DiagnosticsCrashSummary(
                name = "crash-$index.txt",
                sizeBytes = 100L,
                tail = "tail-$index " + "x".repeat(500)
            )
        }
        val json = DiagnosticsReport.build(
            sampleInput(
                lastOperationStatus = "y".repeat(10_000),
                crashReports = crashes,
                abis = (0..11).map { "abi$it" }
            )
        )

        assertTrue("report stayed bounded", json.length < 8_000)
        assertTrue(json.contains("crash-5.txt"))
        assertFalse(json.contains("crash-6.txt"))
        assertTrue(json.contains("\"abi7\""))
        assertFalse(json.contains("\"abi8\""))
    }

    @Test
    fun capsCrashTails() {
        val markerAtEnd = "END-MARKER"
        val json = DiagnosticsReport.build(
            sampleInput(
                crashReports = listOf(
                    DiagnosticsCrashSummary(
                        name = "crash-a.txt",
                        sizeBytes = 50_000L,
                        tail = "java.lang.IllegalStateException: boom at x /data/user/0/app/files\n" +
                            "z".repeat(10_000) +
                            markerAtEnd
                    )
                )
            )
        )

        assertTrue(json.contains("java.lang.IllegalStateException"))
        assertTrue(json.contains("<path>"))
        assertFalse(json.contains("/data/user/0"))
        assertFalse("tail beyond the cap is dropped", json.contains(markerAtEnd))
    }

    @Test
    fun redactsPathsIdempotently() {
        val once = DiagnosticsReport.redactPaths("see /storage/emulated/0/Download/file.zip")
        val twice = DiagnosticsReport.redactPaths(once)

        assertTrue(once.contains("<path>"))
        assertTrue(once == twice)
    }
}
