package com.snowgemm.nexora.saf

import android.content.Context
import android.content.Intent
import android.os.OperationCanceledException
import android.provider.DocumentsContract
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.IOException
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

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
        withTreeGrant(Intent.FLAG_GRANT_READ_URI_PERMISSION) { grant ->
            val gateway = SafTreeGateway(context, grant)
            val rootChildren = gateway.listChildren()
            val worldsFolder = rootChildren.single { it.displayName == "minecraftWorlds" }
            val worlds = gateway.listChildren(worldsFolder.uri)
            assertEquals(listOf("World One"), worlds.map { it.displayName })

            val progress = mutableListOf<SafTransferProgress>()
            gateway.importTreeToWorkspace(
                limits = SafImportLimits(minFreeSpaceBytes = 0),
                onProgress = { progress.add(it) }
            ).use { snapshot ->
                assertEquals(2, snapshot.report.fileCount)
                assertEquals(14L, snapshot.report.totalBytes)
                assertEquals(
                    "level-data",
                    File(snapshot.directory, "minecraftWorlds/World One/level.dat").readText()
                )
                assertTrue(
                    File(snapshot.directory, "minecraftWorlds/World One/db/000001.ldb").isFile
                )
                assertTrue(
                    File(snapshot.directory, "minecraftWorlds/World One/empty-folder").isDirectory
                )
                assertTrue(progress.isNotEmpty())
                assertTrue(progress.last().totalBytesCopied >= snapshot.report.totalBytes)
            }
        }
    }

    @Test
    fun exportsWorkspaceIntoNewProviderDirectoryAndReadsItBack() {
        withTreeGrant(
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        ) { grant ->
            val workspace = newWorkspace("provider-export-fixture")
            val destinationName = "Nexora Backup-${UUID.randomUUID()}"
            File(workspace, "world/db").apply { mkdirs() }
            File(workspace, "world/empty").mkdirs()
            File(workspace, "world/level.dat").writeText("exported-level")
            File(workspace, "world/db/000001.ldb").writeBytes(byteArrayOf(9, 8, 7))
            try {
                val gateway = SafTreeGateway(context, grant)
                val report = gateway.exportWorkspaceToNewChild(
                    sourceDirectory = workspace,
                    displayName = destinationName,
                    limits = SafImportLimits(minFreeSpaceBytes = 0)
                )
                assertEquals(destinationName, report.displayName)
                assertEquals(2, report.fileCount)
                assertEquals(17L, report.totalBytesWritten)
                assertEquals(
                    destinationName,
                    DocumentsContract.getDocumentId(report.documentUri).substringAfterLast('/')
                )

                val backup = gateway.listChildren().single { it.displayName == destinationName }
                val world = gateway.listChildren(backup.uri).single { it.displayName == "world" }
                val children = gateway.listChildren(world.uri)
                assertTrue(children.any { it.isDirectory && it.displayName == "empty" })
                val level = children.single { it.displayName == "level.dat" }
                val content = context.contentResolver.openInputStream(level.uri)
                    ?.bufferedReader()
                    ?.use { it.readText() }
                assertEquals("exported-level", content)

                val db = gateway.listChildren(children.single { it.displayName == "db" }.uri)
                    .single { it.displayName == "000001.ldb" }
                val dbBytes = context.contentResolver.openInputStream(db.uri)
                    ?.use { it.readBytes() }
                assertTrue(dbBytes.contentEquals(byteArrayOf(9, 8, 7)))
            } finally {
                workspace.deleteRecursively()
            }
        }
    }

    @Test
    fun removesEveryCreatedDocumentAfterProviderWriteFailure() {
        withTreeGrant(
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        ) { grant ->
            val workspace = newWorkspace("provider-failure-fixture")
            val destinationName = "Nexora Failed-${UUID.randomUUID()}"
            File(workspace, "world").mkdirs()
            File(workspace, "world/level.dat").writeText("partial-write")
            try {
                val gateway = SafTreeGateway(context, grant)
                val failure = runCatching {
                    gateway.exportWorkspaceToNewChild(
                        sourceDirectory = workspace,
                        displayName = destinationName,
                        limits = SafImportLimits(minFreeSpaceBytes = 0)
                    )
                }.exceptionOrNull()
                val partial = failure as? SafPartialTreeExportException
                assertTrue("Expected a structured partial-export failure, got " + failure, partial != null)
                assertTrue(partial!!.cleanupComplete)
                assertEquals(0, partial.remainingDocuments)
                assertFalse(gateway.listChildren().any { it.displayName == destinationName })
            } finally {
                workspace.deleteRecursively()
            }
        }
    }

    @Test
    fun rejectsARevokedPersistedTreeGrantBeforeQueryingProvider() {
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
        withTreeGrant(Intent.FLAG_GRANT_READ_URI_PERMISSION) { grant ->
            val workspaceBase = File(context.cacheDir, "nexora-saf")
            val before = workspaceBase.listFiles().orEmpty().map { it.name }.toSet()
            val signal = android.os.CancellationSignal().apply { cancel() }
            val failure = runCatching {
                SafTreeGateway(context, grant).importTreeToWorkspace(
                    limits = SafImportLimits(minFreeSpaceBytes = 0),
                    cancellationSignal = signal
                )
            }.exceptionOrNull()
            assertTrue(failure is OperationCanceledException)
            val after = workspaceBase.listFiles().orEmpty().map { it.name }.toSet()
            assertEquals(before, after)
        }
    }

    private fun newWorkspace(name: String): File =
        File(context.cacheDir, "nexora-saf/$name").apply {
            deleteRecursively()
            if (!mkdirs()) throw IOException("Could not create SAF test workspace")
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
            assertTrue(
                grant.hasPersistedAccess(
                    context.contentResolver,
                    requireRead = (modeFlags and Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0,
                    requireWrite = (modeFlags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION) != 0
                )
            )
            block(grant)
        } finally {
            grant.release(context.contentResolver)
            providerContext.revokeUriPermission(uri, modeFlags)
        }
    }
}
