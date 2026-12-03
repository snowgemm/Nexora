package com.snowgemm.nexora.saf

import android.content.Context
import android.content.Intent
import android.os.OperationCanceledException
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import androidx.test.ext.junit.runners.AndroidJUnit4

@RunWith(AndroidJUnit4::class)
class SafTreeGatewayDocumentsProviderTest {
    private val instrumentation
        get() = InstrumentationRegistry.getInstrumentation()

    /** Context of the DocumentsProvider APK. */
    private val providerContext: Context
        get() = instrumentation.context

    /** The launcher app that consumes the persisted URI grant. */
    private val context: Context
        get() = instrumentation.targetContext

    @Test
    fun importsNestedDocumentsAndPreservesEmptyDirectories() {
        val root = FixtureDocumentsProvider.reset(providerContext)
        File(root, "minecraftWorlds/World One/db").apply { mkdirs() }
        File(root, "minecraftWorlds/World One/empty-folder").mkdirs()
        File(root, "minecraftWorlds/World One/level.dat").writeText("level-data")
        File(root, "minecraftWorlds/World One/db/000001.ldb").writeBytes(byteArrayOf(1, 2, 3, 4))

        withTreeGrant(Intent.FLAG_GRANT_READ_URI_PERMISSION) { grant ->
            val gateway = SafTreeGateway(context, grant)
            val rootChildren = gateway.listChildren()
            assertEquals(listOf("minecraftWorlds"), rootChildren.map { it.displayName })

            val worlds = gateway.listChildren(rootChildren.single().uri)
            assertEquals(listOf("World One"), worlds.map { it.displayName })

            val progress = mutableListOf<SafTransferProgress>()
            gateway.importTreeToWorkspace(
                limits = SafImportLimits(minFreeSpaceBytes = 0),
                onProgress = { progress.add(it) }
            ).use { snapshot ->
                assertEquals(2, snapshot.report.fileCount)
                assertEquals(14L, snapshot.report.totalBytes)
                assertEquals("level-data", File(
                    snapshot.directory,
                    "minecraftWorlds/World One/level.dat"
                ).readText())
                assertTrue(File(
                    snapshot.directory,
                    "minecraftWorlds/World One/db/000001.ldb"
                ).isFile)
                assertTrue(File(
                    snapshot.directory,
                    "minecraftWorlds/World One/empty-folder"
                ).isDirectory)
                assertTrue(progress.isNotEmpty())
                assertTrue(progress.last().totalBytesCopied >= snapshot.report.totalBytes)
            }
        }
    }

    @Test
    fun exportsWorkspaceIntoNewProviderDirectoryAndReadsItBack() {
        val root = FixtureDocumentsProvider.reset(providerContext)
        withTreeGrant(
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        ) { grant ->
            val workspace = File(context.cacheDir, "nexora-saf/provider-export-fixture")
            workspace.deleteRecursively()
            File(workspace, "world/db").apply { mkdirs() }
            File(workspace, "world/empty").mkdirs()
            File(workspace, "world/level.dat").writeText("exported-level")
            File(workspace, "world/db/000001.ldb").writeBytes(byteArrayOf(9, 8, 7))
            try {
                val report = SafTreeGateway(context, grant).exportWorkspaceToNewChild(
                    sourceDirectory = workspace,
                    displayName = "Nexora Backup",
                    limits = SafImportLimits(minFreeSpaceBytes = 0)
                )
                assertEquals("Nexora Backup", report.displayName)
                assertEquals(2, report.fileCount)
                assertEquals(17L, report.totalBytesWritten)
                assertEquals(
                    "exported-level",
                    File(root, "Nexora Backup/world/level.dat").readText()
                )
                assertTrue(File(root, "Nexora Backup/world/empty").isDirectory)
                assertEquals(
                    "Nexora Backup",
                    android.provider.DocumentsContract.getDocumentId(report.documentUri)
                )
            } finally {
                workspace.deleteRecursively()
            }
        }
    }

    @Test
    fun removesEveryCreatedDocumentAfterProviderWriteFailure() {
        val root = FixtureDocumentsProvider.reset(providerContext)
        withTreeGrant(
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        ) { grant ->
            val workspace = File(context.cacheDir, "nexora-saf/provider-failure-fixture")
            workspace.deleteRecursively()
            File(workspace, "world").mkdirs()
            File(workspace, "world/level.dat").writeText("partial-write")
            FixtureDocumentsProvider.injectWriteFailure("Nexora Failed/world/level.dat")
            try {
                val failure = runCatching {
                    SafTreeGateway(context, grant).exportWorkspaceToNewChild(
                        sourceDirectory = workspace,
                        displayName = "Nexora Failed",
                        limits = SafImportLimits(minFreeSpaceBytes = 0)
                    )
                }.exceptionOrNull()
                val partial = failure as? SafPartialTreeExportException
                assertTrue("Expected a structured partial-export failure, got " + failure, partial != null)
                assertTrue(partial!!.cleanupComplete)
                assertEquals(0, partial.remainingDocuments)
                assertFalse(File(root, "Nexora Failed").exists())
            } finally {
                FixtureDocumentsProvider.injectWriteFailure(null)
                workspace.deleteRecursively()
            }
        }
    }

    @Test
    fun rejectsARevokedPersistedTreeGrantBeforeQueryingProvider() {
        FixtureDocumentsProvider.reset(providerContext)
        val uri = FixtureDocumentsProvider.grantTree(
            providerContext,
            context,
            Intent.FLAG_GRANT_READ_URI_PERMISSION
        )
        val grant = SafPersistedGrant(
            uriString = uri.toString(),
            modeFlags = Intent.FLAG_GRANT_READ_URI_PERMISSION,
            isTree = true
        )
        val gateway = SafTreeGateway(context, grant)
        try {
            grant.release(context.contentResolver)
            val failure = runCatching { gateway.listChildren() }.exceptionOrNull()
            assertTrue(failure is IOException)
            assertTrue(failure?.message.orEmpty().contains("permission"))
        } finally {
            providerContext.revokeUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    @Test
    fun observesCancellationBeforeStartingTreeImport() {
        val root = FixtureDocumentsProvider.reset(providerContext)
        File(root, "world").mkdirs()
        withTreeGrant(Intent.FLAG_GRANT_READ_URI_PERMISSION) { grant ->
            val signal = android.os.CancellationSignal().apply { cancel() }
            val failure = runCatching {
                SafTreeGateway(context, grant).importTreeToWorkspace(
                    limits = SafImportLimits(minFreeSpaceBytes = 0),
                    cancellationSignal = signal
                )
            }.exceptionOrNull()
            assertTrue(failure is OperationCanceledException)
            val workspaceBase = File(context.cacheDir, "nexora-saf")
            assertFalse(
                workspaceBase.listFiles().orEmpty().any {
                    it.name.startsWith("tree-")
                }
            )
        }
    }

    private inline fun withTreeGrant(
        modeFlags: Int,
        block: (SafPersistedGrant) -> Unit
    ) {
        val uri = FixtureDocumentsProvider.grantTree(providerContext, context, modeFlags)
        val grant = SafPersistedGrant(
            uriString = uri.toString(),
            modeFlags = modeFlags,
            isTree = true
        )
        try {
            assertTrue(grant.hasPersistedAccess(
                context.contentResolver,
                requireRead = (modeFlags and Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0,
                requireWrite = (modeFlags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION) != 0
            ))
            block(grant)
        } finally {
            grant.release(context.contentResolver)
            providerContext.revokeUriPermission(uri, modeFlags)
        }
    }
}
