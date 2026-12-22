package com.snowgemm.nexora.saf

import android.content.Intent
import android.provider.DocumentsContract
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Performance and storage-use profiling for the SAF transfer path (roadmap:
 * performance profiling).
 *
 * Builds a deterministic synthetic tree on the fixture provider, then measures
 * provider-to-workspace import and workspace-to-provider export throughput.
 * Results are emitted on the `NexoraProfile` logcat tag as `PROFILE ...` lines,
 * which CI surfaces as workflow annotations and job summary entries.
 */
@RunWith(AndroidJUnit4::class)
class SafTransferProfileInstrumentedTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    /** Context of the DocumentsProvider APK. */
    private val providerContext
        get() = instrumentation.context

    /** The launcher app that consumes the persisted URI grant. */
    private val context
        get() = instrumentation.targetContext

    @Test
    fun profilesProviderImportAndExportThroughput() {
        val modeFlags = Intent.FLAG_GRANT_READ_URI_PERMISSION or
            Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        val treeUri = FixtureDocumentsProvider.grantTree(providerContext, context, modeFlags)
        val grant = SafPersistedGrant(
            uriString = treeUri.toString(),
            modeFlags = modeFlags,
            isTree = true
        )
        try {
            val resolver = context.contentResolver
            val rootDocumentUri = DocumentsContract.buildDocumentUriUsingTree(
                treeUri, DocumentsContract.getTreeDocumentId(treeUri)
            )
            val fileCount = 12
            val bytesPerFile = 256 * 1024
            val block = ByteArray(bytesPerFile) { index -> (index % 251).toByte() }

            val buildStarted = System.nanoTime()
            var written = 0L
            repeat(fileCount) { index ->
                val createdId = DocumentsContract.getDocumentId(
                    requireNotNull(
                        DocumentsContract.createDocument(
                            resolver,
                            rootDocumentUri,
                            "application/octet-stream",
                            "profile-%02d.bin".format(index)
                        )
                    )
                )
                val documentUri = DocumentsContract.buildDocumentUriUsingTree(
                    treeUri, createdId
                )
                resolver.openOutputStream(documentUri, "w")!!.use { output ->
                    output.write(block)
                }
                written += block.size.toLong()
            }
            val buildSeconds = (System.nanoTime() - buildStarted) / 1_000_000_000.0
            Log.i(
                TAG,
                "PROFILE fixture_build files=$fileCount bytes=$written " +
                    "seconds=${"%.3f".format(buildSeconds)}"
            )

            val gateway = SafTreeGateway(context, grant)
            val importStarted = System.nanoTime()
            gateway.importTreeToWorkspace(
                limits = SafImportLimits(minFreeSpaceBytes = 0)
            ).use { snapshot ->
                val importSeconds = (System.nanoTime() - importStarted) / 1_000_000_000.0
                val importedBytes = snapshot.report.totalBytes
                Log.i(
                    TAG,
                    "PROFILE saf_import files=${snapshot.report.fileCount} " +
                        "bytes=$importedBytes seconds=${"%.3f".format(importSeconds)} " +
                        "mb_s=${"%.1f".format(megabytesPerSecond(importedBytes, importSeconds))}"
                )
                assertTrue(
                    "The profile import must copy the synthetic corpus",
                    snapshot.report.fileCount >= fileCount
                )

                val exportStarted = System.nanoTime()
                val report = gateway.exportWorkspaceToNewChild(
                    sourceDirectory = snapshot.directory,
                    displayName = "nexora-profile-export",
                    limits = SafImportLimits(minFreeSpaceBytes = 0)
                )
                val exportSeconds = (System.nanoTime() - exportStarted) / 1_000_000_000.0
                Log.i(
                    TAG,
                    "PROFILE saf_export files=${report.fileCount} " +
                        "bytes=${report.totalBytesWritten} " +
                        "seconds=${"%.3f".format(exportSeconds)} " +
                        "mb_s=${"%.1f".format(megabytesPerSecond(report.totalBytesWritten, exportSeconds))}"
                )
                assertTrue(report.fileCount >= 1)
            }
        } finally {
            grant.release(context.contentResolver)
            providerContext.revokeUriPermission(treeUri, modeFlags)
            runCatching { context.contentResolver.delete(treeUri, null, null) }
        }
    }

    private fun megabytesPerSecond(bytes: Long, seconds: Double): Double {
        return (bytes.toDouble() / 1_000_000.0) / seconds.coerceAtLeast(1e-9)
    }

    private companion object {
        const val TAG = "NexoraProfile"
    }
}
